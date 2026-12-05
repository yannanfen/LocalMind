<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  Document,
  Goods,
  Money,
  Present,
  Refresh,
  Shop as ShopIcon,
  Ticket,
  TrendCharts
} from '@element-plus/icons-vue'

import { fetchMyShops, updateShopStatus } from '@/api/merchant'
import type { EntityId, Shop } from '@/types/api'

const shops = ref<Shop[]>([])
const loading = ref(false)
const loadFailed = ref(false)
const togglingId = ref<EntityId | null>(null)

async function loadShops(): Promise<void> {
  loading.value = true
  loadFailed.value = false
  try {
    shops.value = await fetchMyShops()
  } catch {
    shops.value = []
    loadFailed.value = true
  } finally {
    loading.value = false
  }
}

async function toggleShop(shop: Shop, open: boolean): Promise<void> {
  if (togglingId.value) {
    return
  }
  togglingId.value = shop.id
  try {
    await updateShopStatus(shop.id, open)
    shop.status = open ? 1 : 0
    ElMessage.success(open ? `「${shop.name}」已开始营业` : `「${shop.name}」已设为歇业`)
  } catch {
    // 失败时不改本地状态，开关保持原值；错误提示由 http 拦截器统一处理。
  } finally {
    togglingId.value = null
  }
}

function handleShopToggle(shop: Shop, value: boolean | string | number): void {
  void toggleShop(shop, value === true)
}

onMounted(() => {
  void loadShops()
})
</script>

<template>
  <div class="page">
    <div class="page__header">
      <div>
        <h1 class="page__title">商家工作台</h1>
        <p class="page__desc">店铺经营概览、状态管理与常用入口</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="loadShops">刷新</el-button>
    </div>

    <div class="metric-grid">
      <article class="metric-card">
        <span class="metric-card__icon metric-card__icon--blue">
          <el-icon><TrendCharts /></el-icon>
        </span>
        <div class="metric-card__body">
          <p class="metric-card__label">今日订单</p>
          <p class="metric-card__value">--</p>
          <p class="metric-card__hint">待接入：商家订单接口尚未开放</p>
        </div>
      </article>

      <article class="metric-card">
        <span class="metric-card__icon metric-card__icon--rose">
          <el-icon><Money /></el-icon>
        </span>
        <div class="metric-card__body">
          <p class="metric-card__label">今日销售额</p>
          <p class="metric-card__value">--</p>
          <p class="metric-card__hint">待接入：商家统计接口尚未开放</p>
        </div>
      </article>

      <article class="metric-card">
        <span class="metric-card__icon metric-card__icon--amber">
          <el-icon><Ticket /></el-icon>
        </span>
        <div class="metric-card__body">
          <p class="metric-card__label">券核销</p>
          <p class="metric-card__value">--</p>
          <p class="metric-card__hint">待接入：核销记录接口尚未开放</p>
        </div>
      </article>
    </div>

    <div class="dashboard-grid">
      <section class="panel">
        <div class="panel__head">
          <h2 class="panel__title">
            <el-icon><ShopIcon /></el-icon>
            店铺状态
          </h2>
          <span class="muted">共 {{ shops.length }} 家</span>
        </div>

        <el-skeleton v-if="loading" :rows="3" animated />

        <el-result
          v-else-if="loadFailed"
          icon="error"
          title="店铺加载失败"
          sub-title="请检查网络后重试"
        >
          <template #extra>
            <el-button type="primary" @click="loadShops">重新加载</el-button>
          </template>
        </el-result>

        <el-empty v-else-if="shops.length === 0" description="暂无店铺，请联系运营开通" />

        <ul v-else class="shop-list">
          <li v-for="shop in shops" :key="shop.id" class="shop-row">
            <div class="shop-row__info">
              <div class="shop-row__title">
                <span>{{ shop.name }}</span>
                <el-tag :type="shop.status === 1 ? 'success' : 'info'" size="small">
                  {{ shop.status === 1 ? '营业中' : '已歇业' }}
                </el-tag>
              </div>
              <p class="muted">{{ shop.category || '未分类' }} · {{ shop.address || '地址待补充' }}</p>
            </div>
            <el-switch
              :model-value="shop.status === 1"
              :loading="togglingId === shop.id"
              :disabled="togglingId !== null && togglingId !== shop.id"
              inline-prompt
              active-text="营业"
              inactive-text="歇业"
              @change="handleShopToggle(shop, $event)"
            />
          </li>
        </ul>
      </section>

      <section class="panel">
        <div class="panel__head">
          <h2 class="panel__title">快捷入口</h2>
        </div>

        <div class="quick-links">
          <RouterLink to="/merchant/products" class="quick-link">
            <span class="quick-link__icon"><el-icon><Goods /></el-icon></span>
            <span class="quick-link__body">
              <span class="quick-link__title">商品管理</span>
              <span class="quick-link__desc">上架、改价与库存维护</span>
            </span>
            <el-icon class="quick-link__arrow"><ArrowRight /></el-icon>
          </RouterLink>

          <RouterLink to="/merchant/marketing" class="quick-link">
            <span class="quick-link__icon"><el-icon><Present /></el-icon></span>
            <span class="quick-link__body">
              <span class="quick-link__title">营销中心</span>
              <span class="quick-link__desc">优惠券模板与秒杀活动</span>
            </span>
            <el-icon class="quick-link__arrow"><ArrowRight /></el-icon>
          </RouterLink>

          <RouterLink to="/merchant/kb" class="quick-link">
            <span class="quick-link__icon"><el-icon><Document /></el-icon></span>
            <span class="quick-link__body">
              <span class="quick-link__title">知识库</span>
              <span class="quick-link__desc">上传资料，供 AI 客服检索</span>
            </span>
            <el-icon class="quick-link__arrow"><ArrowRight /></el-icon>
          </RouterLink>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.metric-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
}

