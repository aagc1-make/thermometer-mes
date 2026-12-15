package com.ktg.mes.optimization.graph;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.ktg.common.degrade.DegradeSwitch;

import lombok.extern.slf4j.Slf4j;

/**
 * 图谱增量数据 ETL 同步（GRAPH-02）。
 *
 * <p>V7 触发器在源表事务内记录增删改及改号，MQ 与手工补扫沿用既有事件格式。
 * 事件消费时重新读取主库，故障重试不会重放旧的属性快照。</p>
 */
@Slf4j
@Service
public class GraphIncrementalSyncService
{
    private static final String WATERMARK_KEY = "mes:graph:sync:watermark";

    private static final String LAST_SYNC_KEY = "mes:graph:sync:last";

    /** 水位扫描分布式锁：三实例只让一个执行补水扫，避免重复入队 */
    private static final String SCAN_LOCK_KEY = "mes:graph:scan:lock";

    static final int MAX_RETRY = 3;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private BusinessGraphService businessGraphService;

    @Autowired
    private BusinessGraphClient graphClient;

    @Autowired
    private GraphChangeWriter changeWriter;

    @Autowired
    private GraphWriteLock writeLock;

    @Autowired
    private StringRedisTemplate redisTemplate;

    /** 本地水位：Redis 不可用时的兜底 */
    private volatile long localWatermark = System.currentTimeMillis() - 60000L;

    private volatile String lastSyncAt;

    /**
     * 每 1 秒消费一次事件队列。
     */
    @Scheduled(fixedDelay = 1000)
    public void scheduledProcess()
    {
        try
        {
            Map<String, Object> result = processPending();
            int synced = ((Number) result.getOrDefault("synced", 0)).intValue();
            if (synced > 0)
            {
                log.info("[graph] 增量同步完成 {} 条", synced);
            }
        }
        catch (Exception e)
        {
            log.warn("[graph] 增量同步扫描异常：{}", e.getMessage());
        }
    }

    /**
     * 每 3 秒按 create_time 水位补扫新增订单/工单（不依赖 MQ，保证 5 秒内建点）。
     */
    @Scheduled(fixedDelay = 3000)
    public void scheduledDeltaScan()
    {
        try
        {
            Boolean locked = redisTemplate.opsForValue().setIfAbsent(SCAN_LOCK_KEY, "1",
                    java.time.Duration.ofSeconds(2));
            if (!Boolean.TRUE.equals(locked))
            {
                return;
            }
            scanDelta(0);
        }
        catch (Exception e)
        {
            log.warn("[graph] 增量水位扫描异常：{}", e.getMessage());
        }
    }

    /**
     * 订单确认事件入队（MQ 消费成功后调用，内部吞掉异常不影响主链路）。
     */
    public void publishOrderById(Long orderId)
    {
        try
        {
            List<String> codes = jdbcTemplate.queryForList(
                    "SELECT order_code FROM wm_sales_order WHERE order_id = ?", String.class, orderId);
            if (codes.isEmpty())
            {
                return;
            }
            publish("ORDER_CONFIRMED", codes.get(0));
        }
        catch (Exception e)
        {
            log.warn("[graph] 订单事件入队失败（不影响主链路）：{}", e.getMessage());
        }
    }

    /**
     * 手工补发一条事件（演示/补跑用）。
     */
    public Map<String, Object> publishEvent(String type, String code)
    {
        String eventType = type == null ? "" : type.trim().toUpperCase(java.util.Locale.ROOT);
        GraphChangeWriter.Entity.forEvent(eventType);
        if (code == null || code.trim().isEmpty() || code.trim().length() > 64)
        {
            throw new IllegalArgumentException("业务编号长度须为 1 到 64");
        }
        boolean created = publish(eventType, code);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("eventType", eventType);
        data.put("bizCode", code);
        data.put("created", created);
        return data;
    }

    /**
     * 手工补跑：重置失败事件 + 按时间窗口补扫 + 立即消费一轮。
     */
    public Map<String, Object> syncNow(int lookbackSeconds)
    {
        int reset = jdbcTemplate.update(
                "UPDATE mes_graph_sync_event SET status='NEW', retry_count=0, next_retry_time=NULL "
                        + "WHERE status='FAILED'");
        Map<String, Object> delta = scanDelta(lookbackSeconds);
        Map<String, Object> process = processPending();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("resetFailed", reset);
        data.put("delta", delta);
        data.put("process", process);
        return data;
    }

