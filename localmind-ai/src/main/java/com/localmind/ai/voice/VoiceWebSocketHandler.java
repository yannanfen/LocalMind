package com.localmind.ai.voice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.config.AiProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;

/**
 * 语音 WebSocket 处理器（AI-32 / AI-33，P1 骨架）。
 *
 * <p>协议（{@code /ws/voice}）：
 * <ul>
 *   <li>二进制帧：一段 16k/16bit 单声道 PCM，累积到当前连接的缓冲区；</li>
 *   <li>文本 {@code {"type":"stop"}}：把已累积的 PCM 交给 {@link AsrClient}，
 *       识别结果以 {@code {"type":"transcript","text":"..."}} 返回；</li>
 *   <li>文本 {@code {"type":"tts","text":"..."}}：合成结果以二进制帧返回；</li>
 *   <li>未知类型统一回 {@code {"type":"error","message":"未知消息类型"}}。</li>
 * </ul>
 *
 * <p>保护策略：握手由 {@link VoiceHandshakeInterceptor} 校验 access token，用户身份只从
 * session attributes 读取；单连接音频上限 {@value #MAX_AUDIO_BYTES} 字节，超限先回错误再以
 * 1009（消息过大）关闭连接；{@code localmind.ai.voice.enabled=false} 时所有消息
 * 统一回“语音功能未启用”，不累积音频、不调用任何外部服务。
 *
 * <p>P1 骨架只做整段累积，不包含 VAD 断句与打断取消；这两项留给后续实现。
 */
@Component
public class VoiceWebSocketHandler extends BinaryWebSocketHandler {

    /** 单连接允许累积的最大音频字节数（2MB）。 */
    static final int MAX_AUDIO_BYTES = 2 * 1024 * 1024;

    static final String MESSAGE_DISABLED = "语音功能未启用";
    static final String MESSAGE_TOO_LARGE = "音频数据超过 2MB 限制";
    static final String MESSAGE_BAD_JSON = "消息格式不正确";
    static final String MESSAGE_UNKNOWN_TYPE = "未知消息类型";
    static final String MESSAGE_EMPTY_TEXT = "待合成文本不能为空";
    static final String MESSAGE_ASR_FAILED = "语音识别失败";
    static final String MESSAGE_TTS_FAILED = "语音合成失败";

    private static final Logger log = LoggerFactory.getLogger(VoiceWebSocketHandler.class);

    private final AsrClient asrClient;
    private final TtsClient ttsClient;
    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final Map<String, ByteArrayOutputStream> audioBuffers = new ConcurrentHashMap<>();

