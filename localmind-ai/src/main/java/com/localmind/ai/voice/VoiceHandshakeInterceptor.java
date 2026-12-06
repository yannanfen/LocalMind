package com.localmind.ai.voice;

import com.localmind.common.security.JwtService;
import com.localmind.common.security.LoginUser;
import java.io.IOException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 语音 WebSocket 握手鉴权（OP-SEC-02）。
 *
 * <p>{@code /ws/voice} 在 {@code SecurityConfig} 里是 permitAll，握手请求仍会到达本拦截器，
 * 因此 token 必须在这里显式校验，否则任何人都能建立语音连接。
 *
 * <p>token 取值优先级：query 参数 {@code token}（浏览器 WebSocket 无法自定义请求头，
 * 前端只能走这个通道）→ {@code Authorization: Bearer <token>}（服务端 / 测试客户端）。
 *
 * <p>校验失败直接回 401 并结束握手；成功把 {@link LoginUser#id()} 写入 session attributes，
 * Handler 只信任该属性，不再读取 query 里的自报 userId。
 */
@Component
public class VoiceHandshakeInterceptor implements HandshakeInterceptor {

    /** 握手通过后写入 WebSocket session attributes 的用户 id 键名。 */
    public static final String ATTR_USER_ID = "userId";

    private static final String TOKEN_PARAM = "token";
    private static final String BEARER_PREFIX = "Bearer ";

    private static final Logger log = LoggerFactory.getLogger(VoiceHandshakeInterceptor.class);

    private final JwtService jwtService;

    public VoiceHandshakeInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler wsHandler,
                                   Map<String, Object> attributes) throws IOException {
        String token = resolveToken(request);
        if (token == null || token.isBlank()) {
            return reject(response, "缺少 token");
        }
        LoginUser user;
        try {
            user = jwtService.parseAccess(token);
        } catch (RuntimeException exception) {
            // 不记录 token 原文，避免把凭据写进日志
            return reject(response, "token 校验失败");
        }
        if (user == null || user.id() == null) {
            return reject(response, "token 中不含用户标识");
        }
        attributes.put(ATTR_USER_ID, user.id());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request,
                               ServerHttpResponse response,
                               WebSocketHandler wsHandler,
                               Exception exception) {
        // 握手完成后无需额外处理
    }

    /**
     * 读取握手请求携带的 access token：优先 query（浏览器场景），其次 Authorization 头。
     */
    private String resolveToken(ServerHttpRequest request) {
        String token = UriComponentsBuilder.fromUri(request.getURI())
                .build()
                .getQueryParams()
                .getFirst(TOKEN_PARAM);
        if (token != null && !token.isBlank()) {
            return token;
        }
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            return header.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }

    /**
     * 拒绝握手：回 401，返回 false 让 Spring 不再建立会话。
     *
     * <p>Servlet 栈的 ServerHttpResponse 没有 setComplete()，设置状态码即可；
     * 返回 false 后 Spring 会终止握手并结束响应。
     */
    private boolean reject(ServerHttpResponse response, String reason) {
        log.debug("语音 WebSocket 握手鉴权失败：{}", reason);
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        return false;
    }
}
