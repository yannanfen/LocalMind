package com.localmind.ai.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.localmind.ai.config.AiProperties;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link VoiceWebSocketHandler} 单元测试（AI-32）。
 *
 * <p>不启动 Spring 容器：用 Mockito 模拟 {@link WebSocketSession}，断言回包 JSON、
 * 音频累积、超限关闭与未启用降级。全部离线。
 */
@ExtendWith(MockitoExtension.class)
class VoiceWebSocketHandlerTest {

    private static final String SESSION_ID = "voice-session-1";

    @Mock
    private WebSocketSession session;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AiProperties properties;
    private final AtomicReference<byte[]> asrInput = new AtomicReference<>();

    @BeforeEach
    void setUp() {
        properties = new AiProperties();
        properties.getVoice().setEnabled(true);
        lenient().when(session.getId()).thenReturn(SESSION_ID);
        lenient().when(session.isOpen()).thenReturn(true);
        // 握手拦截器通过后会把 userId 写进 attributes；Handler 只信任这个来源
        lenient().when(session.getAttributes())
                .thenReturn(new HashMap<String, Object>(Map.of(VoiceHandshakeInterceptor.ATTR_USER_ID, 1L)));
    }

    private VoiceWebSocketHandler handler(String transcript) {
        AsrClient asrClient = pcm -> {
            asrInput.set(pcm);
            return transcript;
        };
        TtsClient ttsClient = text -> ("AUDIO:" + text).getBytes(StandardCharsets.UTF_8);
        return new VoiceWebSocketHandler(asrClient, ttsClient, properties, objectMapper);
    }

    @Test
    void accumulatesBinaryAudioAndReturnsTranscriptOnStop() throws Exception {
        VoiceWebSocketHandler handler = handler("你好，我要退货");
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new BinaryMessage(new byte[] {1, 2, 3}));
        handler.handleMessage(session, new BinaryMessage(new byte[] {4, 5}));
        handler.handleMessage(session, new TextMessage("{\"type\":\"stop\"}"));

