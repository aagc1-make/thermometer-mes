-- =====================================================================
-- Flyway 迁移 4：MQ 可靠投递（MQ-01 ~ MQ-04）
--   1. mes_mq_outbox：本地消息表（Outbox），业务事务内落库，定时投递，保证不丢；
--   2. mes_mq_consume_log：消费幂等日志，message_id 唯一，重复投递只留一条记录。
-- 可重复执行。
-- =====================================================================

CREATE TABLE IF NOT EXISTS `mes_mq_outbox` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `message_id` varchar(64) NOT NULL COMMENT '消息唯一编号',
  `event_type` varchar(40) NOT NULL COMMENT '事件类型，如 ORDER_CONFIRM',
  `exchange` varchar(120) NOT NULL COMMENT '目标交换机',
  `routing_key` varchar(120) NOT NULL COMMENT '路由键',
  `payload` text NOT NULL COMMENT '消息体 JSON',
  `status` varchar(16) NOT NULL DEFAULT 'NEW' COMMENT 'NEW/SENT/FAILED',
  `retry_count` int NOT NULL DEFAULT 0 COMMENT '已重试次数',
  `next_retry_time` datetime DEFAULT NULL COMMENT '下次可重试时间',
  `last_error` varchar(500) DEFAULT NULL COMMENT '最后一次失败原因',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_mq_outbox_message` (`message_id`),
  KEY `idx_mq_outbox_pending` (`status`, `next_retry_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MQ 本地消息表（Outbox）';

CREATE TABLE IF NOT EXISTS `mes_mq_consume_log` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `message_id` varchar(64) NOT NULL COMMENT '消息唯一编号',
  `queue_name` varchar(120) NOT NULL COMMENT '消费队列',
  `status` varchar(16) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/DONE/FAILED',
  `detail` varchar(500) DEFAULT NULL COMMENT '处理结果或异常摘要',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_mq_consume_message` (`message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='MQ 消费幂等日志';
