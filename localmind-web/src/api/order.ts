import { request } from './http'

import type { CreateOrderPayload, Order } from '@/types/api'

export function createOrder(payload: CreateOrderPayload): Promise<Order> {
  return request<Order>({
    url: '/orders',
    method: 'post',
    data: payload
  })
}
