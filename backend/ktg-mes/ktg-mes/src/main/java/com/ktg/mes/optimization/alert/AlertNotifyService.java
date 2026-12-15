package com.ktg.mes.optimization.alert;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.db.ReplicaDelayMonitor;
import com.ktg.mes.optimization.monitor.RequestMetrics;
import com.ktg.mes.optimization.monitor.SlowSqlService;

/**
 * 告警通知渠道（OPS-05）：阈值巡检 + 飞书/企业微信 Webhook 与 SMTP 邮件双通道触达 + 冷却去重。
 *
 * <p>巡检数据源：</p>
 * <ul>
 *   <li>{@link ReplicaDelayMonitor}：从库复制延迟超过 {@code mes.alert.replica-delay-seconds}
 *       或复制线程停止；</li>
 *   <li>{@link RequestMetrics}：最近一分钟慢请求数；</li>
 *   <li>{@link MesCacheManager}：定时巡检之间的增量缓存命中率；</li>
 *   <li>{@link SlowSqlService}：Druid 采集到的慢 SQL 超过 {@code mes.alert.slow-sql-ms}。</li>
 * </ul>
 *
 * <p>同一类告警在 {@code mes.alert.cooldown-seconds} 内只推送一次：三个实例共用 Redis
 * 冷却键 {@code mes:alert:cooldown:<type>}，由 SETNX 抢占，避免 Nginx 轮询到不同实例重复打扰；
 * Redis 不可用时退化为进程内冷却。支持飞书/企业微信 Webhook 与 SMTP 邮件独立或同时推送，
 * 两者均未配置时降级为 WARN 日志，不影响业务。</p>
 *
 * @author ktg
 */
@Service
public class AlertNotifyService
{
    private static final Logger log = LoggerFactory.getLogger(AlertNotifyService.class);

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 最近告警保留条数 */
    private static final int RECENT_LIMIT = 20;

    private boolean enabled;

    /** 飞书自定义机器人 Webhook；企业微信/自建网关同样接受该文本 JSON */
    private String webhook;

    /** SMTP 邮件告警开关与连接参数 */
    private boolean mailEnabled;
    private String mailHost;
    private int mailPort;
    private String mailUsername;
    private String mailPassword;
    private String mailFrom;
    private String mailTo;
    private boolean mailSsl;
    private boolean mailStarttls;
    private int mailTimeoutMs;

    /** 同类告警冷却秒数，防止阈值持续越界时刷屏 */
    private long cooldownSeconds;

    /** 从库延迟告警阈值（秒） */
    private long replicaDelayAlertSeconds;

    /** 慢 SQL 告警阈值（毫秒） */
    private long slowSqlAlertMs;

    /** 慢 SQL 条数阈值 */
    private int slowSqlAlertCount;

    private long checkIntervalMs;
    private long httpSlowCount;
    private double cacheHitRate;
    private long cacheMinLookups;

    // 仅定时巡检推进基线，避免用户手工检查清零本轮样本。
    private long lastLookups;
    private long lastHits;
    private long lastSampleMs = System.currentTimeMillis();
    private volatile Map<String, Object> lastCheck = Collections.emptyMap();

    @Autowired
    private MesCacheManager cacheManager;

    @Autowired
    private RequestMetrics requestMetrics;

    /** 配置首次使用时从 Environment 读取，避免过早注入拿不到 yml 配置 */
    private volatile boolean configLoaded;

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private Environment environment;

    @Autowired
    private SlowSqlService slowSqlService;

    @Autowired
    private ReplicaDelayMonitor replicaDelayMonitor;

    private final RestTemplate restTemplate = createRestTemplate();

    private final SmtpMailClient smtpMailClient = new SmtpMailClient();

    private final String instanceId = System.getenv().getOrDefault("HOSTNAME",
            "local-" + Long.toHexString(System.nanoTime()));

    /** 防止巡检任务重入 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    private final AtomicLong sentCount = new AtomicLong();

    private final AtomicLong failedCount = new AtomicLong();

    private final AtomicLong suppressedCount = new AtomicLong();

    private final AtomicLong mailSentCount = new AtomicLong();

    private final AtomicLong mailFailedCount = new AtomicLong();

    private final Deque<Map<String, Object>> recent = new ArrayDeque<>();

    /** Redis 不可用时的进程内冷却兜底 */
    private final ConcurrentMap<String, Long> localCooldown = new ConcurrentHashMap<>();

