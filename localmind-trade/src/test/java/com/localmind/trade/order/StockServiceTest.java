package com.localmind.trade.order;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.dto.StockLine;
import com.localmind.trade.order.service.StockService;
import com.localmind.trade.product.mapper.ProductMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * TR-19：库存条件扣减的服务层行为（排序、失败即停、参数校验）。
 */
@ExtendWith(MockitoExtension.class)
class StockServiceTest {

    @Mock
    private ProductMapper productMapper;

    @InjectMocks
    private StockService stockService;

    @Test
    void deductShouldCallMapperInAscendingProductIdOrder() {
        when(productMapper.deductStock(anyLong(), anyInt())).thenReturn(1);

        stockService.deduct(List.of(
                new StockLine(30L, 1),
                new StockLine(10L, 2),
                new StockLine(20L, 3)));

        InOrder inOrder = inOrder(productMapper);
        inOrder.verify(productMapper).deductStock(10L, 2);
        inOrder.verify(productMapper).deductStock(20L, 3);
        inOrder.verify(productMapper).deductStock(30L, 1);
    }

    @Test
    void deductShouldThrowConflictAndStopWhenAnyLineAffectsZeroRows() {
        when(productMapper.deductStock(10L, 1)).thenReturn(1);
        when(productMapper.deductStock(20L, 1)).thenReturn(0);

        List<StockLine> lines = List.of(
                new StockLine(10L, 1),
                new StockLine(20L, 1),
                new StockLine(30L, 1));

        assertThatThrownBy(() -> stockService.deduct(lines))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONFLICT);
                    assertThat(ex.getMessage()).isEqualTo("商品库存不足");
                });

        verify(productMapper, never()).deductStock(30L, 1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void deductShouldRejectNonPositiveQuantity(int quantity) {
        List<StockLine> lines = List.of(new StockLine(10L, quantity));

        assertThatThrownBy(() -> stockService.deduct(lines))
                .isInstanceOfSatisfying(BizException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(productMapper);
    }

    @Test
    void deductShouldRejectNullProductId() {
        List<StockLine> lines = List.of(new StockLine(null, 1));

        assertThatThrownBy(() -> stockService.deduct(lines))
                .isInstanceOfSatisfying(BizException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(productMapper);
    }

    @Test
    void deductShouldRejectEmptyLines() {
        assertThatThrownBy(() -> stockService.deduct(List.of()))
                .isInstanceOfSatisfying(BizException.class, ex ->
                        assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));

        verifyNoInteractions(productMapper);
    }
}
