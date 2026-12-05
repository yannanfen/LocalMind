import { request } from './http'

import type {
  CouponTemplate,
  CouponTemplatePayload,
  EntityId,
  KbDocument,
  KbDocumentQuery,
  MerchantProductPayload,
  PageResult,
  Product,
  SeckillActivity,
  SeckillActivityPayload,
  Shop
} from '@/types/api'

/* ------------------------------ 店铺 ------------------------------ */

/** 当前商家名下的店铺（后端返回全量列表，无分页）。 */
export function fetchMyShops(): Promise<Shop[]> {
  return request<Shop[]>({
    url: '/merchant/shops',
    method: 'get'
  })
}

/** 切换店铺营业状态：open=true 营业，false 歇业。 */
export function updateShopStatus(shopId: EntityId, open: boolean): Promise<void> {
  return request<void>({
    url: `/merchant/shops/${shopId}/status`,
    method: 'post',
    params: { open }
  })
}

/* ------------------------------ 商品 ------------------------------ */

export function fetchMerchantProducts(
  shopId: EntityId,
  page = 1,
  size = 10
): Promise<PageResult<Product>> {
  return request<PageResult<Product>>({
    url: `/merchant/shops/${shopId}/products`,
    method: 'get',
    params: { page, size }
  })
}

export function createProduct(
  shopId: EntityId,
  payload: MerchantProductPayload
): Promise<Product> {
  return request<Product>({
    url: `/merchant/shops/${shopId}/products`,
    method: 'post',
    data: payload
  })
}

/** 编辑商品。后端用版本号做乐观锁，冲突时返回 HTTP 409。 */
export function updateProduct(
  productId: EntityId,
  payload: MerchantProductPayload
): Promise<Product> {
  return request<Product>({
    url: `/merchant/products/${productId}`,
    method: 'put',
    data: payload
  })
}

/** 上架/下架商品：on=true 上架。 */
export function updateProductStatus(productId: EntityId, on: boolean): Promise<void> {
  return request<void>({
    url: `/merchant/products/${productId}/status`,
    method: 'post',
    params: { on }
  })
}

/* ------------------------------ 优惠券 ------------------------------ */

export function fetchCouponTemplates(
  shopId: EntityId,
  page = 1,
  size = 10
): Promise<PageResult<CouponTemplate>> {
  return request<PageResult<CouponTemplate>>({
    url: '/merchant/coupons',
    method: 'get',
    params: { shopId, page, size }
  })
}

export function createCouponTemplate(
  payload: CouponTemplatePayload
): Promise<CouponTemplate> {
  return request<CouponTemplate>({
    url: '/merchant/coupons',
    method: 'post',
    data: payload
  })
}

/** 启用/停用券模板：enabled=true 启用。 */
export function updateCouponTemplateStatus(
  templateId: EntityId,
  enabled: boolean
): Promise<void> {
  return request<void>({
    url: `/merchant/coupons/${templateId}/status`,
    method: 'post',
    params: { enabled }
  })
}

/* ------------------------------ 秒杀 ------------------------------ */

/** 商家创建秒杀活动（后端目前只提供创建接口）。 */
export function createSeckillActivity(
  shopId: EntityId,
  payload: SeckillActivityPayload
): Promise<SeckillActivity> {
  return request<SeckillActivity>({
    url: `/merchant/shops/${shopId}/seckill-activities`,
    method: 'post',
    data: payload
  })
}

/**
 * 商家活动列表：后端没有商家侧查询接口，只能复用公开列表
 * `GET /api/v1/seckill/activities?shopId=...`。
 *
 * <p>该接口只返回「已上线且未结束」的活动，因此刚创建（未上线）的活动不会出现在这里。
 */
export function fetchMerchantSeckillActivities(
  shopId: EntityId,
  page = 1,
  size = 10
): Promise<PageResult<SeckillActivity>> {
  return request<PageResult<SeckillActivity>>({
    url: '/seckill/activities',
    method: 'get',
    params: { shopId, page, size }
  })
}

/* ------------------------------ 知识库 ------------------------------ */

export function fetchKbDocuments(
  query: KbDocumentQuery = {}
): Promise<PageResult<KbDocument>> {
  return request<PageResult<KbDocument>>({
    url: '/merchant/kb/documents',
    method: 'get',
    params: {
      page: query.page ?? 1,
      size: query.size ?? 10,
      status: query.status || undefined
    }
  })
}

/**
 * 上传知识库文档：multipart/form-data，文件字段名固定为 `file`。
 *
 * <p>不手动设置 Content-Type，交给浏览器/axios 生成带 boundary 的请求头。
 */
export function uploadKbDocument(
  file: File,
  options: { title?: string; shopId?: EntityId; docType?: string } = {}
): Promise<KbDocument> {
  const form = new FormData()
  form.append('file', file)
  if (options.title) {
    form.append('title', options.title)
  }
  if (options.shopId) {
    form.append('shopId', options.shopId)
  }
  if (options.docType) {
    form.append('docType', options.docType)
  }
  return request<KbDocument>({
    url: '/merchant/kb/documents',
    method: 'post',
    data: form
  })
}

export function deleteKbDocument(documentId: EntityId): Promise<void> {
  return request<void>({
    url: `/merchant/kb/documents/${documentId}`,
    method: 'delete'
  })
}

/** 重建索引：后端返回 202，状态重置为 PENDING 后异步解析。 */
export function reindexKbDocument(documentId: EntityId): Promise<void> {
  return request<void>({
    url: `/merchant/kb/documents/${documentId}/reindex`,
    method: 'post'
  })
}
