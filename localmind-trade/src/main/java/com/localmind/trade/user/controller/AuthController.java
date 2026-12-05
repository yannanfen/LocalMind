package com.localmind.trade.user.controller;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.user.dto.LoginRequest;
import com.localmind.trade.user.dto.RefreshRequest;
import com.localmind.trade.user.dto.RegisterRequest;
import com.localmind.trade.user.dto.TokenResponse;
import com.localmind.trade.user.dto.UserProfile;
import com.localmind.trade.user.service.UserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final UserService userService;

    public AuthController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping("/register")
    public ApiResponse<TokenResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ApiResponse.ok(userService.register(request));
    }

    @PostMapping("/login")
    public ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(userService.login(request));
    }

    @PostMapping("/refresh")
    public ApiResponse<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return ApiResponse.ok(userService.refresh(request.refreshToken()));
    }

    @GetMapping("/me")
    public ApiResponse<UserProfile> me() {
        return ApiResponse.ok(userService.me(SecurityUtils.currentUserId()));
    }
}
