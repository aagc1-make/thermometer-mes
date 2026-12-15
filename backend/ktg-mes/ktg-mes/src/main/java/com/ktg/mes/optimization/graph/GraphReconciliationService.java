package com.ktg.mes.optimization.graph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.common.degrade.DegradeSwitch;

/** 只读核对业务节点及有向边，不调用有 MySQL 回退和条数限制的可视化接口。 */
@Service
public class GraphReconciliationService
{
    private static final Logger LOG = LoggerFactory.getLogger(GraphReconciliationService.class);
    private static final String LAST = "mes:graph:reconcile:last";
    private static final int MAX_ROWS = 100000;
    private static final int SAMPLE_LIMIT = 20;

    // 一个 SQL 快照。物料仅统计实际被引用的编码，孤立外键不应产生指向不存在节点的边。
    // BINARY 令不同排序规则的业务表按编码原文比较，与 Cypher 的字符串匹配一致。
    private static final String PROJECTION =
            "WITH items AS (SELECT BINARY product_code AS code FROM pro_workorder "
            + "UNION SELECT BINARY item_code FROM wm_batch UNION SELECT BINARY item_code FROM qc_oqc) "
            + "SELECT 'MesSalesOrder', BINARY order_code, '', '', '' FROM wm_sales_order "
            + "UNION ALL SELECT 'MesWorkorder', BINARY workorder_code, '', '', '' FROM pro_workorder "
            + "UNION ALL SELECT 'MesBatch', BINARY batch_code, '', '', '' FROM wm_batch "
            + "UNION ALL SELECT 'MesItem', code, '', '', '' FROM items WHERE LENGTH(code)>0 "
            + "UNION ALL SELECT 'MesOqc', BINARY oqc_code, '', '', '' FROM qc_oqc "
            + "UNION ALL SELECT 'MesShipment', BINARY notice_code, '', '', '' FROM wm_sales_notice "
            + "UNION ALL SELECT 'MesSalesOrder', BINARY o.order_code, 'GENERATES_WORKORDER', "
            + "'MesWorkorder', BINARY w.workorder_code FROM pro_workorder w JOIN wm_sales_order o "
            + "ON o.order_code=BINARY w.source_code "
            + "UNION ALL SELECT 'MesWorkorder', BINARY workorder_code, 'PRODUCES_ITEM', 'MesItem', "
            + "BINARY product_code FROM pro_workorder WHERE LENGTH(product_code)>0 "
            + "UNION ALL SELECT 'MesWorkorder', BINARY w.workorder_code, 'PRODUCES_BATCH', "
            + "'MesBatch', BINARY b.batch_code FROM wm_batch b JOIN pro_workorder w "
            + "ON w.workorder_code=BINARY b.workorder_code "
            + "UNION ALL SELECT 'MesBatch', BINARY batch_code, 'OF_ITEM', 'MesItem', "
            + "BINARY item_code FROM wm_batch WHERE LENGTH(item_code)>0 "
            + "UNION ALL SELECT 'MesSalesOrder', BINARY o.order_code, 'HAS_OQC', 'MesOqc', "
            + "BINARY q.oqc_code FROM qc_oqc q JOIN wm_sales_order o ON o.order_code=BINARY q.source_doc_code "
            + "WHERE BINARY q.source_doc_type='SALES_ORDER' "
            + "UNION ALL SELECT 'MesOqc', BINARY oqc_code, 'INSPECTS_ITEM', 'MesItem', "
            + "BINARY item_code FROM qc_oqc WHERE LENGTH(item_code)>0 "
            + "UNION ALL SELECT 'MesSalesOrder', BINARY o.order_code, 'HAS_SHIPMENT', 'MesShipment', "
            + "BINARY s.notice_code FROM wm_sales_notice s JOIN wm_sales_order o "
            + "ON o.order_code=BINARY s.so_code LIMIT " + (MAX_ROWS + 1);

    private static final String LABELS = String.join("|", BusinessGraphService.BUSINESS_LABELS);
    private static final String CYPHER =
            "CALL { MATCH (n:" + LABELS + ") UNWIND [l IN labels(n) WHERE l IN $labels] AS label "
            + "RETURN label AS src, n.code AS code, '' AS rel, '' AS dst, '' AS target "
            + "UNION ALL MATCH (n:" + LABELS + ")-[r]->(m:" + LABELS + ") "
            + "UNWIND [l IN labels(n) WHERE l IN $labels] AS a "
            + "UNWIND [l IN labels(m) WHERE l IN $labels] AS b "
            + "RETURN a AS src, n.code AS code, type(r) AS rel, b AS dst, m.code AS target } "
            + "RETURN src, code, rel, dst, target LIMIT " + (MAX_ROWS + 1);