.metric-card {
  display: flex;
  gap: 14px;
  padding: 20px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.metric-card__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 12px;
  font-size: 22px;
  flex-shrink: 0;
}

.metric-card__icon--blue {
  background: #eff6ff;
  color: #2563eb;
}

.metric-card__icon--rose {
  background: #fff1f2;
  color: #e11d48;
}

.metric-card__icon--amber {
  background: #fffbeb;
  color: #d97706;
}

.metric-card__body {
  min-width: 0;
}

.metric-card__label {
  color: var(--lm-muted);
  font-size: 13px;
}

.metric-card__value {
  font-size: 26px;
  font-weight: 700;
  line-height: 1.3;
}

.metric-card__hint {
  color: var(--lm-muted);
  font-size: 12px;
}

.dashboard-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr);
  gap: 16px;
  margin-top: 20px;
}

.panel {
  padding: 20px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.panel__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.panel__title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 16px;
  font-weight: 600;
}

.shop-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.shop-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 12px 14px;
  border: 1px solid var(--lm-border);
  border-radius: 10px;
}

.shop-row__title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}

.quick-links {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.quick-link {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--lm-border);
  border-radius: 10px;
  transition: border-color 0.18s ease, background 0.18s ease;
}

.quick-link:hover,
.quick-link:focus-visible {
  border-color: #bfdbfe;
  background: #f8fbff;
  outline: none;
}

.quick-link__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: var(--lm-primary-soft);
  color: var(--lm-primary);
  font-size: 18px;
  flex-shrink: 0;
}

.quick-link__body {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.quick-link__title {
  font-weight: 600;
}

.quick-link__desc {
  color: var(--lm-muted);
  font-size: 12px;
}

.quick-link__arrow {
  margin-left: auto;
  color: var(--lm-muted);
}

@media (max-width: 900px) {
  .metric-grid,
  .dashboard-grid {
    grid-template-columns: 1fr;
  }
}
</style>
