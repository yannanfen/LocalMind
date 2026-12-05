package com.localmind.trade.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.localmind.trade.payment.entity.Payment;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PaymentMapper extends BaseMapper<Payment> {
}
