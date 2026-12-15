-- GraphIncrementalSyncService 每 3 秒按创建时间补扫。次列覆盖返回值，避免回表。
CREATE INDEX idx_mes_order_created ON wm_sales_order (create_time, order_code);
CREATE INDEX idx_mes_wo_created ON pro_workorder (create_time, workorder_code);

-- GraphChangeWriter 根据父单号重建边。source_code 与 source_doc_code 不是同一列。
CREATE INDEX idx_mes_wo_parent_code ON pro_workorder (source_code, workorder_code);
CREATE INDEX idx_mes_oqc_parent_code ON qc_oqc (source_doc_code, source_doc_type, oqc_code);
CREATE INDEX idx_mes_notice_parent_code ON wm_sales_notice (so_code, notice_code);
CREATE INDEX idx_mes_batch_parent_code ON wm_batch (workorder_code, batch_code);

-- 流水按日期独立检索时，原有以批次、工单、物料开头的联合索引无法使用左前缀。
CREATE INDEX idx_mes_txn_date ON wm_transaction (transaction_date);
