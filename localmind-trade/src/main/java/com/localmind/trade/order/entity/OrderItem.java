package com.localmind.trade.order.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * 订单明细：商品名与单价均为下单时的快照，商品后续改价改名不影响历史订单。
 */
@Getter
@Setter
@TableName("order_item")
public class OrderItem extends BaseEntity {

    private Long orderId;

    private Long productId;

    /** 下单时的商品名快照。 */
    private String productName;

    /** 下单时的单价快照。 */
    private BigDecimal price;

    private Integer quantity;

    /** 小计 = price * quantity。 */
    private BigDecimal amount;
}