    private final JdbcTemplate jdbc;
    private final BusinessGraphClient client;
    private final GraphWriteLock lock;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final Environment env;
    private volatile Map<String, Object> local = state("NOT_RUN");

    GraphReconciliationService(JdbcTemplate jdbc, BusinessGraphClient client, GraphWriteLock lock,
            StringRedisTemplate redis, ObjectMapper mapper, Environment env)
    {
        this.jdbc = jdbc;
        this.client = client;
        this.lock = lock;
        this.redis = redis;
        this.mapper = mapper;
        this.env = env;
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 10000)
    public void scheduled()
    {
        if (!env.getProperty("mes.graph.reconcile.enabled", Boolean.class, true)
                || !client.configured() || !DegradeSwitch.isGraphEnabled())
        {
            return;
        }
        long interval = Math.max(10000, env.getProperty("mes.graph.reconcile.interval.ms", Long.class, 300000L));
        if (due(local, interval))
        {
            run(interval);
        }
    }

    public Map<String, Object> latest()
    {
        try
        {
            String json = redis.opsForValue().get(LAST);
            if (json != null)
            {
                Map<String, Object> shared = mapper.readValue(json, new TypeReference<Map<String, Object>>() { });
                if (timestamp(shared) > timestamp(local))
                {
                    local = shared;
                }
            }
        }
        catch (Exception e)
        {
            LOG.warn("[graph] 对账记录读取失败，返回本机结果：{}", e.getClass().getSimpleName());
        }
        return local;
    }

    private static long timestamp(Map<String, Object> data)
    {
        return Long.parseLong(String.valueOf(data.getOrDefault("checkedAt", 0L)));
    }

    private static boolean due(Map<String, Object> data, long interval)
    {
        return System.currentTimeMillis() - timestamp(data) >= interval;
    }

    public Map<String, Object> checkNow()
    {
        return run(0);
    }

    private Map<String, Object> run(long interval)
    {
        if (!client.configured() || !DegradeSwitch.isGraphEnabled())
        {
            return state("SKIP");
        }
        try
        {
            // 同一把锁排斥全量导入与增量消费。在锁内复查共享时间戳，避免三实例串行重复扫描。
            return lock.withLock(() -> interval > 0 && !due(latest(), interval)
                    ? local : checkLocked(), () -> state("BUSY"));
        }
        catch (RuntimeException e)
        {
            return save(failure(e), System.currentTimeMillis());
        }
    }

    /** 仅在已持有 GraphWriteLock 时调用。 */
    Map<String, Object> checkLocked()
    {
        long start = System.currentTimeMillis();
        try
        {
            Diff diff = new Diff();
            jdbc.query(PROJECTION, (RowCallbackHandler) row -> {
                byte[] code = row.getBytes(2);
                byte[] target = row.getBytes(5);
                diff.expect(row.getString(1), code == null ? null : new String(code, StandardCharsets.UTF_8),
                        row.getString(3), row.getString(4), target == null ? null : new String(target, StandardCharsets.UTF_8));
            });
            JsonNode rows = client.query(CYPHER, Collections.singletonMap("labels", BusinessGraphService.BUSINESS_LABELS));
            if (rows == null || !rows.isArray())
            {
                throw new IOException("Neo4j 缺少结果集");
            }
            for (JsonNode row : rows)
            {
                if (!row.isArray() || row.size() != 5 || !row.path(0).isTextual() || !row.path(2).isTextual())
                {
                    throw new IOException("Neo4j 返回格式错误");
                }
                diff.actual(row.get(0).asText(), row.get(1).asText(null), row.get(2).asText(),
                        row.get(3).asText(), row.get(4).asText(null));
            }
            Map<String, Object> counts = jdbc.queryForMap("SELECT COUNT(*) AS total, "
                    + "COUNT(CASE WHEN status='FAILED' AND retry_count >= ? THEN 1 END) AS exhausted "
                    + "FROM mes_graph_sync_event WHERE status IN ('NEW','RUNNING','FAILED')",
                    GraphIncrementalSyncService.MAX_RETRY);
            long exhausted = ((Number) counts.get("exhausted")).longValue();
            long pending = ((Number) counts.get("total")).longValue() - exhausted;
            return save(diff.report(pending, exhausted), start);
        }
        catch (Exception e)
        {
            return save(failure(e), start);
        }
    }

    private static Map<String, Object> failure(Exception e)
    {
        LOG.warn("[graph] 自动对账失败", e);
        Map<String, Object> data = state("FAILED");
        data.put("error", e instanceof LimitExceeded ? "节点与关系合计超过 " + MAX_ROWS + " 条，对账中止"
                : "对账未完成，请检查数据库或图服务日志 (" + e.getClass().getSimpleName() + ")");
        return data;
    }

