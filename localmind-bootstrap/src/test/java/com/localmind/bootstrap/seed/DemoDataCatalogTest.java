package com.localmind.bootstrap.seed;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * v1.3.0：内置演示数据清单与 24 篇知识库语料的自检（不依赖 Spring 上下文与数据库）。
 */
class DemoDataCatalogTest {

    private static final String COLLECTED_AT = "2026-12-23";

    @Test
    void shouldLoadFiveShopsWithFourNewOnesAndExpectedProductCounts() {
        DemoDataCatalog.Catalog catalog = DemoDataCatalog.load();

        assertThat(catalog.collectedAt()).isEqualTo(COLLECTED_AT);
        assertThat(catalog.shops()).hasSize(5);

        List<DemoDataCatalog.ShopSeed> fresh = catalog.shops().stream().filter(shop -> !shop.existing()).toList();
        assertThat(fresh).hasSize(4);
        assertThat(fresh).extracting(DemoDataCatalog.ShopSeed::key)
                .containsExactlyInAnyOrder("coffee", "zunbao", "lamian", "laojie");
        assertThat(fresh).extracting(DemoDataCatalog.ShopSeed::merchantPhone).doesNotHaveDuplicates();
        assertThat(fresh).allSatisfy(shop -> {
            assertThat(shop.merchantPhone()).matches("^1[3-9]\\d{9}$");
            assertThat(shop.licenseNo()).startsWith("DEMO-LM-");
            assertThat(shop.products()).hasSizeBetween(3, 6);
            assertThat(shop.businessHours()).isNotBlank();
            assertThat(shop.avgPrice()).isNotBlank();
            assertThat(shop.category()).isNotBlank();
            assertThat(shop.address()).isNotBlank();
            assertThat(shop.sourceUrl()).isNotBlank();
            assertThat(shop.sourceCollectedAt()).isEqualTo(COLLECTED_AT);
            assertThat(shop.products()).allSatisfy(product -> {
                assertThat(product.name()).isNotBlank();
                assertThat(product.description()).isNotBlank();
                assertThat(product.price()).isPositive();
                assertThat(product.stock()).isPositive();
            });
        });
        long totalNewProducts = fresh.stream().mapToLong(shop -> shop.products().size()).sum();
        assertThat(totalNewProducts).isEqualTo(14);

        DemoDataCatalog.ShopSeed existing = catalog.shops().stream().filter(DemoDataCatalog.ShopSeed::existing).findFirst().orElseThrow();
        assertThat(existing.existingShopName()).isEqualTo("阿香米线（厦门软件园店）");
        assertThat(existing.merchantPhone()).isNull();
        assertThat(existing.products()).isEmpty();
    }

    @Test
    void shouldReferenceTwentyFourExistingNonEmptyMarkdownDocumentsWithUniqueTitles() throws IOException {
        DemoDataCatalog.Catalog catalog = DemoDataCatalog.load();
        Set<String> titles = new HashSet<>();
        int count = 0;
        for (DemoDataCatalog.ShopSeed shop : catalog.shops()) {
            assertThat(shop.docs()).hasSize(4);
            for (DemoDataCatalog.DocSeed doc : shop.docs()) {
                assertThat(doc.resource()).startsWith("demo/kb/").endsWith(".md");
                assertThat(doc.title()).isNotBlank();
                assertThat(doc.docType()).isNotBlank();
                assertThat(titles.add(doc.title())).as("文档标题应唯一：%s", doc.title()).isTrue();
                assertResourceNonEmpty(doc.resource());
                count++;
            }
        }
        assertThat(catalog.platformDocs()).hasSize(4);
        for (DemoDataCatalog.PlatformDocSeed doc : catalog.platformDocs()) {
            assertThat(doc.resource()).startsWith("demo/kb/platform/").endsWith(".md");
            assertThat(titles.add(doc.title())).as("平台文档标题应唯一：%s", doc.title()).isTrue();
            assertResourceNonEmpty(doc.resource());
            count++;
        }
        assertThat(count).isEqualTo(24);
        assertThat(catalog.shops().stream().flatMap(shop -> shop.docs().stream()).map(DemoDataCatalog.DocSeed::resource))
                .doesNotHaveDuplicates();
    }

    @Test
    void productPricesShouldBePositiveAndStockDefaultsToHundred() {
        DemoDataCatalog.ProductSeed defaults = new DemoDataCatalog.ProductSeed("示例商品", "说明", new BigDecimal("9.90"), null);
        assertThat(defaults.stock()).isEqualTo(100);
        assertThat(defaults.price()).isEqualByComparingTo("9.90");
    }

    private static void assertResourceNonEmpty(String location) throws IOException {
        ClassPathResource resource = new ClassPathResource(location);
        assertThat(resource.exists()).as("语料应存在：%s", location).isTrue();
        try (InputStream in = resource.getInputStream()) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(text.trim()).as("语料不应为空：%s", location).isNotEmpty();
        }
    }
}
