package com.localmind.trade.user.dto;

/**
 * 登录/注册/刷新统一返回。前端把 accessToken 放 Authorization 头，refreshToken 用于续期。
 */
public record TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        UserProfile user) {
}