    @Scheduled(fixedDelayString = "${mes.alert.check-interval-ms:30000}",
            initialDelayString = "${mes.alert.initial-delay-ms:20000}")
    public void scheduledCheck()
    {
        ensureConfig();
        if (!enabled)
        {
            return;
        }
        evaluate(true);
    }

    /**
     * 配置在首次使用时读取：Environment 已加载 application.yml，读取结果与运行态一致。
     */
    private void ensureConfig()
    {
        if (configLoaded)
        {
            return;
        }
        synchronized (this)
        {
            if (configLoaded)
            {
                return;
            }
            enabled = environment.getProperty("mes.alert.enabled", Boolean.class, true);
            webhook = environment.getProperty("mes.alert.webhook", "");
            mailEnabled = environment.getProperty("mes.alert.mail.enabled", Boolean.class, false);
            mailHost = environment.getProperty("mes.alert.mail.host", "");
            mailPort = environment.getProperty("mes.alert.mail.port", Integer.class, 465);
            mailUsername = environment.getProperty("mes.alert.mail.username", "");
            mailPassword = environment.getProperty("mes.alert.mail.password", "");
            mailFrom = environment.getProperty("mes.alert.mail.from", "");
            mailTo = environment.getProperty("mes.alert.mail.to", "");
            mailSsl = environment.getProperty("mes.alert.mail.ssl", Boolean.class, true);
            mailStarttls = environment.getProperty("mes.alert.mail.starttls", Boolean.class, false);
            mailTimeoutMs = environment.getProperty("mes.alert.mail.timeout-ms", Integer.class, 5000);
            cooldownSeconds = environment.getProperty("mes.alert.cooldown-seconds", Long.class, 300L);
            replicaDelayAlertSeconds = environment.getProperty("mes.alert.replica-delay-seconds", Long.class, 2L);
            slowSqlAlertMs = environment.getProperty("mes.alert.slow-sql-ms", Long.class, 1000L);
            slowSqlAlertCount = environment.getProperty("mes.alert.slow-sql-count", Integer.class, 1);
            checkIntervalMs = environment.getProperty("mes.alert.check-interval-ms", Long.class, 30000L);
            httpSlowCount = Math.max(1L, environment.getProperty("mes.alert.http-slow-count", Long.class, 3L));
            cacheHitRate = environment.getProperty("mes.alert.cache-hit-rate", Double.class, 0.8D);
            if (!Double.isFinite(cacheHitRate) || cacheHitRate < 0D || cacheHitRate > 1D)
            {
                log.warn("[alert] mes.alert.cache-hit-rate 需在 0 到 1 之间，使用默认值 0.8");
                cacheHitRate = 0.8D;
            }
            cacheMinLookups = Math.max(1L, environment.getProperty("mes.alert.cache-min-lookups", Long.class, 20L));
            configLoaded = true;
        }
    }

    /**
     * 立即执行一次巡检（手工触发与定时任务共用）。
     */
    public Map<String, Object> checkNow()
    {
        ensureConfig();
        Map<String, Object> data = evaluate(false);
        data.put("enabled", enabled);
        return data;
    }

