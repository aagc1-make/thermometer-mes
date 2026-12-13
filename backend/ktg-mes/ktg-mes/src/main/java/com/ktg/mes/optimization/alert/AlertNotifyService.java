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

import com.ktg.mes.optimization.db.ReplicaDelayMonitor;
import com.ktg.mes.optimization.monitor.SlowSqlService;

/**
 * 告警通知渠道（OPS-05）：阈值巡检 + 飞书/企业微信 Webhook 触达 + 冷却去重。
 *
 * <p>巡检两个数据源：</p>
 * <ul>
 *   <li>{@link ReplicaDelayMonitor}：从库复制延迟超过 {@code mes.alert.replica-delay-seconds}
 *       或复制线程停止；</li>
 *   <li>{@link SlowSqlService}：Druid 采集到的慢 SQL 超过 {@code mes.alert.slow-sql-ms}。</li>
 * </ul>
 *
 * <p>同一类告警在 {@code mes.alert.cooldown-seconds} 内只推送一次：三个实例共用 Redis
 * 冷却键 {@code mes:alert:cooldown:<type>}，由 SETNX 抢占，避免 Nginx 轮询到不同实例重复打扰；
 * Redis 不可用时退化为进程内冷却。未配置 Webhook 时告警降级为 WARN 日志，不影响业务。</p>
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

    /** 同类告警冷却秒数，防止阈值持续越界时刷屏 */
    private long cooldownSeconds;

    /** 从库延迟告警阈值（秒） */
    private long replicaDelayAlertSeconds;

    /** 慢 SQL 告警阈值（毫秒） */
    private long slowSqlAlertMs;

    /** 慢 SQL 条数阈值 */
    private int slowSqlAlertCount;

    private long checkIntervalMs;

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

    private final String instanceId = System.getenv().getOrDefault("HOSTNAME",
            "local-" + Long.toHexString(System.nanoTime()));

    /** 防止巡检任务重入 */
    private final AtomicBoolean running = new AtomicBoolean(false);

    private final AtomicLong sentCount = new AtomicLong();

    private final AtomicLong failedCount = new AtomicLong();

    private final AtomicLong suppressedCount = new AtomicLong();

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
        evaluate();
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
            cooldownSeconds = environment.getProperty("mes.alert.cooldown-seconds", Long.class, 300L);
            replicaDelayAlertSeconds = environment.getProperty("mes.alert.replica-delay-seconds", Long.class, 2L);
            slowSqlAlertMs = environment.getProperty("mes.alert.slow-sql-ms", Long.class, 1000L);
            slowSqlAlertCount = environment.getProperty("mes.alert.slow-sql-count", Integer.class, 1);
            checkIntervalMs = environment.getProperty("mes.alert.check-interval-ms", Long.class, 30000L);
            configLoaded = true;
        }
    }

    /**
     * 立即执行一次巡检（手工触发与定时任务共用）。
     */
    public Map<String, Object> checkNow()
    {
        ensureConfig();
        Map<String, Object> data = evaluate();
        data.put("enabled", enabled);
        return data;
    }

    private Map<String, Object> evaluate()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        if (!running.compareAndSet(false, true))
        {
            data.put("skipped", "上一轮巡检尚未结束");
            return data;
        }
        try
        {
            data.put("replica", evaluateReplica());
            data.put("slowSql", evaluateSlowSql());
        }
        finally
        {
            running.set(false);
        }
        return data;
    }

    private Map<String, Object> evaluateReplica()
    {
        Map<String, Object> result = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        try
        {
            Map<String, Object> snapshot = replicaDelayMonitor.snapshot();
            Object nodes = snapshot.get("nodes");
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
                    if (!healthy || delay > replicaDelayAlertSeconds)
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
     * 发送测试通知：绕过 enable 开关与冷却，用于现场联调 Webhook。
     */
    public Map<String, Object> test(String url, String title, String content)
    {
        ensureConfig();
        String target = url == null || url.trim().isEmpty() ? webhook : url.trim();
        String text = buildText("TEST", title == null || title.trim().isEmpty() ? "告警通道联调测试" : title.trim(),
                content == null || content.trim().isEmpty() ? "这是一条测试告警，收到即表示通道可用" : content.trim());
        Map<String, Object> data = deliver(target, text);
        record("test", "TEST", "告警通道联调测试", text, data);
        return data;
    }

    /**
     * 状态快照：配置、阈值、发送统计与最近告警，供 /mes/optimization/alert/status 展示。
     */
    public Map<String, Object> status()
    {
        ensureConfig();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("instance", instanceId);
        data.put("enabled", enabled);
        data.put("channel", "feishu-webhook");
        data.put("webhookConfigured", webhook != null && !webhook.trim().isEmpty());
        data.put("webhook", mask(webhook));
        data.put("cooldownSeconds", cooldownSeconds);
        data.put("replicaDelayThresholdSeconds", replicaDelayAlertSeconds);
        data.put("slowSqlThresholdMs", slowSqlAlertMs);
        data.put("slowSqlCountThreshold", slowSqlAlertCount);
        data.put("checkIntervalMs", checkIntervalMs);
        data.put("sentCount", sentCount.get());
        data.put("failedCount", failedCount.get());
        data.put("suppressedCount", suppressedCount.get());
        data.put("recent", recent());
        if (webhook == null || webhook.trim().isEmpty())
        {
            data.put("fallback", "未配置 Webhook，告警仅写 WARN 日志；设置 MES_ALERT_WEBHOOK 后自动推送");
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
        Map<String, Object> delivered = deliver(webhook, buildText(level, title, content));
        data.putAll(delivered);
        record(type, level, title, content, data);
        return data;
    }

    private Map<String, Object> deliver(String target, String text)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean configured = target != null && !target.trim().isEmpty();
        data.put("target", mask(target));
        if (!configured)
        {
            log.warn("[alert] 未配置 Webhook，告警降级为日志输出：{}", text.replace('\n', ' '));
            data.put("channel", "log");
            data.put("ok", true);
            data.put("elapsedMs", 0L);
            data.put("message", "未配置 Webhook，已写 WARN 日志");
            return data;
        }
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
