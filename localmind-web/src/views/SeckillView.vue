<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { CircleCheck, Lightning } from '@element-plus/icons-vue'

import { fetchActivities, grab } from '@/api/seckill'
import { useAuthStore } from '@/stores/auth'
import type { SeckillActivity } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'

const PAGE_SIZE = 9
/** 点击抢购后的防连点时长（毫秒）。 */
const COOLDOWN_MS = 2000

type SeckillPhase = 'upcoming' | 'ongoing' | 'ended'

const router = useRouter()
const auth = useAuthStore()

const activities = ref<SeckillActivity[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const now = ref(Date.now())
const grabbingId = ref('')
const coolingIds = ref<Record<string, boolean>>({})
const grabbedNotice = ref(false)

let tickTimer: ReturnType<typeof setInterval> | null = null
let loadToken = 0
const cooldownTimers = new Map<string, ReturnType<typeof setTimeout>>()

function toTime(value: string | null | undefined): number {
  if (!value) {
    return 0
  }
  const parsed = Date.parse(value)
  return Number.isNaN(parsed) ? 0 : parsed
}

function formatDuration(ms: number): string {
  const seconds = Math.max(0, Math.floor(ms / 1000))
  const days = Math.floor(seconds / 86400)
  const hours = Math.floor((seconds % 86400) / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const rest = seconds % 60
  const clock = [hours, minutes, rest].map((part) => String(part).padStart(2, '0')).join(':')
  return days > 0 ? `${days}天 ${clock}` : clock
}

function activityName(activity: SeckillActivity): string {
  return activity.name || activity.productName || '秒杀商品'
}

function phaseOf(activity: SeckillActivity): SeckillPhase {
  if (activity.status === 2) {
    return 'ended'
  }
  const start = toTime(activity.startAt)
  const end = toTime(activity.endAt)
  if (start > 0 && now.value < start) {
    return 'upcoming'
  }
  if (end > 0 && now.value >= end) {
    return 'ended'
  }
  return 'ongoing'
}

function statusLabel(activity: SeckillActivity): string {
  const phase = phaseOf(activity)
  if (phase === 'upcoming') {
    return '即将开始'
  }
  if (phase === 'ended') {
    return '已结束'
  }
  return '进行中'
}

function statusTagType(activity: SeckillActivity): 'warning' | 'danger' | 'info' {
  const phase = phaseOf(activity)
  if (phase === 'upcoming') {
    return 'warning'
  }
  return phase === 'ended' ? 'info' : 'danger'
}

function remainingOf(activity: SeckillActivity): number {
  const stock = Math.max(0, Number(activity.stock ?? 0))
  const raw = Number(activity.remaining ?? stock)
  if (!Number.isFinite(raw)) {
    return stock
  }
  return Math.min(Math.max(Math.floor(raw), 0), stock)
}

function remainingPercent(activity: SeckillActivity): number {
  const stock = Math.max(0, Number(activity.stock ?? 0))
  if (stock <= 0) {
    return 0
  }
  return Math.min(100, Math.max(0, Math.round((remainingOf(activity) / stock) * 100)))
}

function progressStatus(activity: SeckillActivity): '' | 'warning' | 'exception' {
  const percent = remainingPercent(activity)
  if (percent <= 0) {
    return 'exception'
  }
  return percent < 20 ? 'warning' : ''
}

function hasOriginalPrice(activity: SeckillActivity): boolean {
  return Number(activity.originalPrice ?? 0) > 0
}

function countdownText(activity: SeckillActivity): string {
  const phase = phaseOf(activity)
  if (phase === 'ended') {
    return '活动已结束'
  }
  const target = phase === 'upcoming' ? toTime(activity.startAt) : toTime(activity.endAt)
  if (target <= 0) {
    return phase === 'upcoming' ? '即将开始' : '进行中'
  }
  const label = phase === 'upcoming' ? '距开始' : '距结束'
  return `${label} ${formatDuration(target - now.value)}`
}

function isCooling(activityId: string): boolean {
  return coolingIds.value[activityId] === true
}

function startCooldown(activityId: string): void {
  coolingIds.value = { ...coolingIds.value, [activityId]: true }
  const existing = cooldownTimers.get(activityId)
  if (existing !== undefined) {
    clearTimeout(existing)
  }
  const handle = setTimeout(() => {
    cooldownTimers.delete(activityId)
    const next = { ...coolingIds.value }
    delete next[activityId]
    coolingIds.value = next
  }, COOLDOWN_MS)
  cooldownTimers.set(activityId, handle)
}

function canGrab(activity: SeckillActivity): boolean {
  return (
    phaseOf(activity) === 'ongoing' &&
    remainingOf(activity) > 0 &&
    grabbingId.value === '' &&
    !isCooling(String(activity.id))
  )
}

function actionLabel(activity: SeckillActivity): string {
  const phase = phaseOf(activity)
  if (phase === 'ended') {
    return '已结束'
  }
  if (remainingOf(activity) <= 0) {
    return '已售罄'
  }
  return phase === 'upcoming' ? '即将开抢' : '立即抢购'
}

async function load(): Promise<void> {
  const token = ++loadToken
  loading.value = true
  try {
    const result = await fetchActivities({ page: page.value, size: PAGE_SIZE })
    if (token !== loadToken) {
      return
    }
    activities.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token !== loadToken) {
      return
    }
    activities.value = []
    total.value = 0
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

function handlePageChange(value: number): void {
  page.value = value
  void load()
}

async function handleGrab(activity: SeckillActivity): Promise<void> {
  if (!auth.isAuthenticated) {
    ElMessage.warning('请先登录后再参与秒杀')
    await router.push({ name: 'login', query: { redirect: '/seckill' } })
    return
  }

  const activityId = String(activity.id)
  if (!canGrab(activity)) {
    return
  }

  grabbingId.value = activityId
  startCooldown(activityId)
  try {
    await grab(activityId)
    ElMessage.success('已进入抢购队列')
    grabbedNotice.value = true
    void load()
  } catch (error) {
    // 40900（已售罄/重复参与）与 42900（请求限流）的提示由 http 拦截器统一使用后端
    // message 弹出；这里只在冲突时刷新列表，让按钮尽快反映最新库存。
    if (axios.isAxiosError(error) && error.response?.status === 409) {
      void load()
    }
  } finally {
    grabbingId.value = ''
  }
}

onMounted(() => {
  void load()
  tickTimer = setInterval(() => {
    now.value = Date.now()
  }, 1000)
})

onUnmounted(() => {
  if (tickTimer !== null) {
    clearInterval(tickTimer)
    tickTimer = null
  }
  cooldownTimers.forEach((timer) => clearTimeout(timer))
  cooldownTimers.clear()
})
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">秒杀专区</h1>
        <p class="page__desc">限时低价，库存有限，抢完即止</p>
      </div>
      <RouterLink to="/orders">
        <el-button plain>我的订单</el-button>
      </RouterLink>
    </div>

    <div class="seckill-rules">
      <el-icon class="seckill-rules__icon"><Lightning /></el-icon>
      <p class="seckill-rules__text">
        秒杀规则：活动开始后点击「立即抢购」即进入抢购队列，每人每场限购 1 件，排队订单由系统异步生成。
      </p>
    </div>

    <div v-if="grabbedNotice" class="seckill-notice">
      <el-icon class="seckill-notice__icon"><CircleCheck /></el-icon>
      <span class="seckill-notice__text">
        已进入抢购队列，订单由系统异步生成，请稍后到
        <RouterLink to="/orders" class="seckill-notice__link">我的订单</RouterLink>
        查看。
      </span>
      <button class="seckill-notice__close" type="button" @click="grabbedNotice = false">
        ×
      </button>
    </div>

    <div v-if="loading" class="card-grid">
      <div v-for="n in PAGE_SIZE" :key="n" class="skeleton-card">
        <el-skeleton :rows="4" animated />
      </div>
    </div>

    <el-empty v-else-if="activities.length === 0" description="暂无进行中的秒杀活动">
      <template #extra>
        <RouterLink to="/shops">
          <el-button type="primary">去逛逛</el-button>
        </RouterLink>
      </template>
    </el-empty>

    <template v-else>
      <div class="card-grid">
        <article
          v-for="activity in activities"
          :key="String(activity.id)"
          class="seckill-card"
          :class="{ 'seckill-card--ended': phaseOf(activity) === 'ended' }"
        >
          <div class="seckill-card__head">
            <h2 class="seckill-card__title">{{ activityName(activity) }}</h2>
            <el-tag :type="statusTagType(activity)" size="small">{{ statusLabel(activity) }}</el-tag>
          </div>

          <div class="seckill-card__price">
            <span class="seckill-card__price-now">{{ formatMoney(activity.seckillPrice) }}</span>
            <span v-if="hasOriginalPrice(activity)" class="seckill-card__price-origin">
              {{ formatMoney(activity.originalPrice) }}
            </span>
          </div>

          <div class="seckill-card__stock">
            <div class="seckill-card__stock-head">
              <span>剩余 {{ remainingOf(activity) }} / {{ activity.stock }} 件</span>
              <span>{{ remainingPercent(activity) }}%</span>
            </div>
            <el-progress
              :percentage="remainingPercent(activity)"
              :status="progressStatus(activity)"
              :stroke-width="8"
              :show-text="false"
            />
          </div>

          <p class="seckill-card__time">
            {{ formatDateTime(activity.startAt) }} ~ {{ formatDateTime(activity.endAt) }}
          </p>

          <p class="seckill-card__countdown">{{ countdownText(activity) }}</p>

          <el-button
            class="seckill-card__action"
            :type="phaseOf(activity) === 'ongoing' ? 'danger' : 'default'"
            :disabled="!canGrab(activity)"
            :loading="grabbingId === String(activity.id)"
            @click="handleGrab(activity)"
          >
            {{ actionLabel(activity) }}
          </el-button>
        </article>
      </div>

      <div v-if="total > PAGE_SIZE" class="pagination-bar">
        <el-pagination
          v-model:current-page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          background
          layout="prev, pager, next, total"
          @current-change="handlePageChange"
        />
      </div>
    </template>
  </div>
</template>

<style scoped>
.seckill-rules {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 18px;
  padding: 14px 18px;
  border-radius: var(--lm-radius);
  background: linear-gradient(135deg, #fff7ed, #ffe4e6);
  border: 1px solid #fed7aa;
  color: #9a3412;
}

.seckill-rules__icon {
  margin-top: 2px;
  font-size: 18px;
  color: #e11d48;
  flex-shrink: 0;
}

.seckill-rules__text {
  font-size: 13px;
  line-height: 1.7;
}

.seckill-notice {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 18px;
  padding: 12px 16px;
  border-radius: var(--lm-radius);
  background: #ecfdf5;
  border: 1px solid #a7f3d0;
  color: #065f46;
  font-size: 13px;
}

.seckill-notice__icon {
  margin-top: 2px;
  font-size: 16px;
  color: #059669;
  flex-shrink: 0;
}

.seckill-notice__text {
  line-height: 1.7;
}

.seckill-notice__link {
  color: #047857;
  font-weight: 600;
  text-decoration: underline;
}

.seckill-notice__close {
  margin-left: auto;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
  padding: 0 2px;
}

.seckill-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 20px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  transition: transform 0.18s ease, box-shadow 0.18s ease, border-color 0.18s ease;
}

.seckill-card:hover {
  transform: translateY(-2px);
  box-shadow: var(--lm-shadow-hover);
  border-color: #fecdd3;
}

.seckill-card--ended {
  opacity: 0.72;
  filter: grayscale(0.4);
}

.seckill-card--ended:hover {
  transform: none;
  box-shadow: var(--lm-shadow);
  border-color: var(--lm-border);
}

.seckill-card__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.seckill-card__title {
  font-size: 17px;
  font-weight: 600;
  word-break: break-word;
}

.seckill-card__price {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.seckill-card__price-now {
  color: #e11d48;
  font-size: 26px;
  font-weight: 700;
  line-height: 1.2;
}

.seckill-card__price-origin {
  color: var(--lm-muted);
  font-size: 13px;
  text-decoration: line-through;
}

.seckill-card__stock {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.seckill-card__stock-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--lm-muted);
  font-size: 12px;
}

.seckill-card__time {
  color: var(--lm-muted);
  font-size: 12px;
}

.seckill-card__countdown {
  font-size: 13px;
  font-weight: 600;
  color: #b45309;
  font-variant-numeric: tabular-nums;
}

.seckill-card--ended .seckill-card__countdown {
  color: var(--lm-muted);
}

.seckill-card__action {
  width: 100%;
  margin-top: auto;
}
</style>
