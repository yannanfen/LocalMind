package com.localmind.ai.agent.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/**
 * 预约单（AI-29 新增表 {@code shop_booking}）。
 *
 * <p>只由“用户确认”链路写入；AI 工具本身不直接写这张表。
 */
@Getter
@Setter
@TableName("shop_booking")
public class ShopBooking extends BaseEntity {

    private Long shopId;

    private Long userId;

    private Integer partySize;

    private LocalDateTime arriveAt;

    private String remark;

    /** 预约状态，当前只有 CREATED。 */
    private String status;
}
