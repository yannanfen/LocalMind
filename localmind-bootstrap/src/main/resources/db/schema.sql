-- LocalMind D2 schema（幂等：可重复执行）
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
