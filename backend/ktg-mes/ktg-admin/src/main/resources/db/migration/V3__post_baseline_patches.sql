-- =====================================================================
-- Flyway 迁移 3：基线（2026-11-14 导出）之后的功能补丁
-- 说明：
--   1. 基线 V1/V2 来自 sql/deploy 的全量导出，之后的功能表/字段由 sql/patch_*.sql 演进；
--   2. 本脚本按时间顺序拼接这些补丁，脚本本身都按"可重复执行"编写（IF NOT EXISTS / 预检查）；
--   3. 既有库（j2eedb）通过 baseline-version=3 直接打基线，不会重复执行本脚本。
-- =====================================================================


-- >>>>>>>>>>>>>>>>>> patch_20261114_ai_kb_schema.sql <<<<<<<<<<<<<<<<<<<
-- 智能助手 v1.0 / M1：部门知识库、文档、文档版本、入库任务和文档分块。
-- MySQL 8.0.16+。在已初始化 sys_dept、sys_user 的目标库执行。
-- 可重复执行。兼容已执行过早期四表补丁的数据库，不写入初始数据。

CREATE TABLE IF NOT EXISTS `kb_library` (
  `library_id` bigint NOT NULL AUTO_INCREMENT,
  `dept_id` bigint NOT NULL,
  `name` varchar(120) NOT NULL,
  `type` varchar(20) NOT NULL DEFAULT 'department',
  `owner_id` bigint DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'enabled',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`library_id`),
  UNIQUE KEY `uk_kb_library_dept` (`dept_id`),
  UNIQUE KEY `uk_kb_library_scope` (`dept_id`, `library_id`),
  CONSTRAINT `fk_kb_library_dept` FOREIGN KEY (`dept_id`) REFERENCES `sys_dept` (`dept_id`),
  CONSTRAINT `fk_kb_library_owner` FOREIGN KEY (`owner_id`) REFERENCES `sys_user` (`user_id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='部门知识库';

CREATE TABLE IF NOT EXISTS `kb_document` (
  `doc_id` bigint NOT NULL AUTO_INCREMENT,
  `library_id` bigint NOT NULL,
  `dept_id` bigint NOT NULL,
  `title` varchar(120) NOT NULL,
  `category` varchar(40) NOT NULL,
  `current_version` varchar(40) DEFAULT NULL COMMENT '已发布的版本号，由发布事务与版本启用状态同步维护',
  `graph_enabled` tinyint NOT NULL DEFAULT 0 COMMENT '是否参与建图',
  `status` varchar(16) NOT NULL DEFAULT 'pending',
  `deleted_at` datetime DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`doc_id`),
  UNIQUE KEY `uk_kb_document_name` (`library_id`, `title`, `category`),
  KEY `idx_kb_document_scope` (`dept_id`, `library_id`),
  CONSTRAINT `fk_kb_document_library_scope` FOREIGN KEY (`dept_id`, `library_id`)
    REFERENCES `kb_library` (`dept_id`, `library_id`),
  CONSTRAINT `ck_kb_document_graph_enabled` CHECK (`graph_enabled` IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库文档';

CREATE TABLE IF NOT EXISTS `kb_document_version` (
  `version_id` bigint NOT NULL AUTO_INCREMENT,
  `doc_id` bigint NOT NULL,
  `version` varchar(40) NOT NULL,
  `filename` varchar(255) NOT NULL,
  `size` bigint unsigned NOT NULL COMMENT '原件字节数',
  `chars` int unsigned DEFAULT NULL COMMENT '解析后字符数',
  `storage_path` varchar(512) NOT NULL COMMENT '原件存储路径',
  `checksum_sha256` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原件校验和',
  `active` tinyint NOT NULL DEFAULT 0,
  `active_doc_id` bigint GENERATED ALWAYS AS (CASE WHEN `active` = 1 THEN `doc_id` END) VIRTUAL,
  `deactivated_at` datetime DEFAULT NULL,
  `deleted_at` datetime DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`version_id`),
  UNIQUE KEY `uk_kb_version_label` (`doc_id`, `version`),
  UNIQUE KEY `uk_kb_version_active` (`active_doc_id`),
  CONSTRAINT `fk_kb_version_document` FOREIGN KEY (`doc_id`) REFERENCES `kb_document` (`doc_id`),
  CONSTRAINT `ck_kb_version_active` CHECK (`active` IN (0, 1) AND (`deleted_at` IS NULL OR `active` = 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库文档版本';

CREATE TABLE IF NOT EXISTS `kb_ingest_task` (
  `task_id` bigint NOT NULL AUTO_INCREMENT,
  `version_id` bigint NOT NULL,
  `stage` varchar(16) NOT NULL COMMENT 'parse 解析，embed 向量化，graph 图谱抽取',
  `status` varchar(16) NOT NULL DEFAULT 'pending',
  `error` text,
  `started_at` datetime DEFAULT NULL,
  `finished_at` datetime DEFAULT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`task_id`),
  KEY `idx_kb_task_version_stage` (`version_id`, `stage`, `task_id`),
  CONSTRAINT `fk_kb_task_version` FOREIGN KEY (`version_id`) REFERENCES `kb_document_version` (`version_id`),
  CONSTRAINT `ck_kb_task_stage` CHECK (`stage` IN ('parse', 'embed', 'graph')),
  CONSTRAINT `ck_kb_task_status` CHECK (`status` IN ('pending', 'running', 'completed', 'failed'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库入库任务';

-- 活跃文档占用名称。软删除后释放名称，同时保留原文档及其历史版本。
SET @kb_alter_document = IF(
  EXISTS (SELECT 1 FROM information_schema.COLUMNS
          WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_document' AND COLUMN_NAME = 'name_reserved'),
  'DO 0',
  'ALTER TABLE kb_document
     ADD COLUMN name_reserved tinyint GENERATED ALWAYS AS (CASE WHEN deleted_at IS NULL THEN 1 END) VIRTUAL,
     DROP INDEX uk_kb_document_name,
     ADD UNIQUE KEY uk_kb_document_name (library_id, title, category, name_reserved),
     ADD UNIQUE KEY uk_kb_document_scope (dept_id, library_id, doc_id)'
);
PREPARE kb_alter_document FROM @kb_alter_document;
EXECUTE kb_alter_document;
DEALLOCATE PREPARE kb_alter_document;

SET @kb_alter_version = IF(
  EXISTS (SELECT 1 FROM information_schema.STATISTICS
          WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'kb_document_version' AND INDEX_NAME = 'uk_kb_version_document'),
  'DO 0',
  'ALTER TABLE kb_document_version ADD UNIQUE KEY uk_kb_version_document (doc_id, version_id)'
);
PREPARE kb_alter_version FROM @kb_alter_version;
EXECUTE kb_alter_version;
DEALLOCATE PREPARE kb_alter_version;

CREATE TABLE IF NOT EXISTS `kb_document_chunk` (
  `chunk_id` bigint NOT NULL AUTO_INCREMENT,
  `version_id` bigint NOT NULL,
  `doc_id` bigint NOT NULL,
  `library_id` bigint NOT NULL,
  `dept_id` bigint NOT NULL,
  `chunk_index` int unsigned NOT NULL COMMENT '从 0 开始的分块序号',
  `page_no` int unsigned DEFAULT NULL COMMENT '文件自带页码时从 1 开始',
  `section_label` varchar(160) DEFAULT NULL,
  `content` mediumtext NOT NULL,
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`chunk_id`),
  UNIQUE KEY `uk_kb_chunk_version_index` (`version_id`, `chunk_index`),
  KEY `idx_kb_chunk_scope` (`dept_id`, `library_id`, `doc_id`),
  CONSTRAINT `fk_kb_chunk_document_scope` FOREIGN KEY (`dept_id`, `library_id`, `doc_id`)
    REFERENCES `kb_document` (`dept_id`, `library_id`, `doc_id`),
  CONSTRAINT `fk_kb_chunk_document_version` FOREIGN KEY (`doc_id`, `version_id`)
    REFERENCES `kb_document_version` (`doc_id`, `version_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='知识库文档分块';


-- >>>>>>>>>>>>>>>>>> patch_20261114_biz_key_backfill.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- wm_transaction.biz_key 历史可判定子集回填（幂等，可重复执行）
-- 文件：sql/patch_20261114_biz_key_backfill.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 依据：
--   doc/数据库设计/数值精度与单据取号_20261114.md 第 3 节
--   配合 patch_20261105_workorder_line_biz_key.sql（建立 uk_txn_biz_key）
--
-- 背景：
--   2026-11-05 引入 biz_key 之前写入的库存事务全部为 NULL，不参与幂等去重。
--   当时未回填的原因是 transaction_quantity 为 double，Java 端 BigDecimal 归一化
--   字符串与旧值无法保证逐字一致。20261114 已将所有 double 转为 DECIMAL，
--   DECIMAL 读出的字符串是确定的，因此可以按 Java 规则精确复现键值。
--
-- 回填规则（必须与 WmTransactionServiceImpl#buildBizKey 完全一致）：
--   <transaction_type>:<source_doc_type>:<source_doc_id>:<source_doc_line_id>:D<item>|<batch>|<wh>|<loc>|<area>|<qty>
--   * 空值在 Java 侧记为 '-'，数量去尾零（stripTrailingZeros().toPlainString()）
--   * 只回填「无明细ID」分支：source_doc_type 不是 IR / PRODUCT_PRODUCT
--     这两类 TxBean（ItemRecptTxBean、ProductProductTxBean）在过账时携带 detail_id，
--     键的最后一节是明细ID；明细ID 未落库、事后无法还原，因此保持 NULL 并输出清单。
--
-- 幂等性：
--   * 只处理 biz_key IS NULL 的行；回填后再次执行不会重复处理。
--   * 与既有非空 biz_key 冲突的行不写；候选内部同键多行的整组不写（疑似重复过账）。
--
-- 执行方式：
--   mysql --host=127.0.0.1 --port=3306 --user=root --password=*** \
--         --database=j2eedb --default-character-set=utf8mb4 \
--         -e "source E:/ktg/program/thermometer-mes-linkage/sql/patch_20261114_biz_key_backfill.sql"
-- =============================================================================

SET NAMES utf8mb4;

-- =============================================================================
-- Stage 0：回填前统计
-- =============================================================================
SELECT 'BEFORE' AS stage,
       COUNT(*)                                            AS total_txn,
       SUM(biz_key IS NULL)                                AS null_biz_key,
       SUM(biz_key IS NOT NULL)                            AS has_biz_key
FROM wm_transaction;

-- =============================================================================
-- Stage 1：生成候选（只含可判定分支）
-- =============================================================================
DROP TEMPORARY TABLE IF EXISTS ktg_biz_pending;

CREATE TEMPORARY TABLE ktg_biz_pending (
  transaction_id BIGINT PRIMARY KEY,
  txn_code       VARCHAR(64),
  biz_key        VARCHAR(255),
  key_conflict   TINYINT DEFAULT 0,   -- 与既有非空 biz_key 冲突
  key_duplicated TINYINT DEFAULT 0,   -- 候选内部同键多行
  KEY idx_key (biz_key)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT INTO ktg_biz_pending (transaction_id, txn_code, biz_key)
SELECT t.transaction_id,
       t.txn_code,
       CONCAT(
         t.transaction_type, ':',
         COALESCE(CAST(t.source_doc_type AS CHAR), '-'), ':',
         COALESCE(CAST(t.source_doc_id AS CHAR), '-'), ':',
         t.source_doc_line_id, ':D',
         COALESCE(CAST(t.item_id AS CHAR), '-'), '|',
         COALESCE(CAST(t.batch_id AS CHAR), '-'), '|',
         COALESCE(CAST(t.warehouse_id AS CHAR), '-'), '|',
         COALESCE(CAST(t.location_id AS CHAR), '-'), '|',
         COALESCE(CAST(t.area_id AS CHAR), '-'), '|',
         CASE
           WHEN t.transaction_quantity IS NULL THEN '-'
           WHEN t.transaction_quantity = 0 THEN '0'
           ELSE TRIM(TRAILING '.' FROM TRIM(TRAILING '0' FROM CAST(t.transaction_quantity AS CHAR)))
         END
       )
FROM wm_transaction t
WHERE t.biz_key IS NULL
  AND t.transaction_type IS NOT NULL
  AND t.source_doc_line_id IS NOT NULL
  AND t.transaction_type NOT IN ('ITEM_RECPT', 'PRODUCT_PRODUCE');

-- 与既有非空键冲突：不写（说明历史上已有一条同业务事务）
UPDATE ktg_biz_pending p
JOIN wm_transaction e ON e.biz_key = p.biz_key
SET p.key_conflict = 1;

-- 候选内部同键多行：整组不写（疑似重复过账，交人工核对）
-- 临时表不能在同一个查询里被重复打开（ERROR 1137），先物化重复键。
DROP TEMPORARY TABLE IF EXISTS ktg_biz_dup;

CREATE TEMPORARY TABLE ktg_biz_dup (
  biz_key VARCHAR(255) PRIMARY KEY
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT INTO ktg_biz_dup (biz_key)
SELECT biz_key FROM ktg_biz_pending GROUP BY biz_key HAVING COUNT(*) > 1;

UPDATE ktg_biz_pending p
JOIN ktg_biz_dup d ON d.biz_key = p.biz_key
SET p.key_duplicated = 1;

-- =============================================================================
-- Stage 2：回填
-- =============================================================================
UPDATE wm_transaction t
JOIN ktg_biz_pending p ON p.transaction_id = t.transaction_id
SET t.biz_key = p.biz_key
WHERE t.biz_key IS NULL
  AND p.key_conflict = 0
  AND p.key_duplicated = 0;

-- =============================================================================
-- Stage 3：结果与无法判定清单
-- =============================================================================

-- 3.1 本次回填条数
SELECT 'BACKFILLED' AS category,
       COUNT(*) AS rows_backfilled
FROM wm_transaction t
JOIN ktg_biz_pending p ON p.transaction_id = t.transaction_id
WHERE t.biz_key = p.biz_key;

-- 3.2 回填后仍为 NULL 的总量
SELECT 'REMAINING_NULL' AS category, COUNT(*) AS rows_null
FROM wm_transaction
WHERE biz_key IS NULL;

-- 3.3 清单 A：携带明细ID的类型，明细ID未落库，无法还原
SELECT 'A_DETAIL_ID_UNKNOWN' AS reason,
       transaction_id, txn_code, transaction_type, source_doc_type,
       source_doc_id, source_doc_line_id, item_id, transaction_quantity, create_time
FROM wm_transaction
WHERE biz_key IS NULL
  AND transaction_type IN ('ITEM_RECPT', 'PRODUCT_PRODUCE')
ORDER BY transaction_id;

-- 3.4 清单 B：缺少来源单据行，键无法成立（与 Java 侧返回 null 一致）
SELECT 'B_NO_SOURCE_LINE' AS reason,
       transaction_id, txn_code, transaction_type, source_doc_type,
       source_doc_id, source_doc_line_id, item_id, transaction_quantity, create_time
FROM wm_transaction
WHERE biz_key IS NULL
  AND (source_doc_line_id IS NULL OR transaction_type IS NULL)
ORDER BY transaction_id;

-- 3.5 清单 C：键与既有事务冲突（历史重复过账嫌疑）
SELECT 'C_KEY_CONFLICT' AS reason,
       t.transaction_id, t.txn_code, t.transaction_type, t.source_doc_type,
       t.source_doc_id, t.source_doc_line_id, p.biz_key AS computed_key, t.create_time
FROM ktg_biz_pending p
JOIN wm_transaction t ON t.transaction_id = p.transaction_id
WHERE p.key_conflict = 1
ORDER BY t.transaction_id;

-- 3.6 清单 D：候选内部同键多行（疑似重复过账，整组未回填）
SELECT 'D_DUPLICATE_KEY' AS reason,
       p.biz_key AS computed_key,
       t.transaction_id, t.txn_code, t.transaction_type,
       t.source_doc_type, t.source_doc_id, t.source_doc_line_id, t.create_time
FROM ktg_biz_pending p
JOIN wm_transaction t ON t.transaction_id = p.transaction_id
WHERE p.key_duplicated = 1
ORDER BY p.biz_key, t.transaction_id;

SELECT 'AFTER' AS stage,
       COUNT(*)             AS total_txn,
       SUM(biz_key IS NULL) AS null_biz_key,
       SUM(biz_key IS NOT NULL) AS has_biz_key
FROM wm_transaction;

DROP TEMPORARY TABLE IF EXISTS ktg_biz_pending;
DROP TEMPORARY TABLE IF EXISTS ktg_biz_dup;

SELECT 'SUMMARY: deterministic biz_key backfill done (idempotent)' AS summary;


-- >>>>>>>>>>>>>>>>>> patch_20261114_code_sequence_docs.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 单据编码统一切换到 sys_code_sequence 取号器（幂等，可重复执行）
-- 文件：sql/patch_20261114_code_sequence_docs.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   patch_20261102_workorder_chain_v2.sql 已为工单/批次/采购入库/来料检验/库存事务
--   播种规则（GD/PCGD/PCCG/PCWS/RKZJGD/RKCG/IQC/TXN），应用侧也已切到
--   CodeSequenceService。剩余仍走旧 AutoCodeUtil（sys_auto_code_rule）的单据，
--   本脚本补规则数据并给业务表加唯一索引兜底。
--
-- 内容：
--   1) 播种 20 条单据编码规则（rule_code / prefix / 日期段 / 定长流水）
--   2) 为对应单据号列补 UNIQUE 索引（并发取号 + 业务唯一双保险）
--   3) 输出规则与索引校验结果
--
-- 说明：
--   * 不修改、不删除 sys_auto_code_rule / sys_auto_code_part（主数据编码仍在用旧规则）。
--   * 历史单据不重编号：本脚本只加约束与配置，不 UPDATE 任何业务表。
--   * 目标表当前均为空表（2026-11-14 核对），因此加 UNIQUE 不会与历史数据冲突；
--     若未来在非空库执行，遇到重复值会直接失败，请先人工清理后再重跑。
--
-- 执行方式：
--   mysql --host=127.0.0.1 --port=3306 --user=root --password=*** \
--         --database=j2eedb --default-character-set=utf8mb4 \
--         -e "source E:/ktg/program/thermometer-mes-linkage/sql/patch_20261114_code_sequence_docs.sql"
-- =============================================================================

