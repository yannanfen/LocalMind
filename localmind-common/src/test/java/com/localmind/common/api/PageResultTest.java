package com.localmind.common.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TC-COMMON-07：{@link PageResult} 的分页字段映射。
 *
 * <p>用 MyBatis-Plus 的 {@link Page} 作为 {@code IPage} 实现，验证 page/size/total
 * 取自分页对象而不是记录条数（total 与 records.size() 故意不同）。
 */
class PageResultTest {

    @Test
    void ofShouldMapRecordsAndKeepPaginationMetadata() {
        Page<String> page = new Page<>(3, 5);
        page.setRecords(List.of("a", "b"));
        page.setTotal(12);

        PageResult<String> mapped = PageResult.of(page, String::toUpperCase);

        assertThat(mapped.records()).containsExactly("A", "B");
        assertThat(mapped.page()).isEqualTo(3);
        assertThat(mapped.size()).isEqualTo(5);
        assertThat(mapped.total()).isEqualTo(12);

        // 无 mapper 的重载：记录原样透传，分页元数据保持一致
        PageResult<String> identity = PageResult.of(page);
        assertThat(identity.records()).containsExactly("a", "b");
        assertThat(identity.page()).isEqualTo(3);
        assertThat(identity.size()).isEqualTo(5);
        assertThat(identity.total()).isEqualTo(12);
    }
}
