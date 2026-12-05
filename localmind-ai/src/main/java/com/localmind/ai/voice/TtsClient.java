package com.localmind.ai.voice;

/**
 * 语音合成（TTS）适配端口（AI-33）。
 *
 * <p>P1 阶段只约定“整段文本进、音频字节出”；语音未配置时由
 * {@link NoopTtsClient} 返回空字节，调用方按“合成失败”降级。
 */
@FunctionalInterface
public interface TtsClient {

    /**
     * 把文本合成为音频。
     *
     * @param text 待合成文本，允许为空
     * @return 音频字节；未配置或合成失败时返回空数组，不应返回 {@code null}
     */
    byte[] synthesize(String text);
}
