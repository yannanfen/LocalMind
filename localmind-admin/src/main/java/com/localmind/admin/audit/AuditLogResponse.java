package com.localmind.admin.audit;

import java.time.LocalDateTime;

/**
 * 审计日志查询结果（AD-05）。
 *
 * @param id         日志主键
 * @param actorId    操作人
 * @param action     动作标识
 * @param targetType 目标类型
 * @param targetId   目标主键
 * @param beforeJson 变更前快照
 * @param afterJson  变更后快照
 * @param createdAt  发生时间
 */
public record AuditLogResponse(
        Long id,
        Long actorId,
        String action,
        String targetType,
        Long targetId,
        String beforeJson,
        String afterJson,
        LocalDateTime createdAt) {

    static AuditLogResponse from(AuditLog source) {
        return new AuditLogResponse(
                source.getId(),
                source.getActorId(),
                source.getAction(),
                source.getTargetType(),
                source.getTargetId(),
                source.getBeforeJson(),
                source.getAfterJson(),
                source.getCreatedAt());
    }
}
