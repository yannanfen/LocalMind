package com.localmind.trade.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.trade.product.entity.Product;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ProductMapper extends BaseMapper<Product> {

    /**
     * 条件扣减库存：只有库存足够且在售时才会更新，返回 0 表示扣减失败。
     *
     * <p>单条 UPDATE 在 InnoDB 下对目标行加排他锁，{@code stock >= quantity} 与减库存
     * 在同一语句内完成，天然避免超卖；不使用先查后改。
     *
     * @param productId 商品 ID
     * @param quantity  扣减数量
     * @return 影响行数，0 表示库存不足或商品已下架
     */
    @Update("UPDATE product SET stock = stock - #{quantity}, version = version + 1 "
            + "WHERE id = #{productId} AND stock >= #{quantity} AND status = 1")
    int deductStock(@Param("productId") Long productId, @Param("quantity") int quantity);

    /**
     * 回补库存（取消订单时使用），不校验在售状态：商品下架后仍应把库存还回去。
     *
     * @param productId 商品 ID
     * @param quantity  回补数量
     * @return 影响行数，0 表示商品不存在
     */
    @Update("UPDATE product SET stock = stock + #{quantity}, version = version + 1 "
            + "WHERE id = #{productId}")
    int restoreStock(@Param("productId") Long productId, @Param("quantity") int quantity);
}
