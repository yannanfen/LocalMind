import { request } from './http'

import type { AdminMerchantQuery, EntityId, MerchantProfile, PageResult } from '@/types/api'

/**
 * 运营端商家审核列表。status：0 待审核，1 已通过，2 已驳回；缺省表示全部。
 */
export function fetchMerchants(
  query: AdminMerchantQuery = {}
): Promise<PageResult<MerchantProfile>> {
  return request<PageResult<MerchantProfile>>({
    url: '/admin/merchants',
    method: 'get',
    params: {
      status: typeof query.status === 'number' ? query.status : undefined,
      page: query.page ?? 1,
      size: query.size ?? 10
    }
  })
}

export function approveMerchant(merchantId: EntityId): Promise<void> {
  return request<void>({
    url: `/admin/merchants/${merchantId}/approve`,
    method: 'post'
  })
}

/** 驳回商家入驻申请，reason 必填且不超过 200 字（后端校验）。 */
export function rejectMerchant(merchantId: EntityId, reason: string): Promise<void> {
  return request<void>({
    url: `/admin/merchants/${merchantId}/reject`,
    method: 'post',
    data: { reason }
  })
}
