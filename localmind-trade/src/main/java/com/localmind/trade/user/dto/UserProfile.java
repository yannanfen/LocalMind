package com.localmind.trade.user.dto;

import com.localmind.trade.user.entity.User;

import java.time.LocalDateTime;

public record UserProfile(
        Long id,
        String phone,
        String nickname,
        String role,
        Integer status,
        LocalDateTime createdAt) {

    public static UserProfile from(User user) {
        return new UserProfile(user.getId(), user.getPhone(), user.getNickname(),
                user.getRole(), user.getStatus(), user.getCreatedAt());
    }
}
