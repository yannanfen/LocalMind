/** 订单状态展示元数据：颜色约定 CREATED 橙、PAID 绿、CANCELLED 灰、COMPLETED 蓝。 */
export type OrderTagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

export interface OrderStatusMeta {
  label: string
  type: OrderTagType
}

const ORDER_STATUS_META: Record<string, OrderStatusMeta> = {
  CREATED: { label: '待支付', type: 'warning' },
  PAID: { label: '已支付', type: 'success' },
  CANCELLED: { label: '已取消', type: 'info' },
  COMPLETED: { label: '已完成', type: 'primary' }
}

/** 未知状态原样展示，避免后端新增状态时前端空白。 */
export function orderStatusMeta(status: string): OrderStatusMeta {
  return ORDER_STATUS_META[status] ?? { label: status || '未知状态', type: 'info' }
}

/** 仅待支付订单允许取消。 */
export function canCancelOrder(status: string): boolean {
  return status === 'CREATED'
}
