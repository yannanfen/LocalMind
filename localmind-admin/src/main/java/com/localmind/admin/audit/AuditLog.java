package com.localmind.admin.audit;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 运营后台审计日志（AD-05）。
 *
 * <p>刻意不继承 {@code BaseEntity}：审计表只追加、不更新，没有 {@code updated_at} 列，
 * 继承会触发公共填充器写不存在的字段。
 *
 * <p>{@code beforeJson}/{@code afterJson} 是变更前后快照，本期写的是简单 JSON 字符串，
 * 后续字段变多时也只需保持“仍是合法 JSON”这一约束。
 */
@Getter
@Setter
@TableName("audit_log")
public class AuditLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 操作人用户 ID；系统任务触发时可为空。 */
    private Long actorId;

    /** 动作标识，如 {@code MERCHANT_APPROVE}、{@code MERCHANT_REJECT}。 */
    private String action;

    /** 目标类型，如 {@code MERCHANT}。 */
    private String targetType;

    /** 目标主键。 */
    private Long targetId;

    /** 变更前快照（JSON 字符串）。 */
    private String beforeJson;

    /** 变更后快照（JSON 字符串）。 */
    private String afterJson;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
}
