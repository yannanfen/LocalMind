package com.localmind.trade.user.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.common.security.JwtService;
import com.localmind.common.security.LoginUser;
import com.localmind.trade.support.TradeStatus;
import com.localmind.trade.user.dto.LoginRequest;
import com.localmind.trade.user.dto.RegisterRequest;
import com.localmind.trade.user.dto.TokenResponse;
import com.localmind.trade.user.dto.UserProfile;
import com.localmind.trade.user.entity.User;
import com.localmind.trade.user.mapper.UserMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class UserService {

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public UserService(UserMapper userMapper, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    @Transactional
    public TokenResponse register(RegisterRequest request) {
        if (findByPhone(request.phone()) != null) {
            throw new BizException(ErrorCode.CONFLICT, "该手机号已注册");
        }
        User user = new User();
        user.setPhone(request.phone());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setNickname(StringUtils.hasText(request.nickname())
                ? request.nickname()
                : "用户" + request.phone().substring(7));
        user.setRole(TradeStatus.ROLE_USER);
        user.setStatus(TradeStatus.USER_ENABLED);
        userMapper.insert(user);
        return tokens(user);
    }

    public TokenResponse login(LoginRequest request) {
        User user = findByPhone(request.phone());
        if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "手机号或密码错误");
        }
        if (user.getStatus() == null || user.getStatus() != TradeStatus.USER_ENABLED) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号已被禁用");
        }
        return tokens(user);
    }

    public TokenResponse refresh(String refreshToken) {
        LoginUser tokenUser = jwtService.parseRefresh(refreshToken);
        User user = requireUser(tokenUser.id());
        return tokens(user);
    }

    public UserProfile me(Long userId) {
        return UserProfile.from(requireUser(userId));
    }

    public User requireUser(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return user;
    }

    public User findByPhone(String phone) {
        return userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getPhone, phone));
    }

    private TokenResponse tokens(User user) {
        LoginUser loginUser = new LoginUser(user.getId(), user.getPhone(), user.getRole(), user.getNickname());
        return new TokenResponse(
                jwtService.createAccessToken(loginUser),
                jwtService.createRefreshToken(loginUser),
                "Bearer",
                jwtService.accessTtlSeconds(),
                UserProfile.from(user));
    }
}
