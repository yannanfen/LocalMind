package com.localmind.ai.voice;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 语音 WebSocket 注册（AI-32）。
 *
 * <p>只注册 {@code /ws/voice}，允许任意 Origin（P1 本地联调；生产环境应收敛为
 * 前端域名）。握手鉴权由 {@link VoiceHandshakeInterceptor} 在建立会话前校验 token：
 * {@code SecurityConfig} 的 permitAll 只是让握手请求能到达拦截器，并不代表放行。
 */
@Configuration
@EnableWebSocket
public class VoiceWebSocketConfig implements WebSocketConfigurer {

    /** 语音 WebSocket 路径。 */
    public static final String VOICE_ENDPOINT = "/ws/voice";

    private final VoiceWebSocketHandler voiceWebSocketHandler;
    private final VoiceHandshakeInterceptor voiceHandshakeInterceptor;

    public VoiceWebSocketConfig(VoiceWebSocketHandler voiceWebSocketHandler,
                                VoiceHandshakeInterceptor voiceHandshakeInterceptor) {
        this.voiceWebSocketHandler = voiceWebSocketHandler;
        this.voiceHandshakeInterceptor = voiceHandshakeInterceptor;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(voiceWebSocketHandler, VOICE_ENDPOINT)
                .addInterceptors(voiceHandshakeInterceptor)
                .setAllowedOrigins("*");
    }
}
