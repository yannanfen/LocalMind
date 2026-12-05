package com.localmind.trade.cache;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * 进程内布隆过滤器，用于商品/店铺详情等读多写少场景的缓存穿透防护（TR-40）。
 *
 * <p>刻意不依赖 Guava/Redis：位图放在本进程堆内（默认 1M 位 ≈ 4MB），
 * 由业务侧在预热/新增时 {@link #add(String)}，查询前用 {@link #mightContain(String)} 挡掉
 * 明确不存在的 key，避免“查不存在的数据 → 缓存不命中 → 每次都打 DB”。
 *
 * <p><b>语义</b>：只保证“已加入的一定命中”，未加入的<b>可能</b>误判为命中；
 * 因此它只能减少穿透，不能替代空值缓存。误判率随插入量增长，
 * 容量估算公式约为 {@code m = -n*ln(p)/(ln2)^2}，默认 1M 位在 10 万元素下误判率约 3%。
 *
 * <p>哈希采用双重哈希 {@code index = (h1 + i*h2) & mask}，位图长度向上取整到 2 的幂，
 * 用 {@link AtomicIntegerArray} 保证并发 add/clear/查询的可见性。
 *
 * <p><b>已知限制</b>：单机内存态，多实例之间不共享；应用重启后需要重新预热。
 */
@Component
public class LocalBloomFilter {

    /** 默认位图长度：2^20 位，约 4MB。 */
    static final int DEFAULT_BIT_COUNT = 1 << 20;

    /** 每个元素的探测次数。 */
    static final int HASH_COUNT = 3;

    /** 位图长度上限，避免 {@code size <<= 1} 溢出成负数。 */
    private static final int MAX_BIT_COUNT = 1 << 30;

    private final AtomicIntegerArray bits;

    private final int mask;

    public LocalBloomFilter() {
        this(DEFAULT_BIT_COUNT);
    }

    /**
     * @param bitCount 期望的位数，内部向上取整到 2 的幂；必须为正
     */
    public LocalBloomFilter(int bitCount) {
        if (bitCount <= 0 || bitCount > MAX_BIT_COUNT) {
            throw new IllegalArgumentException("布隆过滤器位数必须在 (0, 2^30] 范围内：" + bitCount);
        }
        int size = 1;
        while (size < bitCount) {
            size <<= 1;
        }
        this.bits = new AtomicIntegerArray(size);
        this.mask = size - 1;
    }

    /** 加入一个元素；{@code null} 直接忽略，避免污染位图。 */
    public void add(String value) {
        if (value == null) {
            return;
        }
        int h1 = value.hashCode();
        int h2 = h1 >>> 16;
        for (int i = 0; i < HASH_COUNT; i++) {
            bits.set((h1 + i * h2) & mask, 1);
        }
    }

    /**
     * 判断元素<b>可能</b>存在。
     *
     * @return {@code false} 表示一定不存在，可以直接拒绝请求；{@code true} 表示可能存在（含误判）
     */
    public boolean mightContain(String value) {
        if (value == null) {
            return false;
        }
        int h1 = value.hashCode();
        int h2 = h1 >>> 16;
        for (int i = 0; i < HASH_COUNT; i++) {
            if (bits.get((h1 + i * h2) & mask) == 0) {
                return false;
            }
        }
        return true;
    }

    /** 清空全部位；用于数据重建或测试。 */
    public void clear() {
        for (int i = 0; i < bits.length(); i++) {
            bits.set(i, 0);
        }
    }

    /** 当前置位数量，供容量观测与单测断言重复 add 的幂等性。 */
    int setBitCount() {
        int count = 0;
        for (int i = 0; i < bits.length(); i++) {
            count += bits.get(i);
        }
        return count;
    }
}
