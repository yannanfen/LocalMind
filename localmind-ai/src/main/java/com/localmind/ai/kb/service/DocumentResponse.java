package com.localmind.ai.kb.service;

import com.localmind.ai.kb.entity.KbDocument;

/**
 * 文档上传/列表返回体（AI-05）。
 *
 * <p>{@code size}/{@code contentType}/{@code ownerId} 由上传时的请求信息回填：
 * 当前 {@code kb_document} 表结构只有 shop_id/doc_type/title/file_path/status/chunk_count/error_msg，
 * 尚未包含这三列（本任务不允许改 schema.sql），因此它们只作为响应字段返回，不落库；
 * 待 DDL 补列后由 {@code KbDocumentService} 直接写入实体即可。
 *
 * @param id         文档 ID
 * @param shopId     归属店铺；未指定时为 0（未绑定店铺）
 * @param docType    文档类型，默认 FAQ
 * @param title      标题
 * @param filePath   服务端落盘路径
 * @param status     状态，新上传固定 PENDING
 * @param errorMsg   失败原因
 * @param chunkCount 已切块数，新上传为 0
 * @param size       原始文件字节数
 * @param contentType 原始文件 MIME 类型
 * @param ownerId    上传者用户 ID
 */
public record DocumentResponse(
        Long id,
        Long shopId,
        String docType,
        String title,
        String filePath,
        String status,
        String errorMsg,
        Integer chunkCount,
        Long size,
        String contentType,
        Long ownerId) {

    /**
     * 由实体与上传元信息组装响应。
     */
    public static DocumentResponse from(KbDocument document, Long size, String contentType, Long ownerId) {
        return new DocumentResponse(
                document.getId(),
                document.getShopId(),
                document.getDocType(),
                document.getTitle(),
                document.getFilePath(),
                document.getStatus(),
                document.getErrorMsg(),
                document.getChunkCount(),
                size,
                contentType,
                ownerId);
    }
}