SET NAMES utf8mb4;

-- =============================================================================
-- Stage 1：单据编码规则（rule_code 与 UserConstants.CODE_RULE_* 一一对应）
--   单号形态：prefix + yyyyMMdd + 5 位流水，如 ll2026111400001
-- =============================================================================
INSERT INTO `sys_code_rule`
  (`rule_code`,`rule_name`,`biz_object`,`prefix`,`date_format`,`serial_length`,`serial_start`,`serial_step`,`reset_cycle`,`enable_flag`,`remark`)
VALUES
  ('DHTZ', '到货通知单号',   'WM_ARRIVAL_NOTICE',    'dhtz', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '到货通知单 dhtz2026111400001'),
  ('LL',   '生产领料单号',   'WM_ISSUE',             'll',   'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '生产领料单 ll2026111400001'),
  ('TL',   '生产退料单号',   'WM_RT_ISSUE',          'tl',   'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '生产退料单 tl2026111400001'),
  ('CTH',  '采购退货单号',   'WM_RT_VENDOR',         'cth',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '采购退货单 cth2026111400001'),
  ('WXLL', '外协领用单号',   'WM_OUTSOURCE_ISSUE',   'wxll', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '外协领用单 wxll2026111400001'),
  ('WXRK', '外协入库单号',   'WM_OUTSOURCE_RECPT',   'wxrk', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '外协入库单 wxrk2026111400001'),
  ('CPRK', '产品入库单号',   'WM_PRODUCT_RECPT',     'cprk', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '产品入库单 cprk2026111400001'),
  ('XSCK', '销售出库单号',   'WM_PRODUCT_SALES',     'xsck', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '销售出库单 xsck2026111400001'),
  ('XSTH', '销售退货单号',   'WM_RT_SALES',          'xsth', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '销售退货单 xsth2026111400001'),
  ('FHTZ', '发货通知单号',   'WM_SALES_NOTICE',      'fhtz', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '发货通知单 fhtz2026111400001'),
  ('YKD',  '移库单号',       'WM_TRANSFER',          'ykd',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '移库单 ykd2026111400001'),
  ('PD',   '库存盘点单号',   'WM_STOCK_TAKING',      'pd',   'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '盘点单 pd2026111400001'),
  ('BG',   '生产报工单号',   'PRO_FEEDBACK',         'bg',   'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '报工单 bg2026111400001'),
  ('IPQC', '过程检验单号',   'QC_IPQC',              'ipqc', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '过程检验单 ipqc2026111400001'),
  ('OQC',  '出货检验单号',   'QC_OQC',               'oqc',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '出货检验单 oqc2026111400001'),
  ('JYYP', '检验样品编号',   'QC_RESULT',            'jyyp', 'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '检验样品 jyyp2026111400001'),
  ('RW',   '生产任务号',     'PRO_TASK',             'rw',   'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '生产任务 rw2026111400001'),
  ('LZK',  '流转卡号',       'PRO_TRANS_ORDER',      'lzk',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '流转卡 lzk2026111400001'),
  ('SCK',  '生产卡号',       'PRO_CARD',             'sck',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '生产卡 sck2026111400001'),
  ('WXD',  '设备维修单号',   'DV_REPAIR',            'wxd',  'yyyyMMdd', 5, 1, 1, 'DAY', 'Y', '维修单 wxd2026111400001')
ON DUPLICATE KEY UPDATE
  rule_name     = VALUES(rule_name),
  biz_object    = VALUES(biz_object),
  prefix        = VALUES(prefix),
  date_format   = VALUES(date_format),
  serial_length = VALUES(serial_length),
  serial_start  = VALUES(serial_start),
  serial_step   = VALUES(serial_step),
  reset_cycle   = VALUES(reset_cycle),
  enable_flag   = VALUES(enable_flag),
  remark        = VALUES(remark);

SELECT 'STAGE 1 done: code rules seeded' AS stage_result;

-- =============================================================================
-- Stage 2：单据号唯一索引（取号器保证不重号，唯一索引作为最后防线）
--   已存在同名索引则跳过；表为空表，重复值风险已核对。
-- =============================================================================
DROP PROCEDURE IF EXISTS ktg2_add_unique;


CREATE PROCEDURE ktg2_add_unique(IN p_table VARCHAR(64), IN p_index VARCHAR(64), IN p_columns TEXT)
BEGIN
  IF (SELECT COUNT(*) FROM information_schema.statistics
      WHERE table_schema = DATABASE() AND table_name = p_table AND index_name = p_index) = 0 THEN
    SET @ktg_ddl = CONCAT('ALTER TABLE `', p_table, '` ADD UNIQUE KEY `', p_index, '` (', p_columns, ')');
    PREPARE ktg_stmt FROM @ktg_ddl;
    EXECUTE ktg_stmt;
    DEALLOCATE PREPARE ktg_stmt;
  END IF;
END;


CALL ktg2_add_unique('wm_arrival_notice',  'uk_wm_arrival_notice_notice_code',  '`notice_code`');
CALL ktg2_add_unique('wm_issue_header',    'uk_wm_issue_header_issue_code',     '`issue_code`');
CALL ktg2_add_unique('wm_rt_issue',        'uk_wm_rt_issue_rt_code',            '`rt_code`');
CALL ktg2_add_unique('wm_rt_vendor',       'uk_wm_rt_vendor_rt_code',           '`rt_code`');
CALL ktg2_add_unique('wm_outsource_issue', 'uk_wm_outsource_issue_issue_code',  '`issue_code`');
CALL ktg2_add_unique('wm_outsource_recpt', 'uk_wm_outsource_recpt_recpt_code',  '`recpt_code`');
CALL ktg2_add_unique('wm_product_recpt',   'uk_wm_product_recpt_recpt_code',    '`recpt_code`');
CALL ktg2_add_unique('wm_product_sales',   'uk_wm_product_sales_sales_code',    '`sales_code`');
CALL ktg2_add_unique('wm_rt_sales',        'uk_wm_rt_sales_rt_code',            '`rt_code`');
CALL ktg2_add_unique('wm_sales_notice',    'uk_wm_sales_notice_notice_code',    '`notice_code`');
CALL ktg2_add_unique('wm_transfer',        'uk_wm_transfer_transfer_code',      '`transfer_code`');
CALL ktg2_add_unique('wm_stock_taking',    'uk_wm_stock_taking_taking_code',    '`taking_code`');
CALL ktg2_add_unique('pro_feedback',       'uk_pro_feedback_feedback_code',     '`feedback_code`');
CALL ktg2_add_unique('qc_ipqc',            'uk_qc_ipqc_ipqc_code',              '`ipqc_code`');
CALL ktg2_add_unique('qc_oqc',             'uk_qc_oqc_oqc_code',                '`oqc_code`');
CALL ktg2_add_unique('qc_result',          'uk_qc_result_result_code',          '`result_code`');
CALL ktg2_add_unique('pro_task',           'uk_pro_task_task_code',             '`task_code`');
CALL ktg2_add_unique('pro_trans_order',    'uk_pro_trans_order_code',           '`trans_order_code`');
CALL ktg2_add_unique('pro_card',           'uk_pro_card_card_code',             '`card_code`');
CALL ktg2_add_unique('dv_repair',          'uk_dv_repair_repair_code',          '`repair_code`');

DROP PROCEDURE IF EXISTS ktg2_add_unique;

SELECT 'STAGE 2 done: unique indexes ready' AS stage_result;

-- =============================================================================
-- Stage 3：校验输出
-- =============================================================================
SELECT rule_code, rule_name, prefix, date_format, serial_length, reset_cycle, enable_flag
FROM `sys_code_rule`
WHERE rule_code IN ('DHTZ','LL','TL','CTH','WXLL','WXRK','CPRK','XSCK','XSTH','FHTZ',
                    'YKD','PD','BG','IPQC','OQC','JYYP','RW','LZK','SCK','WXD')
ORDER BY rule_code;

SELECT table_name, index_name, group_concat(column_name ORDER BY seq_in_index) AS cols
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND index_name IN ('uk_wm_arrival_notice_notice_code','uk_wm_issue_header_issue_code',
                     'uk_wm_rt_issue_rt_code','uk_wm_rt_vendor_rt_code',
                     'uk_wm_outsource_issue_issue_code','uk_wm_outsource_recpt_recpt_code',
                     'uk_wm_product_recpt_recpt_code','uk_wm_product_sales_sales_code',
                     'uk_wm_rt_sales_rt_code','uk_wm_sales_notice_notice_code',
                     'uk_wm_transfer_transfer_code','uk_wm_stock_taking_taking_code',
                     'uk_pro_feedback_feedback_code','uk_qc_ipqc_ipqc_code',
                     'uk_qc_oqc_oqc_code','uk_qc_result_result_code',
                     'uk_pro_task_task_code','uk_pro_trans_order_code',
                     'uk_pro_card_card_code','uk_dv_repair_repair_code')
GROUP BY table_name, index_name
ORDER BY table_name;

SELECT 'SUMMARY: 20 rules + 20 unique indexes (idempotent)' AS summary;


-- >>>>>>>>>>>>>>>>>> patch_20261114_double_to_decimal.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- double / float 列统一转换为 DECIMAL（精度方案 A：原规模换算）
-- 文件：sql/patch_20261114_double_to_decimal.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 依据：
--   doc/数据库设计/数值精度与单据取号_20261114.md
--   用户拍板方案 A：double(12,2) -> DECIMAL(12,2)、double(12,4) -> DECIMAL(12,4)、
--   double(14,2) -> DECIMAL(14,2)，整数位与小数位原样保留，业务语义与前端展示不变。
--
-- 内容：
--   1) 扫描 information_schema，找出所有基础表（不含视图）中的 double/float/real 列
--   2) 按表聚合成每条 ALTER TABLE 语句（同表多列合并，减少表重建次数）
--   3) 逐条执行，列定义保留 UNSIGNED / NOT NULL / DEFAULT / COMMENT
--   4) 校验：输出剩余 double 列数量与每张表的列数
--
-- 幂等性：
--   * 只选取 data_type IN ('double','float','real') 的列，已转换的 DECIMAL 列不会被再次选中，
--     第二次执行时队列为空，不会产生任何 DDL。
--   * 视图 v_stock_alert 不参与转换：它的列类型随基表自动派生。
--
-- 风险与处理：
--   * double(M,D) 的取值本就受 M/D 约束，转换为同规模 DECIMAL 不会截断或溢出；
--     若未来在含异常值的库上执行，严格模式会直接报错而不是静默截断。
--   * 执行前建议做 schema-only 备份（见 sql/README_next.md 第 2 节）。
--
-- 执行方式：
--   mysql --host=127.0.0.1 --port=3306 --user=root --password=*** \
--         --database=j2eedb --default-character-set=utf8mb4 \
--         -e "source E:/ktg/program/thermometer-mes-linkage/sql/patch_20261114_double_to_decimal.sql"
-- =============================================================================

SET NAMES utf8mb4;
SET SESSION group_concat_max_len = 1048576;

-- =============================================================================
-- Stage 0：转换前统计
-- =============================================================================
SELECT 'BEFORE' AS stage,
       COUNT(*) AS double_columns,
       COUNT(DISTINCT c.table_name) AS tables
FROM information_schema.columns c
JOIN information_schema.tables t
  ON t.table_schema = c.table_schema AND t.table_name = c.table_name
WHERE c.table_schema = DATABASE()
  AND t.table_type = 'BASE TABLE'
  AND c.data_type IN ('double','float','real');

-- =============================================================================
-- Stage 1：生成 DDL 队列
--   同表多列合并为一条 ALTER TABLE，列定义保留原属性。
-- =============================================================================
DROP TEMPORARY TABLE IF EXISTS ktg_decimal_ddl;

CREATE TEMPORARY TABLE ktg_decimal_ddl (
  seq        INT AUTO_INCREMENT PRIMARY KEY,
  table_name VARCHAR(64) NOT NULL,
  ddl        TEXT NOT NULL
);

INSERT INTO ktg_decimal_ddl (table_name, ddl)
SELECT x.table_name,
       CONCAT('ALTER TABLE `', x.table_name, '` ',
              GROUP_CONCAT(x.modify_clause ORDER BY x.ordinal_position SEPARATOR ', '))
FROM (
  SELECT c.table_name,
         c.ordinal_position,
         CONCAT('MODIFY COLUMN `', c.column_name, '` DECIMAL(', c.numeric_precision, ',', c.numeric_scale, ')',
                IF(c.column_type LIKE '%unsigned%', ' UNSIGNED', ''),
                IF(c.is_nullable = 'NO', ' NOT NULL', ' NULL'),
                IF(c.column_default IS NULL, '', CONCAT(' DEFAULT ', QUOTE(c.column_default))),
                IF(c.column_comment = '', '', CONCAT(' COMMENT ', QUOTE(c.column_comment)))) AS modify_clause
  FROM information_schema.columns c
  JOIN information_schema.tables t
    ON t.table_schema = c.table_schema AND t.table_name = c.table_name
  WHERE c.table_schema = DATABASE()
    AND t.table_type = 'BASE TABLE'
    AND c.data_type IN ('double','float','real')
) x
GROUP BY x.table_name
ORDER BY x.table_name;

SELECT COUNT(*) AS ddl_batch_count FROM ktg_decimal_ddl;

-- =============================================================================
-- Stage 2：逐条执行
-- =============================================================================
DROP PROCEDURE IF EXISTS ktg2_apply_decimal;


CREATE PROCEDURE ktg2_apply_decimal()
BEGIN
  DECLARE v_done INT DEFAULT 0;
  DECLARE v_ddl  TEXT;
  DECLARE cur CURSOR FOR SELECT ddl FROM ktg_decimal_ddl ORDER BY seq;
  DECLARE CONTINUE HANDLER FOR NOT FOUND SET v_done = 1;

  OPEN cur;
  read_loop: LOOP
    FETCH cur INTO v_ddl;
    IF v_done = 1 THEN
      LEAVE read_loop;
    END IF;
    SET @ktg_ddl = v_ddl;
    PREPARE ktg_stmt FROM @ktg_ddl;
    EXECUTE ktg_stmt;
    DEALLOCATE PREPARE ktg_stmt;
  END LOOP;
  CLOSE cur;
END;


CALL ktg2_apply_decimal();

DROP PROCEDURE IF EXISTS ktg2_apply_decimal;
DROP TEMPORARY TABLE IF EXISTS ktg_decimal_ddl;

-- =============================================================================
-- Stage 3：校验
-- =============================================================================
SELECT 'AFTER' AS stage,
       COUNT(*) AS remaining_double_columns
FROM information_schema.columns c
JOIN information_schema.tables t
  ON t.table_schema = c.table_schema AND t.table_name = c.table_name
WHERE c.table_schema = DATABASE()
  AND t.table_type = 'BASE TABLE'
  AND c.data_type IN ('double','float','real');

-- 抽样确认精度与列属性
SELECT table_name, column_name, column_type, is_nullable, column_default, column_comment
FROM information_schema.columns
WHERE table_schema = DATABASE()
  AND ((table_name = 'wm_transaction'   AND column_name = 'transaction_quantity')
    OR (table_name = 'wm_material_stock' AND column_name = 'quantity_onhand')
    OR (table_name = 'pro_feedback'     AND column_name = 'quantity_qualified')
    OR (table_name = 'md_item'          AND column_name IN ('min_stock','max_stock'))
    OR (table_name = 'wm_package'       AND column_name = 'net_weight')
    OR (table_name = 'sys_attachment'   AND column_name = 'file_size')
    OR (table_name = 'wm_storage_area'  AND column_name = 'area'))
ORDER BY table_name, column_name;

SELECT 'SUMMARY: double/float -> DECIMAL by original precision (idempotent)' AS summary;


-- >>>>>>>>>>>>>>>>>> patch_20261119_ai_graph_menu.sql <<<<<<<<<<<<<<<<<<<
-- 知识图谱沿用智能问答菜单的角色授权。
START TRANSACTION;

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '知识图谱', directory.menu_id, 3, 'graph', 'mes/ai/KnowledgeGraph', 1, 1,
       'C', '0', '0', 'mes:ai:query', 'tree', 'admin', now()
FROM sys_menu directory
WHERE directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_menu existing
    WHERE existing.parent_id = directory.menu_id AND existing.path = 'graph'
  );

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT DISTINCT chat_role.role_id, graph.menu_id
FROM sys_menu directory
JOIN sys_menu chat ON chat.parent_id = directory.menu_id AND chat.path = 'chat' AND chat.perms = 'mes:ai:query'
JOIN sys_role_menu chat_role ON chat_role.menu_id = chat.menu_id
JOIN sys_menu graph ON graph.parent_id = directory.menu_id AND graph.path = 'graph'
  AND graph.component = 'mes/ai/KnowledgeGraph'
WHERE directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_role_menu existing
    WHERE existing.role_id = chat_role.role_id AND existing.menu_id = graph.menu_id
  );

