package com.localmind.trade.order;

import com.localmind.trade.order.service.OrderNoGenerator;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TR-18：订单号生成规则与唯一性。
 */
class OrderNoGeneratorTest {

    private final OrderNoGenerator generator = new OrderNoGenerator();

    @Test
    void nextShouldBeUniqueAcrossOneThousandCalls() {
        Set<String> orderNos = new HashSet<>();

        for (int i = 0; i < 1000; i++) {
            orderNos.add(generator.next());
        }

        assertThat(orderNos).hasSize(1000);
    }

    @Test
    void nextShouldMatchFixedFormat() {
        assertThat(generator.next()).matches("^LM\\d{20}$");
    }

    @Test
    void nextShouldAlwaysBeTwentyTwoCharactersLong() {
        for (int i = 0; i < 100; i++) {
            assertThat(generator.next()).hasSize(22);
        }
    }
}
