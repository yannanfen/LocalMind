package com.localmind.ai.kb.controller;

import com.localmind.ai.kb.service.DocumentResponse;
import com.localmind.ai.kb.service.KbDocumentService;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.security.SecurityUtils;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 商家知识库文档接口（AI-05）。
 *
 * <p>上传需要登录态：Controller 从 {@link SecurityUtils#currentUserId()} 取当前用户 ID，
 * 传给服务层做归属校验；文件类型/大小校验在服务层完成，避免绕过接口直接调用时失效。
 */
@RestController
@RequestMapping("/api/v1/merchant/kb")
public class KbDocumentController {

    private final KbDocumentService documentService;

    public KbDocumentController(KbDocumentService documentService) {
        this.documentService = documentService;
    }

    /**
     * 上传文档。
     *
     * @param file    文件，支持 pdf/docx/md/txt，≤20MB
     * @param title   标题，可选，默认取原始文件名
     * @param shopId  店铺 ID，可选；为空表示未绑定店铺
     * @param docType 文档类型，可选，默认 FAQ
     * @return 新文档信息
     */
    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<DocumentResponse> upload(@RequestParam("file") MultipartFile file,
                                                @RequestParam(value = "title", required = false) String title,
                                                @RequestParam(value = "shopId", required = false) Long shopId,
                                                @RequestParam(value = "docType", required = false) String docType) {
        return ApiResponse.ok(documentService.uploadAndProcess(SecurityUtils.currentUserId(), shopId, file, title, docType));
    }
}
