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
