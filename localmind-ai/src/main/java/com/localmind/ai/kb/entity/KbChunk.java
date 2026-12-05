package com.localmind.ai.kb.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 知识库分块：检索的最小单元，parentId 支持父子块（小块检索、大块入上下文）。
 */
@Getter
@Setter
@TableName("kb_chunk")
public class KbChunk extends BaseEntity {

    private Long documentId;

    private Long shopId;

    /** 父块 ID；null 表示顶级块。 */
    private Long parentId;

    /** 文档内顺序，从 0 开始。 */
    private Integer chunkIndex;

    private String content;

    private Integer tokenCount;

    /** 生效时间；null 表示不受时间约束。 */
    private LocalDateTime effectiveAt;

    /** PUBLIC/INTERNAL，用于按可见性过滤。 */
    private String visibility;
}
