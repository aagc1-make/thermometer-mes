-- =====================================================================
-- Flyway 迁移 6：图谱增量同步事件队列（GRAPH-02）
--   mes_graph_sync_event：Outbox 事件（订单确认/工单新增/水位补扫）落库，
--   由 GraphIncrementalSyncService 定时消费并 MERGE 写入 Neo4j；
--   Neo4j 不可用时事件保持 FAILED，恢复后 POST /graph/incremental/sync 补跑。
-- 可重复执行。
-- =====================================================================

CREATE TABLE IF NOT EXISTS `mes_graph_sync_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `event_id` varchar(96) NOT NULL COMMENT '事件唯一键（幂等）',
  `event_type` varchar(32) NOT NULL COMMENT 'ORDER_CONFIRMED/WORKORDER_CREATED/DELTA_ORDER/DELTA_WORKORDER',
  `biz_code` varchar(64) NOT NULL COMMENT '订单号或工单号',
  `status` varchar(16) NOT NULL DEFAULT 'NEW' COMMENT 'NEW/RUNNING/DONE/FAILED',
  `retry_count` int NOT NULL DEFAULT 0 COMMENT '已重试次数',
  `next_retry_time` datetime(3) DEFAULT NULL COMMENT '下次可重试时间',
  `detail` varchar(500) DEFAULT NULL COMMENT '处理结果或异常摘要',
  `create_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `update_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_graph_sync_event_id` (`event_id`),
  KEY `idx_graph_sync_status` (`status`, `next_retry_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='图谱增量同步事件队列（GRAPH-02）';
