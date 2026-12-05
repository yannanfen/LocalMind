package com.localmind.ai.rag;

import com.localmind.ai.kb.retrieval.ScoredChunk;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 检索接口的轻量单元测试：不走 MVC，直接 new 控制器并 mock 编排服务，
 * 验证返回体包装与异常透传（参数校验注解仍由运行时生效）。
 */
class AiRetrievalControllerTest {

    private RetrieverService retrieverService;
    private AiRetrievalController controller;

    @BeforeEach
    void setUp() {
        retrieverService = mock(RetrieverService.class);
        controller = new AiRetrievalController(retrieverService);
    }

    /**
     * 正常调用返回 code=0，data 为编排服务产出的检索结果。
     */
    @Test
    void shouldReturnOkResponseWrappingRetrievalResult() {
        ScoredChunk chunk = new ScoredChunk(1L, 10L, 5L, "退款政策", "退款需在 7 天内申请",
                0, 0.9, ScoredChunk.SOURCE_RRF);
        RetrievalResult result = new RetrievalResult(
                List.of(chunk),
                List.of(new Citation(1L, 10L, "退款政策", "退款需在 7 天内申请", ScoredChunk.SOURCE_RRF)),
                false, null);
        when(retrieverService.retrieve(5L, "如何退款")).thenReturn(result);

        ApiResponse<RetrievalResult> response =
                controller.retrieve(new AiRetrievalController.RetrievalRequest("如何退款", 5L));

        assertThat(response.getCode()).isZero();
        assertThat(response.getData()).isSameAs(result);
        verify(retrieverService).retrieve(5L, "如何退款");
    }

    /**
     * 空白查询由编排服务抛 BizException，控制器不吞异常，交由全局异常处理器转 400。
     */
    @Test
    void shouldPropagateBizExceptionForBlankQuery() {
        when(retrieverService.retrieve(null, "   "))
                .thenThrow(new BizException(ErrorCode.PARAM_INVALID, "查询内容不能为空"));

        assertThatThrownBy(() ->
                controller.retrieve(new AiRetrievalController.RetrievalRequest("   ", null)))
                .isInstanceOf(BizException.class)
                .hasMessage("查询内容不能为空")
                .satisfies(ex -> assertThat(((BizException) ex).getErrorCode())
                        .isEqualTo(ErrorCode.PARAM_INVALID));
    }
}
