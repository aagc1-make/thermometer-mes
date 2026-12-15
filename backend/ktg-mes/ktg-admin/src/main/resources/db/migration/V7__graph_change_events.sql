-- 业务表和事件表在同一 MySQL 事务中写入，回滚时不会留下待同步事件。
-- 只关注图中使用的字段。改号会分别重算旧编号和新编号，比较时保留大小写。
-- 不改变现有业务触发器。应用必须使用 ROW 格式复制，避免在从库重复执行。

DROP TRIGGER IF EXISTS trg_graph_order_insert;
CREATE TRIGGER trg_graph_order_insert AFTER INSERT ON wm_sales_order
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'ORDER_CHANGED', NEW.order_code);

DROP TRIGGER IF EXISTS trg_graph_order_update;
CREATE TRIGGER trg_graph_order_update AFTER UPDATE ON wm_sales_order
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'ORDER_CHANGED', NEW.order_code
  WHERE NOT ((BINARY OLD.order_code <=> BINARY NEW.order_code)
         AND (BINARY OLD.client_name <=> BINARY NEW.client_name)
         AND (BINARY OLD.status <=> BINARY NEW.status))
  UNION ALL
  SELECT UUID(), 'ORDER_CHANGED', OLD.order_code
  WHERE NOT (BINARY OLD.order_code <=> BINARY NEW.order_code);

DROP TRIGGER IF EXISTS trg_graph_order_delete;
CREATE TRIGGER trg_graph_order_delete AFTER DELETE ON wm_sales_order
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'ORDER_CHANGED', OLD.order_code);

DROP TRIGGER IF EXISTS trg_graph_workorder_insert;
CREATE TRIGGER trg_graph_workorder_insert AFTER INSERT ON pro_workorder
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'WORKORDER_CHANGED', NEW.workorder_code);

DROP TRIGGER IF EXISTS trg_graph_workorder_update;
CREATE TRIGGER trg_graph_workorder_update AFTER UPDATE ON pro_workorder
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'WORKORDER_CHANGED', NEW.workorder_code
  WHERE NOT ((BINARY OLD.workorder_code <=> BINARY NEW.workorder_code)
         AND (BINARY OLD.workorder_name <=> BINARY NEW.workorder_name)
         AND (BINARY OLD.source_code <=> BINARY NEW.source_code)
         AND (BINARY OLD.product_code <=> BINARY NEW.product_code)
         AND (BINARY OLD.status <=> BINARY NEW.status)
         AND (BINARY OLD.quantity <=> BINARY NEW.quantity))
  UNION ALL
  SELECT UUID(), 'WORKORDER_CHANGED', OLD.workorder_code
  WHERE NOT (BINARY OLD.workorder_code <=> BINARY NEW.workorder_code);

DROP TRIGGER IF EXISTS trg_graph_workorder_delete;
CREATE TRIGGER trg_graph_workorder_delete AFTER DELETE ON pro_workorder
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'WORKORDER_CHANGED', OLD.workorder_code);

DROP TRIGGER IF EXISTS trg_graph_batch_insert;
CREATE TRIGGER trg_graph_batch_insert AFTER INSERT ON wm_batch
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'BATCH_CHANGED', NEW.batch_code);

DROP TRIGGER IF EXISTS trg_graph_batch_update;
CREATE TRIGGER trg_graph_batch_update AFTER UPDATE ON wm_batch
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'BATCH_CHANGED', NEW.batch_code
  WHERE NOT ((BINARY OLD.batch_code <=> BINARY NEW.batch_code)
         AND (BINARY OLD.item_code <=> BINARY NEW.item_code)
         AND (BINARY OLD.workorder_code <=> BINARY NEW.workorder_code))
  UNION ALL
  SELECT UUID(), 'BATCH_CHANGED', OLD.batch_code
  WHERE NOT (BINARY OLD.batch_code <=> BINARY NEW.batch_code);

