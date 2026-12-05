package com.localmind.trade.cache;

/**
 * 缓存值载体：把业务值、空值标记与逻辑过期时间打包成同一个 JSON 文档写入 Redis（TR-39/TR-40）。
 *
 * <p>{@code expireAt} 是<b>逻辑</b>过期时间（epoch 毫秒），与 Redis 的物理 TTL 相互独立：
 * 物理 TTL 只负责最终清理，逻辑过期用于 stale-while-revalidate——读到过期值立即返回旧值，
 * 同时后台单飞刷新，避免缓存击穿时所有请求一起回源。
 *
 * <p>{@code nullValue} 标记“loader 返回过 null”，命中时直接返回 null，不再回源。
 * 没有这个标记就无法区分“缓存了 null”与“没缓存”，后者会导致每次请求都穿透。
 *
 * <p>Jackson 依赖无参构造 + getter/setter 反序列化，字段名即 JSON 属性名，不要随意改名，
 * 否则滚动发布期间旧实例写入的缓存会反序列化失败（当前实现按未命中降级处理）。
 */
public class CacheEnvelope {

    /** 业务值；{@code nullValue=true} 时为 null。 */
    private Object value;

    /** 是否为空值缓存。 */
    private boolean nullValue;

    /** 逻辑过期时间（epoch 毫秒）。 */
    private long expireAt;

    public CacheEnvelope() {
    }

    public CacheEnvelope(Object value, boolean nullValue, long expireAt) {
        this.value = value;
        this.nullValue = nullValue;
        this.expireAt = expireAt;
    }

    /**
     * 判断逻辑上是否已过期。
     *
     * <p>过期不等于“不可用”：调用方仍应优先返回 {@link #getValue()}，再决定是否异步刷新。
     */
    public boolean isLogicallyExpired(long nowMillis) {
        return expireAt <= nowMillis;
    }

    public Object getValue() {
        return value;
    }

    public void setValue(Object value) {
        this.value = value;
    }

    public boolean isNullValue() {
        return nullValue;
    }

    public void setNullValue(boolean nullValue) {
        this.nullValue = nullValue;
    }

    public long getExpireAt() {
        return expireAt;
    }

    public void setExpireAt(long expireAt) {
        this.expireAt = expireAt;
    }
}
