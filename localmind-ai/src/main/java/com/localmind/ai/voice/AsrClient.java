package com.localmind.ai.voice;

/**
 * 语音识别（ASR）适配端口（AI-33）。
 *
 * <p>P1 阶段只约定“整段 PCM 进、文本出”，真实的流式识别、VAD 与打断取消
 * 由后续实现自行处理；语音未配置时由 {@link NoopAsrClient} 降级。
 */
@FunctionalInterface
public interface AsrClient {

    /**
     * 识别一段 16k/16bit 单声道 PCM。
     *
     * @param pcm 音频字节，允许为空
     * @return 识别文本；无结果时返回空串，不应返回 {@code null}
     */
    String transcribe(byte[] pcm);
}
