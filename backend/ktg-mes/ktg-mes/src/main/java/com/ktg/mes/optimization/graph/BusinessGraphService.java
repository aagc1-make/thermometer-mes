package com.ktg.mes.optimization.graph;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 业务知识图谱（GRAPH-00 / 01 / 03 / 04 / 05）。
 *
 * <p>模型：销售订单 → 生产工单 → 物料 / 批次 → 质检 → 发货。
 * 所有节点统一使用 `Mes*` 标签，与知识库 `KbEntity` 完全隔离（GRAPH-05）；
 * 全量导入前只删除 `Mes*` 节点，不触碰知识库（GRAPH-04）。</p>
 *
 * <p>Neo4j 不可用时，批次流转查询自动回退 MySQL，并返回与图谱查询同构的 JSON（GRAPH-03）。</p>
 */
@Service
public class BusinessGraphService
{
    static final String[] BUSINESS_LABELS = {
            "MesSalesOrder", "MesWorkorder", "MesBatch", "MesItem", "MesOqc", "MesShipment"
    };

    static final String[] RELATION_TYPES = {
            "GENERATES_WORKORDER", "PRODUCES_ITEM", "PRODUCES_BATCH", "OF_ITEM",
            "HAS_OQC", "INSPECTS_ITEM", "HAS_SHIPMENT"
    };

    @Autowired
    private BusinessGraphClient graphClient;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private GraphWriteLock writeLock;