DROP TRIGGER IF EXISTS trg_graph_batch_delete;
CREATE TRIGGER trg_graph_batch_delete AFTER DELETE ON wm_batch
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'BATCH_CHANGED', OLD.batch_code);

DROP TRIGGER IF EXISTS trg_graph_oqc_insert;
CREATE TRIGGER trg_graph_oqc_insert AFTER INSERT ON qc_oqc
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'OQC_CHANGED', NEW.oqc_code);

DROP TRIGGER IF EXISTS trg_graph_oqc_update;
CREATE TRIGGER trg_graph_oqc_update AFTER UPDATE ON qc_oqc
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'OQC_CHANGED', NEW.oqc_code
  WHERE NOT ((BINARY OLD.oqc_code <=> BINARY NEW.oqc_code)
         AND (BINARY OLD.source_doc_type <=> BINARY NEW.source_doc_type)
         AND (BINARY OLD.source_doc_code <=> BINARY NEW.source_doc_code)
         AND (BINARY OLD.item_code <=> BINARY NEW.item_code)
         AND (BINARY OLD.check_result <=> BINARY NEW.check_result)
         AND (BINARY OLD.status <=> BINARY NEW.status))
  UNION ALL
  SELECT UUID(), 'OQC_CHANGED', OLD.oqc_code
  WHERE NOT (BINARY OLD.oqc_code <=> BINARY NEW.oqc_code);

DROP TRIGGER IF EXISTS trg_graph_oqc_delete;
CREATE TRIGGER trg_graph_oqc_delete AFTER DELETE ON qc_oqc
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'OQC_CHANGED', OLD.oqc_code);

DROP TRIGGER IF EXISTS trg_graph_shipment_insert;
CREATE TRIGGER trg_graph_shipment_insert AFTER INSERT ON wm_sales_notice
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'SHIPMENT_CHANGED', NEW.notice_code);

DROP TRIGGER IF EXISTS trg_graph_shipment_update;
CREATE TRIGGER trg_graph_shipment_update AFTER UPDATE ON wm_sales_notice
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'SHIPMENT_CHANGED', NEW.notice_code
  WHERE NOT ((BINARY OLD.notice_code <=> BINARY NEW.notice_code)
         AND (BINARY OLD.so_code <=> BINARY NEW.so_code)
         AND (BINARY OLD.status <=> BINARY NEW.status))
  UNION ALL
  SELECT UUID(), 'SHIPMENT_CHANGED', OLD.notice_code
  WHERE NOT (BINARY OLD.notice_code <=> BINARY NEW.notice_code);

DROP TRIGGER IF EXISTS trg_graph_shipment_delete;
CREATE TRIGGER trg_graph_shipment_delete AFTER DELETE ON wm_sales_notice
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'SHIPMENT_CHANGED', OLD.notice_code);

DROP TRIGGER IF EXISTS trg_graph_item_insert;
CREATE TRIGGER trg_graph_item_insert AFTER INSERT ON md_item
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'ITEM_CHANGED', NEW.item_code);

DROP TRIGGER IF EXISTS trg_graph_item_update;
CREATE TRIGGER trg_graph_item_update AFTER UPDATE ON md_item
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  SELECT UUID(), 'ITEM_CHANGED', NEW.item_code
  WHERE NOT ((BINARY OLD.item_code <=> BINARY NEW.item_code)
         AND (BINARY OLD.item_name <=> BINARY NEW.item_name))
  UNION ALL
  SELECT UUID(), 'ITEM_CHANGED', OLD.item_code
  WHERE NOT (BINARY OLD.item_code <=> BINARY NEW.item_code);

DROP TRIGGER IF EXISTS trg_graph_item_delete;
CREATE TRIGGER trg_graph_item_delete AFTER DELETE ON md_item
FOR EACH ROW
  INSERT INTO mes_graph_sync_event (event_id, event_type, biz_code)
  VALUES (UUID(), 'ITEM_CHANGED', OLD.item_code);
