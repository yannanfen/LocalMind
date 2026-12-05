package com.localmind.common.trace;

/**
 * 请求级 traceId 上下文。Web 层由 {@link TraceFilter} 写入，非 Web 场景（定时任务、MQ 消费）可手动设置。
 */
public final class TraceContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TraceContext() {
    }

    public static void set(String traceId) {
        CURRENT.set(traceId);
    }

    public static String get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
