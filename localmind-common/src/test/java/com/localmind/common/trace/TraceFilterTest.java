package com.localmind.common.trace;

import com.localmind.common.api.ApiResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-COMMON-01 / TC-COMMON-02：traceId 透传与非法请求头的纠正。
 *
 * <p>直接调用 {@link TraceFilter#doFilter}（{@code OncePerRequestFilter} 的公开入口），
 * 不启动 Spring 容器；{@code MockHttpServletRequest/Response} 由 spring-test 提供，
 * 不需要额外依赖。{@code doFilter} 内部会在 finally 中清理 MDC 与 {@link TraceContext}，
 * 用例结束时再兜底清理一次，避免断言失败时 ThreadLocal 污染后续用例。
 */
class TraceFilterTest {

    /** 满足 {@code [A-Za-z0-9-]{8,64}} 的合法 traceId。 */
    private static final String VALID_TRACE_ID = "12345678-abcd";

    private final TraceFilter filter = new TraceFilter();

    @AfterEach
    void clearTraceContext() {
        TraceContext.clear();
    }

    @Test
    void shouldPassThroughValidTraceIdToResponseHeaderAndApiResponse() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.addHeader(TraceFilter.HEADER, VALID_TRACE_ID);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<ApiResponse<String>> bodyInChain = new AtomicReference<>();

        // 在 chain 内构造返回体：模拟 Controller 在过滤器作用域内写响应
        filter.doFilter(request, response, (req, res) -> bodyInChain.set(ApiResponse.ok("pong")));

        assertThat(response.getHeader(TraceFilter.HEADER)).isEqualTo(VALID_TRACE_ID);
        assertThat(bodyInChain.get()).isNotNull();
        assertThat(bodyInChain.get().getCode()).isZero();
        assertThat(bodyInChain.get().getData()).isEqualTo("pong");
        // 响应头与 ApiResponse.traceId 必须是同一个值（前端据此串联日志）
        assertThat(bodyInChain.get().getTraceId()).isEqualTo(VALID_TRACE_ID);
        // 请求结束后 TraceContext 必须被清理，避免线程复用导致串号
        assertThat(TraceContext.get()).isNull();
    }

    @Test
    void shouldGenerateSixteenCharTraceIdWhenHeaderMissingOrInvalid() throws Exception {
        // 缺失
        assertGeneratedFor(null);
        // 过短
        assertGeneratedFor("a");
        // 含空格
        assertGeneratedFor("abc defgh");
        // 超过 64 位上限
        assertGeneratedFor("-".repeat(65));
    }

    /**
     * 断言非法/缺失的头会被替换成 16 位十六进制串，且 chain 内看到的也是这个生成值。
     */
    private void assertGeneratedFor(String headerValue) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        if (headerValue != null) {
            request.addHeader(TraceFilter.HEADER, headerValue);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> traceIdInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> traceIdInChain.set(TraceContext.get()));

        String generated = response.getHeader(TraceFilter.HEADER);
        assertThat(generated)
                .as("headerValue=%s", headerValue)
                .isNotNull()
                .matches("[0-9a-f]{16}")
                .isNotEqualTo(headerValue);
        assertThat(traceIdInChain.get()).isEqualTo(generated);
        assertThat(TraceContext.get()).isNull();
    }
}