    public Map<String, Object> status()
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("configured", graphClient.configured());
        result.put("endpoint", graphClient.endpoint());
        try
        {
            graphClient.query("RETURN 1", null);
            result.put("online", true);
            Map<String, Long> counts = new LinkedHashMap<>();
            for (String label : BUSINESS_LABELS)
            {
                counts.put(label, countLabel(label));
            }
            result.put("nodeCounts", counts);
        }
        catch (Exception e)
        {
            result.put("online", false);
            result.put("error", e.getMessage());
        }
        return result;
    }

    /**
     * GRAPH-00：创建唯一约束与索引。
     */
    public Map<String, Object> ensureSchema()
    {
        List<String> statements = new ArrayList<>();
        String[] labels = { "MesSalesOrder", "MesWorkorder", "MesBatch", "MesItem", "MesOqc", "MesShipment" };
        for (String label : labels)
        {
            statements.add("CREATE CONSTRAINT mes_" + label.toLowerCase() + "_code IF NOT EXISTS "
                    + "FOR (n:" + label + ") REQUIRE n.code IS UNIQUE");
        }
        statements.add("CREATE INDEX mes_workorder_status IF NOT EXISTS FOR (n:MesWorkorder) ON (n.status)");
        statements.add("CREATE INDEX mes_oqc_status IF NOT EXISTS FOR (n:MesOqc) ON (n.status)");
        statements.add("CREATE INDEX mes_batch_item IF NOT EXISTS FOR (n:MesBatch) ON (n.itemCode)");

        List<String> applied = new ArrayList<>();
        for (String statement : statements)
        {
            try
            {
                graphClient.query(statement, null);
                applied.add(statement);
            }
            catch (IOException e)
            {
                throw new IllegalStateException("创建约束失败：" + e.getMessage(), e);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("applied", applied.size());
        result.put("statements", applied);
        return result;
    }

    /**
     * GRAPH-01 / 04：全量导入业务数据，并输出 MySQL ↔ Neo4j 对账结果。
     */
    public Map<String, Object> importAll()
    {
        return writeLock.withLock(this::importLocked, () -> {
            throw new IllegalStateException("业务图谱正在同步，请稍后重试");
        });
    }

    private Map<String, Object> importLocked()
    {
        long start = System.currentTimeMillis();
        ensureSchema();

        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT order_code, client_name, status FROM wm_sales_order");
        List<Map<String, Object>> workorders = jdbcTemplate.queryForList(
                "SELECT workorder_code, workorder_name, source_code, product_code, status, quantity FROM pro_workorder");
        List<Map<String, Object>> batches = jdbcTemplate.queryForList(
                "SELECT batch_code, item_code, item_name, workorder_code FROM wm_batch");
        List<Map<String, Object>> oqc = jdbcTemplate.queryForList(
                "SELECT oqc_code, source_doc_type, source_doc_code, item_code, check_result, status FROM qc_oqc");
        List<Map<String, Object>> shipments = jdbcTemplate.queryForList(
                "SELECT notice_code, so_code, status FROM wm_sales_notice");

        Set<String> itemCodes = new LinkedHashSet<>();
        for (Map<String, Object> row : workorders)
        {
            addIfPresent(itemCodes, row.get("product_code"));
        }
        for (Map<String, Object> row : batches)
        {
            addIfPresent(itemCodes, row.get("item_code"));
        }
        for (Map<String, Object> row : oqc)
        {
            addIfPresent(itemCodes, row.get("item_code"));
        }

        Map<String, String> itemNames = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("SELECT item_code, item_name FROM md_item"))
        {
            itemNames.put(String.valueOf(row.get("item_code")), String.valueOf(row.get("item_name")));
        }

        try
        {
            clearBusinessGraph();

            writeNodes(orders, workorders, batches, itemCodes, itemNames, oqc, shipments);
            Map<String, Long> relations = writeRelations(workorders, batches, oqc, shipments);

            Map<String, Object> mysqlCounts = new LinkedHashMap<>();
            mysqlCounts.put("MesSalesOrder", orders.size());
            mysqlCounts.put("MesWorkorder", workorders.size());
            mysqlCounts.put("MesBatch", batches.size());
            mysqlCounts.put("MesItem", itemCodes.size());
            mysqlCounts.put("MesOqc", oqc.size());
            mysqlCounts.put("MesShipment", shipments.size());

            Map<String, Long> neo4jCounts = new LinkedHashMap<>();
            boolean reconciled = true;
            for (Map.Entry<String, Object> entry : mysqlCounts.entrySet())
            {
                long count = countLabel(entry.getKey());
                neo4jCounts.put(entry.getKey(), count);
                if (count != ((Number) entry.getValue()).longValue())
                {
                    reconciled = false;
                }
            }

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("elapsedMs", System.currentTimeMillis() - start);
            result.put("mysqlCounts", mysqlCounts);
            result.put("neo4jCounts", neo4jCounts);
            result.put("relations", relations);
            result.put("reconciled", reconciled);
            return result;
        }
        catch (IOException e)
        {
            throw new IllegalStateException("全量导入 Neo4j 失败：" + e.getMessage(), e);
        }
    }

    /**
     * GRAPH-02：按订单增量同步整条业务链（订单→工单→批次/物料/质检/发货）。
     *
     * <p>全部使用 MERGE 写入：重复事件不会重复建点，也不会删除其它订单的节点。</p>
     */
    public Map<String, Object> upsertOrderChain(String orderCode) throws IOException
    {
        String code = orderCode == null ? "" : orderCode.trim();
        if (code.isEmpty())
        {
            throw new IllegalArgumentException("orderCode 不能为空");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderCode", code);
        List<Map<String, Object>> orders = jdbcTemplate.queryForList(
                "SELECT order_code, client_name, status FROM wm_sales_order WHERE order_code = ?", code);
        if (orders.isEmpty())
        {
            result.put("found", false);
            return result;
        }
        List<Map<String, Object>> workorders = jdbcTemplate.queryForList(
                "SELECT workorder_code, workorder_name, source_code, product_code, status, quantity "
                        + "FROM pro_workorder WHERE source_code = ?", code);
        List<Map<String, Object>> batches = jdbcTemplate.queryForList(
                "SELECT batch_code, item_code, workorder_code FROM wm_batch WHERE workorder_code IN "
                        + "(SELECT workorder_code FROM pro_workorder WHERE source_code = ?)", code);
        List<Map<String, Object>> oqc = jdbcTemplate.queryForList(
                "SELECT oqc_code, source_doc_type, source_doc_code, item_code, check_result, status "
                        + "FROM qc_oqc WHERE source_doc_type = 'SALES_ORDER' AND source_doc_code = ?", code);
        List<Map<String, Object>> shipments = jdbcTemplate.queryForList(
                "SELECT notice_code, so_code, status FROM wm_sales_notice WHERE so_code = ?", code);

        Set<String> itemCodes = new LinkedHashSet<>();
        for (Map<String, Object> row : workorders)
        {
            addIfPresent(itemCodes, row.get("product_code"));
        }
        for (Map<String, Object> row : batches)
        {
            addIfPresent(itemCodes, row.get("item_code"));
        }
        for (Map<String, Object> row : oqc)
        {
            addIfPresent(itemCodes, row.get("item_code"));
        }

        writeNodes(orders, workorders, batches, itemCodes, loadItemNames(itemCodes), oqc, shipments);
        result.put("found", true);
        result.put("workorders", workorders.size());
        result.put("batches", batches.size());
        result.put("items", itemCodes.size());
        result.put("oqc", oqc.size());
        result.put("shipments", shipments.size());
        result.put("relations", writeRelations(workorders, batches, oqc, shipments));
        return result;
    }

    /**
     * GRAPH-02：按工单增量同步（工单新增 5 秒内生成节点）。
     */
    public Map<String, Object> upsertWorkorderChain(String workorderCode) throws IOException
    {
        String code = workorderCode == null ? "" : workorderCode.trim();
        if (code.isEmpty())
        {
            throw new IllegalArgumentException("workorderCode 不能为空");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("workorderCode", code);
        List<Map<String, Object>> workorders = jdbcTemplate.queryForList(
                "SELECT workorder_code, workorder_name, source_code, product_code, status, quantity "
                        + "FROM pro_workorder WHERE workorder_code = ?", code);
        if (workorders.isEmpty())
        {
            result.put("found", false);
            return result;
        }
        String orderCode = string(workorders.get(0).get("source_code"));
        List<Map<String, Object>> orders = orderCode.isEmpty() ? new ArrayList<>()
                : jdbcTemplate.queryForList(
                        "SELECT order_code, client_name, status FROM wm_sales_order WHERE order_code = ?", orderCode);
        List<Map<String, Object>> batches = jdbcTemplate.queryForList(
                "SELECT batch_code, item_code, workorder_code FROM wm_batch WHERE workorder_code = ?", code);

        Set<String> itemCodes = new LinkedHashSet<>();
        for (Map<String, Object> row : workorders)
        {
            addIfPresent(itemCodes, row.get("product_code"));
        }
        for (Map<String, Object> row : batches)
        {
            addIfPresent(itemCodes, row.get("item_code"));
        }

        List<Map<String, Object>> noOqc = new ArrayList<>();
        List<Map<String, Object>> noShipment = new ArrayList<>();
        writeNodes(orders, workorders, batches, itemCodes, loadItemNames(itemCodes), noOqc, noShipment);
        result.put("found", true);
        result.put("salesOrderCode", orderCode);
        result.put("batches", batches.size());
        result.put("items", itemCodes.size());
        result.put("relations", writeRelations(workorders, batches, noOqc, noShipment));
        return result;
    }

    /**
     * 图谱总览（GRAPH-03）：返回力导向图所需的 nodes / edges，Neo4j 不可用时回退 MySQL。
     */
    public Map<String, Object> overview()
    {
        try
        {
            JsonNode rows = graphClient.query(
                    "MATCH (a)-[r]->(b) WHERE (a:MesSalesOrder OR a:MesWorkorder OR a:MesBatch OR a:MesItem "
                            + "OR a:MesOqc OR a:MesShipment) AND (b:MesSalesOrder OR b:MesWorkorder OR b:MesBatch "
                            + "OR b:MesItem OR b:MesOqc OR b:MesShipment) "
                            + "RETURN labels(a)[0], a.code, coalesce(a.name,a.code), labels(b)[0], b.code, "
                            + "coalesce(b.name,b.code), type(r) LIMIT 400",
                    null);
            Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
            List<Map<String, Object>> edges = new ArrayList<>();
            for (JsonNode row : rows)
            {
                String aLabel = row.path(0).asText();
                String aCode = row.path(1).asText();
                String bLabel = row.path(3).asText();
                String bCode = row.path(4).asText();
                addNode(nodes, aLabel, aCode, row.path(2).asText());
                addNode(nodes, bLabel, bCode, row.path(5).asText());
                Map<String, Object> edge = new LinkedHashMap<>();
                edge.put("source", aLabel + ":" + aCode);
                edge.put("target", bLabel + ":" + bCode);
                edge.put("type", row.path(6).asText());
                edges.add(edge);
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("source", "neo4j");
            result.put("nodes", nodes.values());
            result.put("edges", edges);
            return result;
        }
        catch (Exception e)
        {
            return mysqlOverview(reason(e));
        }
    }

    /**
     * 批次流转查询（GRAPH-01）：图谱查询失败时回退 MySQL，返回同构 JSON（GRAPH-03）。
     */
    public Map<String, Object> batchFlow(String batchCode)
    {
        String code = batchCode == null ? "" : batchCode.trim();
        if (code.isEmpty())
        {
            throw new IllegalArgumentException("batchCode 不能为空");
        }
        try
        {
            JsonNode rows = graphClient.query(
                    "MATCH (b:MesBatch {code:$code}) "
                            + "OPTIONAL MATCH (w:MesWorkorder)-[:PRODUCES_BATCH]->(b) "
                            + "OPTIONAL MATCH (o:MesSalesOrder)-[:GENERATES_WORKORDER]->(w) "
                            + "OPTIONAL MATCH (o)-[:HAS_OQC]->(q:MesOqc) "
                            + "OPTIONAL MATCH (b)-[:OF_ITEM]->(i:MesItem) "
                            + "RETURN b.code, b.itemCode, w.code, w.name, o.code, i.code, i.name, collect(DISTINCT q.code)",
                    map("code", code));
            if (rows.size() == 0)
            {
                return notFound(code, "neo4j");
            }
            JsonNode row = rows.get(0);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("source", "neo4j");
            result.put("batchCode", text(row, 0));
            result.put("itemCode", text(row, 1));
            result.put("workorderCode", text(row, 2));
            result.put("workorderName", text(row, 3));
            result.put("salesOrderCode", text(row, 4));
            result.put("itemGraphCode", text(row, 5));
            result.put("itemName", text(row, 6));
            result.put("oqcCodes", strings(row.path(7)));
            return result;
        }
        catch (Exception e)
        {
            Map<String, Object> fallback = mysqlBatchFlow(code);
            fallback.put("fallbackReason", reason(e));
            return fallback;
        }
    }

    private Map<String, Object> mysqlBatchFlow(String code)
    {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT b.batch_code, b.item_code, b.workorder_code, w.workorder_name, w.source_code AS order_code "
                        + "FROM wm_batch b LEFT JOIN pro_workorder w ON b.workorder_code = w.workorder_code "
                        + "WHERE b.batch_code = ?", code);
        if (rows.isEmpty())
        {
            return notFound(code, "mysql-fallback");
        }
        Map<String, Object> row = rows.get(0);
        String orderCode = string(row.get("order_code"));
        List<Map<String, Object>> oqcRows = jdbcTemplate.queryForList(
                "SELECT oqc_code FROM qc_oqc WHERE batch_code = ? OR source_doc_code = ?", code, orderCode);
        List<String> oqcCodes = new ArrayList<>();
        for (Map<String, Object> oqc : oqcRows)
        {
            oqcCodes.add(string(oqc.get("oqc_code")));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "mysql-fallback");
        result.put("batchCode", code);
        result.put("itemCode", string(row.get("item_code")));
        result.put("workorderCode", string(row.get("workorder_code")));
        result.put("workorderName", string(row.get("workorder_name")));
        result.put("salesOrderCode", orderCode);
        result.put("itemGraphCode", string(row.get("item_code")));
        result.put("itemName", itemName(string(row.get("item_code"))));
        result.put("oqcCodes", oqcCodes);
        return result;
    }

    private Map<String, Object> mysqlOverview(String reason)
    {
        Map<String, Map<String, Object>> nodes = new LinkedHashMap<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT workorder_code, workorder_name, source_code, product_code FROM pro_workorder"))
        {
            String wo = string(row.get("workorder_code"));
            String so = string(row.get("source_code"));
            String item = string(row.get("product_code"));
            addNode(nodes, "MesWorkorder", wo, string(row.get("workorder_name")));
            addNode(nodes, "MesItem", item, itemName(item));
            if (!so.isEmpty())
            {
                addNode(nodes, "MesSalesOrder", so, so);
                edges.add(edge("MesSalesOrder:" + so, "MesWorkorder:" + wo, "GENERATES_WORKORDER"));
            }
            if (!item.isEmpty())
            {
                edges.add(edge("MesWorkorder:" + wo, "MesItem:" + item, "PRODUCES_ITEM"));
            }
        }
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT batch_code, item_code FROM wm_batch"))
        {
            String batch = string(row.get("batch_code"));
            String item = string(row.get("item_code"));
            addNode(nodes, "MesBatch", batch, batch);
            if (!item.isEmpty())
            {
                addNode(nodes, "MesItem", item, itemName(item));
                edges.add(edge("MesBatch:" + batch, "MesItem:" + item, "OF_ITEM"));
            }
        }
        for (Map<String, Object> row : jdbcTemplate.queryForList(
                "SELECT oqc_code, source_doc_type, source_doc_code, item_code FROM qc_oqc"))
        {
            String oqc = string(row.get("oqc_code"));
            addNode(nodes, "MesOqc", oqc, oqc);
            if ("SALES_ORDER".equals(string(row.get("source_doc_type"))))
            {
                String order = string(row.get("source_doc_code"));
                addNode(nodes, "MesSalesOrder", order, order);
                edges.add(edge("MesSalesOrder:" + order, "MesOqc:" + oqc, "HAS_OQC"));
            }
            String item = string(row.get("item_code"));
            if (!item.isEmpty())
            {
                addNode(nodes, "MesItem", item, itemName(item));
                edges.add(edge("MesOqc:" + oqc, "MesItem:" + item, "INSPECTS_ITEM"));
            }
        }
        for (Map<String, Object> row : jdbcTemplate.queryForList("SELECT notice_code, so_code FROM wm_sales_notice"))
        {
            String shipment = string(row.get("notice_code"));
            String order = string(row.get("so_code"));
            addNode(nodes, "MesShipment", shipment, shipment);
            if (!order.isEmpty())
            {
                addNode(nodes, "MesSalesOrder", order, order);
                edges.add(edge("MesSalesOrder:" + order, "MesShipment:" + shipment, "HAS_SHIPMENT"));
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", "mysql-fallback");
        result.put("fallbackReason", reason);
        result.put("nodes", nodes.values());
        result.put("edges", edges);
        return result;
    }

    private void writeNodes(List<Map<String, Object>> orders, List<Map<String, Object>> workorders,
            List<Map<String, Object>> batches, Set<String> itemCodes, Map<String, String> itemNames,
            List<Map<String, Object>> oqc, List<Map<String, Object>> shipments) throws IOException
    {
        List<Map<String, Object>> orderRows = new ArrayList<>();
        for (Map<String, Object> row : orders)
        {
            orderRows.add(map("code", row.get("order_code"), "name", row.get("client_name"),
                    "status", row.get("status")));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesSalesOrder {code:row.code}) "
                + "SET n.name=row.name, n.status=row.status", map("rows", orderRows));

        List<Map<String, Object>> workorderRows = new ArrayList<>();
        for (Map<String, Object> row : workorders)
        {
            workorderRows.add(map("code", row.get("workorder_code"), "name", row.get("workorder_name"),
                    "status", row.get("status"), "quantity", row.get("quantity"),
                    "productCode", row.get("product_code")));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesWorkorder {code:row.code}) "
                + "SET n.name=row.name, n.status=row.status, n.quantity=row.quantity, n.productCode=row.productCode",
                map("rows", workorderRows));

        List<Map<String, Object>> batchRows = new ArrayList<>();
        for (Map<String, Object> row : batches)
        {
            batchRows.add(map("code", row.get("batch_code"), "itemCode", row.get("item_code"),
                    "name", row.get("batch_code")));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesBatch {code:row.code}) "
                + "SET n.itemCode=row.itemCode, n.name=row.name", map("rows", batchRows));

        List<Map<String, Object>> itemRows = new ArrayList<>();
        for (String code : itemCodes)
        {
            itemRows.add(map("code", code, "name", itemNames.getOrDefault(code, code)));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesItem {code:row.code}) SET n.name=row.name",
                map("rows", itemRows));

        List<Map<String, Object>> oqcRows = new ArrayList<>();
        for (Map<String, Object> row : oqc)
        {
            oqcRows.add(map("code", row.get("oqc_code"), "status", row.get("status"),
                    "result", row.get("check_result"), "itemCode", row.get("item_code")));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesOqc {code:row.code}) "
                + "SET n.status=row.status, n.result=row.result, n.itemCode=row.itemCode",
                map("rows", oqcRows));

        List<Map<String, Object>> shipmentRows = new ArrayList<>();
        for (Map<String, Object> row : shipments)
        {
            shipmentRows.add(map("code", row.get("notice_code"), "status", row.get("status")));
        }
        graphClient.query("UNWIND $rows AS row MERGE (n:MesShipment {code:row.code}) SET n.status=row.status",
                map("rows", shipmentRows));
    }

    private Map<String, Long> writeRelations(List<Map<String, Object>> workorders,
            List<Map<String, Object>> batches, List<Map<String, Object>> oqc,
            List<Map<String, Object>> shipments) throws IOException
    {
        Map<String, Long> relations = new LinkedHashMap<>();
        relations.put("GENERATES_WORKORDER", relate(
                "UNWIND $rows AS row MATCH (o:MesSalesOrder {code:row.order}), (w:MesWorkorder {code:row.workorder}) "
                        + "MERGE (o)-[:GENERATES_WORKORDER]->(w)",
                pairRows("order", workorders, "source_code", "workorder", "workorder_code")));
        relations.put("PRODUCES_ITEM", relate(
                "UNWIND $rows AS row MATCH (w:MesWorkorder {code:row.workorder}), (i:MesItem {code:row.item}) "
                        + "MERGE (w)-[:PRODUCES_ITEM]->(i)",
                pairRows("workorder", workorders, "workorder_code", "item", "product_code")));
        relations.put("PRODUCES_BATCH", relate(
                "UNWIND $rows AS row MATCH (w:MesWorkorder {code:row.workorder}), (b:MesBatch {code:row.batch}) "
                        + "MERGE (w)-[:PRODUCES_BATCH]->(b)",
                pairRows("workorder", batches, "workorder_code", "batch", "batch_code")));
        relations.put("OF_ITEM", relate(
                "UNWIND $rows AS row MATCH (b:MesBatch {code:row.batch}), (i:MesItem {code:row.item}) "
                        + "MERGE (b)-[:OF_ITEM]->(i)",
                pairRows("batch", batches, "batch_code", "item", "item_code")));
        relations.put("HAS_OQC", relate(
                "UNWIND $rows AS row MATCH (o:MesSalesOrder {code:row.order}), (q:MesOqc {code:row.oqc}) "
                        + "MERGE (o)-[:HAS_OQC]->(q)",
                salesOrderOqcPairs(oqc)));
        relations.put("INSPECTS_ITEM", relate(
                "UNWIND $rows AS row MATCH (q:MesOqc {code:row.oqc}), (i:MesItem {code:row.item}) "
                        + "MERGE (q)-[:INSPECTS_ITEM]->(i)",
                pairRows("oqc", oqc, "oqc_code", "item", "item_code")));
        relations.put("HAS_SHIPMENT", relate(
                "UNWIND $rows AS row MATCH (o:MesSalesOrder {code:row.order}), (s:MesShipment {code:row.shipment}) "
                        + "MERGE (o)-[:HAS_SHIPMENT]->(s)",
                pairRows("order", shipments, "so_code", "shipment", "notice_code")));
        return relations;
    }

    private Map<String, String> loadItemNames(Collection<String> itemCodes)
    {
        Map<String, String> itemNames = new LinkedHashMap<>();
        for (String code : itemCodes)
        {
            itemNames.put(code, itemName(code));
        }
        return itemNames;
    }

    private long relate(String statement, List<Map<String, Object>> rows)
    {
        if (rows.isEmpty())
        {
            return 0;
        }
        try
        {
            graphClient.query(statement, map("rows", rows));
            return rows.size();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("创建关系失败：" + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> pairRows(String leftKey, List<Map<String, Object>> rows, String leftColumn,
            String rightKey, String rightColumn)
    {
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (Map<String, Object> row : rows)
        {
            String left = string(row.get(leftColumn));
            String right = string(row.get(rightColumn));
            if (!left.isEmpty() && !right.isEmpty())
            {
                pairs.add(map(leftKey, left, rightKey, right));
            }
        }
        return pairs;
    }

    private List<Map<String, Object>> salesOrderOqcPairs(List<Map<String, Object>> oqcRows)
    {
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (Map<String, Object> row : oqcRows)
        {
            String order = "SALES_ORDER".equals(string(row.get("source_doc_type")))
                    ? string(row.get("source_doc_code")) : "";
            String oqc = string(row.get("oqc_code"));
            if (!order.isEmpty() && !oqc.isEmpty())
            {
                pairs.add(map("order", order, "oqc", oqc));
            }
        }
        return pairs;
    }

    private void clearBusinessGraph() throws IOException
    {
        StringBuilder labels = new StringBuilder();
        for (String label : BUSINESS_LABELS)
        {
            if (labels.length() > 0)
            {
                labels.append(" OR ");
            }
            labels.append("n:").append(label);
        }
        graphClient.query("MATCH (n) WHERE " + labels + " DETACH DELETE n", null);
    }

    private long countLabel(String label)
    {
        try
        {
            JsonNode rows = graphClient.query("MATCH (n:" + label + ") RETURN count(n)", null);
            return rows.size() == 0 ? 0 : rows.get(0).path(0).asLong();
        }
        catch (IOException e)
        {
            return -1;
        }
    }

    private void addNode(Map<String, Map<String, Object>> nodes, String label, String code, String name)
    {
        if (code == null || code.isEmpty())
        {
            return;
        }
        String id = label + ":" + code;
        if (!nodes.containsKey(id))
        {
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", id);
            node.put("label", label);
            node.put("code", code);
            node.put("name", name == null || name.isEmpty() ? code : name);
            nodes.put(id, node);
        }
    }

    private Map<String, Object> edge(String source, String target, String type)
    {
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("source", source);
        edge.put("target", target);
        edge.put("type", type);
        return edge;
    }

    private Map<String, Object> notFound(String code, String source)
    {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("source", source);
        result.put("batchCode", code);
        result.put("found", false);
        result.put("message", "未找到该批次");
        return result;
    }

    private String reason(Exception e)
    {
        String message = e.getMessage();
        return "Neo4j 不可用（" + e.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message) + "），已回退 MySQL";
    }

    private String itemName(String code)    {
        if (code == null || code.isEmpty())
        {
            return "";
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT item_name FROM md_item WHERE item_code = ? LIMIT 1", code);
        return rows.isEmpty() ? code : string(rows.get(0).get("item_name"));
    }

    private String text(JsonNode row, int index)
    {
        JsonNode node = row.path(index);
        return node.isNull() || node.isMissingNode() ? "" : node.asText();
    }

    private List<String> strings(JsonNode array)
    {
        List<String> values = new ArrayList<>();
        if (array != null && array.isArray())
        {
            for (JsonNode node : array)
            {
                values.add(node.asText());
            }
        }
        return values;
    }

    private void addIfPresent(Collection<String> values, Object value)
    {
        String text = string(value);
        if (!text.isEmpty())
        {
            values.add(text);
        }
    }

    private String string(Object value)
    {
        return value == null ? "" : String.valueOf(value);
    }

    private Map<String, Object> map(Object... entries)
    {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2)
        {
            fields.put((String) entries[i], entries[i + 1]);
        }
        return fields;
    }
}