    private Map<String, Object> save(Map<String, Object> data, long start)
    {
        long now = System.currentTimeMillis();
        data.put("checkedAt", now);
        data.put("elapsedMs", now - start);
        local = data;
        if ("DIFF".equals(data.get("status")))
        {
            LOG.warn("[graph] 对账发现缺失 {}，多余 {}", data.get("missing"), data.get("extra"));
        }
        try
        {
            redis.opsForValue().set(LAST, mapper.writeValueAsString(data), 7, TimeUnit.DAYS);
        }
        catch (Exception e)
        {
            LOG.warn("[graph] 对账结果仅保存在本机：{}", e.getClass().getSimpleName());
        }
        return data;
    }

    private static Map<String, Object> state(String status)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", status);
        data.put("reconciled", "MATCH".equals(status));
        return data;
    }

    private static final class LimitExceeded extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;
    }

    /** 使用多重集合逐条抵消，捕获同数量错连、反向关系、重复边和孤立节点。 */
    static final class Diff
    {
        private final Map<List<String>, Integer> remaining = new LinkedHashMap<>();
        private final Map<String, Integer> mysqlCounts = zeros(BusinessGraphService.BUSINESS_LABELS);
        private final Map<String, Integer> neoCounts = zeros(BusinessGraphService.BUSINESS_LABELS);
        private final Map<String, Integer> mysqlRelations = zeros(BusinessGraphService.RELATION_TYPES);
        private final Map<String, Integer> neoRelations = zeros(BusinessGraphService.RELATION_TYPES);
        private final List<Map<String, Object>> samples = new ArrayList<>();
        private int expected;
        private int observed;
        private int extra;

        private static Map<String, Integer> zeros(String[] names)
        {
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String name : names)
            {
                counts.put(name, 0);
            }
            return counts;
        }

        void expect(String label, String code, String relation, String targetLabel, String targetCode)
        {
            if (++expected > MAX_ROWS)
            {
                throw new LimitExceeded();
            }
            add(mysqlCounts, mysqlRelations, label, relation);
            remaining.merge(Arrays.asList(label, code, relation, targetLabel, targetCode), 1, Integer::sum);
        }

        void actual(String label, String code, String relation, String targetLabel, String targetCode)
        {
            if (++observed > MAX_ROWS)
            {
                throw new LimitExceeded();
            }
            add(neoCounts, neoRelations, label, relation);
            List<String> key = Arrays.asList(label, code, relation, targetLabel, targetCode);
            Integer count = remaining.get(key);
            if (count == null)
            {
                extra++;
                sample("EXTRA", key);
            }
            else if (count == 1)
            {
                remaining.remove(key);
            }
            else
            {
                remaining.put(key, count - 1);
            }
        }

        private static void add(Map<String, Integer> nodes, Map<String, Integer> relations, String label, String relation)
        {
            if (relation.isEmpty())
            {
                nodes.merge(label, 1, Integer::sum);
            }
            else
            {
                relations.merge(relation, 1, Integer::sum);
            }
        }

        private void sample(String reason, List<String> row)
        {
            if (samples.size() < SAMPLE_LIMIT)
            {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("reason", reason);
                data.put("label", row.get(0));
                data.put("code", row.get(1));
                if (!row.get(2).isEmpty())
                {
                    data.put("relation", row.get(2));
                    data.put("targetLabel", row.get(3));
                    data.put("targetCode", row.get(4));
                }
                samples.add(data);
            }
        }

        Map<String, Object> report(long pending, long exhausted)
        {
            int missing = expected - observed + extra;
            for (List<String> row : remaining.keySet())
            {
                if (samples.size() == SAMPLE_LIMIT)
                {
                    break;
                }
                sample("MISSING", row);
            }
            Map<String, Object> data = state(exhausted > 0 ? "FAILED" : pending > 0 ? "PENDING" : missing == 0 && extra == 0 ? "MATCH" : "DIFF");
            data.put("pendingEvents", pending);
            data.put("exhaustedEvents", exhausted);
            if (exhausted > 0)
            {
                data.put("error", "图同步事件重试耗尽，请检查并重试失败事件");
                LOG.warn("[graph] {} 条图同步事件重试耗尽", exhausted);
            }
            data.put("mysqlCounts", mysqlCounts);
            data.put("neo4jCounts", neoCounts);
            data.put("mysqlRelations", mysqlRelations);
            data.put("neo4jRelations", neoRelations);
            data.put("missing", missing);
            data.put("extra", extra);
            data.put("samples", samples);
            return data;
        }
    }
}
