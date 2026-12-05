/**
 * 与后端 `com.localmind.common.api` 及 trade 模块 DTO 对齐的类型定义。
 *
 * 金额字段后端为 `BigDecimal`，默认序列化为 JSON number；
 * ID 字段后端为 `Long`，规划中的 JacksonConfig 会统一序列化为 string，
 * 因此前端统一以 string 处理并在提交时原样回传（Jackson 可把数字字符串反序列化为 Long）。
 */

/** 实体 ID。后端 Long 统一按字符串处理，避免 JS 精度丢失。 */
export type EntityId = string

/** 统一响应体 `{code,message,data,traceId}`，`code=0` 表示成功。 */
export interface ApiResponse<T> {
  code: number
  message: string
  data: T
  traceId?: string
}

/** 统一分页返回。 */
export interface PageResult<T> {
  records: T[]
  total: number
  page: number
  size: number
}

export type UserRole = 'USER' | 'MERCHANT' | 'ADMIN'

/** `UserProfile`：登录用户资料。 */
export interface LoginUser {
  id: EntityId
  phone: string
  nickname: string | null
  role: UserRole
  status: number
  createdAt: string
}

/** `TokenResponse`：登录/注册/刷新统一返回。 */
export interface TokenResponse {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresIn: number
  user: LoginUser
}

export interface LoginPayload {
  phone: string
  password: string
}

export interface RegisterPayload {
  phone: string
  password: string
  nickname?: string
}

export interface RefreshPayload {
  refreshToken: string
}

/** `ShopResponse`。status：0 歇业，1 营业。 */
export interface Shop {
  id: EntityId
  merchantId: EntityId
  name: string
  category: string
  address: string
  lat: number | null
  lng: number | null
  status: number
  createdAt: string
}

/** `ProductResponse`。status：0 下架，1 上架。 */
export interface Product {
  id: EntityId
  shopId: EntityId
  name: string
  description: string | null
  price: number
  stock: number
  status: number
  createdAt: string
}

export interface ShopQuery {
  category?: string
  page?: number
  size?: number
}

export interface ProductQuery {
  page?: number
  size?: number
}

/** `CreateOrderRequest`。金额由服务端按 productId 回查计算。 */
export interface CreateOrderItemPayload {
  productId: EntityId
  quantity: number
}

export interface CreateOrderPayload {
  shopId: EntityId
  items: CreateOrderItemPayload[]
  couponId?: EntityId | null
}

/** `OrderResponse.ItemView`。 */
export interface OrderItemView {
  productId: EntityId
  productName: string
  price: number
  quantity: number
  amount: number
}

/** `OrderResponse`：下单结果 / 订单详情。 */
export interface Order {
  orderNo: string
  shopId: EntityId
  status: string
  totalAmount: number
  discountAmount: number
  payAmount: number
  expireAt: string
  /** 收货地址；后端当前版本未返回，前端按需展示。 */
  address?: string | null
  /** 订单备注；后端当前版本未返回，前端按需展示。 */
  remark?: string | null
  items: OrderItemView[]
}

/** `OrderBrief`：我的订单列表项。 */
export interface OrderBrief {
  orderNo: string
  shopId: EntityId
  totalAmount: number
  payAmount: number
  status: string
  createdAt: string
}

/** `OrderQuery`：我的订单分页查询，`status` 缺省表示全部状态。 */
export interface OrderQuery {
  status?: string
  page?: number
  size?: number
}

/**
 * `SeckillActivityResponse`：用户侧秒杀活动。
 *
 * <p>status：0 已下线，1 已上线，2 已结束；列表接口只返回可参与的活动。
 * 名称与原价在不同后端版本中字段名不同（`name` / `productName`、`originalPrice`），
 * 展示时做回退，缺省不渲染对应区块。
 */
export interface SeckillActivity {
  id: EntityId
  shopId: EntityId
  productId: EntityId
  /** 活动名称；缺省时回退到 `productName`。 */
  name?: string
  /** 商品名称；部分后端版本用它代替 `name`。 */
  productName?: string
  seckillPrice: number
  /** 原价，用于划线展示；缺省时隐藏。 */
  originalPrice?: number | null
  stock: number
  /** 剩余库存；缺省时按 `stock` 处理。 */
  remaining?: number
  startAt: string
  endAt: string
  status: number
}

/** `SeckillQuery`：秒杀活动分页查询。 */
export interface SeckillQuery {
  shopId?: EntityId
  page?: number
  size?: number
}

/** `SeckillGrabResult`：抢购受理结果，`status=QUEUED` 表示已进入异步落单队列。 */
export interface SeckillGrabResult {
  activityId: EntityId
  status: string
}
