import { request } from './http'

import type {
  CreateOrderPayload,
  Order,
  OrderBrief,
  OrderQuery,
  PageResult
} from '@/types/api'

export function createOrder(payload: CreateOrderPayload): Promise<Order> {
  return request<Order>({
    url: '/orders',
    method: 'post',
    data: payload
  })
}

export function fetchOrders(query: OrderQuery = {}): Promise<PageResult<OrderBrief>> {
  return request<PageResult<OrderBrief>>({
    url: '/orders',
    method: 'get',
    params: {
      status: query.status || undefined,
      page: query.page ?? 1,
      size: query.size ?? 10
    }
  })
}

export function fetchOrderDetail(orderNo: string): Promise<Order> {
  return request<Order>({
    url: `/orders/${orderNo}`,
    method: 'get'
  })
}

export function cancelOrder(orderNo: string): Promise<void> {
  return request<void>({
    url: `/orders/${orderNo}/cancel`,
    method: 'post'
  })
}
