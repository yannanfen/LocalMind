package com.localmind.ai.kb.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.localmind.common.mybatis.BaseEntity;
import lombok.Getter;
import lombok.Setter;

/**
 * 知识库文档：一份原始资料对应一条记录，解析/切分/向量化状态都落在这里。
 */
@Getter
@Setter
@TableName("kb_document")
public class KbDocument extends BaseEntity {

    private Long shopId;

    /** FAQ/PRODUCT/POLICY/ORDER_RULE 等，见文档导入任务。 */
    private String docType;

    private String title;

    /** 原始文件路径或对象存储 key。 */
    private String filePath;

    /** 文件字节数。 */
    private Long size;

    /** 原始 MIME。 */
    private String contentType;

    /** 上传人（商家用户 id）。 */
    private Long ownerId;

    /** PENDING/PARSING/INDEXING/READY/FAILED。 */
    private String status;

    private String errorMsg;

    private Integer chunkCount;
}
