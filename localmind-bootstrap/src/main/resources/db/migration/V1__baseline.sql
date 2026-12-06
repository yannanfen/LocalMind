-- LocalMind v1.1 数据库基线（20 张表，utf8mb4）。
-- 由已运行库的 SHOW CREATE TABLE 整理而来：全部 CREATE TABLE IF NOT EXISTS，
-- 对已有库（baseline-version=0）和空库都可安全执行；后续变更请新增 V2__*.sql，勿改本文件。

-- ---------------------------------------------------------------------
-- 交易域
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `user` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `phone`         VARCHAR(20)     NOT NULL COMMENT '手机号，登录账号',
    `password_hash` VARCHAR(100)    NOT NULL COMMENT 'BCrypt 哈希',
    `nickname`      VARCHAR(30)     NOT NULL,
    `role`          VARCHAR(20)     NOT NULL DEFAULT 'USER' COMMENT 'USER/MERCHANT/ADMIN',
    `status`        TINYINT         NOT NULL DEFAULT 1 COMMENT '0 禁用 1 正常',
    `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_phone` (`phone`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户';

CREATE TABLE IF NOT EXISTS `merchant` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`       BIGINT UNSIGNED NOT NULL COMMENT '申请人',
    `name`          VARCHAR(50)     NOT NULL,
    `license_no`    VARCHAR(50)     NOT NULL,
    `status`        TINYINT         NOT NULL DEFAULT 0 COMMENT '0 待审核 1 已通过 2 已驳回',
    `reject_reason` VARCHAR(200)    DEFAULT NULL,
    `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_merchant_user` (`user_id`),
    KEY `idx_merchant_status` (`status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商家入驻';

CREATE TABLE IF NOT EXISTS `shop` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `merchant_id` BIGINT UNSIGNED NOT NULL,
    `name`        VARCHAR(50)     NOT NULL,
    `category`    VARCHAR(30)     NOT NULL,
    `address`     VARCHAR(200)    NOT NULL,
    `lat`         DECIMAL(10, 6)  DEFAULT NULL,
    `lng`         DECIMAL(10, 6)  DEFAULT NULL,
    `status`      TINYINT         NOT NULL DEFAULT 1 COMMENT '0 歇业 1 营业',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_shop_merchant` (`merchant_id`),
    KEY `idx_shop_status_category` (`status`, `category`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '店铺';

CREATE TABLE IF NOT EXISTS `product` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `shop_id`     BIGINT UNSIGNED NOT NULL,
    `name`        VARCHAR(60)     NOT NULL,
    `description` VARCHAR(500)    DEFAULT NULL,
    `price`       DECIMAL(10, 2)  NOT NULL,
    `stock`       INT             NOT NULL DEFAULT 0,
    `status`      TINYINT         NOT NULL DEFAULT 1 COMMENT '0 下架 1 在售',
    `version`     INT             NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_product_shop_status` (`shop_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商品';

CREATE TABLE IF NOT EXISTS `coupon_template` (
    `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `shop_id`          BIGINT UNSIGNED NOT NULL,
    `name`             VARCHAR(50)     NOT NULL,
    `type`             VARCHAR(20)     NOT NULL COMMENT 'FULL_REDUCTION 满减 / DISCOUNT 折扣',
    `threshold_amount` DECIMAL(10, 2)  NOT NULL DEFAULT 0.00 COMMENT '使用门槛，0 表示无门槛',
    `discount_amount`  DECIMAL(10, 2)  DEFAULT NULL COMMENT '满减金额',
    `discount_rate`    DECIMAL(5, 4)   DEFAULT NULL COMMENT '折扣率，0.85 表示 85 折',
    `total`            INT             NOT NULL DEFAULT 0 COMMENT '发行总量',
    `remaining`        INT             NOT NULL DEFAULT 0 COMMENT '剩余数量',
    `valid_from`       DATETIME        NOT NULL,
    `valid_to`         DATETIME        NOT NULL,
    `status`           TINYINT         NOT NULL DEFAULT 1 COMMENT '0 停用 1 启用',
    `created_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`       DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_shop_status` (`shop_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '优惠券模板';

CREATE TABLE IF NOT EXISTS `user_coupon` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`     BIGINT UNSIGNED NOT NULL,
    `template_id` BIGINT UNSIGNED NOT NULL,
    `status`      VARCHAR(20)     NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED/USED/EXPIRED',
    `order_id`    BIGINT UNSIGNED DEFAULT NULL,
    `received_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `used_at`     DATETIME        DEFAULT NULL,
    `expire_at`   DATETIME        NOT NULL,
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_template` (`user_id`, `template_id`),
    KEY `idx_user_status` (`user_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户优惠券';

CREATE TABLE IF NOT EXISTS `orders` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `order_no`        VARCHAR(32)     NOT NULL COMMENT '订单号：LM + yyyyMMddHHmmss + 6 位随机数',
    `user_id`         BIGINT UNSIGNED NOT NULL,
    `shop_id`         BIGINT UNSIGNED NOT NULL,
    `total_amount`    DECIMAL(10, 2)  NOT NULL DEFAULT 0.00 COMMENT '商品合计',
    `discount_amount` DECIMAL(10, 2)  NOT NULL DEFAULT 0.00 COMMENT '券抵扣金额',
    `pay_amount`      DECIMAL(10, 2)  NOT NULL DEFAULT 0.00 COMMENT '实付金额',
    `coupon_id`       BIGINT UNSIGNED DEFAULT NULL COMMENT '使用的 user_coupon.id',
    `status`          VARCHAR(16)     NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/PAID/CANCELLED/COMPLETED',
    `expire_at`       DATETIME        NOT NULL COMMENT '支付截止时间，下单后 15 分钟',
    `paid_at`         DATETIME        DEFAULT NULL,
    `cancelled_at`    DATETIME        DEFAULT NULL,
    `version`         INT             NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_order_no` (`order_no`),
    KEY `idx_user_status` (`user_id`, `status`),
    KEY `idx_expire` (`expire_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '订单';

CREATE TABLE IF NOT EXISTS `order_item` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `order_id`     BIGINT UNSIGNED NOT NULL,
    `product_id`   BIGINT UNSIGNED NOT NULL,
    `product_name` VARCHAR(60)     NOT NULL COMMENT '下单时商品名快照',
    `price`        DECIMAL(10, 2)  NOT NULL COMMENT '下单时单价快照',
    `quantity`     INT             NOT NULL,
    `amount`       DECIMAL(10, 2)  NOT NULL COMMENT 'price * quantity',
    `created_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_order` (`order_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '订单明细';

CREATE TABLE IF NOT EXISTS `outbox_event` (
    `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `aggregate_type` VARCHAR(32)     NOT NULL COMMENT '聚合类型，如 ORDER',
    `aggregate_id`   VARCHAR(64)     NOT NULL COMMENT '聚合 ID，如订单号',
    `event_type`     VARCHAR(64)     NOT NULL COMMENT '事件类型，如 ORDER_CREATED',
    `payload`        JSON            NOT NULL COMMENT '事件负载',
    `status`         VARCHAR(16)     NOT NULL DEFAULT 'NEW' COMMENT 'NEW/SENT/FAILED',
    `retry_count`    INT             NOT NULL DEFAULT 0 COMMENT '已重试次数',
    `next_retry_at`  DATETIME        DEFAULT NULL COMMENT '下次可投递时间，NULL 表示立即可投递',
    `created_at`     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`     DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_status_next` (`status`, `next_retry_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '事务性发件箱';

CREATE TABLE IF NOT EXISTS `payment` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `pay_no`      VARCHAR(40)     NOT NULL COMMENT '渠道支付流水号',
    `order_no`    VARCHAR(32)     NOT NULL COMMENT '业务订单号',
    `channel`     VARCHAR(20)     DEFAULT NULL COMMENT '支付渠道，Mock 为 MOCK',
    `amount`      DECIMAL(10, 2)  NOT NULL DEFAULT 0.00 COMMENT '回调支付金额',
    `status`      VARCHAR(16)     NOT NULL DEFAULT 'INIT' COMMENT 'INIT/SUCCESS/FAILED',
    `raw_payload` JSON            NULL COMMENT '渠道原始回调报文',
    `paid_at`     DATETIME        DEFAULT NULL COMMENT '支付成功时间',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_pay_no` (`pay_no`),
    UNIQUE KEY `uk_order_no` (`order_no`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '支付流水';

CREATE TABLE IF NOT EXISTS `seckill_activity` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `shop_id`       BIGINT UNSIGNED NOT NULL,
    `product_id`    BIGINT UNSIGNED NOT NULL,
    `seckill_price` DECIMAL(10, 2)  NOT NULL,
    `stock`         INT             NOT NULL,
    `start_at`      DATETIME        NOT NULL,
    `end_at`        DATETIME        NOT NULL,
    `status`        TINYINT         NOT NULL DEFAULT 1 COMMENT '0 offline 1 online 2 ended',
    `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_start_status` (`start_at`, `status`),
    KEY `idx_product` (`product_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'Seckill activity';

CREATE TABLE IF NOT EXISTS `seckill_order` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `activity_id` BIGINT UNSIGNED NOT NULL,
    `user_id`     BIGINT UNSIGNED NOT NULL,
    `order_no`    VARCHAR(32)     NOT NULL,
    `status`      VARCHAR(16)     NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED/PAID/CANCELLED/FAILED',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_activity_user` (`activity_id`, `user_id`),
    KEY `idx_order_no` (`order_no`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'Seckill order';

-- ---------------------------------------------------------------------
-- AI 域：知识库、会话、工具审计、用量、预约
-- 所有表带 created_at/updated_at，以复用 common 模块 BaseEntity 与自动填充。
-- ---------------------------------------------------------------------

CREATE TABLE IF NOT EXISTS `kb_document` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `shop_id`      BIGINT UNSIGNED NOT NULL COMMENT '归属店铺',
    `doc_type`     VARCHAR(20)     NOT NULL COMMENT 'FAQ/PRODUCT/POLICY/ORDER_RULE 等',
    `title`        VARCHAR(200)    NOT NULL,
    `file_path`    VARCHAR(500)    NOT NULL COMMENT '原始文件路径或对象存储 key',
    `status`       VARCHAR(20)     NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PARSING/INDEXING/READY/FAILED',
    `error_msg`    VARCHAR(500)    DEFAULT NULL COMMENT '失败原因',
    `chunk_count`  INT             NOT NULL DEFAULT 0 COMMENT '切分后的 chunk 数',
    `created_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `size`         BIGINT          NOT NULL DEFAULT 0 COMMENT '文件字节数',
    `content_type` VARCHAR(100)    DEFAULT NULL COMMENT '原始 MIME',
    `owner_id`     BIGINT UNSIGNED DEFAULT NULL COMMENT '上传人（商家用户）',
    PRIMARY KEY (`id`),
    KEY `idx_shop_status` (`shop_id`, `status`),
    KEY `idx_owner` (`owner_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '知识库文档';

CREATE TABLE IF NOT EXISTS `kb_chunk` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `document_id`  BIGINT UNSIGNED NOT NULL,
    `shop_id`      BIGINT UNSIGNED NOT NULL,
    `parent_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '父块，null 表示顶级块',
    `chunk_index`  INT             NOT NULL COMMENT '文档内顺序，从 0 开始',
    `content`      TEXT            NOT NULL,
    `token_count`  INT             NOT NULL DEFAULT 0,
    `effective_at` DATETIME        DEFAULT NULL COMMENT '生效时间；null 表示不受时间约束',
    `visibility`   VARCHAR(20)     NOT NULL DEFAULT 'PUBLIC' COMMENT 'PUBLIC/INTERNAL',
    `created_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`   DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_doc` (`document_id`),
    KEY `idx_shop` (`shop_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '知识库分块';

CREATE TABLE IF NOT EXISTS `ai_conversation` (
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`    BIGINT UNSIGNED NOT NULL,
    `shop_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '店铺维度会话；null 表示通用会话',
    `title`      VARCHAR(100)    NOT NULL DEFAULT '' COMMENT '会话标题，可由首条消息摘要生成',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI 会话';

CREATE TABLE IF NOT EXISTS `ai_message` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `conversation_id` BIGINT UNSIGNED NOT NULL,
    `role`            VARCHAR(20)     NOT NULL COMMENT 'USER/ASSISTANT/SYSTEM/TOOL',
    `content`         TEXT            NOT NULL,
    `tokens`          INT             NOT NULL DEFAULT 0,
    `latency_ms`      INT             NOT NULL DEFAULT 0,
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `citations`       TEXT            NULL COMMENT '回答引用 JSON，仅 assistant 消息使用',
    `feedback`        TINYINT         NULL COMMENT '1赞 -1踩',
    PRIMARY KEY (`id`),
    KEY `idx_conv` (`conversation_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI 消息';

CREATE TABLE IF NOT EXISTS `ai_tool_audit` (
    `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`         BIGINT UNSIGNED NOT NULL,
    `conversation_id` BIGINT UNSIGNED DEFAULT NULL,
    `tool_name`       VARCHAR(50)     NOT NULL,
    `arguments`       TEXT            NULL COMMENT '调用参数 JSON',
    `result_summary`  VARCHAR(500)    DEFAULT NULL COMMENT '结果摘要，避免存全量敏感数据',
    `success`         TINYINT         NOT NULL DEFAULT 0 COMMENT '0 失败 1 成功',
    `created_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `cost_ms`         INT             NOT NULL DEFAULT 0 COMMENT '工具执行耗时，毫秒',
    PRIMARY KEY (`id`),
    KEY `idx_user_time` (`user_id`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI 工具调用审计';

CREATE TABLE IF NOT EXISTS `ai_usage` (
    `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id`           BIGINT UNSIGNED NOT NULL,
    `conversation_id`   BIGINT UNSIGNED DEFAULT NULL,
    `model`             VARCHAR(50)     NOT NULL,
    `prompt_tokens`     INT             NOT NULL DEFAULT 0,
    `completion_tokens` INT             NOT NULL DEFAULT 0,
    `cost`              DECIMAL(10, 4)  NOT NULL DEFAULT 0.0000 COMMENT '预估费用，单位元',
    `created_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at`        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `latency_ms`        INT             NOT NULL DEFAULT 0 COMMENT '端到端耗时，毫秒',
    PRIMARY KEY (`id`),
    KEY `idx_user_time` (`user_id`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI 用量';

-- AI Agent 预约单（AI-29）：只有用户确认后才写入，AI 工具本身不直接落库
CREATE TABLE IF NOT EXISTS `shop_booking` (
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `shop_id`    BIGINT UNSIGNED NOT NULL,
    `user_id`    BIGINT UNSIGNED NOT NULL,
    `party_size` INT             NOT NULL COMMENT '就餐人数',
    `arrive_at`  DATETIME        NOT NULL COMMENT '到店时间',
    `remark`     VARCHAR(200)    DEFAULT NULL,
    `status`     VARCHAR(20)     NOT NULL DEFAULT 'CREATED' COMMENT '当前仅 CREATED',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_user` (`user_id`),
    KEY `idx_shop` (`shop_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = 'AI 预约单';

-- 运营后台审计（AD-05）：管理端写操作留痕，只追加、不提供更新/删除
CREATE TABLE IF NOT EXISTS `audit_log` (
    `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `actor_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '操作人用户 ID，系统任务可为空',
    `action`      VARCHAR(64)     NOT NULL COMMENT '动作标识，如 MERCHANT_APPROVE',
    `target_type` VARCHAR(32)     NOT NULL COMMENT '目标类型，如 MERCHANT',
    `target_id`   BIGINT UNSIGNED DEFAULT NULL COMMENT '目标主键',
    `before_json` TEXT            NULL COMMENT '变更前快照 JSON',
    `after_json`  TEXT            NULL COMMENT '变更后快照 JSON',
    `created_at`  DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    KEY `idx_actor_created` (`actor_id`, `created_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '运营后台审计日志';
