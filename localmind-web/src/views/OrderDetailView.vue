<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft } from '@element-plus/icons-vue'

import { cancelOrder, fetchOrderDetail } from '@/api/order'
import type { Order } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'
import { canCancelOrder, orderStatusMeta } from '@/utils/order'

const route = useRoute()

const orderNo = computed(() => String(route.params.orderNo ?? ''))
const order = ref<Order | null>(null)
const loading = ref(true)
const loadFailed = ref(false)
const notFound = ref(false)
const canceling = ref(false)

function isNotFound(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 404
}

function hasDiscount(current: Order): boolean {
  return Number(current.discountAmount ?? 0) > 0
}

function itemSubtotal(price: number, quantity: number): number {
  return Number(price) * Number(quantity)
}

async function load(): Promise<void> {
  const no = orderNo.value
  if (!no) {
    loading.value = false
    notFound.value = true
    return
  }

  loading.value = true
  loadFailed.value = false
  notFound.value = false
  try {
    order.value = await fetchOrderDetail(no)
  } catch (error) {
    order.value = null
    if (isNotFound(error)) {
      notFound.value = true
    } else {
      loadFailed.value = true
    }
  } finally {
    loading.value = false
  }
}

async function handleCancel(): Promise<void> {
  const current = order.value
  if (!current || canceling.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定取消订单 ${current.orderNo} 吗？取消后不可恢复。`,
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

  canceling.value = true
  try {
    await cancelOrder(current.orderNo)
    ElMessage.success('订单已取消')
    try {
      // 静默刷新状态，避免整页回到骨架屏
      order.value = await fetchOrderDetail(current.orderNo)
    } catch {
      // 刷新失败不影响取消结果，保留旧数据并允许用户手动重试
    }
  } catch (error) {
    // 40900（状态不允许取消）等错误由 http 拦截器使用后端 message 提示；
    // 冲突时刷新详情，让页面状态与后端保持一致。
    if (axios.isAxiosError(error) && error.response?.status === 409) {
      void load()
    }
  } finally {
    canceling.value = false
  }
}

watch(orderNo, () => {
  void load()
}, { immediate: true })
</script>

<template>
  <div class="page container">
    <div class="page__bar">
      <RouterLink to="/orders" class="back-link">
        <el-icon><ArrowLeft /></el-icon>
        <span>返回订单列表</span>
      </RouterLink>
    </div>

    <div v-if="loading" class="detail-loading">
      <el-skeleton :rows="6" animated />
    </div>

    <el-result v-else-if="notFound" icon="warning" title="404" sub-title="订单不存在或无权查看">
      <template #extra>
        <RouterLink to="/orders">
          <el-button type="primary">返回订单列表</el-button>
        </RouterLink>
      </template>
    </el-result>

    <el-result
      v-else-if="loadFailed || !order"
      icon="warning"
      title="订单加载失败"
      sub-title="网络异常或订单已失效，请稍后重试"
    >
      <template #extra>
        <el-button type="primary" @click="load">重新加载</el-button>
      </template>
    </el-result>

    <template v-else>
      <section class="order-hero">
        <div class="order-hero__main">
          <div class="order-hero__title-row">
            <h1 class="page__title">订单详情</h1>
            <el-tag :type="orderStatusMeta(order.status).type">
              {{ orderStatusMeta(order.status).label }}
            </el-tag>
          </div>
          <p class="order-hero__no">{{ order.orderNo }}</p>
          <p class="muted">支付截止时间：{{ formatDateTime(order.expireAt) }}</p>
        </div>

        <div class="order-hero__aside">
          <span class="muted">应付金额</span>
          <span class="order-hero__amount price">{{ formatMoney(order.payAmount) }}</span>
          <el-button
            v-if="canCancelOrder(order.status)"
            type="danger"
            plain
            :loading="canceling"
            @click="handleCancel"
          >
            取消订单
          </el-button>
        </div>
      </section>

      <el-alert
        class="order-pay-hint"
        type="info"
        :closable="false"
        show-icon
        title="支付回调由后端模拟，本页不发起"
      >
        <template #default>
          <p class="order-pay-hint__text">
            支付回调由后端模拟，本页不发起；订单支付状态以服务端回调结果为准，刷新本页即可查看最新状态。
          </p>
        </template>
      </el-alert>

      <div class="order-detail">
        <section class="order-items">
          <h2 class="order-section__title">商品明细</h2>
          <div class="order-items__head">
            <span>商品</span>
            <span>单价</span>
            <span>数量</span>
            <span>小计</span>
          </div>
          <article v-for="item in order.items" :key="item.productId" class="order-item">
            <div class="order-item__info">
              <RouterLink
                :to="{ name: 'product-detail', params: { id: item.productId } }"
                class="order-item__name"
              >
                {{ item.productName }}
              </RouterLink>
            </div>
            <span class="order-item__price">{{ formatMoney(item.price) }}</span>
            <span class="order-item__qty">× {{ item.quantity }}</span>
            <span class="order-item__subtotal">
              {{ formatMoney(itemSubtotal(item.price, item.quantity)) }}
            </span>
          </article>
        </section>

        <aside class="order-summary">
          <h2 class="order-section__title">金额</h2>
          <div class="summary-row">
            <span>商品金额</span>
            <span>{{ formatMoney(order.totalAmount) }}</span>
          </div>
          <div v-if="hasDiscount(order)" class="summary-row">
            <span>优惠金额</span>
            <span>- {{ formatMoney(order.discountAmount) }}</span>
          </div>
          <div class="summary-row summary-row--total">
            <span>应付金额</span>
            <span class="price">{{ formatMoney(order.payAmount) }}</span>
          </div>

          <template v-if="order.address || order.remark">
            <h2 class="order-section__title order-section__title--sub">其他信息</h2>
            <div v-if="order.address" class="order-extra">
              <span class="muted">收货地址</span>
              <span class="order-extra__text">{{ order.address }}</span>
            </div>
            <div v-if="order.remark" class="order-extra">
              <span class="muted">订单备注</span>
              <span class="order-extra__text">{{ order.remark }}</span>
            </div>
          </template>
        </aside>
      </div>
    </template>
  </div>
</template>

<style scoped>
.order-hero {
  display: flex;
  justify-content: space-between;
  gap: 24px;
  padding: 22px 24px;
  margin-top: 8px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.order-hero__main {
  min-width: 0;
}

.order-hero__title-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.order-hero__no {
  margin: 10px 0 4px;
  font-family: 'SFMono-Regular', Consolas, 'Liberation Mono', monospace;
  font-size: 14px;
  font-weight: 600;
  word-break: break-all;
}

.order-hero__aside {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  justify-content: center;
  gap: 8px;
  min-width: 180px;
  padding-left: 24px;
  border-left: 1px solid var(--lm-border);
}

.order-hero__amount {
  font-size: 26px;
  line-height: 1.2;
}

.order-pay-hint {
  margin-top: 16px;
}

.order-pay-hint__text {
  font-size: 13px;
  line-height: 1.7;
}

.order-detail {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 20px;
  align-items: start;
  margin-top: 16px;
}

.order-items,
.order-summary {
  padding: 20px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.order-section__title {
  margin-bottom: 14px;
  font-size: 16px;
  font-weight: 600;
}

.order-section__title--sub {
  margin-top: 20px;
}

.order-items__head,
.order-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 90px 70px 100px;
  gap: 12px;
  align-items: center;
}

.order-items__head {
  padding-bottom: 10px;
  border-bottom: 1px solid var(--lm-border);
  color: var(--lm-muted);
  font-size: 12px;
}

.order-items__head span:not(:first-child),
.order-item > .order-item__price,
.order-item > .order-item__qty,
.order-item > .order-item__subtotal {
  text-align: right;
}

.order-item {
  padding: 14px 0;
  border-bottom: 1px dashed var(--lm-border);
  font-size: 13px;
}

.order-item:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.order-item__name {
  font-weight: 600;
  word-break: break-word;
}

.order-item__name:hover {
  color: var(--lm-primary);
}

.order-item__subtotal {
  font-weight: 600;
}

.order-extra {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 0;
}

.order-extra__text {
  font-size: 13px;
  line-height: 1.7;
  word-break: break-word;
}

.order-summary {
  position: sticky;
  top: 88px;
}

@media (max-width: 900px) {
  .order-hero {
    flex-direction: column;
  }

  .order-hero__aside {
    align-items: flex-start;
    min-width: 0;
    padding-top: 16px;
    padding-left: 0;
    border-top: 1px solid var(--lm-border);
    border-left: none;
  }

  .order-detail {
    grid-template-columns: 1fr;
  }

  .order-summary {
    position: static;
  }
}

@media (max-width: 600px) {
  .order-items__head {
    display: none;
  }

  .order-item {
    grid-template-columns: minmax(0, 1fr) auto;
    grid-template-areas:
      'info subtotal'
      'price qty';
    row-gap: 6px;
  }

  .order-item__info {
    grid-area: info;
  }

  .order-item__price {
    grid-area: price;
    text-align: left;
  }

  .order-item__qty {
    grid-area: qty;
  }

  .order-item__subtotal {
    grid-area: subtotal;
  }
}
</style>
