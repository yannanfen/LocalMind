import { request } from './http'

import type {
  EntityId,
  PageResult,
  SeckillActivity,
  SeckillGrabResult,
  SeckillQuery
} from '@/types/api'

export function fetchActivities(query: SeckillQuery = {}): Promise<PageResult<SeckillActivity>> {
  return request<PageResult<SeckillActivity>>({
    url: '/seckill/activities',
    method: 'get',
    params: {
      shopId: query.shopId || undefined,
      page: query.page ?? 1,
      size: query.size ?? 9
    }
  })
}

export function fetchActivity(activityId: EntityId): Promise<SeckillActivity> {
  return request<SeckillActivity>({
    url: `/seckill/activities/${activityId}`,
    method: 'get'
  })
}

/** 发起抢购：成功只表示已进入异步落单队列，订单稍后由后端生成。 */
export function grab(activityId: EntityId): Promise<SeckillGrabResult> {
  return request<SeckillGrabResult>({
    url: `/seckill/activities/${activityId}/orders`,
    method: 'post'
  })
}
