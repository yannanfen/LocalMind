/**
 * AI 对话接口（T-LM-WE-09/10）。
 *
 * <p>除流式对话外均复用 axios 实例；流式对话必须使用原生 `fetch`，否则拿不到
 * `ReadableStream` 逐块解析 SSE。所有响应先按 `unknown` 解析再归一化，
 * 兼容后端 Long 以 number / string 两种形式出现。
 */
import { ApiError, getAccessToken, request } from './http'

import type {
  ChatConversation,
  ChatEvent,
  ChatEventType,
  ChatMessage,
  Citation,
  EntityId,
  PageResult
} from '@/types/api'

/** 与 http.ts 中 axios 实例保持一致的后端前缀。 */
const API_BASE = '/api/v1'
/** 会话列表默认分页大小，与后端默认值一致。 */
const DEFAULT_PAGE_SIZE = 20

/** 会话列表查询参数。 */
export interface ConversationQuery {
  page?: number
  size?: number
}

/** 确认写操作的返回：`{bookingId, status}`。 */
export interface ActionConfirmResult {
  bookingId: EntityId
  status: string
}

/** 流式对话失败：`status=0` 表示网络中断或本地异常，非 HTTP 状态码。 */
export class ChatStreamError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.name = 'ChatStreamError'
    this.status = status
  }
}

/** `chatStream` 的入参与回调。 */
export interface ChatStreamOptions {
  question: string
  /** 空表示新建会话。 */
  conversationId?: EntityId | null
  /** 店铺上下文，用于知识库检索。 */
  shopId?: EntityId | null
  onEvent: (event: ChatEvent) => void
  /** 请求失败或网络中断时调用，之后不会再触发 onComplete。 */
  onError?: (error: ChatStreamError) => void
  /** 事件流正常结束或本地主动中断时调用。 */
  onComplete?: () => void
}

interface ChatStreamPayload {
  conversationId: EntityId | null
  shopId: EntityId | null
  question: string
}

/* ------------------------------ 解析工具 ------------------------------ */

function asRecord(value: unknown): Record<string, unknown> | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null
}

function toArray(value: unknown): unknown[] {
  return Array.isArray(value) ? value : []
}

function toText(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

function toNumber(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value
  }
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value)
    return Number.isFinite(parsed) ? parsed : null
  }
  return null
}

/** 把后端 Long（number 或数字字符串）归一化为前端 ID 字符串。 */
function toId(value: unknown): EntityId | null {
  if (typeof value === 'string') {
    const trimmed = value.trim()
    return trimmed === '' ? null : trimmed
  }
  if (typeof value === 'number' && Number.isFinite(value)) {
    return String(value)
  }
  return null
}

function toEventType(value: string): ChatEventType | null {
  switch (value) {
    case 'delta':
    case 'refusal':
    case 'done':
    case 'error':
    case 'action':
      return value
    default:
      return null
  }
}

function parseCitation(value: unknown): Citation | null {
  const record = asRecord(value)
  if (!record) {
    return null
  }
  const docId = toId(record.docId)
  if (!docId) {
    return null
  }
  const title = toText(record.title).trim()
  const source = toText(record.source).trim()
  return {
    chunkId: toId(record.chunkId) ?? docId,
    docId,
    title: title === '' ? `文档 ${docId}` : title,
    snippet: toText(record.snippet),
    source: source === '' ? null : source
  }
}

function parseCitations(value: unknown): Citation[] {
  const result: Citation[] = []
  for (const item of toArray(value)) {
    const citation = parseCitation(item)
    if (citation) {
      result.push(citation)
    }
  }
  return result
}

function parseConversation(value: unknown): ChatConversation | null {
  const record = asRecord(value)
  if (!record) {
    return null
  }
  const id = toId(record.id)
  if (!id) {
    return null
  }
  const title = toText(record.title).trim()
  return {
    id,
    title: title === '' ? '未命名会话' : title,
    shopId: toId(record.shopId),
    createdAt: toText(record.createdAt),
    updatedAt: toText(record.updatedAt)
  }
}