COMMIT;


-- >>>>>>>>>>>>>>>>>> patch_20261119_ai_kb_menu.sql <<<<<<<<<<<<<<<<<<<
-- 在现有智能问答菜单下补充知识库管理入口，沿用智能问答的角色授权。
START TRANSACTION;

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '知识库管理', directory.menu_id, 2, 'knowledge', 'mes/ai/KnowledgeManagement', 1, 1,
       'C', '0', '0', 'mes:ai:query', 'documentation', 'admin', now()
FROM sys_menu directory
WHERE directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_menu current_menu
    WHERE current_menu.parent_id = directory.menu_id AND current_menu.path = 'knowledge'
  );

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT DISTINCT chat_role.role_id, knowledge.menu_id
FROM sys_menu directory
JOIN sys_menu chat ON chat.parent_id = directory.menu_id AND chat.path = 'chat' AND chat.perms = 'mes:ai:query'
JOIN sys_role_menu chat_role ON chat_role.menu_id = chat.menu_id
JOIN sys_menu knowledge ON knowledge.parent_id = directory.menu_id AND knowledge.path = 'knowledge'
  AND knowledge.component = 'mes/ai/KnowledgeManagement'
WHERE directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_role_menu current_role
    WHERE current_role.role_id = chat_role.role_id AND current_role.menu_id = knowledge.menu_id
  );

COMMIT;


-- >>>>>>>>>>>>>>>>>> patch_20261120_ai_evaluation_menu.sql <<<<<<<<<<<<<<<<<<<
-- 评测使用单独的管理员入口。
START TRANSACTION;

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '问答评测', directory.menu_id, 4, 'evaluation', 'mes/ai/Evaluation', 1, 1,
       'C', '0', '0', 'mes:ai:query', 'chart', 'admin', now()
