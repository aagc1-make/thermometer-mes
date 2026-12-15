package com.ktg.mes.optimization.graph;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 对单个业务编号重新投影当前状态。事件只携带编号，旧事件重试也会重新读取主库。
 * 单条 Cypher 原子替换该节点负责的关系，避免先删除再创建时暴露中间状态。
 */
@Component
class GraphChangeWriter
{
    private final JdbcTemplate jdbc;
    private final BusinessGraphClient client;

    GraphChangeWriter(JdbcTemplate jdbc, BusinessGraphClient client)
    {
        this.jdbc = jdbc;
        this.client = client;
    }

    enum Entity
    {
        ORDER("MesSalesOrder", "wm_sales_order", "order_code", "client_name AS name, status",
                "GENERATES_WORKORDER|HAS_OQC|HAS_SHIPMENT"),
        WORKORDER("MesWorkorder", "pro_workorder", "workorder_code",
                "workorder_name AS name, status, quantity, product_code AS productCode, source_code AS parent",
                "GENERATES_WORKORDER|PRODUCES_ITEM|PRODUCES_BATCH"),
        BATCH("MesBatch", "wm_batch", "batch_code",
                "batch_code AS name, item_code AS itemCode, workorder_code AS parent", "PRODUCES_BATCH|OF_ITEM"),
        OQC("MesOqc", "qc_oqc", "oqc_code", "status, check_result AS result, item_code AS itemCode, "
                + "CASE WHEN BINARY source_doc_type='SALES_ORDER' THEN source_doc_code END AS parent", "HAS_OQC|INSPECTS_ITEM"),
        SHIPMENT("MesShipment", "wm_sales_notice", "notice_code", "status, so_code AS parent", "HAS_SHIPMENT"),
        ITEM("MesItem", "md_item", "item_code", "item_name AS name", "");

        final String label;
        final String sql;
        final String relations;

        Entity(String label, String table, String key, String columns, String relations)
        {
            this.label = label;
            this.sql = "SELECT " + key + " AS code, " + columns + " FROM " + table
                    + " WHERE " + key + "=? AND BINARY " + key + "=BINARY ? LIMIT 1";
            this.relations = relations;
        }

        static Entity forEvent(String event)
        {
            switch (event)
            {
                case "ORDER_CONFIRMED":
                case "DELTA_ORDER":
                case "ORDER_CHANGED": return ORDER;
                case "WORKORDER_CREATED":
                case "DELTA_WORKORDER":
                case "WORKORDER_CHANGED": return WORKORDER;
                case "BATCH_CHANGED": return BATCH;
                case "OQC_CHANGED": return OQC;
                case "SHIPMENT_CHANGED": return SHIPMENT;
                case "ITEM_CHANGED": return ITEM;
                default: throw new IllegalArgumentException("未知图谱事件类型");
            }
        }
    }

    private static final String CLEAN_ITEMS =
            " WITH oldItems UNWIND oldItems AS i WITH DISTINCT i WHERE NOT (i)--() DELETE i";

    void refresh(Entity entity, String code) throws IOException
    {
        List<Map<String, Object>> rows = jdbc.queryForList(entity.sql, code, code);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("code", code);
        if (entity == Entity.ITEM)
        {
            // 物料仅由工单、批次或质检引用时建点。主数据被删除时仍保留历史引用和物料码。
            params.put("name", rows.isEmpty() ? code : rows.get(0).get("name"));
            client.query("MATCH (n:MesItem {code:$code}) SET n.name=coalesce($name,$code)", params);
            return;
        }

        String target = "(n:" + entity.label + " {code:$code})";
        if (rows.isEmpty())
        {
            client.query("MATCH " + target + " OPTIONAL MATCH (n)--(i:MesItem) "
                    + "WITH n, collect(i) AS oldItems DETACH DELETE n" + CLEAN_ITEMS, params);
            return;
        }

        Map<String, Object> node = new LinkedHashMap<>(rows.get(0));
        params.put("parent", node.remove("parent"));
        params.put("node", node);
        String cypher = "MERGE " + target + " SET n += $node WITH n "
                + "OPTIONAL MATCH (n)-[r:" + entity.relations + "]-(other) "
                + "WITH n, collect(CASE WHEN other:MesItem THEN other END) AS oldItems, collect(r) AS links "
                + "FOREACH (link IN links | DELETE link) WITH n, oldItems ";
        // 父子节点可能按任意顺序到达。父节点重算时也会补齐先到的子节点。
        switch (entity)
        {
            case ORDER:
                params.put("workorders", jdbc.queryForList(
                        "SELECT workorder_code FROM pro_workorder WHERE source_code=? AND BINARY source_code=BINARY ?", String.class, code, code));
                params.put("checks", jdbc.queryForList("SELECT oqc_code FROM qc_oqc "
                        + "WHERE BINARY source_doc_type='SALES_ORDER' AND source_doc_code=? AND BINARY source_doc_code=BINARY ?", String.class, code, code));
                params.put("shipments", jdbc.queryForList(
                        "SELECT notice_code FROM wm_sales_notice WHERE so_code=? AND BINARY so_code=BINARY ?", String.class, code, code));
                cypher += children("workorders", "MesWorkorder", "GENERATES_WORKORDER")
                        + children("checks", "MesOqc", "HAS_OQC")
                        + children("shipments", "MesShipment", "HAS_SHIPMENT");
                break;
            case WORKORDER:
                params.put("batches", jdbc.queryForList(
                        "SELECT batch_code FROM wm_batch WHERE workorder_code=? AND BINARY workorder_code=BINARY ?", String.class, code, code));
                cypher += parent("MesSalesOrder", "GENERATES_WORKORDER")
                        + children("batches", "MesBatch", "PRODUCES_BATCH")
                        + item(node.get("productCode"), "PRODUCES_ITEM", params);
                break;
            case BATCH:
                cypher += parent("MesWorkorder", "PRODUCES_BATCH") + item(node.get("itemCode"), "OF_ITEM", params);
                break;
            case OQC:
                cypher += parent("MesSalesOrder", "HAS_OQC") + item(node.get("itemCode"), "INSPECTS_ITEM", params);
                break;
            case SHIPMENT:
                cypher += parent("MesSalesOrder", "HAS_SHIPMENT");
                break;
            default:
                throw new IllegalArgumentException("未知图谱实体");
        }
        client.query(cypher + CLEAN_ITEMS, params);
    }

    private String parent(String label, String type)
    {
        return "CALL { WITH n MATCH (p:" + label + " {code:$parent}) MERGE (p)-[:" + type + "]->(n) } ";
    }

    private String children(String key, String label, String type)
    {
        return "CALL { WITH n UNWIND $" + key + " AS child MATCH (c:" + label
                + " {code:child}) MERGE (n)-[:" + type + "]->(c) } ";
    }

    private String item(Object code, String type, Map<String, Object> params)
    {
        if (code == null || code.toString().isEmpty())
        {
            return "";
        }
        List<String> names = jdbc.queryForList(
                "SELECT item_name FROM md_item WHERE item_code=? LIMIT 1", String.class, code);
        params.put("itemCode", code);
        params.put("itemName", names.isEmpty() ? code : names.get(0));
        return "MERGE (i:MesItem {code:$itemCode}) SET i.name=$itemName MERGE (n)-[:" + type + "]->(i) ";
    }
}
