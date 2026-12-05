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
