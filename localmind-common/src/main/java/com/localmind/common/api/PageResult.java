package com.localmind.common.api;

import com.baomidou.mybatisplus.core.metadata.IPage;

import java.util.List;
import java.util.function.Function;

/**
 * 统一分页返回，隔离 MyBatis-Plus 的 Page 类型，Controller 不直接暴露 ORM 对象。
 */
public record PageResult<T>(List<T> records, long total, long page, long size) {

    public static <E, T> PageResult<T> of(IPage<E> source, Function<E, T> mapper) {
        return new PageResult<>(
                source.getRecords().stream().map(mapper).toList(),
                source.getTotal(),
                source.getCurrent(),
                source.getSize());
    }

    public static <T> PageResult<T> of(IPage<T> source) {
        return new PageResult<>(source.getRecords(), source.getTotal(), source.getCurrent(), source.getSize());
    }
}
