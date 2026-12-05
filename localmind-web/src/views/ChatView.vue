<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  ChatDotRound,
  Delete,
  Document,
  Plus,
  Promotion,
  Refresh,
  VideoPause
} from '@element-plus/icons-vue'

import {
  ChatStreamError,
  chatStream,
  confirmAction,
  deleteConversation,
  fetchConversations,
  fetchMessages
} from '@/api/ai'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import type {
  ChatConversation,
  ChatEvent,
  ChatMessage,
  Citation,
  EntityId
} from '@/types/api'
import { formatDateTime } from '@/utils/format'

/** 语音输入尚未接入，联调完成前保持隐藏。 */
const VOICE_ENABLED = false
const CONVERSATION_PAGE_SIZE = 15

const REFUSAL_REASON_LABELS: Record<string, string> = {
  NO_EVIDENCE: '知识库中暂未找到相关资料',
  LOW_CONFIDENCE: '检索到的资料相关性不足'
}

const QUICK_PROMPTS: string[] = [
  '帮我看看附近有什么好吃的',
  '查询一下我的订单状态',
  '我有哪些优惠券可以用？',
  '帮我预约今晚 7 点两人桌'
]

const ACTION_ID_PATTERNS: RegExp[] = [
  /actionId\s*[=:]\s*["']?([A-Za-z0-9_-]{4,})/i,
  /\bID\s*=\s*["']?(pa_[A-Za-z0-9_-]+)/i
]

type ChatItemRole = 'user' | 'assistant' | 'system'
type ChatItemStatus = 'streaming' | 'done' | 'error' | 'stopped'

/** 页面内的消息模型：在历史消息基础上增加流式与写操作状态。 */
interface ChatItem {
  key: string
  role: ChatItemRole
  content: string
  citations: Citation[]
  reason: string | null
  actionId: EntityId | null
  actionConfirmed: boolean
  bookingId: EntityId | null
  actionError: string
  status: ChatItemStatus
  /** 非空表示该错误气泡可以按此问题重试。 */
  retryQuestion: string | null
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const conversations = ref<ChatConversation[]>([])
const conversationTotal = ref(0)
const conversationPage = ref(1)
const conversationsLoading = ref(false)
const currentConversationId = ref<EntityId | null>(null)
const messages = ref<ChatItem[]>([])
const messagesLoading = ref(false)
const input = ref('')
const streaming = ref(false)
const stopping = ref(false)
const confirmingActionId = ref<EntityId | null>(null)
const citationDialogVisible = ref(false)
const activeCitation = ref<Citation | null>(null)
const listRef = ref<HTMLElement | null>(null)

let controller: AbortController | null = null
let lastQuestion = ''
let itemSeq = 0
let conversationsToken = 0
let stickToBottom = true

const conversationPageCount = computed(() =>
  Math.max(1, Math.ceil(conversationTotal.value / CONVERSATION_PAGE_SIZE))
)

const currentTitle = computed(() => {
  if (!currentConversationId.value) {
    return '新会话'
  }
  const found = conversations.value.find((item) => item.id === currentConversationId.value)
  return found?.title ?? '历史会话'
})

const canSend = computed(() => !streaming.value && input.value.trim() !== '')

const shopId = computed<EntityId | null>(() => {
  const raw = route.query.shopId
  if (typeof raw === 'string' && raw.trim() !== '') {
    return raw.trim()
  }
  if (Array.isArray(raw)) {
    const first = raw[0]
    return typeof first === 'string' && first.trim() !== '' ? first.trim() : null
  }
  return null
})

function nextItemKey(): string {
  itemSeq += 1
  return `item-${itemSeq}`
}

function createItem(partial: Partial<ChatItem> & Pick<ChatItem, 'role'>): ChatItem {
  return {
    key: nextItemKey(),
    role: partial.role,
    content: partial.content ?? '',
    citations: partial.citations ?? [],
    reason: partial.reason ?? null,
    actionId: partial.actionId ?? null,
    actionConfirmed: partial.actionConfirmed ?? false,
    bookingId: partial.bookingId ?? null,
    actionError: partial.actionError ?? '',
    status: partial.status ?? 'done',
    retryQuestion: partial.retryQuestion ?? null
  }
}

function refusalReasonLabel(reason: string | null): string {
  if (!reason) {
    return '本条回答未引用知识库资料'
  }
  return REFUSAL_REASON_LABELS[reason] ?? `未引用知识库资料（${reason}）`
}

/** 从助手文本中识别预约确认请求：`actionId=...` 或 `ID=pa_...`。 */
function extractActionId(text: string): EntityId | null {
  for (const pattern of ACTION_ID_PATTERNS) {
    const match = pattern.exec(text)
    if (match && match[1]) {
      return match[1]
    }
  }
  return null
}

/* ------------------------------ 会话列表 ------------------------------ */

async function loadConversations(): Promise<void> {
  const token = ++conversationsToken
  conversationsLoading.value = true
  try {
    const result = await fetchConversations({
      page: conversationPage.value,
      size: CONVERSATION_PAGE_SIZE
    })
    if (token !== conversationsToken) {
      return
    }
    conversations.value = result.records
    conversationTotal.value = result.total
  } catch {
    if (token !== conversationsToken) {
      return
    }
    conversations.value = []
    conversationTotal.value = 0
  } finally {
    if (token === conversationsToken) {
      conversationsLoading.value = false
    }
  }
}

function changeConversationPage(delta: number): void {
  const next = conversationPage.value + delta
  if (next < 1 || next > conversationPageCount.value) {
    return
  }
  conversationPage.value = next
  void loadConversations()
}

async function loadMessages(conversationId: EntityId): Promise<void> {
  messagesLoading.value = true
  try {
    const history = await fetchMessages(conversationId)
    if (currentConversationId.value !== conversationId) {
      return
    }
    messages.value = history.map(toChatItem)
    stickToBottom = true
    await scrollToBottom(true)
  } catch {
    if (currentConversationId.value === conversationId) {
      messages.value = []
    }
  } finally {
    messagesLoading.value = false
  }
}

function toChatItem(message: ChatMessage): ChatItem {
  return createItem({
    role: message.role,
    content: message.content,
    citations: message.citations,
    actionId: message.role === 'assistant' ? extractActionId(message.content) : null,
    status: 'done'
  })
}

async function selectConversation(conversation: ChatConversation): Promise<void> {
  if (streaming.value) {
    ElMessage.warning('请先停止当前回答')
    return
  }
  if (currentConversationId.value === conversation.id) {
    return
  }
  currentConversationId.value = conversation.id
  await loadMessages(conversation.id)
}

function startNewConversation(): void {
  if (streaming.value) {
    ElMessage.warning('请先停止当前回答')
    return
  }
  currentConversationId.value = null
  messages.value = []
  input.value = ''
  stickToBottom = true
}

async function handleDelete(conversation: ChatConversation): Promise<void> {
  if (streaming.value && currentConversationId.value === conversation.id) {
    ElMessage.warning('请先停止当前回答')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定删除会话「${conversation.title}」吗？删除后聊天记录不可恢复。`,
      '删除会话',
      {
        confirmButtonText: '确定删除',
        cancelButtonText: '再想想',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  try {
    await deleteConversation(conversation.id)
    ElMessage.success('会话已删除')
    if (currentConversationId.value === conversation.id) {
      startNewConversation()
    }
    if (conversations.value.length === 1 && conversationPage.value > 1) {
      conversationPage.value -= 1
    }
    await loadConversations()
  } catch {
    // 业务错误（404 等）由 http 拦截器提示原文。
  }
}

/* ------------------------------ 滚动控制 ------------------------------ */

function handleScroll(): void {
  const element = listRef.value
  if (!element) {
    return
  }
  stickToBottom = element.scrollHeight - element.scrollTop - element.clientHeight < 80
}

async function scrollToBottom(force = false): Promise<void> {
  if (!force && !stickToBottom) {
    return
  }
  await nextTick()
  const element = listRef.value
  if (element) {
    element.scrollTop = element.scrollHeight
  }
}

/* ------------------------------ 流式对话 ------------------------------ */

function handleStreamEvent(event: ChatEvent, item: ChatItem): void {
  if (event.conversationId && currentConversationId.value !== event.conversationId) {
    currentConversationId.value = event.conversationId
  }

  switch (event.type) {
    case 'delta':
      item.content += event.content
      if (item.status !== 'streaming') {
        item.status = 'streaming'
      }
      break
    case 'action':
      if (event.content) {
        item.content += event.content
      }
      if (event.actionId) {
        item.actionId = event.actionId
      }
      break
    case 'refusal':
      item.role = 'system'
      item.reason = event.reason
      item.content = event.content || '抱歉，我暂时无法回答这个问题。'
      item.citations = event.citations
      item.status = 'done'
      break
    case 'done':
      if (event.citations.length > 0) {
        item.citations = event.citations
      }
      item.actionId = item.actionId ?? event.actionId ?? extractActionId(item.content)
      item.status = 'done'
      break
    case 'error':
      item.role = 'system'
      item.status = 'error'
      item.content = event.content || '回答生成失败，请稍后重试'
      item.retryQuestion = lastQuestion || null
      break
    default:
      break
  }
  void scrollToBottom()
}

function handleStreamError(error: ChatStreamError, item: ChatItem, question: string): void {
  streaming.value = false
  stopping.value = false
  controller = null

  if (error.status === 401) {
    item.role = 'system'
    item.status = 'error'
    item.content = '登录已过期，请重新登录后继续对话。'
    item.retryQuestion = null
    auth.logout()
    ElMessage.error('登录已过期，请重新登录')
    void router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }

  item.role = 'system'
  item.status = 'error'
  item.content = error.message || '网络连接中断，请重试'
  item.retryQuestion = question
  if (error.status === 429) {
    ElMessage.warning(error.message || '提问过于频繁，请稍后再试')
  } else {
    ElMessage.error(error.message || '网络连接中断，请重试')
  }
  void scrollToBottom()
}

function handleStreamComplete(item: ChatItem): void {
  const wasStopping = stopping.value
  streaming.value = false
  stopping.value = false
  controller = null

  if (item.status === 'streaming') {
    if (wasStopping) {
      item.status = 'stopped'
    } else if (item.content.trim() === '') {
      item.role = 'system'
      item.status = 'error'
      item.content = '未收到回答内容，请重试'
      item.retryQuestion = lastQuestion || null
    } else {
      item.status = 'done'
    }
  }

  if (currentConversationId.value) {
    void loadConversations()
  }
  void scrollToBottom()
}

function startStream(question: string): void {
  if (streaming.value) {
    return
  }
  lastQuestion = question
  const item = createItem({ role: 'assistant', content: '', status: 'streaming' })
  messages.value.push(item)
  streaming.value = true
  stopping.value = false
  stickToBottom = true
  void scrollToBottom(true)

  controller = chatStream({
    conversationId: currentConversationId.value,
    shopId: shopId.value,
    question,
    onEvent: (event) => handleStreamEvent(event, item),
    onError: (error) => handleStreamError(error, item, question),
    onComplete: () => handleStreamComplete(item)
  })
}

function sendMessage(): void {
  const question = input.value.trim()
  if (!question || streaming.value) {
    return
  }
  if (!auth.isAuthenticated) {
    void router.push({ name: 'login', query: { redirect: route.fullPath } })
    return
  }
  input.value = ''
  messages.value.push(createItem({ role: 'user', content: question }))
  stickToBottom = true
  void scrollToBottom(true)
  startStream(question)
}

function handleKeydown(event: Event): void {
  if (!(event instanceof KeyboardEvent)) {
    return
  }
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) {
    return
  }
  event.preventDefault()
  sendMessage()
}

function stopGenerating(): void {
  if (!controller) {
    return
  }
  stopping.value = true
  controller.abort()
}

function retry(item: ChatItem): void {
  const question = item.retryQuestion
  if (!question || streaming.value) {
    return
  }
  const index = messages.value.indexOf(item)
  if (index !== -1) {
    messages.value.splice(index, 1)
  }
  startStream(question)
}

function useQuickPrompt(prompt: string): void {
  input.value = prompt
}

/* ------------------------------ 引用与写操作 ------------------------------ */

function openCitation(citation: Citation): void {
  activeCitation.value = citation
  citationDialogVisible.value = true
}

async function handleConfirmAction(item: ChatItem): Promise<void> {
  const actionId = item.actionId
  if (!actionId || item.actionConfirmed || confirmingActionId.value) {
    return
  }
  confirmingActionId.value = actionId
  item.actionError = ''
  try {
    const result = await confirmAction(actionId)
    item.actionConfirmed = true
    item.bookingId = result.bookingId
    ElMessage.success(`预约成功，预约单号：${result.bookingId}`)
  } catch (error) {
    // 失败原文优先取后端 message（ApiError 由 http 拦截器构造），否则给出兜底文案。
    item.actionError = error instanceof ApiError ? error.message : '确认失败，请稍后重试'
  } finally {
    confirmingActionId.value = null
  }
}

onMounted(() => {
  void loadConversations()
})

onBeforeUnmount(() => {
  controller?.abort()
})
</script>

<template>
  <div class="page container chat-page">
    <div class="page__header chat-page__header">
      <div>
        <h1 class="page__title">AI 助手</h1>
        <p class="page__desc">基于门店知识库的智能问答，支持商品推荐、订单查询、优惠券与预约</p>
      </div>
      <div class="chat-page__actions">
        <el-tag v-if="shopId" type="info" effect="plain">店铺 #{{ shopId }}</el-tag>
        <el-button :icon="Refresh" :loading="conversationsLoading" @click="loadConversations">
          刷新会话
        </el-button>
      </div>
    </div>

    <div class="chat-layout">
      <aside class="chat-sidebar">
        <el-button class="chat-sidebar__new" type="primary" :icon="Plus" @click="startNewConversation">
          新建会话
        </el-button>

        <div class="chat-sidebar__list">
          <el-skeleton v-if="conversationsLoading && conversations.length === 0" :rows="4" animated />
          <p v-else-if="conversations.length === 0" class="chat-sidebar__empty muted">还没有历史会话</p>
          <template v-else>
            <div
              v-for="conversation in conversations"
              :key="conversation.id"
              class="conversation"
              :class="{ 'conversation--active': conversation.id === currentConversationId }"
            >
              <button
                type="button"
                class="conversation__main"
                @click="selectConversation(conversation)"
              >
                <span class="conversation__title">{{ conversation.title }}</span>
                <span class="conversation__time">{{ formatDateTime(conversation.updatedAt) }}</span>
              </button>
              <button
                type="button"
                class="conversation__delete"
                title="删除会话"
                @click="handleDelete(conversation)"
              >
                <el-icon><Delete /></el-icon>
              </button>
            </div>
          </template>
        </div>

        <div v-if="conversationTotal > CONVERSATION_PAGE_SIZE" class="chat-sidebar__pager">
          <el-button size="small" :disabled="conversationPage <= 1" @click="changeConversationPage(-1)">
            上一页
          </el-button>
          <span class="muted">{{ conversationPage }} / {{ conversationPageCount }}</span>
          <el-button
            size="small"
            :disabled="conversationPage >= conversationPageCount"
            @click="changeConversationPage(1)"
          >
            下一页
          </el-button>
        </div>
      </aside>

      <section class="chat-main">
        <header class="chat-main__head">
          <div class="chat-main__title">
            <el-icon><ChatDotRound /></el-icon>
            <span>{{ currentTitle }}</span>
          </div>
          <el-tag v-if="streaming" type="warning" effect="plain" size="small">正在生成…</el-tag>
        </header>

        <div ref="listRef" class="chat-log" @scroll="handleScroll">
          <div v-if="messagesLoading" class="chat-log__loading">
            <el-skeleton :rows="6" animated />
          </div>

          <div v-else-if="messages.length === 0" class="chat-welcome">
            <div class="chat-welcome__icon">
              <el-icon><ChatDotRound /></el-icon>
            </div>
            <h2>你好，我是 LocalMind AI 助手</h2>
            <p>可以问我门店信息、商品推荐、订单状态、优惠券和预约等问题。</p>
            <div class="chat-welcome__prompts">
              <el-button
                v-for="prompt in QUICK_PROMPTS"
                :key="prompt"
                plain
                size="small"
                @click="useQuickPrompt(prompt)"
              >
                {{ prompt }}
              </el-button>
            </div>
          </div>

          <template v-else>
            <div
              v-for="item in messages"
              :key="item.key"
              class="msg"
              :class="`msg--${item.role}`"
            >
              <span
                v-if="item.role !== 'system'"
                class="msg__avatar"
                :class="`msg__avatar--${item.role}`"
              >
                {{ item.role === 'user' ? '我' : 'AI' }}
              </span>

              <div class="msg__body">
                <div class="msg__bubble">
                  <p class="msg__text">{{ item.content }}<span v-if="item.status === 'streaming'" class="msg__caret" /></p>
                  <p v-if="item.reason" class="msg__reason">{{ refusalReasonLabel(item.reason) }}</p>
                </div>

                <p v-if="item.status === 'stopped'" class="msg__note">已停止生成</p>

                <div
                  v-if="item.role !== 'user' && item.citations.length > 0"
                  class="msg__citations"
                >
                  <button
                    v-for="(citation, index) in item.citations"
                    :key="citation.docId"
                    type="button"
                    class="citation-chip"
                    :title="citation.title"
                    @click="openCitation(citation)"
                  >
                    {{ index + 1 }}. {{ citation.title }}
                  </button>
                </div>

                <div v-if="item.actionId && item.role === 'assistant'" class="msg__action">
                  <el-button
                    type="primary"
                    size="small"
                    :loading="confirmingActionId === item.actionId"
                    :disabled="item.actionConfirmed"
                    @click="handleConfirmAction(item)"
                  >
                    {{ item.actionConfirmed ? '已确认预约' : '确认预约' }}
                  </el-button>
                  <span v-if="item.bookingId" class="msg__booking">预约单号：{{ item.bookingId }}</span>
                  <span v-if="item.actionError" class="msg__error">{{ item.actionError }}</span>
                </div>

                <div v-if="item.retryQuestion" class="msg__retry">
                  <el-button size="small" plain :icon="Refresh" @click="retry(item)">重试</el-button>
                </div>
              </div>
            </div>
          </template>
        </div>

        <footer class="chat-composer">
          <div class="chat-composer__box">
            <el-input
              v-model="input"
              type="textarea"
              :autosize="{ minRows: 1, maxRows: 5 }"
              resize="none"
              placeholder="输入问题，Enter 发送，Shift + Enter 换行"
              @keydown="handleKeydown"
            />
            <div class="chat-composer__bar">
              <span class="muted chat-composer__hint">回答基于门店知识库，仅供参考</span>
              <div class="chat-composer__buttons">
                <el-button v-if="VOICE_ENABLED" circle plain title="语音输入（未接入）">语音</el-button>
                <el-button v-if="streaming" :icon="VideoPause" @click="stopGenerating">停止生成</el-button>
                <el-button
                  v-else
                  type="primary"
                  :icon="Promotion"
                  :disabled="!canSend"
                  @click="sendMessage"
                >
                  发送
                </el-button>
              </div>
            </div>
          </div>
        </footer>
      </section>
    </div>

    <el-dialog v-model="citationDialogVisible" title="引用详情" width="520px">
      <template v-if="activeCitation">
        <h3 class="citation-dialog__title">
          <el-icon><Document /></el-icon>
          {{ activeCitation.title }}
        </h3>
        <p class="citation-dialog__meta">
          文档 ID：{{ activeCitation.docId }}
          <span v-if="activeCitation.source"> · 来源：{{ activeCitation.source }}</span>
        </p>
        <p class="citation-dialog__snippet">{{ activeCitation.snippet || '（该引用暂无原文摘录）' }}</p>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.chat-page {
  padding-top: 8px;
}

.chat-page__header {
  margin-bottom: 16px;
}

.chat-page__actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.chat-page__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.chat-layout {
  display: grid;
  grid-template-columns: 272px minmax(0, 1fr);
  gap: 16px;
  height: calc(100vh - 236px);
  min-height: 520px;
}

/* ---------- 会话列表 ---------- */
.chat-sidebar {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  padding: 14px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  overflow: hidden;
}

.chat-sidebar__new {
  width: 100%;
}

.chat-sidebar__list {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-height: 0;
  margin: 0 -4px;
  padding: 0 4px;
  overflow-y: auto;
}

.chat-sidebar__empty {
  margin: 28px 0;
  text-align: center;
}

.chat-sidebar__pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-top: 10px;
  border-top: 1px dashed var(--lm-border);
}

.conversation {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
  border: 1px solid transparent;
  border-radius: 10px;
  transition: background 0.16s ease, border-color 0.16s ease;
}

.conversation:hover {
  background: #f8fafc;
}

.conversation--active {
  background: var(--lm-primary-soft);
  border-color: #bfdbfe;
}

.conversation__main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 9px 10px;
  background: transparent;
  border: none;
  border-radius: 9px;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.conversation__title {
  width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
}

.conversation__time {
  font-size: 11px;
  color: var(--lm-muted);
}

.conversation__delete {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 26px;
  height: 26px;
  margin-right: 4px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--lm-muted);
  cursor: pointer;
  opacity: 0;
  transition: opacity 0.16s ease, background 0.16s ease, color 0.16s ease;
}

.conversation:hover .conversation__delete,
.conversation--active .conversation__delete,
.conversation__delete:focus-visible {
  opacity: 1;
}

.conversation__delete:hover {
  background: #fee2e2;
  color: #dc2626;
}

/* ---------- 消息区 ---------- */
.chat-main {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  overflow: hidden;
}

.chat-main__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 18px;
  border-bottom: 1px solid var(--lm-border);
}

.chat-main__title {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  font-weight: 600;
}

.chat-main__title span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-log {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 18px;
  min-height: 0;
  padding: 20px 18px;
  background: #fbfcfe;
  overflow-y: auto;
}

.chat-log__loading {
  width: 100%;
  max-width: 640px;
  margin: 0 auto;
}

.chat-welcome {
  max-width: 560px;
  margin: auto;
  padding: 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  text-align: center;
}

.chat-welcome__icon {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  border-radius: 18px;
  background: linear-gradient(135deg, #2563eb, #0ea5e9);
  color: #fff;
  font-size: 26px;
}

.chat-welcome h2 {
  font-size: 18px;
}

.chat-welcome p {
  color: var(--lm-muted);
  font-size: 13px;
}

.chat-welcome__prompts {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 6px;
}

.chat-welcome__prompts :deep(.el-button + .el-button) {
  margin-left: 0;
}

.msg {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.msg--user {
  flex-direction: row-reverse;
}

.msg--system {
  justify-content: center;
}

.msg__avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  width: 32px;
  height: 32px;
  border-radius: 10px;
  font-size: 12px;
  font-weight: 600;
}

.msg__avatar--user {
  background: #dbeafe;
  color: #1d4ed8;
}

.msg__avatar--assistant {
  background: linear-gradient(135deg, #2563eb, #0ea5e9);
  color: #fff;
}

.msg__body {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  max-width: min(78%, 680px);
}

.msg--system .msg__body {
  width: 100%;
  max-width: 100%;
  align-items: center;
}

.msg__bubble {
  padding: 11px 14px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: 12px;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.04);
  overflow-wrap: break-word;
}

.msg--user .msg__bubble {
  background: var(--lm-primary);
  border-color: var(--lm-primary);
  color: #fff;
}

.msg--system .msg__bubble {
  width: 100%;
  background: #f8fafc;
  border-style: dashed;
  color: var(--lm-muted);
  text-align: center;
  box-shadow: none;
}

.msg__text {
  font-size: 14px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.msg__caret {
  display: inline-block;
  width: 2px;
  height: 1em;
  margin-left: 2px;
  background: currentColor;
  vertical-align: -2px;
  animation: blink 1s steps(1) infinite;
}

@keyframes blink {
  50% {
    opacity: 0;
  }
}

.msg__reason {
  margin-top: 6px;
  font-size: 12px;
  color: #b45309;
}

.msg__note {
  font-size: 12px;
  color: var(--lm-muted);
}

.msg__citations {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.citation-chip {
  display: inline-block;
  max-width: 100%;
  padding: 2px 9px;
  border: 1px solid var(--lm-border);
  border-radius: 6px;
  background: #f8fafc;
  color: var(--lm-muted);
  font: inherit;
  font-size: 12px;
  line-height: 20px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
  transition: color 0.16s ease, border-color 0.16s ease, background 0.16s ease;
}

.citation-chip:hover {
  color: var(--lm-primary);
  border-color: var(--lm-primary);
  background: var(--lm-primary-soft);
}

.msg__action {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.msg__booking {
  font-size: 12px;
  color: #047857;
}

.msg__error {
  font-size: 12px;
  color: #dc2626;
}

.msg__retry {
  display: flex;
}

/* ---------- 输入区 ---------- */
.chat-composer {
  padding: 12px 16px 14px;
  background: var(--lm-surface);
  border-top: 1px solid var(--lm-border);
}

.chat-composer__box {
  padding: 8px 10px;
  border: 1px solid var(--lm-border);
  border-radius: 12px;
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.chat-composer__box:focus-within {
  border-color: #93c5fd;
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.08);
}

.chat-composer__box :deep(.el-textarea__inner) {
  padding: 4px 2px;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.6;
  box-shadow: none;
}

.chat-composer__bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 6px;
}

.chat-composer__hint {
  font-size: 12px;
}

.chat-composer__buttons {
  display: flex;
  align-items: center;
  gap: 8px;
}

.chat-composer__buttons :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* ---------- 引用弹窗 ---------- */
.citation-dialog__title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 15px;
  font-weight: 600;
}

.citation-dialog__meta {
  margin: 8px 0 12px;
  font-size: 12px;
  color: var(--lm-muted);
}

.citation-dialog__snippet {
  font-size: 13px;
  line-height: 1.8;
  white-space: pre-wrap;
}

/* ---------- 响应式 ---------- */
@media (max-width: 900px) {
  .chat-layout {
    grid-template-columns: 1fr;
    height: auto;
  }

  .chat-sidebar {
    max-height: 220px;
  }

  .chat-sidebar__list {
    max-height: 130px;
  }

  .chat-main {
    height: 72vh;
    min-height: 480px;
  }

  .msg__body {
    max-width: 84%;
  }

  .chat-composer__hint {
    display: none;
  }
}
</style>
