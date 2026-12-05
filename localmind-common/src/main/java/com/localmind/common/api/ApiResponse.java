package com.localmind.common.api;

import com.localmind.common.trace.TraceContext;

import java.io.Serializable;

/**
 * 统一返回体。{@code code=0} 表示成功，其余为业务错误码；{@code traceId} 用于串联日志。
 */
public final class ApiResponse<T> implements Serializable {

    private final int code;
    private final String message;
    private final T data;
    private final String traceId;

    public ApiResponse(int code, String message, T data, String traceId) {
        this.code = code;
        this.message = message;
        this.data = data;
        this.traceId = traceId;
    }

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data, TraceContext.get());
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "ok", null, TraceContext.get());
    }

    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, null, TraceContext.get());
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public T getData() {
        return data;
    }

    public String getTraceId() {
        return traceId;
    }
}
