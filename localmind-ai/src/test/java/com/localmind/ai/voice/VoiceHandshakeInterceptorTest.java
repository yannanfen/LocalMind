package com.localmind.ai.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.localmind.common.security.JwtProperties;
import com.localmind.common.security.JwtService;
import com.localmind.common.security.LoginUser;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;

/**
 * 语音 WebSocket 握手鉴权测试：query token、Bearer 头、缺 token、坏 token。
 */
class VoiceHandshakeInterceptorTest {

    private JwtService jwtService;
    private VoiceHandshakeInterceptor interceptor;

    @BeforeEach
    void setUp() {
        JwtProperties properties = new JwtProperties();
        properties.setSecret("localmind-test-secret-0123456789-0123456789-0123456789");
        properties.setAccessTtl(Duration.ofHours(2));
        properties.setRefreshTtl(Duration.ofDays(7));
        properties.setIssuer("localmind");
        jwtService = new JwtService(properties);
        interceptor = new VoiceHandshakeInterceptor(jwtService);
    }

    @Test
    void acceptsQueryTokenAndStoresUserId() throws Exception {
        String token = jwtService.createAccessToken(new LoginUser(7L, "13700000001", "USER", "测试"));
        ServerHttpRequest request = request("ws://localhost/ws/voice?token=" + token, new HttpHeaders());
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        Map<String, Object> attributes = new HashMap<>();

        boolean accepted = interceptor.beforeHandshake(request, response, null, attributes);

        assertThat(accepted).isTrue();
        assertThat(attributes).containsEntry(VoiceHandshakeInterceptor.ATTR_USER_ID, 7L);
    }

    @Test
    void acceptsAuthorizationHeader() throws Exception {
        String token = jwtService.createAccessToken(new LoginUser(8L, "13700000002", "USER", "测试"));
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ServerHttpRequest request = request("ws://localhost/ws/voice", headers);

        Map<String, Object> attributes = new HashMap<>();
        boolean accepted = interceptor.beforeHandshake(request, mock(ServerHttpResponse.class), null, attributes);

        assertThat(accepted).isTrue();
        assertThat(attributes).containsEntry(VoiceHandshakeInterceptor.ATTR_USER_ID, 8L);
    }

    @Test
    void rejectsMissingTokenWith401() throws Exception {
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        ServerHttpRequest request = request("ws://localhost/ws/voice", new HttpHeaders());

        boolean accepted = interceptor.beforeHandshake(request, response, null, new HashMap<>());

        assertThat(accepted).isFalse();
        verify(response).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void rejectsInvalidTokenWith401() throws Exception {
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        ServerHttpRequest request = request("ws://localhost/ws/voice?token=bad-token", new HttpHeaders());

        boolean accepted = interceptor.beforeHandshake(request, response, null, new HashMap<>());

        assertThat(accepted).isFalse();
        verify(response).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    private ServerHttpRequest request(String uri, HttpHeaders headers) {
        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create(uri));
        when(request.getHeaders()).thenReturn(headers);
        return request;
    }
}
