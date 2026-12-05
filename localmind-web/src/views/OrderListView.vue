<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowRight, Refresh } from '@element-plus/icons-vue'

import { cancelOrder, fetchOrders } from '@/api/order'
import type { OrderBrief } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'
import { canCancelOrder, orderStatusMeta } from '@/utils/order'

const PAGE_SIZE = 10

interface StatusTab {
  label: string
  value: string
}

const STATUS_TABS: StatusTab[] = [
  { label: '全部', value: '' },
  { label: '待支付', value: 'CREATED' },
  { label: '已支付', value: 'PAID' },
  { label: '已取消', value: 'CANCELLED' },
  { label: '已完成', value: 'COMPLETED' }
]

const router = useRouter()
const orders = ref<OrderBrief[]>([])
const total = ref(0)
const page = ref(1)
const status = ref('')
const loading = ref(false)
const cancelingNo = ref('')
let loadToken = 0

function emptyDescription(): string {
  if (!status.value) {
    return '还没有订单'
  }
  const tab = STATUS_TABS.find((item) => item.value === status.value)
  return tab ? `暂无「${tab.label}」订单` : '暂无订单'
}

async function load(): Promise<void> {
  const token = ++loadToken
  loading.value = true
  try {
    const result = await fetchOrders({
      status: status.value || undefined,
      page: page.value,
      size: PAGE_SIZE
    })
    if (token !== loadToken) {
      return
    }
    orders.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token !== loadToken) {
      return
    }
    orders.value = []
    total.value = 0
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

function handleStatusChange(value: unknown): void {
  const next = typeof value === 'string' ? value : ''
  if (next === status.value) {
    return
  }
  status.value = next
  page.value = 1
  void load()
}

function handlePageChange(value: number): void {
  page.value = value
  void load()
}

function openDetail(orderNo: string): void {
  void router.push({ name: 'order-detail', params: { orderNo } })
}

async function handleCancel(order: OrderBrief): Promise<void> {
  if (cancelingNo.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定取消订单 ${order.orderNo} 吗？取消后不可恢复。`,
      '取消订单',
      {
        confirmButtonText: '确定取消',
        cancelButtonText: '再想想',
        type: 'warning'
      }
    )
  } catch {
    return
  }

  cancelingNo.value = order.orderNo
  try {
    await cancelOrder(order.orderNo)
    ElMessage.success('订单已取消')
    await load()
  } catch (error) {
    // 40900（状态不允许取消）等业务错误由 http 拦截器使用后端 message 提示；
    // 冲突说明列表中的状态已过期，刷新一次拿最新数据。
    if (axios.isAxiosError(error) && error.response?.status === 409) {
      void load()
    }
  } finally {
    cancelingNo.value = ''
  }
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">我的订单</h1>
        <p class="page__desc">查看订单状态、金额明细，待支付订单可随时取消</p>
      </div>
      <div class="order-actions">
        <RouterLink to="/seckill">
          <el-button plain>去秒杀</el-button>
        </RouterLink>
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <el-tabs
      class="order-tabs"
      :model-value="status"
      @update:model-value="handleStatusChange"
    >
      <el-tab-pane
        v-for="tab in STATUS_TABS"
        :key="tab.value"
        :label="tab.label"
        :name="tab.value"
      />
    </el-tabs>

    <div v-if="loading" class="order-list">
      <div v-for="n in 3" :key="n" class="skeleton-card">
        <el-skeleton :rows="3" animated />
      </div>
    </div>

    <el-empty v-else-if="orders.length === 0" :description="emptyDescription()">
      <template #extra>
        <RouterLink to="/shops">
          <el-button type="primary">去逛逛</el-button>
        </RouterLink>
      </template>
    </el-empty>

    <template v-else>
      <div class="order-list">
        <article v-for="order in orders" :key="order.orderNo" class="order-card">
          <div class="order-card__head">
            <div class="order-card__no">
              <span class="muted">订单号</span>
              <span class="order-card__no-text">{{ order.orderNo }}</span>
            </div>
            <el-tag :type="orderStatusMeta(order.status).type" size="small">
              {{ orderStatusMeta(order.status).label }}
            </el-tag>
          </div>

          <div class="order-card__body">
            <div class="order-card__meta">
              <span class="muted">下单时间</span>
              <span>{{ formatDateTime(order.createdAt) }}</span>
            </div>
            <div class="order-card__meta">
              <span class="muted">订单金额</span>
              <span>
                <span class="price">{{ formatMoney(order.payAmount) }}</span>
                <span
                  v-if="Number(order.totalAmount) !== Number(order.payAmount)"
                  class="order-card__origin"
                >
                  {{ formatMoney(order.totalAmount) }}
                </span>
              </span>
            </div>
          </div>

          <div class="order-card__actions">
            <el-button
              v-if="canCancelOrder(order.status)"
              :loading="cancelingNo === order.orderNo"
              @click="handleCancel(order)"
            >
              取消订单
            </el-button>
            <el-button type="primary" plain @click="openDetail(order.orderNo)">
              查看详情
              <el-icon class="el-icon--right"><ArrowRight /></el-icon>
            </el-button>
          </div>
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
.order-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.order-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.order-tabs {
  margin-bottom: 8px;
}

.order-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.order-card {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px 20px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}

.order-card:hover {
  border-color: #bfdbfe;
  box-shadow: var(--lm-shadow-hover);
}

.order-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.order-card__no {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.order-card__no-text {
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', monospace;
  font-size: 14px;
  font-weight: 600;
  word-break: break-all;
}

.order-card__body {
  display: flex;
  align-items: center;
  gap: 32px;
  flex-wrap: wrap;
}

.order-card__meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 13px;
}

.order-card__origin {
  margin-left: 8px;
  color: var(--lm-muted);
  font-size: 12px;
  font-weight: 400;
  text-decoration: line-through;
}

.order-card__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 12px;
  border-top: 1px dashed var(--lm-border);
}

.order-card__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

@media (max-width: 600px) {
  .order-card__body {
    gap: 8px;
    flex-direction: column;
    align-items: flex-start;
  }

  .order-card__actions {
    justify-content: flex-start;
  }
}
</style>
