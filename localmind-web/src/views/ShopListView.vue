<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Lightning, Location, Search } from '@element-plus/icons-vue'

import { fetchShops } from '@/api/shop'
import type { EntityId, Shop } from '@/types/api'
import { formatDateTime } from '@/utils/format'

const PAGE_SIZE = 9
const SEARCH_DEBOUNCE = 300
const CATEGORIES = ['快餐简餐', '饮品甜点', '小吃夜宵', '生鲜果蔬']

const router = useRouter()
const shops = ref<Shop[]>([])
const total = ref(0)
const page = ref(1)
const category = ref('')
const keyword = ref('')
const appliedKeyword = ref('')
const loading = ref(false)
let searchTimer: ReturnType<typeof setTimeout> | null = null
let loadToken = 0

const filteredShops = computed<Shop[]>(() => {
  const query = appliedKeyword.value.trim().toLowerCase()
  if (!query) {
    return shops.value
  }
  return shops.value.filter((shop) => {
    const name = shop.name.toLowerCase()
    const address = (shop.address ?? '').toLowerCase()
    return name.includes(query) || address.includes(query)
  })
})

async function load(): Promise<void> {
  const token = ++loadToken
  loading.value = true
  try {
    const result = await fetchShops({
      category: category.value || undefined,
      page: page.value,
      size: PAGE_SIZE
    })
    if (token !== loadToken) {
      return
    }
    shops.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token !== loadToken) {
      return
    }
    shops.value = []
    total.value = 0
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

function handleCategory(value: unknown): void {
  category.value = typeof value === 'string' ? value : ''
  page.value = 1
  void load()
}

function applyKeyword(next: string): void {
  if (next === appliedKeyword.value) {
    return
  }
  appliedKeyword.value = next
  if (page.value !== 1) {
    page.value = 1
    void load()
  }
}

function handleKeywordInput(value: string): void {
  keyword.value = value
  if (searchTimer !== null) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
  if (!value.trim()) {
    applyKeyword('')
    return
  }
  searchTimer = setTimeout(() => {
    searchTimer = null
    applyKeyword(value.trim())
  }, SEARCH_DEBOUNCE)
}

function clearKeyword(): void {
  if (searchTimer !== null) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
  keyword.value = ''
  appliedKeyword.value = ''
}

function handlePageChange(value: number): void {
  page.value = value
  void load()
}

function resetCategory(): void {
  category.value = ''
  page.value = 1
  void load()
}

function openShop(shopId: EntityId): void {
  void router.push({ name: 'shop-detail', params: { id: String(shopId) } })
}

onMounted(() => {
  void load()
})

onBeforeUnmount(() => {
  if (searchTimer !== null) {
    clearTimeout(searchTimer)
    searchTimer = null
  }
})
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">附近好店</h1>
        <p class="page__desc">发现本地优质商家，支持搜索、分类筛选与分页浏览</p>
      </div>
    </div>

    <div class="toolbar">
      <el-input
        :model-value="keyword"
        class="toolbar__search"
        placeholder="搜索店铺名称或地址"
        clearable
        :prefix-icon="Search"
        @update:model-value="handleKeywordInput"
      />
      <div class="filter-bar">
        <el-select
          :model-value="category"
          class="filter-bar__select"
          placeholder="全部分类"
          clearable
          filterable
          allow-create
          default-first-option
          @update:model-value="handleCategory"
        >
          <el-option label="全部" value="" />
          <el-option v-for="item in CATEGORIES" :key="item" :label="item" :value="item" />
        </el-select>
      </div>
    </div>

    <RouterLink to="/seckill" class="seckill-entry">
      <span class="seckill-entry__icon">
        <el-icon><Lightning /></el-icon>
      </span>
      <span class="seckill-entry__body">
        <span class="seckill-entry__title">秒杀专区</span>
        <span class="seckill-entry__desc">限时低价，整点开抢</span>
      </span>
      <el-icon class="seckill-entry__arrow"><ArrowRight /></el-icon>
    </RouterLink>

    <div v-if="loading" class="card-grid">
      <div v-for="n in PAGE_SIZE" :key="n" class="skeleton-card">
        <el-skeleton :rows="4" animated />
      </div>
    </div>

    <el-empty
      v-else-if="shops.length === 0"
      :description="category ? '该分类下暂无店铺' : '暂无店铺'"
    >
      <template #extra>
        <el-button v-if="category" @click="resetCategory">查看全部分类</el-button>
      </template>
    </el-empty>

    <el-empty v-else-if="filteredShops.length === 0" description="没有匹配的店铺">
      <template #extra>
        <el-button @click="clearKeyword">清空搜索</el-button>
      </template>
    </el-empty>

    <template v-else>
      <div class="card-grid">
        <article
          v-for="shop in filteredShops"
          :key="shop.id"
          class="shop-card"
          role="link"
          tabindex="0"
          @click="openShop(shop.id)"
          @keyup.enter="openShop(shop.id)"
        >
          <div class="shop-card__head">
            <h2 class="shop-card__title">{{ shop.name }}</h2>
            <el-tag :type="shop.status === 1 ? 'success' : 'info'" size="small">
              {{ shop.status === 1 ? '营业中' : '休息中' }}
            </el-tag>
          </div>

          <el-tag class="shop-card__category" size="small" effect="plain">
            {{ shop.category || '未分类' }}
          </el-tag>

          <p class="shop-card__address">
            <el-icon><Location /></el-icon>
            <span>{{ shop.address || '地址待补充' }}</span>
          </p>

          <div class="shop-card__foot">
            <span class="muted">创建于 {{ formatDateTime(shop.createdAt) }}</span>
            <el-button type="primary" link @click.stop="openShop(shop.id)">
              查看详情
              <el-icon class="el-icon--right"><ArrowRight /></el-icon>
            </el-button>
          </div>
        </article>
      </div>

      <div class="pagination-bar">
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
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 18px;
}

.toolbar__search {
  max-width: 360px;
}

.seckill-entry {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 20px;
  padding: 16px 20px;
  border-radius: var(--lm-radius);
  background: linear-gradient(135deg, #f97316, #e11d48);
  color: #fff;
  box-shadow: 0 10px 24px rgba(225, 29, 72, 0.18);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}

.seckill-entry:hover,
.seckill-entry:focus-visible {
  transform: translateY(-2px);
  box-shadow: 0 14px 30px rgba(225, 29, 72, 0.28);
  outline: none;
}

.seckill-entry__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.18);
  font-size: 22px;
  flex-shrink: 0;
}

.seckill-entry__body {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.seckill-entry__title {
  font-size: 16px;
  font-weight: 700;
}

.seckill-entry__desc {
  font-size: 12px;
  opacity: 0.9;
}

.seckill-entry__arrow {
  margin-left: auto;
  font-size: 18px;
}

@media (max-width: 900px) {
  .toolbar {
    flex-direction: column;
    align-items: stretch;
  }

  .toolbar__search {
    max-width: none;
  }
}
</style>