    public VoiceWebSocketHandler(AsrClient asrClient,
                                 TtsClient ttsClient,
                                 AiProperties properties,
                                 ObjectMapper objectMapper) {
        this.asrClient = asrClient;
        this.ttsClient = ttsClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // 用户身份只信任握手拦截器写入的 session attribute，绝不读 query 里的自报 userId。
        // 这里再兜底校验一次：即使拦截器被误删注册，未鉴权连接也会被立刻关闭。
        Object userId = session.getAttributes().get(VoiceHandshakeInterceptor.ATTR_USER_ID);
        if (!(userId instanceof Long)) {
            log.warn("语音连接缺少握手鉴权信息，拒绝建立会话，sessionId={}", session.getId());
            closeUnauthorized(session);
            return;
        }
        log.debug("语音连接已建立，sessionId={}，userId={}", session.getId(), userId);
        audioBuffers.put(session.getId(), new ByteArrayOutputStream());
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) throws IOException {
        if (!voiceEnabled()) {
            sendError(session, MESSAGE_DISABLED);
            return;
        }
        ByteBuffer payload = message.getPayload();
        byte[] bytes = new byte[payload.remaining()];
        payload.get(bytes);

        ByteArrayOutputStream buffer = audioBuffers.computeIfAbsent(
                session.getId(), id -> new ByteArrayOutputStream());
        boolean overflow;
        synchronized (buffer) {
            overflow = buffer.size() + bytes.length > MAX_AUDIO_BYTES;
            if (!overflow) {
                buffer.writeBytes(bytes);
            }
        }
        if (overflow) {
            audioBuffers.remove(session.getId());
            sendError(session, MESSAGE_TOO_LARGE);
            closeQuietly(session);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            if (!voiceEnabled()) {
                sendError(session, MESSAGE_DISABLED);
                return;
            }
            JsonNode node;
            try {
                node = objectMapper.readTree(message.getPayload());
            } catch (JsonProcessingException exception) {
                sendError(session, MESSAGE_BAD_JSON);
                return;
            }
            String type = node == null ? "" : node.path("type").asText("");
            switch (type) {
                case "stop" -> handleStop(session);
                case "tts" -> handleTts(session, node.path("text").asText(""));
                default -> sendError(session, MESSAGE_UNKNOWN_TYPE);
            }
        } catch (IOException exception) {
            log.warn("Voice websocket send failed: {}", exception.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        audioBuffers.remove(session.getId());
    }

    /**
     * 结束本轮录音：取走缓冲、调用 ASR、回 transcript。
     */
    private void handleStop(WebSocketSession session) throws IOException {
        ByteArrayOutputStream buffer = audioBuffers.remove(session.getId());
        byte[] pcm = new byte[0];
        if (buffer != null) {
            synchronized (buffer) {
                pcm = buffer.toByteArray();
            }
        }
        String transcript;
        try {
            transcript = asrClient.transcribe(pcm);
        } catch (RuntimeException exception) {
            log.warn("语音识别失败，sessionId={}", session.getId(), exception);
            sendError(session, MESSAGE_ASR_FAILED);
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "transcript");
        payload.put("text", transcript == null ? "" : transcript);
        sendText(session, objectMapper.writeValueAsString(payload));
    }

    /**
     * 合成文本：音频以二进制帧返回；空音频按合成失败处理。
     */
    private void handleTts(WebSocketSession session, String text) throws IOException {
        if (text == null || text.isBlank()) {
            sendError(session, MESSAGE_EMPTY_TEXT);
            return;
        }
        byte[] audio;
        try {
            audio = ttsClient.synthesize(text);
        } catch (RuntimeException exception) {
            log.warn("语音合成失败，sessionId={}", session.getId(), exception);
            sendError(session, MESSAGE_TTS_FAILED);
            return;
        }
        if (audio == null || audio.length == 0) {
            sendError(session, MESSAGE_TTS_FAILED);
            return;
        }
        send(session, new BinaryMessage(audio));
    }

    private boolean voiceEnabled() {
        return properties != null
                && properties.getVoice() != null
                && properties.getVoice().isEnabled();
    }

    private void sendError(WebSocketSession session, String message) throws IOException {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "error");
        payload.put("message", message);
        sendText(session, objectMapper.writeValueAsString(payload));
    }

    private void sendText(WebSocketSession session, String json) throws IOException {
        send(session, new TextMessage(json));
    }

    /**
     * WebSocketSession 不保证线程安全，同一连接的发送统一串行化。
     */
    private void send(WebSocketSession session, WebSocketMessage<?> message) throws IOException {
        synchronized (session) {
            if (session.isOpen()) {
                session.sendMessage(message);
            }
        }
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            session.close(new CloseStatus(1009, "payload too large"));
        } catch (IOException exception) {
            log.debug("关闭超限语音连接失败，sessionId={}", session.getId(), exception);
        }
    }

    /**
     * 关闭未通过握手鉴权的连接：1008（策略违规），提示客户端重新携带有效 token 连接。
     */
    private void closeUnauthorized(WebSocketSession session) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("unauthorized"));
        } catch (IOException exception) {
            log.debug("关闭未鉴权语音连接失败，sessionId={}", session.getId(), exception);
        }
    }
}
