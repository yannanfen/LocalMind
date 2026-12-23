-- v1.3.0 店铺公开信息（来自公开渠道整理，仅供演示参考；没有来源的字段保持 NULL）
ALTER TABLE shop
    ADD COLUMN business_hours      VARCHAR(100)  DEFAULT NULL COMMENT '营业时间（公开信息）' AFTER status,
    ADD COLUMN avg_price           VARCHAR(50)   DEFAULT NULL COMMENT '人均参考（公开信息原文口径）' AFTER business_hours,
    ADD COLUMN signature_dishes    VARCHAR(300)  DEFAULT NULL COMMENT '招牌/推荐菜品（公开信息）' AFTER avg_price,
    ADD COLUMN source_url          VARCHAR(1000) DEFAULT NULL COMMENT '来源链接，多个用空白分隔' AFTER signature_dishes,
    ADD COLUMN source_collected_at DATE          DEFAULT NULL COMMENT '来源采集日期' AFTER source_url;
