package com.localmind.admin.merchant;

import com.localmind.admin.audit.AuditLogService;
import com.localmind.admin.audit.AuditSnapshots;
import com.localmind.common.api.ApiResponse;
import com.localmind.common.api.PageResult;
import com.localmind.common.security.SecurityUtils;
import com.localmind.trade.merchant.dto.MerchantRejectRequest;
import com.localmind.trade.merchant.dto.MerchantResponse;
import com.localmind.trade.merchant.entity.Merchant;
import com.localmind.trade.merchant.service.MerchantService;
import com.localmind.trade.support.TradeStatus;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 商家审核后台接口。
 *
 * <p>AD-05 起，通过/驳回都会追加一条审计日志（操作人取当前登录的管理员，前后快照为简单 JSON）。
 * 审计写入在业务操作成功之后进行，失败只记日志，不影响已经生效的审核结果。
 */
@PreAuthorize("hasRole('ADMIN')")
@RestController
@RequestMapping("/api/v1/admin/merchants")
public class AdminMerchantController {

    private static final String TARGET_MERCHANT = "MERCHANT";
    private static final String ACTION_APPROVE = "MERCHANT_APPROVE";
    private static final String ACTION_REJECT = "MERCHANT_REJECT";

    private final MerchantService merchantService;
    private final AuditLogService auditLogService;
    private final AuditSnapshots auditSnapshots;

    public AdminMerchantController(MerchantService merchantService,
                                   AuditLogService auditLogService,
                                   AuditSnapshots auditSnapshots) {
        this.merchantService = merchantService;
        this.auditLogService = auditLogService;
        this.auditSnapshots = auditSnapshots;
    }

    @GetMapping
    public ApiResponse<PageResult<MerchantResponse>> page(
            @RequestParam(required = false) Integer status,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "10") long size) {
        return ApiResponse.ok(merchantService.page(status, page, size));
    }

    @PostMapping("/{merchantId}/approve")
    public ApiResponse<Void> approve(@PathVariable Long merchantId) {
        Merchant before = merchantService.requireById(merchantId);
        merchantService.approve(merchantId);
        record(ACTION_APPROVE, merchantId,
                auditSnapshots.merchant(before.getStatus(), before.getRejectReason()),
                auditSnapshots.merchant(TradeStatus.MERCHANT_APPROVED, null));
        return ApiResponse.ok();
    }

    @PostMapping("/{merchantId}/reject")
    public ApiResponse<Void> reject(@PathVariable Long merchantId, @Valid @RequestBody MerchantRejectRequest request) {
        Merchant before = merchantService.requireById(merchantId);
        merchantService.reject(merchantId, request.reason());
        record(ACTION_REJECT, merchantId,
                auditSnapshots.merchant(before.getStatus(), before.getRejectReason()),
                auditSnapshots.merchant(TradeStatus.MERCHANT_REJECTED, request.reason()));
        return ApiResponse.ok();
    }

    /** 写审计：操作人取当前登录用户，目标统一是商家。 */
    private void record(String action, Long merchantId, String beforeJson, String afterJson) {
        auditLogService.record(SecurityUtils.currentUserId(), action, TARGET_MERCHANT, merchantId,
                beforeJson, afterJson);
    }
}
