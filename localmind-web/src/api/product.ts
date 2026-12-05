import { request } from './http'

import type { EntityId, PageResult, Product, ProductQuery } from '@/types/api'

export function fetchShopProducts(
  shopId: EntityId,
  query: ProductQuery = {}
): Promise<PageResult<Product>> {
  return request<PageResult<Product>>({
    url: `/shops/${shopId}/products`,
    method: 'get',
    params: {
      page: query.page ?? 1,
      size: query.size ?? 20
    }
  })
}

export function fetchProductDetail(productId: EntityId): Promise<Product> {
  return request<Product>({
    url: `/products/${productId}`,
    method: 'get'
  })
}
