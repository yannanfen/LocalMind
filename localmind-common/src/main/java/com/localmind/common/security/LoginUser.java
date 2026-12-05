package com.localmind.common.security;

/**
 * 认证后的当前用户快照，放进 SecurityContext 的 principal。
 */
public record LoginUser(Long id, String phone, String role, String nickname) {
}