function parseMessage(value: unknown): ChatMessage | null {
  const record = asRecord(value)
  if (!record) {
    return null
  }
  const id = toId(record.id)
  const conversationId = toId(record.conversationId)
  const role = toText(record.role)
  if (!id || !conversationId || (role !== 'user' && role !== 'assistant')) {
    return null
  }
  return {
    id,
    conversationId,
    role,
    content: toText(record.content),
    tokens: toNumber(record.tokens),
    latencyMs: toNumber(record.latencyMs),
    citations: parseCitations(record.citations),
    feedback: toNumber(record.feedback),
    createdAt: toText(record.createdAt)
  }
}

function parseChatEvent(payload: string, eventName: string): ChatEvent | null {
  let parsed: unknown
  try {
    parsed = JSON.parse(payload) as unknown
  } catch {
    return null
  }
  const record = asRecord(parsed)
  if (!record) {
    return null
  }
  // 优先取 data 内的 type，缺失时回退到 SSE 的 event 名。
  const type = toEventType(toText(record.type)) ?? toEventType(eventName)
  if (!type) {
    return null
  }
  return {
    type,
    content: toText(record.content),
    conversationId: toId(record.conversationId),
    messageId: toId(record.messageId),
    citations: parseCitations(record.citations),
    reason: toText(record.reason).trim() || null,
    actionId: toId(record.actionId)
  }
}

/* ------------------------------ 会话接口 ------------------------------ */

/** 当前用户的会话分页，按最近更新时间倒序。 */
export async function fetchConversations(
  query: ConversationQuery = {}
): Promise<PageResult<ChatConversation>> {
  const page = query.page ?? 1
  const size = query.size ?? DEFAULT_PAGE_SIZE
  const raw = await request<unknown>({
    url: '/ai/conversations',
    method: 'get',
    params: { page, size }
  })
  const record = asRecord(raw)
  const records: ChatConversation[] = []
  for (const item of toArray(record?.records)) {
    const conversation = parseConversation(item)
    if (conversation) {
      records.push(conversation)
    }
  }
  return {
    records,
    total: toNumber(record?.total) ?? records.length,
    page: toNumber(record?.page) ?? page,
    size: toNumber(record?.size) ?? size
  }
}

/** 会话下的全部历史消息，按时间正序。 */
export async function fetchMessages(conversationId: EntityId): Promise<ChatMessage[]> {
  const raw = await request<unknown>({
    url: `/ai/conversations/${encodeURIComponent(conversationId)}/messages`,
    method: 'get'
  })
  const messages: ChatMessage[] = []
  for (const item of toArray(raw)) {
    const message = parseMessage(item)
    if (message) {
      messages.push(message)
    }
  }
  return messages
}

/** 删除会话及其消息。 */
export function deleteConversation(conversationId: EntityId): Promise<void> {
  return request<void>({
    url: `/ai/conversations/${encodeURIComponent(conversationId)}`,
    method: 'delete'
  })
}

/** 确认一条 AI 生成的写操作（预约），服务端保证重复确认幂等。 */
export async function confirmAction(actionId: EntityId): Promise<ActionConfirmResult> {
  const raw = await request<unknown>({
    url: `/ai/actions/${encodeURIComponent(actionId)}/confirm`,
    method: 'post'
  })
  const record = asRecord(raw)
  const bookingId = toId(record?.bookingId)
  if (!bookingId) {
    throw new ApiError(-1, '预约结果异常，请稍后在订单中确认')
  }
  return {
    bookingId,
    status: toText(record?.status) || 'CREATED'
  }
}

/* ------------------------------ 流式对话 ------------------------------ */

function defaultStatusMessage(status: number): string {
  if (status === 401) {
    return '登录已过期，请重新登录'
  }
  if (status === 403) {
    return '没有权限访问该会话'
  }
  if (status === 404) {
    return '会话不存在或已删除'
  }
  if (status === 429) {
    return '提问过于频繁，请稍后再试'
  }
  if (status >= 500) {
    return 'AI 服务暂时不可用，请稍后重试'
  }
  return '请求失败，请稍后重试'
}

