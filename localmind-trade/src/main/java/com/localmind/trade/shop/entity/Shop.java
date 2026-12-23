package com.localmind.trade.shop.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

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

    /** 以下为 v1.3.0 公开信息字段：可能为空，仅在商家主动维护或演示数据种子写入时有值。 */
    private String businessHours;

    private String avgPrice;

    private String signatureDishes;

    /** 公开信息来源链接，多个用空白分隔。 */
    private String sourceUrl;

    private LocalDate sourceCollectedAt;
}
