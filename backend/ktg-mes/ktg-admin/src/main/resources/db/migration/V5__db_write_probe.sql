-- =====================================================================
-- Flyway 迁移 5：主库故障演练写探针（DB-04）
--   mes_db_write_probe：每次写探针落一行，用于证明「主库可写 / 主库不可写」
--   以及主库恢复后写入链路恢复；演练报告 DOC-02 直接引用该表数据。
-- 可重复执行。
-- =====================================================================

CREATE TABLE IF NOT EXISTS `mes_db_write_probe` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `marker` varchar(64) NOT NULL COMMENT '探针唯一标记（UUID）',
  `source` varchar(64) DEFAULT NULL COMMENT '触发来源（接口/脚本）',
  `create_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_db_write_probe_marker` (`marker`),
  KEY `idx_db_write_probe_time` (`create_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='主库故障演练写探针记录（DB-04）';
