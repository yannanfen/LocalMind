package com.localmind.trade.shop.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
@TableName("shop")
public class Shop extends BaseEntity {

    private Long merchantId;

    private String name;

    private String category;

    private String address;

    private BigDecimal lat;

    private BigDecimal lng;

    /** 0 歇业，1 营业 */
    private Integer status;
}
