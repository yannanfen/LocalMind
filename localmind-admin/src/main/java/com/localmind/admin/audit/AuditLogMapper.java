package com.localmind.admin.audit;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 审计日志只追加，不提供更新/删除方法，读写入口仅 {@link AuditLogService}。
 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLog> {
}
