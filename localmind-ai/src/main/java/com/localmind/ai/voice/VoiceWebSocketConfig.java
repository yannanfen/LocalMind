package com.localmind.ai.voice;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 语音 WebSocket 注册（AI-32）。
 *
 * <p>只注册 {@code /ws/voice}，允许任意 Origin（P1 本地联调；生产环境应收敛为
 * 前端域名）。握手鉴权由网关/安全层负责，本配置不额外放行其他路径。
 */
@Configuration
@EnableWebSocket
public class VoiceWebSocketConfig implements WebSocketConfigurer {

    /** 语音 WebSocket 路径。 */
    public static final String VOICE_ENDPOINT = "/ws/voice";

    private final VoiceWebSocketHandler voiceWebSocketHandler;

    public VoiceWebSocketConfig(VoiceWebSocketHandler voiceWebSocketHandler) {
        this.voiceWebSocketHandler = voiceWebSocketHandler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(voiceWebSocketHandler, VOICE_ENDPOINT)
                .setAllowedOrigins("*");
    }
}
