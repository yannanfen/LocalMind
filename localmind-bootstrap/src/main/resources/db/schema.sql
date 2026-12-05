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
