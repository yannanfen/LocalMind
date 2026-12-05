package com.localmind.ai.rag;

import com.localmind.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 检索接口（AI-16）。
 *
 * <p>登录态由 Spring Security 的默认规则保证：本接口不在白名单内，命中
 * {@code anyRequest().authenticated()}，未登录请求由 JWT 过滤器链直接拒绝。
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiRetrievalController {

    private final RetrieverService retrieverService;

    public AiRetrievalController(RetrieverService retrieverService) {
        this.retrieverService = retrieverService;
    }

    /**
     * 执行检索。
     *
     * <p>{@code code=0} 只表示接口调用成功；是否拒答由返回体中的
     * {@code data.refused} 与 {@code data.refusalReason} 表达。
     *
     * @param request 查询与门店
     * @return 统一返回体包装的检索结果
     */
    @PostMapping("/retrieval")
    public ApiResponse<RetrievalResult> retrieve(@Valid @RequestBody RetrievalRequest request) {
        return ApiResponse.ok(retrieverService.retrieve(request.shopId(), request.query()));
    }

    /**
     * 检索入参。
     *
     * @param query  查询内容，必填且不能为空白
     * @param shopId 门店 ID，可选
     */
    public record RetrievalRequest(@NotBlank String query, Long shopId) {
    }
}
