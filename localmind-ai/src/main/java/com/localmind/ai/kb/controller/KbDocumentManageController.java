package com.localmind.ai.kb.controller;

import com.localmind.ai.kb.service.DocumentResponse;
import com.localmind.ai.kb.service.KbDocumentManageService;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家知识库文档管理接口（AI-11）：列表 / 删除 / 重建索引。
 *
 * <p>与 {@link KbDocumentController} 的上传接口互补：上传走 {@code POST /api/v1/merchant/kb/documents}，
 * 本类挂在 {@code /api/v1/merchant/kb/documents} 下提供查询与维护动作，两者无路径冲突。
 *
 * <p>登录态由全局安全链保证（未登录 401），Controller 只负责取当前用户 ID 并向下传，
 * 归属校验与业务异常统一由服务层抛出，交给全局异常处理器转成 {@link ApiResponse}。
 */
@RestController
@RequestMapping("/api/v1/merchant/kb/documents")
public class KbDocumentManageController {

    private final KbDocumentManageService manageService;

    public KbDocumentManageController(KbDocumentManageService manageService) {
        this.manageService = manageService;
    }

    /**
     * 分页查询当前用户的文档列表，按 ID 倒序。
     *
     * @param page   页码，默认 1
     * @param size   每页条数，默认 20，上限 100
     * @param status 可选状态过滤：PENDING/PARSING/INDEXING/READY/FAILED
     */
    @GetMapping
    public ApiResponse<PageResult<DocumentResponse>> list(@RequestParam(value = "page", defaultValue = "1") long page,
                                                          @RequestParam(value = "size", defaultValue = "20") long size,
                                                          @RequestParam(value = "status", required = false) String status) {
        return ApiResponse.ok(manageService.listDocuments(SecurityUtils.currentUserId(), page, size, status));
    }

    /**
     * 删除文档（同时清理分块、向量索引与落盘文件）。
     *
     * @param id 文档 ID
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable("id") Long id) {
        manageService.deleteDocument(id, SecurityUtils.currentUserId());
        return ApiResponse.ok();
    }

    /**
     * 重建索引：状态重置为 PENDING 后异步重新解析，返回 202 表示已受理。
     *
     * @param id 文档 ID
     */
    @PostMapping("/{id}/reindex")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Void> reindex(@PathVariable("id") Long id) {
        manageService.reindex(id, SecurityUtils.currentUserId());
        return ApiResponse.ok();
    }
}
