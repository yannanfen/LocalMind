package com.localmind.trade.facade;

import java.math.BigDecimal;

/**
 * 推荐商品摘要（门面视图，TR-45），只含展示所需的最小字段。
 *
 * @param id    商品 ID
 * @param name  商品名
 * @param price 售价
 */
public record ProductBrief(
        Long id,
        String name,
        BigDecimal price) {
}
