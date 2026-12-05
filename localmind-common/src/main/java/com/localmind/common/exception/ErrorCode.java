package com.localmind.common.exception;

/**
 * 业务错误码。HTTP 状态码由 Web 层映射，避免领域层依赖 Servlet API。
 */
public enum ErrorCode {

    PARAM_INVALID(40000, "参数不合法"),
    UNAUTHORIZED(40100, "未认证"),
    FORBIDDEN(40300, "无权限"),
    NOT_FOUND(40400, "资源不存在"),
    CONFLICT(40900, "状态冲突"),
    TOO_MANY_REQUESTS(42900, "请求过于频繁"),
    INTERNAL(50000, "服务器内部错误");

    private final int code;
    private final String message;

    ErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