/** 读取错误响应中的后端 message，读不到时退回状态码文案。 */
async function readErrorMessage(response: Response): Promise<string> {
  try {
    const text = await response.text()
    if (!text) {
      return defaultStatusMessage(response.status)
    }
    try {
      const record = asRecord(JSON.parse(text) as unknown)
      const message = toText(record?.message).trim()
      if (message) {
        return message
      }
    } catch {
      // 非 JSON 错误体（如网关返回的 HTML 页面）退回状态码文案。
    }
    return defaultStatusMessage(response.status)
  } catch {
    // 读取响应体失败时忽略，使用状态码兜底文案。
  }
  return defaultStatusMessage(response.status)
}

/**
 * 解析一个 SSE 事件块（不含结尾空行）：
 *
 * ```
 * event:delta
 * data:{"type":"delta","content":"你","conversationId":1}
 * ```
 *
 * `data:` 允许多行，按 SSE 规范用 `\n` 合并；`:` 开头为心跳注释，直接忽略。
 */
function dispatchBlock(block: string, onEvent: (event: ChatEvent) => void): void {
  const lines = block.split('\n')
  let eventName = ''
  const dataLines: string[] = []
  for (const line of lines) {
    if (line === '' || line.startsWith(':')) {
      continue
    }
    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    let value = colon === -1 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      eventName = value.trim()
    } else if (field === 'data') {
      dataLines.push(value)
    }
  }
  if (dataLines.length === 0) {
    return
  }
  const event = parseChatEvent(dataLines.join('\n'), eventName)
  if (event) {
    onEvent(event)
  }
}

/**
 * 发起一次流式提问，立即返回 `AbortController` 供「停止生成」调用。
 *
 * 事件流以 `done` / `error` 结束后服务端会关闭连接；本地中断不会触发 `onError`，
 * 只会触发 `onComplete`。
 */
export function chatStream(options: ChatStreamOptions): AbortController {
  const controller = new AbortController()
  const token = getAccessToken()
  const payload: ChatStreamPayload = {
    conversationId: options.conversationId ?? null,
    shopId: options.shopId ?? null,
    question: options.question
  }

  void (async () => {
    try {
      const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream'
      }
      if (token) {
        headers.Authorization = `Bearer ${token}`
      }
      const response = await fetch(`${API_BASE}/ai/chat`, {
        method: 'POST',
        headers,
        body: JSON.stringify(payload),
        signal: controller.signal
      })
      if (!response.ok) {
        options.onError?.(new ChatStreamError(response.status, await readErrorMessage(response)))
        return
      }
      const contentType = response.headers.get('Content-Type') ?? ''
      if (contentType !== '' && !contentType.includes('text/event-stream')) {
        // 服务端在建立 SSE 前发生异常时可能直接返回 JSON 错误体。
        options.onError?.(new ChatStreamError(response.status, await readErrorMessage(response)))
        return
      }
      if (!response.body) {
        options.onError?.(new ChatStreamError(0, '当前浏览器不支持流式响应'))
        return
      }

      const reader = response.body.getReader()
      const decoder = new TextDecoder()
      let buffer = ''
      let finished = false
      while (!finished) {
        const chunk = await reader.read()
        finished = chunk.done
        if (!chunk.value) {
          continue
        }
        buffer += decoder.decode(chunk.value, { stream: true })
        buffer = buffer.replace(/\r\n/g, '\n')
        let boundary = buffer.indexOf('\n\n')
        while (boundary !== -1) {
          const block = buffer.slice(0, boundary)
          buffer = buffer.slice(boundary + 2)
          dispatchBlock(block, options.onEvent)
          boundary = buffer.indexOf('\n\n')
        }
      }
      buffer += decoder.decode()
      if (buffer.trim() !== '') {
        dispatchBlock(buffer, options.onEvent)
      }
      // 正常读完流（含 done/error 事件后服务端关闭连接）都会走到这里；
      // 本地中断会在 reader 抛 AbortError 时进入 catch 分支，同样只回调 onComplete。
      options.onComplete?.()
    } catch (error) {
      if (controller.signal.aborted) {
        options.onComplete?.()
        return
      }
      const message =
        error instanceof Error && error.message.trim() !== ''
          ? error.message
          : '网络连接中断，请检查网络后重试'
      options.onError?.(new ChatStreamError(0, message))
    }
  })()

  return controller
}