FROM sys_menu directory
WHERE directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_menu child WHERE child.parent_id = directory.menu_id AND child.path = 'evaluation'
  );

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, evaluation.menu_id
FROM sys_role r
JOIN sys_menu directory ON directory.parent_id = 0 AND directory.path = 'mes/ai' AND directory.menu_type = 'M'
JOIN sys_menu evaluation ON evaluation.parent_id = directory.menu_id AND evaluation.path = 'evaluation'
  AND evaluation.component = 'mes/ai/Evaluation'
WHERE r.role_key = 'admin' AND r.del_flag = '0'
  AND NOT EXISTS (
    SELECT 1 FROM sys_role_menu existing WHERE existing.role_id = r.role_id AND existing.menu_id = evaluation.menu_id
  );

COMMIT;


-- >>>>>>>>>>>>>>>>>> patch_20261121_batch_workorder_binding.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 成品批次按工单绑定
-- 文件：sql/patch_20261121_batch_workorder_binding.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   成品 TG-FG-001 的批次配置未把工单作为命名维度，导致同一天多个工单的产出
--   共用同一个批次（如 pc2026112100001），工单、入库、发货、出库的批次全部串在一起。
--   以工单为核心后，产出批次必须按工单区分，批次号沿用链号（pc2026112100002）。
--
-- 内容：
--   1) 成品 TG-FG-001（item_id=9201）批次配置打开 workorder_flag
--   2) 校验结果
--
-- 幂等性：固定更新，重复执行无副作用。
-- =============================================================================

SET NAMES utf8mb4;

UPDATE md_item_batch_config
SET workorder_flag = 'Y'
WHERE item_id = 9201 AND workorder_flag <> 'Y';

SELECT config_id, item_id, workorder_flag, produce_date_flag, co_code_flag
FROM md_item_batch_config
WHERE item_id = 9201;


-- >>>>>>>>>>>>>>>>>> patch_20261121_chain_code_alignment.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 以工单为核心的链号对齐：允许链号子序号 + 工单批次统一 pc 前缀
-- 文件：sql/patch_20261121_chain_code_alignment.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   订单 dd2026112100004 确认后，系统自动预建工单、OQC、发货通知等下游单据，
--   单号统一为「2位业务前缀 + 订单的日期+流水」，如 gd2026112100004、zj2026112100004。
--   同一订单下同类单据多张时追加 -01/-02 子序号，因此需要放开单号校验。
--
-- 内容：
--   1) fn_doc_code_valid 增加可选的 "-两位子序号" 后缀
--   2) 工单产出批次规则 PCGD 前缀改为 pc（与业务口径 pc2026112100004 一致）
--
-- 幂等性：
--   * 函数 DROP 后重建；
--   * 前缀更新为定值，重复执行无副作用。
-- =============================================================================

SET NAMES utf8mb4;

DROP FUNCTION IF EXISTS fn_doc_code_valid;


CREATE FUNCTION fn_doc_code_valid(p_code VARCHAR(64)) RETURNS tinyint
    DETERMINISTIC
BEGIN
  IF p_code IS NULL OR p_code = '' THEN
    RETURN 0;
  END IF;
  -- 标准单号：2位业务前缀 + yyyyMMdd + 5位流水；链号多张时允许 -01/-02 子序号
  IF p_code COLLATE utf8mb4_bin REGEXP '^[a-z]{2}[0-9]{13}(-[0-9]{2})?$' THEN
    RETURN 1;
  END IF;
  RETURN 0;
END;


-- 工单产出批次统一用 pc 前缀（采购来料 cb、外协 wb 保持各自业务前缀）
UPDATE sys_code_rule SET prefix = 'pc' WHERE rule_code = 'PCGD' AND prefix <> 'pc';

-- 验证
SELECT rule_code, prefix FROM sys_code_rule WHERE rule_code IN ('PCGD','PCCG','PCWS');
SELECT fn_doc_code_valid('gd2026112100004') AS base_ok,
       fn_doc_code_valid('zj2026112100004-01') AS sub_ok,
       fn_doc_code_valid('pc2026112100004') AS batch_ok;


-- >>>>>>>>>>>>>>>>>> patch_20261121_face_hardening.sql <<<<<<<<<<<<<<<<<<<
-- 人脸登录加固：授权留痕、补充角度模板、管理员入口
-- 执行顺序：先 sql/face_login.sql（已执行过的可跳过），再执行本脚本。
-- 仅新增列、新增表与菜单，不删除任何数据。

START TRANSACTION;

-- 1. 授权留痕：记录同意时间与授权说明版本，便于举证与撤回（可重复执行）
SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `sys_user_face` ADD COLUMN `consent_at` datetime DEFAULT NULL COMMENT ''授权同意时间'' AFTER `update_time`',
  'DO 0')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'sys_user_face' AND column_name = 'consent_at');
PREPARE alter_consent_at FROM @ddl;
EXECUTE alter_consent_at;
DEALLOCATE PREPARE alter_consent_at;

SET @ddl = (SELECT IF(COUNT(*) = 0,
  'ALTER TABLE `sys_user_face` ADD COLUMN `consent_version` varchar(20) DEFAULT NULL COMMENT ''授权说明版本'' AFTER `consent_at`',
  'DO 0')
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'sys_user_face' AND column_name = 'consent_version');
PREPARE alter_consent_version FROM @ddl;
EXECUTE alter_consent_version;
DEALLOCATE PREPARE alter_consent_version;

-- 2. 补充角度模板（多模板）：主模板仍在 sys_user_face，这里只放额外角度，最多 3 条
CREATE TABLE IF NOT EXISTS `sys_user_face_alt` (
  `user_id` bigint(20) NOT NULL COMMENT '用户ID',
  `seq` tinyint(4) NOT NULL DEFAULT '1' COMMENT '补充角度序号，从 1 开始',
  `descriptor` text NOT NULL COMMENT '加密特征（gcm:v1:...）',
  `algorithm` varchar(64) NOT NULL COMMENT '特征算法版本',
  `samples` int(11) DEFAULT '0' COMMENT '录入样本帧数',
  `quality` decimal(5,4) DEFAULT NULL COMMENT '录入质量分0-1',
  `create_time` datetime DEFAULT NULL COMMENT '录入时间',
  PRIMARY KEY (`user_id`, `seq`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='人脸补充角度模板（只存加密特征）';

-- 3. 管理员菜单：系统管理 → 人脸管理
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '人脸管理', parent.menu_id, 6, 'face', 'system/user/face/index', 1, 1,
       'C', '0', '0', 'system:user:face:list', 'peoples', 'admin', now()
FROM sys_menu parent
WHERE parent.parent_id = 0 AND parent.path = 'system' AND parent.menu_type = 'M'
  AND NOT EXISTS (
    SELECT 1 FROM sys_menu existing
    WHERE existing.parent_id = parent.menu_id AND existing.path = 'face'
  );

-- 4. 按钮权限：重置模板、停用/启用人脸登录
INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '人脸模板重置', face.menu_id, 1, '', '', 1, 1, 'F', '0', '0', 'system:user:face:remove', '#', 'admin', now()
FROM sys_menu face
WHERE face.path = 'face' AND face.component = 'system/user/face/index'
  AND NOT EXISTS (SELECT 1 FROM sys_menu e WHERE e.perms = 'system:user:face:remove');

INSERT INTO sys_menu (menu_name, parent_id, order_num, path, component, is_frame, is_cache,
                      menu_type, visible, status, perms, icon, create_by, create_time)
SELECT '人脸登录启停', face.menu_id, 2, '', '', 1, 1, 'F', '0', '0', 'system:user:face:status', '#', 'admin', now()
FROM sys_menu face
WHERE face.path = 'face' AND face.component = 'system/user/face/index'
  AND NOT EXISTS (SELECT 1 FROM sys_menu e WHERE e.perms = 'system:user:face:status');

-- 5. 授权给管理员角色
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.role_id, m.menu_id
FROM sys_role r
JOIN sys_menu m ON m.perms IN ('system:user:face:list', 'system:user:face:remove', 'system:user:face:status')
WHERE r.role_key = 'admin' AND r.del_flag = '0'
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu e WHERE e.role_id = r.role_id AND e.menu_id = m.menu_id);

COMMIT;


-- >>>>>>>>>>>>>>>>>> patch_20261121_face_login_policy.sql <<<<<<<<<<<<<<<<<<<
-- 管理员的登录策略随账号保存，不受模板更新或解绑影响。
CREATE TABLE IF NOT EXISTS `sys_user_face_policy` (
  `user_id` bigint(20) NOT NULL COMMENT '用户ID',
  `enabled` tinyint(1) NOT NULL DEFAULT 1 COMMENT '1启用人脸登录，0停用人脸登录',
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户人脸登录策略';


-- >>>>>>>>>>>>>>>>>> patch_20261121_feedback_code_short.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 报工单号缩短：父工单号-bg三位序号
-- 文件：sql/patch_20261121_feedback_code_short.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   报工单号原来内嵌完整取号（如 gd2026112100003-bg2026112100012）。
--   工单号本身已含日期，报工号再带一遍日期冗余；新格式改为
--   「父工单号-bg三位序号」，如 gd2026112100003-bg012。
--   序号按该工单已有报工递增，单工单百级数量足够。
--
-- 内容：
--   1) 重建 fn_feedback_code_valid，允许「工单号-bg数字」后缀（3 位起，兼容历史长格式）
--   2) 重建报工单号校验触发器
--   3) 已存在的长格式报工号迁移成短格式，并同步更新 qc_ipqc.source_doc_code
--
-- 幂等性：
--   * 函数/触发器先 DROP 再建；
--   * 迁移只处理「-bg 后缀长度大于 5」的长格式，重复执行不会再次改写。
-- =============================================================================

SET NAMES utf8mb4;

DROP TRIGGER IF EXISTS trg_pro_feedback_code_bi;
DROP TRIGGER IF EXISTS trg_pro_feedback_code_bu;
DROP FUNCTION IF EXISTS fn_feedback_code_valid;


CREATE FUNCTION fn_feedback_code_valid(p_code VARCHAR(64)) RETURNS tinyint
    DETERMINISTIC
BEGIN
  IF fn_doc_code_valid(p_code) = 1 THEN
    RETURN 1;
  END IF;
  -- 工单号-bg序号：新格式 3 位起，兼容历史 13 位日期流水
  IF p_code COLLATE utf8mb4_bin REGEXP '^[a-z]{2}[0-9]{13}-[a-z]{2}[0-9]{3,}$' THEN
    RETURN 1;
  END IF;
  RETURN 0;
END;