    /**
     * 消费事件队列：先抢占（UPDATE ... WHERE status IN ('NEW','FAILED')）再写入，多实例下不重复处理。
     */
    public Map<String, Object> processPending()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        if (!DegradeSwitch.isGraphEnabled())
        {
            data.put("synced", 0);
            data.put("failed", 0);
            data.put("skipped", true);
            data.put("reason", "图库降级开关为 OFF");
            return data;
        }
        if (!graphClient.configured())
        {
            data.put("synced", 0);
            data.put("skipped", true);
            data.put("reason", "Neo4j 未配置，保留待同步事件");
            return data;
        }
        return writeLock.withLock(this::processLocked, () -> {
            data.put("synced", 0);
            data.put("skipped", true);
            data.put("reason", "其他实例正在同步");
            return data;
        });
    }

    private Map<String, Object> processLocked()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        // 已持有全局写锁，之前进程异常退出遗留的 RUNNING 可以安全重新消费。
        jdbcTemplate.update("UPDATE mes_graph_sync_event SET status='NEW' WHERE status='RUNNING'");
        List<Map<String, Object>> pending = jdbcTemplate.queryForList(
                "SELECT id, event_type, biz_code FROM mes_graph_sync_event "
                        + "WHERE status IN ('NEW','FAILED') AND retry_count < ? "
                        + "AND (next_retry_time IS NULL OR next_retry_time <= NOW(3)) ORDER BY id LIMIT 50",
                MAX_RETRY);
        int synced = 0;
        int failed = 0;
        for (Map<String, Object> row : pending)
        {
            long id = ((Number) row.get("id")).longValue();
            int claimed = jdbcTemplate.update(
                    "UPDATE mes_graph_sync_event SET status='RUNNING' WHERE id=? AND status IN ('NEW','FAILED')",
                    id);
            if (claimed != 1)
            {
                continue;
            }
            String eventType = String.valueOf(row.get("event_type"));
            String bizCode = String.valueOf(row.get("biz_code"));
            try
            {
                GraphChangeWriter.Entity entity = GraphChangeWriter.Entity.forEvent(eventType);
                if ("ORDER_CONFIRMED".equals(eventType))
                {
                    businessGraphService.upsertOrderChain(bizCode);
                }
                else if ("WORKORDER_CREATED".equals(eventType))
                {
                    businessGraphService.upsertWorkorderChain(bizCode);
                }
                changeWriter.refresh(entity, bizCode);
                jdbcTemplate.update("UPDATE mes_graph_sync_event SET status='DONE', retry_count=0, "
                        + "next_retry_time=NULL, detail=? WHERE id=?",
                        "已按主库当前状态同步：" + eventType + " " + bizCode, id);
                synced++;
                markLastSync();
            }
            catch (Exception e)
            {
                failed++;
                jdbcTemplate.update("UPDATE mes_graph_sync_event SET status='FAILED', "
                        + "retry_count=retry_count+1, next_retry_time=DATE_ADD(NOW(3), INTERVAL 5 SECOND), "
                        + "detail=? WHERE id=?", truncate(e.getMessage()), id);
                log.warn("[graph] 事件写入失败 {} {}：{}", eventType, bizCode, e.getMessage());
                // 服务端不可达时本轮及时退出，不让连续 HTTP 超时阻塞其它定时任务。
                if (e instanceof java.net.SocketException || e instanceof java.net.SocketTimeoutException)
                {
                    break;
                }
            }
        }
        data.put("synced", synced);
        data.put("failed", failed);
        data.put("skipped", false);
        return data;
    }

    /**
     * 按 create_time 水位扫描新增订单/工单并补发事件。
     *
     * @param lookbackSeconds 大于 0 时按“最近 N 秒”补扫，否则使用持久化水位
     */
    public Map<String, Object> scanDelta(int lookbackSeconds)
    {
        long now = System.currentTimeMillis();
        long watermark = readWatermark(now - 60000L);
        long from = lookbackSeconds > 0 ? now - lookbackSeconds * 1000L : watermark - 2000L;
        long fromSeconds = Math.max(0L, from / 1000L);

        List<String> orderCodes = jdbcTemplate.queryForList(
                "SELECT order_code FROM wm_sales_order WHERE create_time >= FROM_UNIXTIME(?)",
                String.class, fromSeconds);
        List<String> workorderCodes = jdbcTemplate.queryForList(
                "SELECT workorder_code FROM pro_workorder WHERE create_time >= FROM_UNIXTIME(?)",
                String.class, fromSeconds);

        int events = 0;
        for (String code : orderCodes)
        {
            events += publish("DELTA_ORDER", code) ? 1 : 0;
        }
        for (String code : workorderCodes)
        {
            events += publish("DELTA_WORKORDER", code) ? 1 : 0;
        }
        writeWatermark(now);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("scannedFrom", format(from));
        data.put("orders", orderCodes);
        data.put("workorders", workorderCodes);
        data.put("eventsCreated", events);
        data.put("watermark", format(now));
        return data;
    }

    /**
     * 增量同步运行状态：图库连通性、事件计数、水位与最近事件。
     */
    public Map<String, Object> status()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("graphSwitch", DegradeSwitch.isGraphEnabled() ? "ON" : "OFF");
        data.put("configured", graphClient.configured());
        data.put("endpoint", graphClient.endpoint());
        boolean online = false;
        try
        {
            graphClient.query("RETURN 1", null);
            online = true;
        }
        catch (Exception e)
        {
            data.put("error", e.getMessage());
        }
        data.put("online", online);

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("NEW", 0L);
        counts.put("RUNNING", 0L);
        counts.put("DONE", 0L);
        counts.put("FAILED", 0L);
        try
        {
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT status, COUNT(*) AS total FROM mes_graph_sync_event GROUP BY status"))
            {
                counts.put(String.valueOf(row.get("status")), ((Number) row.get("total")).longValue());
            }
            data.put("eventCounts", counts);
            data.put("lastSyncAt", readLastSync());
            data.put("watermark", format(readWatermark(System.currentTimeMillis() - 60000L)));
            data.put("recent", jdbcTemplate.queryForList(
                    "SELECT event_type, biz_code, status, retry_count, detail, create_time "
                            + "FROM mes_graph_sync_event ORDER BY id DESC LIMIT 10"));
        }
        catch (Exception e)
        {
            data.put("eventCounts", counts);
            data.put("error", e.getMessage());
        }
        return data;
    }

    private boolean publish(String eventType, String bizCode)
    {
        if (bizCode == null || bizCode.trim().isEmpty())
        {
            return false;
        }
        String eventId = java.util.UUID.randomUUID().toString();
        String biz = bizCode.trim();
        try
        {
            Boolean first = redisTemplate.opsForValue().setIfAbsent(
                    "mes:graph:enqueued:" + eventType + ":" + biz, "1", java.time.Duration.ofSeconds(60));
            if (!Boolean.TRUE.equals(first))
            {
                return false;
            }
        }
        catch (Exception ignore)
        {
            // Redis 不可用时不做入队去重，依赖 MERGE 保证写幂等
        }
        try
        {
            int inserted = jdbcTemplate.update(
                    "INSERT IGNORE INTO mes_graph_sync_event (event_id, event_type, biz_code, status, detail) "
                            + "VALUES (?, ?, ?, 'NEW', '事件已入队，等待增量同步')",
                    eventId, eventType, biz);
            return inserted == 1;
        }
        catch (Exception e)
        {
            log.warn("[graph] 事件入队失败 {} {}：{}", eventType, bizCode, e.getMessage());
            return false;
        }
    }

    private long readWatermark(long defaultValue)
    {
        try
        {
            String value = redisTemplate.opsForValue().get(WATERMARK_KEY);
            if (value != null)
            {
                localWatermark = Long.parseLong(value);
                return localWatermark;
            }
        }
        catch (Exception ignore)
        {
            // Redis 不可用时使用本地水位
        }
        if (localWatermark <= 0)
        {
            localWatermark = defaultValue;
        }
        return localWatermark;
    }

    private void writeWatermark(long watermark)
    {
        localWatermark = watermark;
        try
        {
            redisTemplate.opsForValue().set(WATERMARK_KEY, String.valueOf(watermark));
        }
        catch (Exception ignore)
        {
            // Redis 不可用时仅保留本地水位
        }
    }

    private void markLastSync()
    {
        lastSyncAt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        try
        {
            redisTemplate.opsForValue().set(LAST_SYNC_KEY, lastSyncAt);
        }
        catch (Exception ignore)
        {
            // Redis 不可用时仅保留本地时间
        }
    }

    private String readLastSync()
    {
        try
        {
            String value = redisTemplate.opsForValue().get(LAST_SYNC_KEY);
            if (value != null)
            {
                lastSyncAt = value;
            }
        }
        catch (Exception ignore)
        {
            // Redis 不可用时使用本地时间
        }
        return lastSyncAt;
    }

    private String format(long millis)
    {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(millis));
    }

    private static String truncate(String value)
    {
        if (value == null)
        {
            return null;
        }
        return value.length() > 480 ? value.substring(0, 480) : value;
    }
}
