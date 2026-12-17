-- ============================================================================
-- BedrockKit 通用任务队列表（MySQL 8+）
--
-- 设计：DB 表是任务状态与幂等的唯一真相源；Kafka / MQ 只负责分发信号。
--      即使消息丢失或重复，靠 biz_key 唯一索引 + 租约字段仍保证任务不丢、不重跑。
--
-- 三件套：
--   * 幂等：biz_key 唯一索引，同一业务动作重复入队只落一条；
--   * 租约：领取时写 lease_owner + lease_until，租约到期前其他 worker 不可抢；
--   * 退避：失败后按 attempt 指数计算 next_retry_at，超过 max_attempt 转 DEAD。
--
-- 表名可在 JdbcTaskQueueStore 构造时替换，SQL 中不含任何业务语义。
-- ============================================================================

CREATE TABLE IF NOT EXISTS `task_queue` (
  `id`             BIGINT       NOT NULL AUTO_INCREMENT,
  `biz_key`        VARCHAR(128) NOT NULL COMMENT '业务幂等键，唯一',
  `task_type`      VARCHAR(48)  NOT NULL COMMENT '任务类型，由调用方自定义',
  `payload`        TEXT         NOT NULL COMMENT '任务参数，原样存储，序列化方式由调用方决定',
  `status`         VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCEEDED/DEAD/CANCELLED',
  `attempt`        INT          NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  `max_attempt`    INT          NOT NULL DEFAULT 5 COMMENT '最大尝试次数，超过转 DEAD',
  `lease_owner`    VARCHAR(64)  DEFAULT NULL COMMENT '当前领取者 worker id',
  `lease_until`    DATETIME     DEFAULT NULL COMMENT '租约到期时间',
  `next_retry_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次可领取时间',
  `last_error`     VARCHAR(512) DEFAULT NULL COMMENT '最近失败原因，截断存储',
  `result`         TEXT         DEFAULT NULL COMMENT '成功结果，原样存储',
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz_key` (`biz_key`),
  KEY `idx_claim` (`status`, `next_retry_at`, `lease_until`),
  KEY `idx_type_status` (`task_type`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='通用异步任务队列（DB 真相源）';

-- 死信表：超过 max_attempt 的任务归档，保留完整上下文供排查与重放。
CREATE TABLE IF NOT EXISTS `task_dead_letter` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT,
  `task_id`    BIGINT       NOT NULL COMMENT '原任务 id',
  `biz_key`    VARCHAR(128) NOT NULL,
  `task_type`  VARCHAR(48)  NOT NULL,
  `payload`    TEXT         NOT NULL,
  `attempt`    INT          NOT NULL,
  `last_error` VARCHAR(512) DEFAULT NULL,
  `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_id` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务死信归档';
