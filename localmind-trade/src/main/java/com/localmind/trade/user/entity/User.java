package com.localmind.trade.user.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("user")
public class User extends BaseEntity {

    private String phone;

    private String passwordHash;

    private String nickname;

    /** USER / MERCHANT / ADMIN */
    private String role;

    /** 1 正常，0 禁用 */
    private Integer status;
}
