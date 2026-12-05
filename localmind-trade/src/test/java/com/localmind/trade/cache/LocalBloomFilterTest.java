package com.localmind.trade.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * {@link LocalBloomFilter} 单元测试：位图是纯内存状态，不需要任何外部依赖。
 *
 * <p>误判率断言留了余量（默认 1M 位、100 个元素，理论误判率约 1e-4），
 * 只要求"未加入元素绝大多数不命中"，不把测试绑死在哈希的具体分布上。
 */
class LocalBloomFilterTest {

    @Test
    @DisplayName("已加入的 100 个元素零漏判")
    void addedElements_areAlwaysReportedAsPresent() {
        LocalBloomFilter filter = new LocalBloomFilter();

        List<String> added = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String value = "sku:" + i;
            added.add(value);
            filter.add(value);
        }

        assertThat(added).allSatisfy(value -> assertThat(filter.mightContain(value)).isTrue());
    }

    @Test
    @DisplayName("未加入的元素绝大多数不命中")
    void absentElements_areMostlyReportedAsAbsent() {
        LocalBloomFilter filter = new LocalBloomFilter();
        for (int i = 0; i < 100; i++) {
            filter.add("sku:" + i);
        }

        int falsePositives = 0;
        int probes = 1000;
        for (int i = 0; i < probes; i++) {
            if (filter.mightContain("absent:" + i)) {
                falsePositives++;
            }
        }

        assertThat(falsePositives).isLessThan(probes / 10);
    }

    @Test
    @DisplayName("clear 之后所有元素都不再命中")
    void clear_resetsAllBits() {
        LocalBloomFilter filter = new LocalBloomFilter();
        filter.add("sku:1");
        filter.add("shop:1");

        filter.clear();

        assertThat(filter.mightContain("sku:1")).isFalse();
        assertThat(filter.mightContain("shop:1")).isFalse();
        assertThat(filter.setBitCount()).isZero();
    }

    @Test
    @DisplayName("重复 add 同一个元素不会继续占用位图")
    void repeatedAdd_isIdempotent() {
        LocalBloomFilter filter = new LocalBloomFilter();

        filter.add("sku:1");
        int afterFirstAdd = filter.setBitCount();
        filter.add("sku:1");
        filter.add("sku:1");

        assertThat(afterFirstAdd).isPositive();
        assertThat(filter.setBitCount()).isEqualTo(afterFirstAdd);
        assertThat(filter.mightContain("sku:1")).isTrue();
    }

    @Test
    @DisplayName("null 值安全：add 忽略、查询返回 false")
    void nullValue_isTolerated() {
        LocalBloomFilter filter = new LocalBloomFilter();

        filter.add(null);

        assertThat(filter.setBitCount()).isZero();
        assertThat(filter.mightContain(null)).isFalse();
    }

    @Test
    @DisplayName("非法位数在构造时被拒绝")
    void invalidBitCount_isRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalBloomFilter(0));
        assertThatIllegalArgumentException().isThrownBy(() -> new LocalBloomFilter(-1024));
    }

    @Test
    @DisplayName("非 2 的幂的位数会向上取整，且功能正常")
    void nonPowerOfTwoBitCount_isRoundedUp() {
        LocalBloomFilter filter = new LocalBloomFilter(1000);

        filter.add("sku:42");

        assertThat(filter.mightContain("sku:42")).isTrue();
    }
}