        assertThat(asrInput.get()).containsExactly(new byte[] {1, 2, 3, 4, 5});
        TextMessage reply = captureSingleTextMessage();
        JsonNode json = objectMapper.readTree(reply.getPayload());
        assertThat(json.path("type").asText()).isEqualTo("transcript");
        assertThat(json.path("text").asText()).isEqualTo("你好，我要退货");
    }

    @Test
    void rejectsOversizedAudioAndClosesSession() throws Exception {
        VoiceWebSocketHandler handler = handler("不会走到识别");
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new BinaryMessage(new byte[VoiceWebSocketHandler.MAX_AUDIO_BYTES + 1]));

        TextMessage reply = captureSingleTextMessage();
        JsonNode json = objectMapper.readTree(reply.getPayload());
        assertThat(json.path("type").asText()).isEqualTo("error");
        assertThat(json.path("message").asText()).isEqualTo(VoiceWebSocketHandler.MESSAGE_TOO_LARGE);
        assertThat(asrInput.get()).isNull();

        ArgumentCaptor<CloseStatus> status = ArgumentCaptor.forClass(CloseStatus.class);
        verify(session).close(status.capture());
        assertThat(status.getValue().getCode()).isEqualTo(1009);
    }

    @Test
    void returnsErrorForEveryMessageWhenVoiceDisabled() throws Exception {
        properties.getVoice().setEnabled(false);
        VoiceWebSocketHandler handler = handler("不应识别");
        handler.afterConnectionEstablished(session);

        handler.handleMessage(session, new BinaryMessage(new byte[] {1, 2}));
        handler.handleMessage(session, new TextMessage("{\"type\":\"stop\"}"));
        handler.handleMessage(session, new TextMessage("{\"type\":\"tts\",\"text\":\"你好\"}"));

        ArgumentCaptor<WebSocketMessage<?>> captor = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(session, times(3)).sendMessage(captor.capture());
        for (WebSocketMessage<?> message : captor.getAllValues()) {
            JsonNode json = objectMapper.readTree(((TextMessage) message).getPayload());
            assertThat(json.path("type").asText()).isEqualTo("error");
            assertThat(json.path("message").asText()).isEqualTo(VoiceWebSocketHandler.MESSAGE_DISABLED);
        }
        assertThat(asrInput.get()).isNull();
    }

    @Test
    void closesSessionWhenHandshakeAttributesMissing() throws Exception {
        // 模拟拦截器未写入 userId（例如被误删注册）：Handler 必须立刻以 1008 关闭连接
        when(session.getAttributes()).thenReturn(Map.of());
        VoiceWebSocketHandler handler = handler("不应识别");

        handler.afterConnectionEstablished(session);

        ArgumentCaptor<CloseStatus> status = ArgumentCaptor.forClass(CloseStatus.class);
        verify(session).close(status.capture());
        assertThat(status.getValue().getCode()).isEqualTo(1008);
    }

    @Test
    void returnsErrorForUnknownMessageType() throws Exception {
        VoiceWebSocketHandler handler = handler("不应识别");

        handler.handleMessage(session, new TextMessage("{\"type\":\"ping\"}"));

        JsonNode json = objectMapper.readTree(captureSingleTextMessage().getPayload());
        assertThat(json.path("type").asText()).isEqualTo("error");
        assertThat(json.path("message").asText()).isEqualTo(VoiceWebSocketHandler.MESSAGE_UNKNOWN_TYPE);
    }

    @Test
    void returnsErrorForMalformedJson() throws Exception {
        VoiceWebSocketHandler handler = handler("不应识别");

        handler.handleMessage(session, new TextMessage("not-json"));

        JsonNode json = objectMapper.readTree(captureSingleTextMessage().getPayload());
        assertThat(json.path("type").asText()).isEqualTo("error");
        assertThat(json.path("message").asText()).isEqualTo(VoiceWebSocketHandler.MESSAGE_BAD_JSON);
    }

    @Test
    void synthesizesTextIntoBinaryReply() throws Exception {
        VoiceWebSocketHandler handler = handler("不应识别");

        handler.handleMessage(session, new TextMessage("{\"type\":\"tts\",\"text\":\"欢迎光临\"}"));

        ArgumentCaptor<WebSocketMessage<?>> captor = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(session).sendMessage(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(BinaryMessage.class);
        BinaryMessage binary = (BinaryMessage) captor.getValue();
        byte[] payload = new byte[binary.getPayload().remaining()];
        binary.getPayload().get(payload);
        assertThat(new String(payload, StandardCharsets.UTF_8)).isEqualTo("AUDIO:欢迎光临");
    }

    @Test
    void rejectsBlankTtsText() throws Exception {
        VoiceWebSocketHandler handler = handler("不应识别");

        handler.handleMessage(session, new TextMessage("{\"type\":\"tts\",\"text\":\"  \"}"));

        JsonNode json = objectMapper.readTree(captureSingleTextMessage().getPayload());
        assertThat(json.path("type").asText()).isEqualTo("error");
        assertThat(json.path("message").asText()).isEqualTo(VoiceWebSocketHandler.MESSAGE_EMPTY_TEXT);
    }

    @Test
    void doesNotSendWhenSessionClosed() throws Exception {
        when(session.isOpen()).thenReturn(false);
        VoiceWebSocketHandler handler = handler("你好");

        handler.handleMessage(session, new TextMessage("{\"type\":\"stop\"}"));

        verify(session, never()).sendMessage(any());
    }

    private TextMessage captureSingleTextMessage() throws Exception {
        ArgumentCaptor<WebSocketMessage<?>> captor = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(session).sendMessage(captor.capture());
        assertThat(captor.getValue()).isInstanceOf(TextMessage.class);
        return (TextMessage) captor.getValue();
    }
}
