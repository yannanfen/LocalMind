package com.localmind.ai.kb.storage;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * 知识库本地文件存储配置（AI-05）。
 *
 * <p>对应 {@code localmind.ai.kb.storage-dir}，默认 {@code data/kb}。单独建类而不是
 * 往 {@code AiProperties} 里加字段，避免改动已交付的配置类；两个
 * {@code @ConfigurationProperties} 前缀不冲突（{@code localmind.ai} 会忽略未知的 {@code kb} 节点）。
 *
 * <p>相对路径以进程工作目录为基准，启动时不需要提前创建目录，首次上传时由
 * {@link KbFileStorage} 递归创建。
 */
@Getter
@Setter
@Component
@Validated
@ConfigurationProperties(prefix = "localmind.ai.kb")
public class KbStorageProperties {

    /** 原始文档落盘目录，默认 data/kb。 */
    @NotBlank
    private String storageDir = "data/kb";
}
