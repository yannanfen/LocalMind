package com.localmind.trade.product.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
@TableName("product")
public class Product extends BaseEntity {

    private Long shopId;

    private String name;

    private String description;

    private BigDecimal price;

    private Integer stock;

    /** 0 下架，1 上架 */
    private Integer status;

    /** 乐观锁版本号，秒杀与后台编辑并发时使用 */
    @Version
    private Integer version;
}
