import { request } from './http'

import type { EntityId, PageResult, Shop, ShopQuery } from '@/types/api'

export function fetchShops(query: ShopQuery = {}): Promise<PageResult<Shop>> {
  return request<PageResult<Shop>>({
    url: '/shops',
    method: 'get',
    params: {
      category: query.category || undefined,
      page: query.page ?? 1,
      size: query.size ?? 10
    }
  })
}

export function fetchShopDetail(shopId: EntityId): Promise<Shop> {
  return request<Shop>({
    url: `/shops/${shopId}`,
    method: 'get'
  })
}
