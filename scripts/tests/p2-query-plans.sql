-- 用独立会话运行。仅写本连接的临时表，复制业务列定义，采用 V8 迁移后的真实索引。
-- EXPLAIN ANALYZE 需要 MySQL 8.0.18+。IGNORE INDEX 模拟未建索引的查询。
SET SESSION cte_max_recursion_depth = 20001;
CREATE TEMPORARY TABLE p2_orders LIKE wm_sales_order;
INSERT INTO p2_orders (order_code, order_name, client_id, create_time)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 20000)
SELECT CONCAT('SO-', n), 'probe', 1, TIMESTAMPADD(SECOND, n, '2026-01-01 00:00:00') FROM seq;
CREATE TEMPORARY TABLE p2_notices LIKE wm_sales_notice;
INSERT INTO p2_notices (notice_code, notice_name, so_code)
SELECT CONCAT('SN-', order_id), 'probe', order_code FROM p2_orders;
ANALYZE TABLE p2_orders, p2_notices;
EXPLAIN ANALYZE SELECT order_code FROM p2_orders IGNORE INDEX (idx_mes_order_created)
 WHERE create_time >= FROM_UNIXTIME(UNIX_TIMESTAMP('2026-01-01 05:33:10'));
EXPLAIN ANALYZE SELECT order_code FROM p2_orders
 WHERE create_time >= FROM_UNIXTIME(UNIX_TIMESTAMP('2026-01-01 05:33:10'));
EXPLAIN ANALYZE SELECT notice_code FROM p2_notices IGNORE INDEX (idx_mes_notice_parent_code) WHERE so_code='SO-19980';
EXPLAIN ANALYZE SELECT notice_code FROM p2_notices WHERE so_code='SO-19980';
CREATE TEMPORARY TABLE p2_txns LIKE wm_transaction;
INSERT INTO p2_txns (transaction_type, item_id, warehouse_id, material_stock_id, transaction_date)
SELECT 'P2', 1, 1, 1, create_time FROM p2_orders;
ANALYZE TABLE p2_txns;
EXPLAIN ANALYZE SELECT * FROM p2_txns IGNORE INDEX (idx_mes_txn_date)
 WHERE transaction_date >= '2026-01-01 05:33:10';
EXPLAIN ANALYZE SELECT * FROM p2_txns WHERE transaction_date >= '2026-01-01 05:33:10';
