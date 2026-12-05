package com.localmind.common.security;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * 从 SecurityContext 读取当前登录用户。
 */
public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static LoginUser currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof LoginUser user) {
            return user;
        }
        throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录");
    }

    public static Long currentUserId() {
        return currentUser().id();
    }
}
