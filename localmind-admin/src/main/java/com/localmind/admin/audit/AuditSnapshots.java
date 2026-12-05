package com.localmind.admin.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/**
 * 审计快照序列化（AD-05）。
 *
 * <p>把业务对象压成“简单 JSON 字符串”存进 {@code audit_log.before_json/after_json}：
 * 用 Jackson 拼而不是手写字符串，驳回原因里出现引号、换行、反斜杠时也不会产生非法 JSON。
 *
 * <p>单独放在这里而不是写进 Controller：一来 Controller 保持只做编排，
 * 二来架构测试规定 Controller 不能依赖简单名以 {@code Mapper} 结尾的类，
 * 而 {@code ObjectMapper} 正好撞上这条规则的字面匹配。
 */
@Component
public class AuditSnapshots {

    private final ObjectMapper objectMapper;

    public AuditSnapshots(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 商家状态快照。
     *
     * @param status       审核状态码
     * @param rejectReason 驳回原因，可为空
     * @return 形如 {@code {"status":1,"rejectReason":null}} 的 JSON
     */
    public String merchant(Integer status, String rejectReason) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("status", status);
        node.put("rejectReason", rejectReason);
        return node.toString();
    }
}
