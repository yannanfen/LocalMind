package com.localmind.bootstrap.web;

import com.localmind.common.api.ApiResponse;
import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.MethodParameter;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;

import java.lang.reflect.Method;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-COMMON-08：全局异常出口的 HTTP 状态与响应体映射。
 *
 * <p>本用例放在 bootstrap 模块而不是 common：{@link GlobalExceptionHandler} 属于 Web 装配层，
 * common 不依赖 bootstrap（否则会形成模块反向依赖），因此跟随被测类所在模块。
 *
 * <p>纯单元测试，直接 new handler 并调用方法，不启动 Spring 容器。
 */
class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @ParameterizedTest(name = "{0} -> HTTP {1}")
    @MethodSource("bizCases")
    void bizExceptionShouldMapErrorCodeToHttpStatusAndKeepBody(ErrorCode errorCode, int expectedStatus) {
        ResponseEntity<ApiResponse<Void>> response =
                handler.handleBiz(new BizException(errorCode, "业务拒绝"));

        assertThat(response.getStatusCode().value()).isEqualTo(expectedStatus);
        assertThat(response.getBody()).isNotNull();
        // 响应体沿用业务错误码，且 message 是业务异常自身的文案（可展示给前端）
        assertThat(response.getBody().getCode()).isEqualTo(errorCode.getCode());
        assertThat(response.getBody().getMessage()).isEqualTo("业务拒绝");
    }

    @Test
    void validationExceptionShouldReturnBadRequestWithFieldDetails() throws Exception {
        BeanPropertyBindingResult binding =
                new BeanPropertyBindingResult(new CreateOrderBody(), "createOrderRequest");
        binding.rejectValue("shopId", "NotNull", "店铺 ID 不能为空");
        binding.rejectValue("items", "NotEmpty", "订单商品不能为空");

        ResponseEntity<ApiResponse<Void>> response =
                handler.handleValidation(new MethodArgumentNotValidException(bodyParameter(), binding));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.PARAM_INVALID.getCode());
        assertThat(response.getBody().getMessage())
                .contains("shopId", "店铺 ID 不能为空", "items", "订单商品不能为空");
    }

    @Test
    void unknownExceptionShouldReturnInternalErrorWithoutLeakingMessage() {
        // 模拟底层异常里常见的敏感信息（连接串/口令），确认不会被回显
        ResponseEntity<ApiResponse<Void>> response = handler.handleUnknown(
                new IllegalStateException("jdbc:mysql://secret-host/db password=hunter2"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.INTERNAL.getCode());
        assertThat(response.getBody().getMessage()).isEqualTo(ErrorCode.INTERNAL.getMessage());
        assertThat(response.getBody().getMessage())
                .doesNotContain("jdbc", "secret-host", "hunter2", "IllegalStateException");
    }

    private static Stream<Arguments> bizCases() {
        return Stream.of(
                Arguments.of(ErrorCode.PARAM_INVALID, 400),
                Arguments.of(ErrorCode.UNAUTHORIZED, 401),
                Arguments.of(ErrorCode.FORBIDDEN, 403),
                Arguments.of(ErrorCode.NOT_FOUND, 404),
                Arguments.of(ErrorCode.CONFLICT, 409),
                Arguments.of(ErrorCode.TOO_MANY_REQUESTS, 429),
                Arguments.of(ErrorCode.INTERNAL, 500));
    }

    /**
     * 构造一个带 {@code Object} 参数的 {@link MethodParameter}，仅用于实例化
     * {@link MethodArgumentNotValidException}；handler 只读取 {@code BindingResult}。
     */
    private static MethodParameter bodyParameter() throws NoSuchMethodException {
        Method method = GlobalExceptionHandlerTest.class.getDeclaredMethod("sampleBody", Object.class);
        return new MethodParameter(method, 0);
    }

    @SuppressWarnings("unused")
    private void sampleBody(Object body) {
        // 占位方法，不需要实现
    }

    /** 只为 {@code rejectValue} 提供可读属性，模拟下单请求体。 */
    static class CreateOrderBody {

        private Long shopId;

        private java.util.List<Long> items;

        public Long getShopId() {
            return shopId;
        }

        public void setShopId(Long shopId) {
            this.shopId = shopId;
        }

        public java.util.List<Long> getItems() {
            return items;
        }

        public void setItems(java.util.List<Long> items) {
            this.items = items;
        }
    }
}
