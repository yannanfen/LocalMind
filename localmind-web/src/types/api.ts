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
  /** v1.3.0 公开信息整理字段（可空，老示例店为 null） */
  businessHours?: string | null
  avgPrice?: string | null
  signatureDishes?: string | null
  sourceUrl?: string | null
  sourceCollectedAt?: string | null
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

/* ------------------------------------------------------------------ */
/* AI 对话（com.localmind.ai.chat / com.localmind.ai.rag）              */
/*                                                                     */
/* 后端 Long 目前仍按 JSON number 序列化，前端的 JSON 解析层           */
/* （src/api/ai.ts）统一归一化为字符串，页面层只按 EntityId 使用。      */
/* ------------------------------------------------------------------ */

/** `Citation`：一条引用对应一个文档，而非一个 chunk。 */
export interface Citation {
  /** 代表 chunk，取该文档在检索结果中分数最高的那条。 */
  chunkId: EntityId
  /** 文档 ID，引用按它去重。 */
  docId: EntityId
  /** 文档标题；后端缺失时回退为 `文档 {docId}`。 */
  title: string
  /** 原文摘录，已由后端折叠空白并截断到 120 字符。 */
  snippet: string
  /** 召回来源；后端可能不返回。 */
  source: string | null
}

/** SSE 事件类型；`action` 为前端预留的写操作事件类型。 */
export type ChatEventType = 'delta' | 'refusal' | 'done' | 'error' | 'action'

/** `ChatEvent`：流式对话事件，`data:` 行为该对象的 JSON。 */
export interface ChatEvent {
  type: ChatEventType
  /** delta 为增量 token；refusal / error 为提示文案；无内容时为空字符串。 */
  content: string
  /** 会话 ID；delta 阶段也会携带。 */
  conversationId: EntityId | null
  /** assistant 消息 ID；done / refusal 时非空。 */
  messageId: EntityId | null
  /** 引用列表；done / refusal 时可能非空。 */
  citations: Citation[]
  /** 拒答原因：NO_EVIDENCE / LOW_CONFIDENCE（仅 refusal 事件）。 */
  reason: string | null
  /** 待确认写操作 ID；后端 createBooking 工具返回文本中形如 `ID=pa_xxx`。 */
  actionId: EntityId | null
}

/** `ChatConversationResponse`：会话列表项。 */
export interface ChatConversation {
  id: EntityId
  title: string
  shopId: EntityId | null
  createdAt: string
  updatedAt: string
}

/** `ChatMessageResponse`：历史消息，`role` 只有 user / assistant。 */
export interface ChatMessage {
  id: EntityId
  conversationId: EntityId
  role: 'user' | 'assistant'
  content: string
  tokens: number | null
  latencyMs: number | null
  citations: Citation[]
  /** 1 赞、-1 踩、null 未评价。 */
  feedback: number | null
  createdAt: string
}

/* -------------------------------------------------------------------------- */
/*                          商家端 / 运营端（WE-11 ~ WE-15）                    */
/* -------------------------------------------------------------------------- */

/** `MerchantResponse`：商家入驻资料。status：0 待审核，1 已通过，2 已驳回。 */
export interface MerchantProfile {
  id: EntityId
  userId: EntityId
  name: string
  licenseNo: string
  status: number
  rejectReason: string | null
  createdAt: string
}

/** 券类型：满减 / 折扣。 */
export type CouponType = 'FULL_REDUCTION' | 'DISCOUNT'

/**
 * `CouponTemplateResponse`：商家券模板。status：0 停用，1 启用。
 *
 * <p>满减券只有 `discountAmount`，折扣券只有 `discountRate`，另一个字段为 null。
 */
export interface CouponTemplate {
  id: EntityId
  shopId: EntityId
  name: string
  type: CouponType
  thresholdAmount: number | null
  discountAmount: number | null
  discountRate: number | null
  total: number
  remaining: number
  validFrom: string
  validTo: string
  status: number
  createdAt: string
}

/** `CouponTemplateRequest`：创建券模板。互斥字段未使用的一侧传 null。 */
export interface CouponTemplatePayload {
  shopId: EntityId
  name: string
  type: CouponType
  thresholdAmount: number | null
  discountAmount: number | null
  discountRate: number | null
  total: number
  validFrom: string
  validTo: string
}

/** `SeckillActivityRequest`：商家创建秒杀活动。 */
export interface SeckillActivityPayload {
  productId: EntityId
  seckillPrice: number
  stock: number
  startAt: string
  endAt: string
}

/** 知识库文档处理状态。 */
export type KbDocumentStatus = 'PENDING' | 'PARSING' | 'INDEXING' | 'READY' | 'FAILED'

/** `DocumentResponse`：知识库文档。 */
export interface KbDocument {
  id: EntityId
  shopId: EntityId | null
  docType: string
  title: string
  filePath: string
  status: KbDocumentStatus
  errorMsg: string | null
  chunkCount: number | null
  size: number | null
  contentType: string | null
  ownerId: EntityId | null
}

/** 知识库文档列表查询。 */
export interface KbDocumentQuery {
  page?: number
  size?: number
  status?: KbDocumentStatus
}

/** `ProductRequest`：商家新增/编辑商品。 */
export interface MerchantProductPayload {
  name: string
  description: string | null
  price: number
  stock: number
}

/** 运营端商家审核列表查询。 */
export interface AdminMerchantQuery {
  status?: number
  page?: number
  size?: number
}
