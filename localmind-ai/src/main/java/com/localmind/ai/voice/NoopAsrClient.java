package com.localmind.ai.voice;

import org.springframework.stereotype.Component;

/**
 * 未配置 ASR 时的降级实现（AI-33）。
 *
 * <p>不访问任何外部服务，固定返回提示文案，保证 {@code /ws/voice} 仍可连通。
 */
@Component
public class NoopAsrClient implements AsrClient {

    /** 未配置语音服务时返回的提示文案。 */
    public static final String MESSAGE_NOT_CONFIGURED = "语音服务未配置";

    @Override
    public String transcribe(byte[] pcm) {
        return MESSAGE_NOT_CONFIGURED;
    }
}