    private Map<String, Object> evaluate(boolean scheduled)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        if (!running.compareAndSet(false, true))
        {
            data.put("skipped", "上一轮巡检尚未结束");
            return data;
        }
        try
        {
            data.put("checkedAt", System.currentTimeMillis());
            data.put("instance", instanceId);
            data.put("httpLatency", evaluateHttp());
            data.put("cacheHitRate", evaluateCache(scheduled));
            data.put("replica", evaluateReplica());
            data.put("slowSql", evaluateSlowSql());
            lastCheck = new LinkedHashMap<>(data);
        }
        finally
        {
            running.set(false);
        }
        return data;
    }

    private Map<String, Object> evaluateHttp()
    {
        Map<String, Object> result = requestMetrics.latency();
        long count = longValue(result.get("slowCount"));
        result.put("thresholdCount", httpSlowCount);
        result.put("triggered", count >= httpSlowCount);
        if (count >= httpSlowCount)
        {
            result.put("notify", notify("http-latency", "P2", "接口响应耗时过长",
                    "最近 60 秒 " + count + " 次请求耗时达到 " + result.get("thresholdMs") + "ms，最慢 "
                            + result.get("slowestPath") + " 用时 " + result.get("maxMs") + "ms"));
        }
        return result;
    }

    private Map<String, Object> evaluateCache(boolean scheduled)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("threshold", cacheHitRate);
        result.put("minLookups", cacheMinLookups);
        result.put("triggered", false);
        try
        {
            Map<String, Object> snapshot = cacheManager.stats();
            long now = System.currentTimeMillis();
            long lookups = longValue(snapshot.get("lookups"));
            long hits = longValue(snapshot.get("hits"));
            long requests = lookups - lastLookups;
            long matched = hits - lastHits;
            result.put("windowMs", now - lastSampleMs);
            if (scheduled)
            {
                lastLookups = lookups;
                lastHits = hits;
                lastSampleMs = now;
            }
            if (!Boolean.TRUE.equals(snapshot.get("enabled")))
            {
                result.put("skipped", "缓存已关闭");
                return result;
            }
            // LongAdder 分项采集非原子，切点在并发查询中途时本轮可能不完整。
            if (requests < 0 || matched < 0 || matched > requests)
            {
                result.put("skipped", "计数器已重置或采样不完整");
                return result;
            }
            result.put("lookups", requests);
            result.put("hits", matched);
            if (requests < cacheMinLookups)
            {
                result.put("skipped", "本轮查询量不足");
                return result;
            }
            double rate = (double) matched / requests;
            result.put("hitRate", rate);
            if (rate < cacheHitRate)
            {
                result.put("triggered", true);
                result.put("notify", notify("cache-hit-rate", "P2", "缓存命中率过低",
                        "本轮 " + requests + " 次查询命中 " + matched + " 次，命中率 "
                                + Math.round(rate * 10000D) / 100D + "%，低于 " + cacheHitRate * 100D + "%"));
            }
        }
        catch (RuntimeException ex)
        {
            result.put("error", ex.getMessage());
        }
        return result;
    }

    private Map<String, Object> evaluateReplica()
    {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        try
        {
            Map<String, Object> snapshot = replicaDelayMonitor.snapshot();
            Object nodes = snapshot.get("nodes");
            result.put("nodes", nodes);
            result.put("masterDown", Boolean.TRUE.equals(snapshot.get("masterDown")));
            if (nodes instanceof Map)
            {
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) nodes).entrySet())
                {
                    Object value = entry.getValue();
                    if (!(value instanceof Map))
                    {
                        continue;
                    }
                    Map<?, ?> node = (Map<?, ?>) value;
                    long delay = longValue(node.get("delaySeconds"));
                    boolean healthy = Boolean.TRUE.equals(node.get("healthy"));
                    if (!healthy || delay > replicaDelayAlertSeconds
                            || Boolean.FALSE.equals(node.get("ioThreadRunning"))
                            || Boolean.FALSE.equals(node.get("sqlThreadRunning")))
                    {
                        problems.add(entry.getKey() + " 延迟 " + delay + "s（阈值 " + replicaDelayAlertSeconds
                                + "s，healthy=" + healthy + "，" + node.get("detail") + "）");
                    }
                }
            }
            if (Boolean.TRUE.equals(snapshot.get("masterDown")))
            {
                problems.add("主库不可达，读写已降级（masterDown=true）");
            }
            result.put("thresholdSeconds", replicaDelayAlertSeconds);
            result.put("triggered", !problems.isEmpty());
            result.put("problems", problems);
            if (!problems.isEmpty())
            {
                result.put("notify", notify("replica-delay", "P1", "从库复制延迟/可用性告警",
                        String.join("；", problems)));
            }
        }
        catch (Exception e)
        {
            result.put("triggered", false);
            result.put("error", e.getMessage());
        }
        return result;
    }

    private Map<String, Object> evaluateSlowSql()
    {
        Map<String, Object> result = new LinkedHashMap<>();
        try
        {
            Map<String, Object> top = slowSqlService.top(slowSqlAlertCount);
            int count = (int) longValue(top.get("slowSqlCount"));
            long maxMs = 0L;
            String worstSql = "";
            Object list = top.get("top");
            if (list instanceof List && !((List<?>) list).isEmpty())
            {
                Map<?, ?> first = (Map<?, ?>) ((List<?>) list).get(0);
                maxMs = longValue(first.get("maxMs"));
                worstSql = String.valueOf(first.get("sql"));
            }
            boolean triggered = count >= slowSqlAlertCount && count > 0 && maxMs >= slowSqlAlertMs;
            result.put("thresholdMs", slowSqlAlertMs);
            result.put("slowSqlCount", count);
            result.put("maxMs", maxMs);
            result.put("triggered", triggered);
            if (triggered)
            {
                result.put("notify", notify("slow-sql", "P2", "慢 SQL 超过阈值",
                        "近 " + count + " 条 SQL 超过 " + slowSqlAlertMs + "ms，最慢 " + maxMs + "ms：" + worstSql));
            }
        }
        catch (Exception e)
        {
            result.put("triggered", false);
            result.put("error", e.getMessage());
        }
        return result;
    }

    /**
     * 发送测试通知：绕过 enable 开关与冷却，用于现场联调 Webhook / SMTP 邮件。
     */
    public Map<String, Object> test(String url, String title, String content)
    {
        return test(url, null, title, content);
    }

    /**
     * 发送测试通知（支持临时指定 Webhook URL 或收件邮箱地址）。
     */
    public Map<String, Object> test(String url, String overrideMailTo, String title, String content)
    {
        ensureConfig();
        String targetUrl = url == null || url.trim().isEmpty() ? webhook : url.trim();
        String targetMailTo = overrideMailTo == null || overrideMailTo.trim().isEmpty()
                ? (isMailConfigured() ? mailTo : "")
                : overrideMailTo.trim();
        String resolvedTitle = title == null || title.trim().isEmpty() ? "告警通道联调测试" : title.trim();
        String resolvedContent = content == null || content.trim().isEmpty()
                ? "这是一条测试告警，收到即表示通道可用" : content.trim();
        String text = buildText("TEST", resolvedTitle, resolvedContent);
        Map<String, Object> data = deliver(targetUrl, targetMailTo, "[MES 告警][TEST] " + resolvedTitle, text);
        record("test", "TEST", resolvedTitle, text, data);
        return data;
    }

    /**
     * 状态快照：配置、阈值、发送统计与最近告警，供 /mes/optimization/alert/status 展示。
     */
    public Map<String, Object> status()
    {
        ensureConfig();
        boolean webhookReady = webhook != null && !webhook.trim().isEmpty();
        boolean mailReady = isMailConfigured();
        List<String> activeChannels = new ArrayList<>();
        if (webhookReady)
        {
            activeChannels.add("feishu-webhook");
        }
        if (mailReady)
        {
            activeChannels.add("smtp-mail");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("instance", instanceId);
        data.put("enabled", enabled);
        data.put("channel", activeChannels.isEmpty() ? "feishu-webhook" : String.join("+", activeChannels));
        data.put("channels", activeChannels);
        data.put("webhookConfigured", webhookReady);
        data.put("webhook", mask(webhook));
        data.put("mailEnabled", mailEnabled);
        data.put("mailConfigured", mailReady);
        data.put("mailHost", mailHost == null ? "" : mailHost.trim());
        data.put("mailPort", mailPort);
        data.put("mailFrom", maskEmail(mailFrom == null || mailFrom.trim().isEmpty() ? mailUsername : mailFrom));
        data.put("mailTo", maskEmails(mailTo));
        data.put("mailSsl", mailSsl);
        data.put("mailStarttls", mailStarttls);
        data.put("cooldownSeconds", cooldownSeconds);
        data.put("replicaDelayThresholdSeconds", replicaDelayAlertSeconds);
        data.put("slowSqlThresholdMs", slowSqlAlertMs);
        data.put("slowSqlCountThreshold", slowSqlAlertCount);
        data.put("checkIntervalMs", checkIntervalMs);
        data.put("httpSlowThresholdMs", requestMetrics.latency().get("thresholdMs"));
        data.put("httpSlowCountThreshold", httpSlowCount);
        data.put("cacheHitRateThreshold", cacheHitRate);
        data.put("cacheMinLookups", cacheMinLookups);
        data.put("lastCheck", lastCheck);
        data.put("sentCount", sentCount.get());
        data.put("failedCount", failedCount.get());
        data.put("mailSentCount", mailSentCount.get());
        data.put("mailFailedCount", mailFailedCount.get());
        data.put("suppressedCount", suppressedCount.get());
        data.put("recent", recent());
        if (!webhookReady && !mailReady)
        {
            data.put("fallback", "未配置 Webhook 与 SMTP 邮件，告警仅写 WARN 日志；设置 MES_ALERT_WEBHOOK 或 MES_ALERT_MAIL_* 后自动推送");
        }
        return data;
    }

    /**
     * 冷却判定 + 发送：抢占冷却键成功才真正推送，否则只记一次 suppressed。
     */
    private Map<String, Object> notify(String type, String level, String title, String content)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("type", type);
        if (!enabled)
        {
            // 总开关关闭时手工检查仍展示异常，但不发送，仅 /alert/test 可显式测试通道。
            data.put("skipped", "告警通知已关闭");
            return data;
        }
        data.put("cooldownKey", "mes:alert:cooldown:" + type);
        if (!acquireCooldown("mes:alert:cooldown:" + type))
        {
            suppressedCount.incrementAndGet();
            data.put("cooldownHit", true);
            data.put("ok", true);
            data.put("message", "冷却期内，本次不重复推送");
            record(type, level, title, content, data);
            return data;
        }
        data.put("cooldownHit", false);
        String subject = "[MES 告警][" + level + "] " + title;
        String text = buildText(level, title, content);
        Map<String, Object> delivered = deliver(webhook, isMailConfigured() ? mailTo : "", subject, text);
        data.putAll(delivered);
        record(type, level, title, content, data);
        return data;
    }

    private Map<String, Object> deliver(String targetUrl, String targetMailTo, String subject, String text)
    {
        boolean webhookReady = targetUrl != null && !targetUrl.trim().isEmpty();
        boolean mailReady = targetMailTo != null && !targetMailTo.trim().isEmpty()
                && mailHost != null && !mailHost.trim().isEmpty();

        if (!webhookReady && !mailReady)
        {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("target", "");
            log.warn("[alert] 未配置 Webhook 与 SMTP 邮件，告警降级为日志输出：{}", text.replace('\n', ' '));
            data.put("channel", "log");
            data.put("ok", true);
            data.put("elapsedMs", 0L);
            data.put("message", "未配置 Webhook 与 SMTP 邮件，已写 WARN 日志");
            return data;
        }

        if (webhookReady && !mailReady)
        {
            return deliverWebhook(targetUrl, text);
        }
        if (!webhookReady)
        {
            return deliverMail(targetMailTo, subject, text);
        }

        Map<String, Object> webhookResult = deliverWebhook(targetUrl, text);
        Map<String, Object> mailResult = deliverMail(targetMailTo, subject, text);
        Map<String, Object> combined = new LinkedHashMap<>();
        combined.put("channel", "webhook+mail");
        combined.put("target", webhookResult.get("target"));
        combined.put("mailTo", maskEmails(targetMailTo));
        combined.put("httpStatus", webhookResult.get("httpStatus"));
        combined.put("smtpCode", mailResult.get("smtpCode"));
        combined.put("ok", Boolean.TRUE.equals(webhookResult.get("ok"))
                && Boolean.TRUE.equals(mailResult.get("ok")));
        combined.put("elapsedMs", longValue(webhookResult.get("elapsedMs"))
                + longValue(mailResult.get("elapsedMs")));
        combined.put("webhook", webhookResult);
        combined.put("mail", mailResult);
        return combined;
    }

    private Map<String, Object> deliverWebhook(String target, String text)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("target", mask(target));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msg_type", "text");
        payload.put("content", Collections.singletonMap("text", text));
        long start = System.currentTimeMillis();
        try
        {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<String> response = restTemplate.postForEntity(target.trim(),
                    new HttpEntity<>(payload, headers), String.class);
            boolean ok = response.getStatusCode().is2xxSuccessful();
            data.put("channel", "webhook");
            data.put("httpStatus", response.getStatusCodeValue());
            data.put("response", snippet(response.getBody()));
            data.put("ok", ok);
            if (!ok)
            {
                failedCount.incrementAndGet();
            }
        }
        catch (Exception e)
        {
            failedCount.incrementAndGet();
            data.put("channel", "webhook");
            data.put("httpStatus", -1);
            data.put("ok", false);
            data.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            log.warn("[alert] Webhook 推送失败：{}", e.getMessage());
        }
        data.put("elapsedMs", System.currentTimeMillis() - start);
        return data;
    }

    private Map<String, Object> deliverMail(String targetMailTo, String subject, String text)
    {
        SmtpMailClient.MailConfig config = new SmtpMailClient.MailConfig();
        config.setHost(mailHost);
        config.setPort(mailPort);
        config.setUsername(mailUsername);
        config.setPassword(mailPassword);
        config.setFrom(mailFrom);
        config.setTo(targetMailTo);
        config.setSsl(mailSsl);
        config.setStarttls(mailStarttls);
        config.setTimeoutMs(mailTimeoutMs);

        Map<String, Object> data = smtpMailClient.send(config, subject, text);
        data.put("channel", "mail");
        data.put("target", maskEmails(targetMailTo));
        boolean ok = Boolean.TRUE.equals(data.get("ok"));
        if (ok)
        {
            mailSentCount.incrementAndGet();
        }
        else
        {
            mailFailedCount.incrementAndGet();
            failedCount.incrementAndGet();
            log.warn("[alert] SMTP 邮件推送失败：{}", data.get("error"));
        }
        return data;
    }

    private boolean isMailConfigured()
    {
        return mailEnabled
                && mailHost != null && !mailHost.trim().isEmpty()
                && mailTo != null && !mailTo.trim().isEmpty();
    }

    private String buildText(String level, String title, String content)
    {
        return "[MES 告警][" + level + "] " + title + "\n"
                + "时间：" + LocalDateTime.now().format(FORMATTER) + "\n"
                + "实例：" + instanceId + "\n"
                + "详情：" + content;
    }

    /**
     * 冷却抢占：优先 Redis SETNX（三实例共享），失败后回落进程内时间戳。
     */
    private boolean acquireCooldown(String key)
    {
        if (cooldownSeconds <= 0L)
        {
            return true;
        }
        if (stringRedisTemplate != null)
        {
            try
            {
                Boolean acquired = stringRedisTemplate.opsForValue()
                        .setIfAbsent(key, instanceId, cooldownSeconds, TimeUnit.SECONDS);
                return Boolean.TRUE.equals(acquired);
            }
            catch (Exception e)
            {
                log.warn("[alert] Redis 冷却键写入失败，回落到进程内冷却：{}", e.getMessage());
            }
        }
        long now = System.currentTimeMillis();
        synchronized (localCooldown)
        {
            Long until = localCooldown.get(key);
            if (until != null && until > now)
            {
                return false;
            }
            localCooldown.put(key, now + cooldownSeconds * 1000L);
            return true;
        }
    }

    private void record(String type, String level, String title, String content, Map<String, Object> delivery)
    {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("time", LocalDateTime.now().format(FORMATTER));
        item.put("type", type);
        item.put("level", level);
        item.put("title", title);
        item.put("content", content);
        item.put("instance", instanceId);
        item.put("cooldownHit", Boolean.TRUE.equals(delivery.get("cooldownHit")));
        item.put("ok", delivery.get("ok"));
        item.put("channel", delivery.get("channel"));
        item.put("httpStatus", delivery.get("httpStatus"));
        boolean ok = Boolean.TRUE.equals(delivery.get("ok"));
        boolean suppressed = Boolean.TRUE.equals(delivery.get("cooldownHit"));
        if (ok && !suppressed)
        {
            sentCount.incrementAndGet();
        }
        synchronized (recent)
        {
            recent.addFirst(item);
            while (recent.size() > RECENT_LIMIT)
            {
                recent.removeLast();
            }
        }
    }

    private List<Map<String, Object>> recent()
    {
        synchronized (recent)
        {
            return new ArrayList<>(recent);
        }
    }

    private String mask(String url)
    {
        if (url == null || url.trim().isEmpty())
        {
            return "";
        }
        String trimmed = url.trim();
        int index = trimmed.lastIndexOf('/');
        if (index <= 8)
        {
            return trimmed;
        }
        return trimmed.substring(0, index + 1) + "****";
    }

    private String maskEmails(String raw)
    {
        List<String> list = SmtpMailClient.parseRecipients(raw);
        if (list.isEmpty())
        {
            return "";
        }
        List<String> masked = new ArrayList<>(list.size());
        for (String email : list)
        {
            masked.add(maskEmail(email));
        }
        return String.join(",", masked);
    }

    private String maskEmail(String email)
    {
        if (email == null || email.trim().isEmpty())
        {
            return "";
        }
        String trimmed = email.trim();
        int at = trimmed.indexOf('@');
        if (at <= 1)
        {
            return "***" + (at >= 0 ? trimmed.substring(at) : "");
        }
        int keep = Math.min(2, at);
        return trimmed.substring(0, keep) + "***" + trimmed.substring(at);
    }

    private String snippet(String body)
    {
        if (body == null)
        {
            return "";
        }
        String normalized = body.replaceAll("\\s+", " ").trim();
        return normalized.length() > 300 ? normalized.substring(0, 300) + "..." : normalized;
    }

    private long longValue(Object value)
    {
        if (value instanceof Number)
        {
            return ((Number) value).longValue();
        }
        if (value == null)
        {
            return 0L;
        }
        try
        {
            return Long.parseLong(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return 0L;
        }
    }

    private static RestTemplate createRestTemplate()
    {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        return new RestTemplate(factory);
    }
}
