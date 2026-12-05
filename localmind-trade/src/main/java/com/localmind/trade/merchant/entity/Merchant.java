package com.localmind.trade.merchant.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("merchant")
public class Merchant extends BaseEntity {

    private Long userId;

    private String name;

    private String licenseNo;

    /** 0 待审核，1 通过，2 驳回 */
    private Integer status;

    private String rejectReason;
}
