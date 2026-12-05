package com.localmind.trade.order.dto;

/**
 * 库存扣减行：下单时的一个商品与数量。
 *
 * <p>不在此处校验数量，交由 {@code StockService} 统一校验并抛业务异常。
 *
 * @param productId 商品 ID
 * @param quantity  购买数量，必须 ≥ 1
 */
public record StockLine(Long productId, int quantity) {
}
