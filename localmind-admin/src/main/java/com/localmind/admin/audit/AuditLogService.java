package com.localmind.admin.audit;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.localmind.common.api.PageResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 审计日志读写（AD-05）。
 *
 * <p>写入策略：审计落库失败只记错误日志、不向调用方抛异常。
 * 因为业务操作（如商家审核）在自己的事务里已经提交，此处再抛只会让调用方看到
 * “业务成功但接口 500”的假象。若后续要求强一致审计，应把 {@code record}
 * 并入业务事务（统一事务边界 + 同库），而不是在这里加异常。
 */
@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

    private final AuditLogMapper auditLogMapper;

    public AuditLogService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    /**
     * 追加一条审计记录。
     *
     * @param actorId    操作人用户 ID，可为空
     * @param action     动作标识，如 {@code MERCHANT_APPROVE}
     * @param targetType 目标类型，如 {@code MERCHANT}
     * @param targetId   目标主键
     * @param beforeJson 变更前快照（简单 JSON）
     * @param afterJson  变更后快照（简单 JSON）
     */
    public void record(Long actorId, String action, String targetType, Long targetId,
                       String beforeJson, String afterJson) {
        AuditLog row = new AuditLog();
        row.setActorId(actorId);
        row.setAction(action);
        row.setTargetType(targetType);
        row.setTargetId(targetId);
        row.setBeforeJson(beforeJson);
        row.setAfterJson(afterJson);
        try {
            auditLogMapper.insert(row);
            log.info("审计 action={} target={}:{} actor={}", action, targetType, targetId, actorId);
        } catch (RuntimeException ex) {
            log.error("审计写入失败 action={} target={}:{} actor={}", action, targetType, targetId, actorId, ex);
        }
    }

    /**
     * 倒序分页查询审计日志。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数，调用方需已做上限截断
     */
    public PageResult<AuditLogResponse> page(long page, long size) {
        Page<AuditLog> pager = new Page<>(page, size);
        auditLogMapper.selectPage(pager, new LambdaQueryWrapper<AuditLog>().orderByDesc(AuditLog::getId));
        return PageResult.of(pager, AuditLogResponse::from);
    }
}