CREATE TRIGGER trg_pro_feedback_code_bi BEFORE INSERT ON pro_feedback
FOR EACH ROW
BEGIN
  IF fn_feedback_code_valid(NEW.feedback_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '报工单号格式错误：历史格式或“工单号-bg三位序号”';
  END IF;
END;

CREATE TRIGGER trg_pro_feedback_code_bu BEFORE UPDATE ON pro_feedback
FOR EACH ROW
BEGIN
  IF NOT (OLD.feedback_code <=> NEW.feedback_code) AND fn_feedback_code_valid(NEW.feedback_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '报工单号格式错误：历史格式或“工单号-bg三位序号”';
  END IF;
END;


-- 迁移：先改引用方 qc_ipqc，再改报工单自身
UPDATE qc_ipqc
SET source_doc_code = CONCAT(workorder_code, '-bg', LPAD(CAST(RIGHT(source_doc_code, 5) AS UNSIGNED), 3, '0'))
WHERE source_doc_type = 'FEEDBACK'
  AND source_doc_code LIKE CONCAT(workorder_code, '-bg%')
  AND CHAR_LENGTH(SUBSTRING_INDEX(source_doc_code, '-', -1)) > 5;

UPDATE pro_feedback
SET feedback_code = CONCAT(workorder_code, '-bg', LPAD(CAST(RIGHT(feedback_code, 5) AS UNSIGNED), 3, '0'))
WHERE feedback_code LIKE CONCAT(workorder_code, '-bg%')
  AND CHAR_LENGTH(SUBSTRING_INDEX(feedback_code, '-', -1)) > 5;

-- 验证：应为 gd...-bg006、gd...-bg007 ... 这类短单号
SELECT record_id, feedback_code FROM pro_feedback WHERE feedback_code LIKE '%-bg%' ORDER BY record_id;
SELECT ipqc_id, ipqc_code, source_doc_code FROM qc_ipqc WHERE source_doc_type = 'FEEDBACK' ORDER BY ipqc_id;


-- >>>>>>>>>>>>>>>>>> patch_20261121_product_stocking.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 产品入库：库区/库位容量、上架混放策略与状态字典
-- 文件：sql/patch_20261121_product_stocking.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   1) wm_storage_location / wm_storage_area 只有面积(area)与最大载重量(max_loa)，
--      没有可计算“余量”的数量上限字段，入库时无法给出库区余量，也无法做超量拦截。
--   2) 库位表已有 product_mixing / batch_mixing 开关（默认 Y），但没有全局兜底策略，
--      服务端也从未校验过混放。
--   3) 产品入库状态沿用通用 mes_order_status，展示为“审批中/已审批”，
--      与“待上架/已上架/已入库”的业务语义不一致。
--
-- 内容：
--   1) wm_storage_location 增加 max_qty（库区最大存放数量，NULL=不限）
--   2) wm_storage_area     增加 max_qty（库位最大存放数量，NULL=不限）
--   3) 为现有库区/库位回填初始容量（仅在该列为 NULL 时写入，不覆盖人工维护值）：
--        成品仓(FG)   500
--        原料仓(RAW) 5000
--        线边仓(LINE)1000
--        其它        10000
--      库位默认继承所属库区容量。
--   4) sys_config 增加 mes.wm.mixing.enforce（默认 true）：
--        为 true 时按库位 product_mixing / batch_mixing 开关校验混放；
--        false 时关闭服务端混放校验（保留前端提示）。
--   5) 新增字典 mes_product_recpt_status：待上架/已上架/已入库。
--
-- 幂等性：
--   * 加列前查 information_schema.columns，已存在则跳过；
--   * 容量回填只更新 max_qty IS NULL 的行，重复执行不会覆盖之后人工调整的容量；
--   * 字典/参数使用 WHERE NOT EXISTS 插入，重复执行不产生重复行。
--
-- 执行方式：
--   mysql --host=127.0.0.1 --port=3306 --user=root --password=*** \
--         --database=j2eedb --default-character-set=utf8mb4 \
--         -e "source E:/ktg/program/thermometer-mes-linkage/sql/patch_20261121_product_stocking.sql"
-- =============================================================================

SET NAMES utf8mb4;

-- -----------------------------------------------------------------------------
-- Stage 1：加列（幂等）
-- -----------------------------------------------------------------------------
DROP PROCEDURE IF EXISTS patch_add_column_if_absent;
CREATE PROCEDURE patch_add_column_if_absent(
    IN p_table VARCHAR(64),
    IN p_column VARCHAR(64),
    IN p_definition VARCHAR(500)
)
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = p_table AND column_name = p_column
    ) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD COLUMN `', p_column, '` ', p_definition);
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END;

CALL patch_add_column_if_absent('wm_storage_location', 'max_qty',
    'DECIMAL(18,3) NULL DEFAULT NULL COMMENT ''库区最大存放数量（按数量计），NULL=不限'' AFTER `area`');
CALL patch_add_column_if_absent('wm_storage_area', 'max_qty',
    'DECIMAL(18,3) NULL DEFAULT NULL COMMENT ''库位最大存放数量（按数量计），NULL=不限'' AFTER `max_loa`');

DROP PROCEDURE IF EXISTS patch_add_column_if_absent;

-- -----------------------------------------------------------------------------
-- Stage 2：回填初始容量（只填 NULL，不覆盖已配置值）
--   说明：这里的数值是可维护的初始配置，不是业务数据；后续在
--   “库区设置 / 库位设置”页面直接修改 max_qty 即可。
-- -----------------------------------------------------------------------------
UPDATE wm_storage_location l
JOIN wm_warehouse w ON w.warehouse_id = l.warehouse_id
SET l.max_qty = CASE w.warehouse_type
                    WHEN 'FG'   THEN 500
                    WHEN 'RAW'  THEN 5000
                    WHEN 'LINE' THEN 1000
                    ELSE 10000
                END
WHERE l.max_qty IS NULL;

UPDATE wm_storage_area a
JOIN wm_storage_location l ON l.location_id = a.location_id
SET a.max_qty = l.max_qty
WHERE a.max_qty IS NULL AND l.max_qty IS NOT NULL;

-- -----------------------------------------------------------------------------
-- Stage 3：混放策略开关（服务端读取；默认开启校验）
-- -----------------------------------------------------------------------------
INSERT INTO sys_config (config_name, config_key, config_value, config_type, create_by, create_time, remark)
SELECT '产品上架-是否启用库位混放校验', 'mes.wm.mixing.enforce', 'true', 'N', 'system', NOW(),
       'true=按库位 product_mixing/batch_mixing 开关校验；false=关闭服务端混放校验'
WHERE NOT EXISTS (SELECT 1 FROM sys_config WHERE config_key = 'mes.wm.mixing.enforce');

-- -----------------------------------------------------------------------------
-- Stage 4：产品入库专用状态字典
-- -----------------------------------------------------------------------------
INSERT INTO sys_dict_type (dict_name, dict_type, status, create_by, create_time, remark)
SELECT '产品入库单状态', 'mes_product_recpt_status', '0', 'system', NOW(), '待上架/已上架/已入库'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_type WHERE dict_type = 'mes_product_recpt_status');

INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 1, '草稿',   'PREPARE',  'mes_product_recpt_status', 'info',    'Y', '0', 'system', NOW(), '可编辑入库行'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'PREPARE');
INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 2, '待上架', 'APPROVING','mes_product_recpt_status', 'warning', 'N', '0', 'system', NOW(), '需在库位完成上架'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'APPROVING');
INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 3, '已上架', 'APPROVED', 'mes_product_recpt_status', 'primary', 'N', '0', 'system', NOW(), '上架数量已齐，可过账入库'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'APPROVED');
INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 4, '已入库', 'FINISHED', 'mes_product_recpt_status', 'success', 'N', '0', 'system', NOW(), '已完成过账'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'FINISHED');
INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 5, '已取消', 'CANCELED', 'mes_product_recpt_status', 'danger',  'N', '0', 'system', NOW(), '已撤销'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'CANCELED');
INSERT INTO sys_dict_data (dict_sort, dict_label, dict_value, dict_type, list_class, is_default, status, create_by, create_time, remark)
SELECT 6, '已确认', 'CONFIRMED','mes_product_recpt_status', 'success', 'N', '0', 'system', NOW(), '历史单据状态（保留展示）'
WHERE NOT EXISTS (SELECT 1 FROM sys_dict_data WHERE dict_type = 'mes_product_recpt_status' AND dict_value = 'CONFIRMED');

-- -----------------------------------------------------------------------------
-- Stage 5：校验输出
-- -----------------------------------------------------------------------------
SELECT l.location_id, l.location_code, l.location_name, w.warehouse_type,
       l.max_qty,
       IFNULL((SELECT SUM(s.quantity_onhand) FROM wm_material_stock s WHERE s.location_id = l.location_id), 0) AS occupied,
       l.max_qty - IFNULL((SELECT SUM(s.quantity_onhand) FROM wm_material_stock s WHERE s.location_id = l.location_id), 0) AS remaining
FROM wm_storage_location l
JOIN wm_warehouse w ON w.warehouse_id = l.warehouse_id
ORDER BY l.location_id;

SELECT a.area_id, a.area_code, a.area_name, a.max_qty,
       IFNULL((SELECT SUM(s.quantity_onhand) FROM wm_material_stock s WHERE s.area_id = a.area_id), 0) AS occupied,
       a.max_qty - IFNULL((SELECT SUM(s.quantity_onhand) FROM wm_material_stock s WHERE s.area_id = a.area_id), 0) AS remaining
FROM wm_storage_area a
ORDER BY a.area_id;


-- >>>>>>>>>>>>>>>>>> patch_20261121_workorder_auto_schedule.sql <<<<<<<<<<<<<<<<<<<
-- =============================================================================
-- 工单确认自动排产补丁：任务表幂等约束
-- 文件：sql/patch_20261121_workorder_auto_schedule.sql
-- 目标库：j2eedb（MySQL 8.4）
--
-- 背景：
--   工单确认时由 ProAutoSchedulingServiceImpl 按工艺路线一次性生成全部工序任务，
--   任务编号规则改为「工单号-两位工序序号」（如 gd2026111400002-01）。
--   为防止重复确认/并发确认生成重复任务，给 pro_task 增加
--   (workorder_id, process_id) 唯一约束；同一工单同一工序只允许一条任务。
--
-- 幂等性：
--   * 仅新增索引，不修改任何历史任务数据；
--   * 历史 rw2026... 任务编号保留不变，与新编号共存；
--   * 重复执行不会报错（索引已存在时跳过）。
--
-- 注意：
--   * 若历史库已存在同一工单同一工序的多条任务，本脚本会因唯一键创建失败而中止，
--     这是预期行为：请先人工确认这些重复任务的处理方式，不要静默删除历史数据。
--   * 执行前可先跑文末「重复数据检查」确认结果为空。
--
-- 执行方式：
--   mysql --host=127.0.0.1 --port=3306 --user=root --password=*** \
--         --database=j2eedb --default-character-set=utf8mb4 \
--         -e "source E:/ktg/program/thermometer-mes-linkage/sql/patch_20261121_workorder_auto_schedule.sql"
-- =============================================================================

SET NAMES utf8mb4;

-- 重复数据检查：期望 0 行。若非空，请先人工处理后再执行下面的索引创建。
SELECT workorder_id, process_id, COUNT(*) AS duplicate_count
FROM pro_task
GROUP BY workorder_id, process_id
HAVING COUNT(*) > 1;

DROP PROCEDURE IF EXISTS ktg_sched_add_index;


CREATE PROCEDURE ktg_sched_add_index(IN p_table VARCHAR(64),
                                     IN p_index VARCHAR(64),
                                     IN p_columns TEXT,
                                     IN p_unique TINYINT)
BEGIN
  IF (SELECT COUNT(*) FROM information_schema.statistics
      WHERE table_schema = DATABASE()
        AND table_name = p_table
        AND index_name = p_index) = 0 THEN
    SET @ktg_ddl = CONCAT('ALTER TABLE `', p_table, '` ADD ',
                          IF(p_unique = 1, 'UNIQUE ', ''), 'KEY `', p_index, '` (', p_columns, ')');
    PREPARE ktg_stmt FROM @ktg_ddl;
    EXECUTE ktg_stmt;
    DEALLOCATE PREPARE ktg_stmt;
  END IF;
END;


-- 幂等核心：同一工单同一工序只能存在一条任务
CALL ktg_sched_add_index('pro_task', 'uk_pro_task_wo_process', '`workorder_id`,`process_id`', 1);

-- 查询性能：按工单查任务（工单详情「生产任务」页签、报工下拉）
CALL ktg_sched_add_index('pro_task', 'idx_pro_task_workorder', '`workorder_id`', 0);

DROP PROCEDURE IF EXISTS ktg_sched_add_index;

-- -----------------------------------------------------------------------------
-- 单号校验放开「父工单号-工序序号」「父工单号-报工流水」两种复合格式
-- 原校验 fn_doc_code_valid 只允许 2位小写拼音+8位日期+5位流水，会把新单号判为非法。
-- 这里不改全局函数，只给 pro_task / pro_feedback 各建一个扩展校验函数并重建触发器。
-- -----------------------------------------------------------------------------
DROP TRIGGER IF EXISTS trg_pro_task_code_bi;
DROP TRIGGER IF EXISTS trg_pro_task_code_bu;
DROP TRIGGER IF EXISTS trg_pro_feedback_code_bi;
DROP TRIGGER IF EXISTS trg_pro_feedback_code_bu;
DROP FUNCTION IF EXISTS fn_task_code_valid;
DROP FUNCTION IF EXISTS fn_feedback_code_valid;


-- 任务号：兼容历史 rw...，并允许「工单号-两位工序序号」，如 gd2026111400002-01
CREATE FUNCTION fn_task_code_valid(p_code VARCHAR(64)) RETURNS tinyint
    DETERMINISTIC
BEGIN
  IF fn_doc_code_valid(p_code) = 1 THEN
    RETURN 1;
  END IF;
  IF p_code COLLATE utf8mb4_bin REGEXP '^[a-z]{2}[0-9]{13}-[0-9]{2}$' THEN
    RETURN 1;
  END IF;
  RETURN 0;
END;

