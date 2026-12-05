package com.localmind.ai.voice;

import org.springframework.stereotype.Component;

/**
 * 未配置 TTS 时的降级实现（AI-33）。
 *
 * <p>不访问任何外部服务，固定返回空音频；WebSocket 层据此回“语音合成失败”。
 */
@Component
public class NoopTtsClient implements TtsClient {

    private static final byte[] EMPTY_AUDIO = new byte[0];

    @Override
    public byte[] synthesize(String text) {
        return EMPTY_AUDIO;
    }
}
