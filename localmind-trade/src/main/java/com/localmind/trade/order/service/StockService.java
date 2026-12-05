package com.localmind.trade.order.service;

import com.localmind.common.exception.BizException;
import com.localmind.common.exception.ErrorCode;
import com.localmind.trade.order.dto.StockLine;
import com.localmind.trade.product.mapper.ProductMapper;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;

/**
 * 下单库存扣减。按 {@code productId} 升序逐条执行条件 UPDATE，保证多商品订单在并发下
 * 以相同顺序加锁，避免死锁；任一商品扣减失败立即抛 {@code CONFLICT("商品库存不足")}。
 *
 * <p>回滚依赖调用方的事务：本类不自行开事务，前序已扣减的行由外层
 * {@code @Transactional} 统回滚。因此本方法必须运行在事务中，单独调用时已扣的行不会自动恢复。
 */
@Service
public class StockService {

    private static final Comparator<StockLine> BY_PRODUCT_ID =
            Comparator.comparing(StockLine::productId);

    private final ProductMapper productMapper;

    public StockService(ProductMapper productMapper) {
        this.productMapper = productMapper;
    }

    /**
     * 扣减订单中所有商品的库存。
     *
     * @param lines 商品与数量，不能为空
     * @throws BizException {@code PARAM_INVALID} 入参为空或数量小于 1；
     *                      {@code CONFLICT} 任一商品库存不足或已下架
     */
    public void deduct(List<StockLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "订单商品不能为空");
        }
        // 先整体校验再写库：避免部分行已扣减后才发现非法数量
        for (StockLine line : lines) {
            if (line == null || line.productId() == null) {
                throw new BizException(ErrorCode.PARAM_INVALID, "商品 ID 不能为空");
            }
            if (line.quantity() < 1) {
                throw new BizException(ErrorCode.PARAM_INVALID, "购买数量必须大于 0");
            }
        }
        List<StockLine> sorted = lines.stream().sorted(BY_PRODUCT_ID).toList();
        for (StockLine line : sorted) {
            int rows = productMapper.deductStock(line.productId(), line.quantity());
            if (rows == 0) {
                throw new BizException(ErrorCode.CONFLICT, "商品库存不足");
            }
        }
    }
}