-- 报工单号：兼容历史 bg...，并允许「工单号-报工流水」，如 gd2026111400002-bg2026112100006
CREATE FUNCTION fn_feedback_code_valid(p_code VARCHAR(64)) RETURNS tinyint
    DETERMINISTIC
BEGIN
  IF fn_doc_code_valid(p_code) = 1 THEN
    RETURN 1;
  END IF;
  IF p_code COLLATE utf8mb4_bin REGEXP '^[a-z]{2}[0-9]{13}-[a-z]{2}[0-9]{13}$' THEN
    RETURN 1;
  END IF;
  RETURN 0;
END;

CREATE TRIGGER trg_pro_task_code_bi BEFORE INSERT ON pro_task
FOR EACH ROW
BEGIN
  IF fn_task_code_valid(NEW.task_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '任务编号格式错误：历史格式或“工单号-两位工序序号”';
  END IF;
END;

CREATE TRIGGER trg_pro_task_code_bu BEFORE UPDATE ON pro_task
FOR EACH ROW
BEGIN
  IF NOT (OLD.task_code <=> NEW.task_code) AND fn_task_code_valid(NEW.task_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '任务编号格式错误：历史格式或“工单号-两位工序序号”';
  END IF;
END;

CREATE TRIGGER trg_pro_feedback_code_bi BEFORE INSERT ON pro_feedback
FOR EACH ROW
BEGIN
  IF fn_feedback_code_valid(NEW.feedback_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '报工单号格式错误：历史格式或“工单号-报工流水”';
  END IF;
END;

CREATE TRIGGER trg_pro_feedback_code_bu BEFORE UPDATE ON pro_feedback
FOR EACH ROW
BEGIN
  IF NOT (OLD.feedback_code <=> NEW.feedback_code) AND fn_feedback_code_valid(NEW.feedback_code) = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '报工单号格式错误：历史格式或“工单号-报工流水”';
  END IF;
END;


-- 验证：应看到 uk_pro_task_wo_process 与 idx_pro_task_workorder
SELECT index_name, non_unique, seq_in_index, column_name
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND table_name = 'pro_task'
  AND index_name IN ('uk_pro_task_wo_process', 'idx_pro_task_workorder')
ORDER BY index_name, seq_in_index;

-- 验证：应看到两个扩展校验函数与四个触发器
SELECT routine_name FROM information_schema.routines
WHERE routine_schema = DATABASE() AND routine_name IN ('fn_task_code_valid', 'fn_feedback_code_valid');
SELECT trigger_name FROM information_schema.triggers
WHERE trigger_schema = DATABASE()
  AND trigger_name IN ('trg_pro_task_code_bi', 'trg_pro_task_code_bu', 'trg_pro_feedback_code_bi', 'trg_pro_feedback_code_bu');


-- >>>>>>>>>>>>>>>>>> patch_20261122_sales_line_workorder_binding.sql <<<<<<<<<<<<<<<<<<<
-- 销售出库行补齐工单/成品批次绑定，并让发货通知状态跟随出库单完成。
-- 背景：早期出库行未写入 workorder_id/batch_code，导致工单流水线“销售完成”统计不到已发货数量。

-- 1) 按订单的已入库记录回填出库行的工单与批次（同一订单多张工单时按已入库批次锁定）
UPDATE wm_product_sales_line l
JOIN wm_product_sales s ON s.sales_id = l.sales_id
JOIN (
    SELECT r.workorder_id, r.workorder_code, rl.item_id, rl.batch_id, rl.batch_code, o.source_doc_code
    FROM wm_product_recpt_line rl
    JOIN wm_product_recpt r ON r.recpt_id = rl.recpt_id
    JOIN pro_workorder o ON o.workorder_id = r.workorder_id
    WHERE r.status = 'FINISHED'
    ORDER BY rl.line_id
) b ON b.source_doc_code = s.so_code AND b.item_id = l.item_id
SET l.workorder_id = COALESCE(l.workorder_id, b.workorder_id),
    l.workorder_code = COALESCE(l.workorder_code, b.workorder_code),
    l.batch_id = COALESCE(l.batch_id, b.batch_id),
    l.batch_code = COALESCE(l.batch_code, b.batch_code)
WHERE l.workorder_id IS NULL OR l.batch_code IS NULL;

-- 2) 出库单已完成时，回写关联发货通知为已完成，避免“出库完成、通知仍待确认”
UPDATE wm_sales_notice n
JOIN wm_product_sales s ON s.notice_id = n.notice_id
SET n.status = 'FINISHED'
WHERE s.status = 'FINISHED' AND n.status <> 'FINISHED';

-- 3) 校验：允许结果为空，表示已无未绑定工单的已出库行
SELECT l.line_id, l.sales_id, s.sales_code, s.so_code, l.item_code, l.workorder_id, l.batch_code
FROM wm_product_sales_line l
JOIN wm_product_sales s ON s.sales_id = l.sales_id
WHERE s.status = 'FINISHED' AND (l.workorder_id IS NULL OR l.batch_code IS NULL);


-- >>>>>>>>>>>>>>>>>> patch_20261123_miniapp_alignment.sql <<<<<<<<<<<<<<<<<<<
-- 小程序（miniapp）与 MES 数据/接口对齐
-- 1) 目录：新增 miniapp_product 维护订货参数，商品本身仍取 md_item 真实主数据
-- 2) 客户/账号：按 md_client 的 9751~9753 三家客户建档，账号 c-tg-001~003 / 密码 123456
-- 3) 地址/联系人/FAQ：补齐小程序演示所需基础数据
SET NAMES utf8mb4;

