package com.localmind.bootstrap.seed;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.List;

/**
 * v1.3.0 演示数据清单：内置真实商家公开信息与知识库语料索引。
 *
 * <p>清单位于 {@code classpath:demo/demo-data.json}，与 24 篇 Markdown 语料一起随应用发布。
 * 所有价格均为公开来源的参考价，来源链接统一记录在 {@code docs/DATA_SOURCES.md}。
 * 本类只负责读取与解析，不访问数据库。
 */
public final class DemoDataCatalog {

    public static final String RESOURCE = "demo/demo-data.json";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private DemoDataCatalog() {
    }

    /** 单个商品参考价。 */
    public record ProductSeed(String name, String description, BigDecimal price, Integer stock) {
        public ProductSeed {
            if (stock == null) {
                stock = 100;
            }
        }
    }

    /** 一篇内置知识库 Markdown 文档。 */
    public record DocSeed(String resource, String title, String docType) {
    }

    /** 一家店铺的种子：新商家带 merchantPhone/licenseNo；原有示例店只带 existingShopName 与 docs。 */
    public record ShopSeed(
            String key,
            String existingShopName,
            String merchantPhone,
            String merchantNickname,
            String licenseNo,
            String name,
            String category,
            String address,
            BigDecimal lat,
            BigDecimal lng,
            String businessHours,
            String avgPrice,
            String signatureDishes,
            String sourceUrl,
            String sourceCollectedAt,
            List<ProductSeed> products,
            List<DocSeed> docs) {
        public ShopSeed {
            products = products == null ? List.of() : List.copyOf(products);
            docs = docs == null ? List.of() : List.copyOf(docs);
        }

        public boolean existing() {
            return existingShopName != null && !existingShopName.isBlank();
        }
    }

    /** 平台通用知识库文档（shopId = 0）。 */
    public record PlatformDocSeed(String resource, String title, String docType) {
    }

    /** 清单根对象。 */
    public record Catalog(String collectedAt, List<ShopSeed> shops, List<PlatformDocSeed> platformDocs) {
        public Catalog {
            shops = shops == null ? List.of() : List.copyOf(shops);
            platformDocs = platformDocs == null ? List.of() : List.copyOf(platformDocs);
        }
    }

    /** 读取 classpath 中的演示数据清单；失败抛出 {@link IllegalStateException}，由调用方决定是否中断启动。 */
    public static Catalog load() {
        ClassPathResource resource = new ClassPathResource(RESOURCE);
        try (InputStream in = resource.getInputStream()) {
            return MAPPER.readValue(in, Catalog.class);
        } catch (IOException exception) {
            throw new IllegalStateException("读取演示数据清单失败：" + RESOURCE, exception);
        }
    }
}