-- ==================== 订货商品参数 ====================
CREATE TABLE IF NOT EXISTS `miniapp_product` (
  `item_code`  varchar(64)   NOT NULL COMMENT '物料编码，对应 md_item.item_code',
  `moq`        decimal(12,4) NOT NULL DEFAULT 1 COMMENT '起订量',
  `lead_days`  int           NOT NULL DEFAULT 7 COMMENT '交付天数',
  `art`        varchar(16)            DEFAULT NULL COMMENT '产品示意图类型',
  `summary`    varchar(255)           DEFAULT NULL COMMENT '小程序详情说明',
  `sort_no`    int           NOT NULL DEFAULT 0 COMMENT '排序',
  `enabled`    char(1)       NOT NULL DEFAULT 'Y' COMMENT '是否上架',
  `update_time` datetime              DEFAULT NULL,
  PRIMARY KEY (`item_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='小程序订货商品参数';

REPLACE INTO `miniapp_product` (`item_code`,`moq`,`lead_days`,`art`,`summary`,`sort_no`,`enabled`,`update_time`) VALUES
('TG-FG-001', 10, 15, 'thermometer', '本期唯一成品，演示生产 10 台', 1, 'Y', NOW()),
('TG-SF-001', 50, 10, 'pcb', '半成品，需总装前预装并过程检验', 2, 'Y', NOW()),
('TG-SF-002', 50, 10, 'trigger', '半成品，需过程检验后供总装', 3, 'Y', NOW()),
('TG-EL-001', 500, 5, 'mainboard', '按整体外购，BOM 不展开内部器件', 4, 'Y', NOW()),
('TG-EL-002', 500, 5, 'sensor', '测温核心器件', 5, 'Y', NOW()),
('TG-EL-003', 500, 5, 'pcb', '显示测温结果与状态', 6, 'Y', NOW()),
('TG-EL-004', 500, 5, 'pcb', '手柄预装件组成', 7, 'Y', NOW()),
('TG-EL-005', 500, 5, 'pcb', '超温与按键提示音', 8, 'Y', NOW()),
('TG-EL-006', 1000, 3, 'pcb', '手柄预装件组成', 9, 'Y', NOW()),
('TG-ST-001', 500, 5, 'trigger', '整机结构件', 10, 'Y', NOW()),
('TG-ST-002', 500, 5, 'trigger', '整机结构件', 11, 'Y', NOW()),
('TG-ST-003', 500, 5, 'trigger', '手柄预装件组成', 12, 'Y', NOW()),
('TG-ST-004', 500, 5, 'sensor', '电控预装件组成', 13, 'Y', NOW()),
('TG-ST-005', 1000, 3, 'pcb', '整机装配紧固件', 14, 'Y', NOW()),
('TG-ST-006', 1000, 3, 'pcb', '电控件缓冲固定', 15, 'Y', NOW()),
('TG-PK-001', 1000, 3, 'pcb', '整机包装附件', 16, 'Y', NOW()),
('TG-PK-002', 1000, 3, 'pcb', '整机包装附件', 17, 'Y', NOW());

-- ==================== 企业客户（与 md_client 一致） ====================
REPLACE INTO `miniapp_customer`
(`client_id`,`company_name`,`short_name`,`credit_code`,`level_name`,`level_desc`,`buyer`,`region`,`sales_name`,`sales_phone`,`stat_consulting`,`stat_pending`,`stat_closed`,`create_time`) VALUES
(9751,'华东医疗器械经销有限公司','华东医疗','91310115MA1K35XXXX','A 级战略客户','A 级战略客户 · 月结 30 天','张采购','上海浦东新区','李销售','13800000001',2,1,6,NOW()),
(9752,'北京康泰健康科技有限公司','北京康泰','91110105MA01K36YYYY','B 级客户','B 级客户 · 月结 45 天','王工','北京朝阳区','陈销售','13800000002',1,0,3,NOW()),
(9753,'广州社区健康服务中心','广州社区','91440104MA5C37ZZZZ','B 级客户','B 级客户 · 款到发货','刘主任','广州越秀区','周销售','13800000003',0,0,2,NOW());

-- ==================== 企业账号（密码统一 123456，SHA-256(salt+明文)） ====================
REPLACE INTO `miniapp_account`
(`client_id`,`username`,`password_hash`,`salt`,`display_name`,`enabled`,`create_time`) VALUES
(9751,'c-tg-001','c787b54f9a7fd95fdbcd7a7d6af2d87bb8bfb384911a0df26d568669b086d41c','ktg-mp-001','华东医疗','Y',NOW()),
(9752,'c-tg-002','d945461976cc589c31264c78ea51ad2961b8c78f891716e5af7b19416daefd17','ktg-mp-002','北京康泰','Y',NOW()),
(9753,'c-tg-003','98f92dfa634705715b142f62f843dbe0d8e86b98f75eb01e0411d24398d0786c','ktg-mp-003','广州社区','Y',NOW());

-- ==================== 收货地址 / 联系人 ====================
DELETE FROM `miniapp_address` WHERE `client_id` IN (9751,9752,9753);
INSERT INTO `miniapp_address` (`client_id`,`contact_name`,`contact_tel`,`region`,`detail`,`tag`,`is_default`,`create_time`,`update_time`) VALUES
(9751,'张采购','13800000001','上海市浦东新区','张江路 88 号 3 号楼','总部','Y',NOW(),NOW()),
(9752,'王工','13800000002','北京市朝阳区','建国路 66 号 A 座 12 层','总部','Y',NOW(),NOW()),
(9753,'刘主任','13800000003','广州市越秀区','中山二路 18 号社区中心','收货点','Y',NOW(),NOW());

DELETE FROM `miniapp_contact` WHERE `client_id` IN (9751,9752,9753);
INSERT INTO `miniapp_contact` (`client_id`,`name`,`dept`,`tel`,`email`,`is_default`) VALUES
(9751,'张采购','采购部','13800000001','zhang@huadong.example','Y'),
(9752,'王工','采购部','13800000002','wang@kangtai.example','Y'),
(9753,'刘主任','后勤部','13800000003','liu@gzsq.example','Y');

-- ==================== 帮助中心 ====================
REPLACE INTO `miniapp_faq` (`faq_id`,`category`,`question`,`answer`,`sort_no`) VALUES
(1,'询价下单','询价单多久可以收到报价？','销售会在 2 小时内响应，报价有效期默认 7 天。',1),
(2,'询价下单','起订量可以调整吗？','起订量为参考值，批量需求可联系专属销售协商。',2),
(3,'交付物流','如何查询交付进度？','在「我的-交付进度」中按订单号查看生产与发货节点。',3);


-- >>>>>>>>>>>>>>>>>> patch_20261123_worker_roles.sql <<<<<<<<<<<<<<<<<<<
-- 工人端小程序：补齐 6 类角色中的车间主任、采购员，并对齐操作工/质检员/仓管的可见权限
-- 账号统一复用 MES；演示密码与 admin 相同（admin123）
SET NAMES utf8mb4;

-- ==================== 新增角色 ====================
INSERT INTO `sys_role` (`role_id`,`role_name`,`role_key`,`role_sort`,`data_scope`,`menu_check_strictly`,`dept_check_strictly`,`status`,`del_flag`,`create_by`,`create_time`,`remark`)
VALUES
(110,'车间主任','workshop_director',4,'1',1,1,'0','0','admin',NOW(),'工人端：工单确认/排产/报工审核/流水线'),
(111,'采购员','purchaser',8,'1',1,1,'0','0','admin',NOW(),'工人端：采购到货与收货')
ON DUPLICATE KEY UPDATE `role_name`=VALUES(`role_name`),`role_key`=VALUES(`role_key`),`status`='0',`del_flag`='0';

-- ==================== 车间主任：工单 + 排产 + 报工审核 + 质检查看 + 领料/入库查看 ====================
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT 110, `menu_id` FROM `sys_menu` WHERE `perms` IN (
 'mes:pro:workorder','mes:pro:workorder:list','mes:pro:workorder:query','mes:pro:workorder:edit',
 'mes:pro:protask','mes:pro:protask:list','mes:pro:protask:query','mes:pro:protask:add','mes:pro:protask:edit',
 'mes:pro:feedback','mes:pro:feedback:list','mes:pro:feedback:query','mes:pro:feedback:approve',
 'mes:qc:ipqc','mes:qc:ipqc:list','mes:qc:ipqc:query','mes:qc:pending:list',
 'mes:wm:issueheader','mes:wm:issueheader:list','mes:wm:issueheader:query',
 'mes:wm:productrecpt','mes:wm:productrecpt:list','mes:wm:productrecpt:query',
 'mes:wm:wmstock','mes:wm:wmstock:list'
);

-- ==================== 采购员：采购入库 + 到货通知 + 采购退货 + 库存查看 ====================
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT 111, `menu_id` FROM `sys_menu` WHERE `perms` IN (
 'mes:wm:itemrecpt','mes:wm:itemrecpt:list','mes:wm:itemrecpt:query','mes:wm:itemrecpt:add','mes:wm:itemrecpt:edit',
 'mes:wm:arrivalnotice','mes:wm:arrivalnotice:list','mes:wm:arrivalnotice:query','mes:wm:arrivalnotice:add','mes:wm:arrivalnotice:edit',
 'mes:wm:rtvendor','mes:wm:rtvendor:list','mes:wm:rtvendor:query',
 'mes:wm:wmstock','mes:wm:wmstock:list'
);

-- ==================== 生产操作工：只保留报工与工单/领料查看，去掉审批评审与排产维护 ====================
DELETE rm FROM `sys_role_menu` rm JOIN `sys_menu` m ON m.`menu_id` = rm.`menu_id`
WHERE rm.`role_id` = 104 AND m.`perms` IN (
 'mes:pro:feedback:approve','mes:pro:feedback:remove',
 'mes:pro:protask:add','mes:pro:protask:edit','mes:pro:protask:remove'
);
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT 104, `menu_id` FROM `sys_menu` WHERE `perms` IN (
 'mes:pro:workorder','mes:pro:workorder:list','mes:pro:workorder:query',
 'mes:wm:issueheader','mes:wm:issueheader:list','mes:wm:issueheader:query'
);

-- ==================== 质检员：补工单与报工查看，便于按批次追溯 ====================
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT 105, `menu_id` FROM `sys_menu` WHERE `perms` IN (
 'mes:pro:workorder','mes:pro:workorder:list','mes:pro:workorder:query',
 'mes:pro:feedback','mes:pro:feedback:list','mes:pro:feedback:query'
);

-- ==================== 仓库管理员：补工单查看与库存查看 ====================
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT 103, `menu_id` FROM `sys_menu` WHERE `perms` IN (
 'mes:pro:workorder','mes:pro:workorder:list','mes:pro:workorder:query',
 'mes:wm:wmstock','mes:wm:wmstock:list'
);

-- ==================== 演示账号：车间主任 / 采购员（密码与 admin 相同） ====================
INSERT INTO `sys_user` (`user_id`,`dept_id`,`user_name`,`nick_name`,`user_type`,`password`,`status`,`del_flag`,`create_by`,`create_time`,`remark`)
SELECT 207,100,'workshop','周主任','00',u.`password`,'0','0','admin',NOW(),'工人端-车间主任'
FROM `sys_user` u WHERE u.`user_id` = 1
ON DUPLICATE KEY UPDATE `nick_name`='周主任',`status`='0',`del_flag`='0';

INSERT INTO `sys_user` (`user_id`,`dept_id`,`user_name`,`nick_name`,`user_type`,`password`,`status`,`del_flag`,`create_by`,`create_time`,`remark`)
SELECT 208,100,'purchaser','钱采购','00',u.`password`,'0','0','admin',NOW(),'工人端-采购员'
FROM `sys_user` u WHERE u.`user_id` = 1
ON DUPLICATE KEY UPDATE `nick_name`='钱采购',`status`='0',`del_flag`='0';

INSERT IGNORE INTO `sys_user_role` (`user_id`,`role_id`) VALUES (207,110),(208,111);

-- ==================== 流水线只读权限 ====================
-- productproduce:list 没有现成菜单，补一个按钮权限位，供各岗位查看工单产出
INSERT INTO `sys_menu` (`menu_id`,`menu_name`,`parent_id`,`order_num`,`path`,`component`,`query`,`is_frame`,`is_cache`,`menu_type`,`visible`,`status`,`perms`,`icon`,`create_by`,`create_time`,`remark`)
VALUES (2441,'产品产出查询',2042,99,'','','',1,0,'F','0','0','mes:wm:productproduce:list','#','admin',NOW(),'工人端流水线只读权限')
ON DUPLICATE KEY UPDATE `perms`='mes:wm:productproduce:list',`status`='0';

-- 各岗位统一补齐流水线只读数据源（不影响写操作）
INSERT IGNORE INTO `sys_role_menu` (`role_id`,`menu_id`)
SELECT r.`role_id`, m.`menu_id`
FROM `sys_role` r
JOIN `sys_menu` m ON m.`perms` IN (
 'mes:qc:ipqc:list','mes:wm:productrecpt:list','mes:wm:productproduce:list',
 'mes:wm:wmstock:list','mes:wm:productsales:list'
)
WHERE r.`role_key` IN ('workshop_director','warehouse','operator','inspector','purchaser');


-- >>>>>>>>>>>>>>>>>> patch_20261124_workorder_sales_chain.sql <<<<<<<<<<<<<<<<<<<
-- MES 主线增量迁移。先在数据库副本运行，再部署引用这些列的后端。
-- 保留已有业务单据编号、库存流水和菜单。由 DBA 在业务停止写入后执行。
-- 适用于项目当前 MySQL 8.x 主线库。

CREATE TABLE IF NOT EXISTS `sys_code_rule` (
  `rule_id`       bigint       NOT NULL AUTO_INCREMENT COMMENT '规则ID',
  `rule_code`     varchar(64)  NOT NULL                COMMENT '规则编码，如 GD/PCGD/RKZJGD',
  `rule_name`     varchar(128) NOT NULL                COMMENT '规则名称',
  `biz_object`    varchar(64)  NOT NULL                COMMENT '业务对象 WORKORDER/BATCH/INBOUND_QC/ITEM_RECPT',
  `prefix`        varchar(16)  NOT NULL                COMMENT '单号前缀，如 gd/pcgd/rkzjgd',
  `date_format`   varchar(16)  DEFAULT 'yyyyMMdd'      COMMENT '日期段格式；NULL 或空 = 无日期段',
  `serial_length` tinyint      NOT NULL DEFAULT 5      COMMENT '流水段定长',
  `serial_start`  bigint       NOT NULL DEFAULT 1      COMMENT '起始流水号',
  `serial_step`   int          NOT NULL DEFAULT 1      COMMENT '流水步长',
  `reset_cycle`   varchar(8)   NOT NULL DEFAULT 'DAY'  COMMENT '流水重置周期 NONE/YEAR/MONTH/DAY',
  `enable_flag`   char(1)      NOT NULL DEFAULT 'Y'    COMMENT '是否启用 Y/N',
  `remark`        varchar(500) DEFAULT ''              COMMENT '备注',
  `create_by`     varchar(64)  DEFAULT ''              COMMENT '创建者',
  `create_time`   datetime     DEFAULT NULL            COMMENT '创建时间',
  `update_by`     varchar(64)  DEFAULT ''              COMMENT '更新者',
  `update_time`   datetime     DEFAULT NULL            COMMENT '更新时间',
  PRIMARY KEY (`rule_id`),
  UNIQUE KEY `uk_code_rule_code` (`rule_code`),
  KEY `idx_code_rule_biz` (`biz_object`),
  CONSTRAINT `ck_code_rule_reset` CHECK (`reset_cycle` IN ('NONE','YEAR','MONTH','DAY')),
  CONSTRAINT `ck_code_rule_enable` CHECK (`enable_flag` IN ('Y','N'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='编码规则表';

CREATE TABLE IF NOT EXISTS `pro_workorder_line` (
  `line_id`            bigint        NOT NULL AUTO_INCREMENT COMMENT '行ID',
  `workorder_id`       bigint        NOT NULL              COMMENT '工单ID',
  `line_no`            int           NOT NULL DEFAULT 1    COMMENT '工单内行号',
  `item_id`            bigint        NOT NULL              COMMENT '产出物料ID',
  `item_code`          varchar(64)   DEFAULT NULL          COMMENT '产出物料编码（快照）',
  `item_name`          varchar(255)  DEFAULT NULL          COMMENT '产出物料名称（快照）',
  `item_spc`           varchar(255)  DEFAULT NULL          COMMENT '规格型号（快照）',
  `unit_of_measure`    varchar(64)   DEFAULT NULL          COMMENT '计量单位（快照）',
  `unit_name`          varchar(64)   DEFAULT NULL          COMMENT '单位名称（快照）',
  `plan_quantity`      decimal(18,4) NOT NULL DEFAULT 0    COMMENT '计划数量',
  `produced_quantity`  decimal(18,4) NOT NULL DEFAULT 0    COMMENT '已产数量',
  `qualified_quantity` decimal(18,4) NOT NULL DEFAULT 0    COMMENT '合格数量',
  `scrapped_quantity`  decimal(18,4) NOT NULL DEFAULT 0    COMMENT '报废数量',
  `batch_strategy`     varchar(8)    NOT NULL DEFAULT 'SINGLE' COMMENT '批次策略 SINGLE/MULTI/NONE',
  `route_id`           bigint        DEFAULT NULL          COMMENT '工艺路线ID',
  `status`             varchar(16)   NOT NULL DEFAULT 'PREPARE' COMMENT '状态 PREPARE/IN_PROGRESS/FINISHED/CANCELLED',
  `remark`             varchar(500)  DEFAULT ''            COMMENT '备注',
  `create_by`          varchar(64)   DEFAULT ''            COMMENT '创建者',
  `create_time`        datetime      DEFAULT NULL          COMMENT '创建时间',
  `update_by`          varchar(64)   DEFAULT ''            COMMENT '更新者',
  `update_time`        datetime      DEFAULT NULL          COMMENT '更新时间',
  PRIMARY KEY (`line_id`),
  UNIQUE KEY `uk_wo_line_no` (`workorder_id`, `line_no`),
  KEY `idx_wo_line_item` (`item_id`),
  KEY `idx_wo_line_route` (`route_id`),
  CONSTRAINT `ck_wo_line_status` CHECK (`status` IN ('PREPARE','IN_PROGRESS','FINISHED','CANCELLED')),
  CONSTRAINT `ck_wo_line_batch_strategy` CHECK (`batch_strategy` IN ('SINGLE','MULTI','NONE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='工单行（成品产出维度）';

CREATE TABLE IF NOT EXISTS sys_code_reservation (
    document_code varchar(64) NOT NULL PRIMARY KEY,
    created_at datetime NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT IGNORE INTO sys_code_rule (rule_code, rule_name, biz_object, prefix) VALUES
('GD','生产工单','WORKORDER','gd'), ('XSDD','销售订单','SALES_ORDER','dd'),
('RW','生产任务','TASK','rw'), ('BG','生产报工','FEEDBACK','bg'),
('LL','生产领料','ISSUE','ll'), ('ZJ','质量检验','QC','zj'),
('IQC','来料检验','IQC','zj'), ('IPQC','过程检验','IPQC','zj'),
('OQC','出货检验','OQC','zj'), ('RQC','退料检验','RQC','zj'),
('PCGD','成品批次','BATCH','pc'), ('PCCG','来料批次','BATCH','pcg'),
('PCWS','外协批次','BATCH','pcw'), ('CPRK','产品入库','PRODUCT_RECPT','cr'),
('FHTZ','发货通知','SALES_NOTICE','ft'), ('XSCK','销售出库','PRODUCT_SALES','xc'),
('TXN','库存事务','TRANSACTION','tx'), ('RKCG','采购入库','ITEM_RECPT','rc'),
('DHTZ','到货通知','ARRIVAL','dt'), ('TL','生产退料','RT_ISSUE','tl'),
('CTH','供应商退货','RT_VENDOR','ct'), ('WXLL','外协领用','OUTSOURCE_ISSUE','wl'),
('WXRK','外协入库','OUTSOURCE_RECPT','wr'), ('XSTH','销售退货','RT_SALES','xt'),
('YKD','移库','TRANSFER','yk'), ('PD','库存盘点','STOCK_TAKING','pd'),
('PDJH','盘点方案','STOCK_TAKING_PLAN','pj'), ('JYYP','检验样品','QC_RESULT','jy'),
('LZK','流转卡','TRANS_ORDER','lz'), ('SCK','生产卡','CARD','sk'),
('WXD','设备维修','REPAIR','wx'), ('ZCL','杂项出库','MISC_ISSUE','zl'),
('ZCR','杂项入库','MISC_RECPT','zr'), ('BZ','装箱','PACKAGE','bz');

CREATE TABLE IF NOT EXISTS wm_sales_order (
    order_id bigint NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_code varchar(64) NOT NULL,
    order_name varchar(250) NOT NULL,
    client_id bigint NOT NULL,
    client_code varchar(64) DEFAULT NULL,
    client_name varchar(255) DEFAULT NULL,
    client_nick varchar(255) DEFAULT NULL,
    order_date date DEFAULT NULL,
    delivery_date date DEFAULT NULL,
    recipient varchar(100) DEFAULT NULL,
    tel varchar(64) DEFAULT NULL,
    address varchar(500) DEFAULT NULL,
    total_quantity decimal(18,4) NOT NULL DEFAULT 0,
    total_amount decimal(18,4) NOT NULL DEFAULT 0,
    status varchar(24) NOT NULL DEFAULT 'PREPARE',
    notice_id bigint DEFAULT NULL,
    notice_code varchar(64) DEFAULT NULL,
    remark varchar(500) DEFAULT NULL,
    attr1 varchar(255) DEFAULT NULL,
    attr2 varchar(255) DEFAULT NULL,
    attr3 bigint DEFAULT NULL,
    attr4 bigint DEFAULT NULL,
    create_by varchar(64) DEFAULT NULL,
    create_time datetime DEFAULT NULL,
    update_by varchar(64) DEFAULT NULL,
    update_time datetime DEFAULT NULL,
    UNIQUE KEY uk_sales_order_code (order_code),
    KEY idx_sales_order_notice (notice_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS wm_sales_order_line (
    line_id bigint NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id bigint NOT NULL,
    item_id bigint NOT NULL,
    item_code varchar(64) NOT NULL,
    item_name varchar(255) DEFAULT NULL,
    specification varchar(500) DEFAULT NULL,
    unit_of_measure varchar(64) DEFAULT NULL,
    unit_name varchar(64) DEFAULT NULL,
    quantity decimal(18,4) NOT NULL,
    price decimal(18,4) NOT NULL DEFAULT 0,
    amount decimal(18,4) NOT NULL DEFAULT 0,
    quantity_produced decimal(18,4) NOT NULL DEFAULT 0,
    quantity_shipped decimal(18,4) NOT NULL DEFAULT 0,
    workorder_id bigint DEFAULT NULL,
    workorder_code varchar(64) DEFAULT NULL,
    oqc_id bigint DEFAULT NULL,
    oqc_code varchar(64) DEFAULT NULL,
    status varchar(24) NOT NULL DEFAULT 'PREPARE',
    remark varchar(500) DEFAULT NULL,
    attr1 varchar(255) DEFAULT NULL,
    attr2 varchar(255) DEFAULT NULL,
    attr3 bigint DEFAULT NULL,
    attr4 bigint DEFAULT NULL,
    create_by varchar(64) DEFAULT NULL,
    create_time datetime DEFAULT NULL,
    update_by varchar(64) DEFAULT NULL,
    update_time datetime DEFAULT NULL,
    KEY idx_sales_order_line_order (order_id),
    KEY idx_sales_order_line_workorder (workorder_id),
    CONSTRAINT fk_sales_order_line_order FOREIGN KEY (order_id) REFERENCES wm_sales_order (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DROP PROCEDURE IF EXISTS mes_add_chain_column;
CREATE PROCEDURE mes_add_chain_column(IN target_table varchar(64), IN target_column varchar(64), IN definition varchar(255))
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name=target_table AND column_name=target_column) THEN
        SET @chain_ddl = CONCAT('ALTER TABLE ', target_table, ' ADD COLUMN ', target_column, ' ', definition);
        PREPARE chain_stmt FROM @chain_ddl;
        EXECUTE chain_stmt;
        DEALLOCATE PREPARE chain_stmt;
    END IF;
END;
DROP PROCEDURE IF EXISTS mes_add_chain_index;
CREATE PROCEDURE mes_add_chain_index(IN target_table varchar(64), IN target_index varchar(64), IN definition varchar(255))
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.statistics
        WHERE table_schema=DATABASE() AND table_name=target_table AND index_name=target_index) THEN
        SET @chain_ddl = CONCAT('ALTER TABLE ', target_table, ' ADD ', definition);
        PREPARE chain_stmt FROM @chain_ddl;
        EXECUTE chain_stmt;
        DEALLOCATE PREPARE chain_stmt;
    END IF;
END;

CALL mes_add_chain_column('pro_workorder','source_doc_type','varchar(32) DEFAULT NULL');
CALL mes_add_chain_column('pro_workorder','source_doc_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('pro_workorder','source_doc_code','varchar(64) DEFAULT NULL');
CALL mes_add_chain_column('pro_workorder_bom','workorder_line_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('wm_batch','workorder_line_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('wm_batch','batch_source','varchar(16) DEFAULT NULL');
CALL mes_add_chain_column('wm_batch','initial_quantity','decimal(18,4) DEFAULT NULL');
CALL mes_add_chain_column('wm_batch','batch_status','varchar(16) DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','txn_code','varchar(64) DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','biz_key','varchar(191) DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','qty_before','decimal(18,4) DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','qty_after','decimal(18,4) DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','workorder_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','inspection_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('wm_transaction','recpt_id','bigint DEFAULT NULL');
CALL mes_add_chain_column('wm_storage_location','max_qty','decimal(18,4) DEFAULT NULL');
CALL mes_add_chain_column('wm_storage_area','max_qty','decimal(18,4) DEFAULT NULL');

CALL mes_add_chain_index('pro_workorder','idx_chain_source_code','INDEX idx_chain_source_code (source_doc_code)');
CALL mes_add_chain_index('wm_transaction','uk_chain_txn_code','UNIQUE INDEX uk_chain_txn_code (txn_code)');
CALL mes_add_chain_index('wm_transaction','uk_chain_txn_biz','UNIQUE INDEX uk_chain_txn_biz (biz_key)');

DROP PROCEDURE mes_add_chain_column;
DROP PROCEDURE mes_add_chain_index;

INSERT INTO pro_workorder_line (workorder_id,line_no,item_id,item_code,item_name,item_spc,unit_of_measure,unit_name,plan_quantity,status,create_by,create_time)
SELECT w.workorder_id,1,w.product_id,w.product_code,w.product_name,w.product_spc,w.unit_of_measure,w.unit_name,COALESCE(w.quantity,0),
       CASE w.status WHEN 'FINISHED' THEN 'FINISHED' WHEN 'CANCELED' THEN 'CANCELLED'
            WHEN 'DELETED' THEN 'CANCELLED' WHEN 'CONFIRMED' THEN 'IN_PROGRESS' ELSE 'PREPARE' END,
       w.create_by,w.create_time
FROM pro_workorder w
WHERE w.product_id > 0 AND NOT EXISTS (
    SELECT 1 FROM pro_workorder_line l WHERE l.workorder_id=w.workorder_id AND l.line_no=1
);

UPDATE pro_workorder_bom b JOIN pro_workorder_line l ON l.workorder_id=b.workorder_id AND l.line_no=1
SET b.workorder_line_id=l.line_id WHERE b.workorder_line_id IS NULL;

UPDATE wm_batch b JOIN pro_workorder_line l ON l.workorder_id=b.workorder_id AND l.item_id=b.item_id AND l.line_no=1
SET b.workorder_line_id=l.line_id, b.batch_source=COALESCE(b.batch_source,'WORKORDER')
WHERE b.workorder_line_id IS NULL;

-- 按已知批次回填，并且只接受唯一工单。无批次或有多个候选的历史行保留原值。
UPDATE wm_product_sales_line l
JOIN (
    SELECT line.line_id, MIN(r.workorder_id) AS workorder_id
    FROM wm_product_sales_line line
    JOIN wm_product_sales h ON h.sales_id=line.sales_id
    JOIN wm_product_recpt_line rl ON rl.batch_id=line.batch_id AND rl.item_id=line.item_id
    JOIN wm_product_recpt r ON r.recpt_id=rl.recpt_id AND r.status='FINISHED'
    JOIN pro_workorder w ON w.workorder_id=r.workorder_id AND w.source_doc_code=h.so_code
    WHERE line.workorder_id IS NULL
    GROUP BY line.line_id
    HAVING COUNT(DISTINCT r.workorder_id)=1
) resolved ON resolved.line_id=l.line_id
JOIN pro_workorder w ON w.workorder_id=resolved.workorder_id
SET l.workorder_id=w.workorder_id, l.workorder_code=w.workorder_code
WHERE l.workorder_id IS NULL;

INSERT INTO sys_config (config_name,config_key,config_value,config_type,create_by,create_time,remark)
SELECT '产品上架混放校验','mes.wm.mixing.enforce','true','N','admin',NOW(),'按库位物料或批次混放设置校验'
WHERE NOT EXISTS (SELECT 1 FROM sys_config WHERE config_key='mes.wm.mixing.enforce');

INSERT INTO sys_menu (menu_name,parent_id,order_num,path,component,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT '销售订单',d.menu_id,8,'salesorder','mes/wm/salesorder/index',1,0,'C','0','0','mes:wm:salesorder:list','list','admin',NOW()
FROM sys_menu d WHERE d.path='mes/wm' AND d.parent_id=0 AND d.menu_type='M'
AND NOT EXISTS (SELECT 1 FROM sys_menu m WHERE m.parent_id=d.menu_id AND m.path='salesorder');

INSERT INTO sys_menu (menu_name,parent_id,order_num,path,is_frame,is_cache,menu_type,visible,status,perms,icon,create_by,create_time)
SELECT a.menu_name,m.menu_id,a.order_num,'#',1,0,'F','0','0',CONCAT('mes:wm:salesorder:',a.action),'#','admin',NOW()
FROM sys_menu m
CROSS JOIN (
    SELECT '订单查询' AS menu_name,1 AS order_num,'query' AS action
    UNION ALL SELECT '订单新增',2,'add'
    UNION ALL SELECT '订单修改',3,'edit'
    UNION ALL SELECT '订单删除',4,'remove'
    UNION ALL SELECT '订单导出',5,'export'
    UNION ALL SELECT '订单确认',6,'confirm'
    UNION ALL SELECT '生成工单',7,'workorder'
    UNION ALL SELECT '生成出货检验',8,'oqc'
    UNION ALL SELECT '生成发货通知',9,'notice'
) a
WHERE m.component='mes/wm/salesorder/index'
AND NOT EXISTS (SELECT 1 FROM sys_menu existing WHERE existing.parent_id=m.menu_id AND existing.perms=CONCAT('mes:wm:salesorder:',a.action));

INSERT INTO sys_role_menu (role_id,menu_id)
SELECT r.role_id,m.menu_id FROM sys_role r CROSS JOIN sys_menu m
WHERE r.role_key='admin' AND m.perms LIKE 'mes:wm:salesorder:%'
AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.role_id AND rm.menu_id=m.menu_id);

