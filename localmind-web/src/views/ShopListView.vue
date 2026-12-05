<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Location } from '@element-plus/icons-vue'

import { fetchShops } from '@/api/shop'
import type { EntityId, Shop } from '@/types/api'
import { formatDateTime } from '@/utils/format'

const PAGE_SIZE = 9
const CATEGORIES = ['快餐简餐', '饮品甜点', '小吃夜宵', '生鲜果蔬']

const router = useRouter()
const shops = ref<Shop[]>([])
const total = ref(0)
const page = ref(1)
const category = ref('')
const loading = ref(false)

async function load(): Promise<void> {
  loading.value = true
  try {
    const result = await fetchShops({
      category: category.value || undefined,
      page: page.value,
      size: PAGE_SIZE
    })
    shops.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    shops.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function handleCategory(value: unknown): void {
  category.value = typeof value === 'string' ? value : ''
  page.value = 1
  void load()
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
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">附近好店</h1>
        <p class="page__desc">发现本地优质商家，支持分类筛选与分页浏览</p>
      </div>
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
          <el-option v-for="item in CATEGORIES" :key="item" :label="item" :value="item" />
        </el-select>
      </div>
    </div>

    <div v-if="loading" class="card-grid">
      <div v-for="n in PAGE_SIZE" :key="n" class="skeleton-card">
        <el-skeleton :rows="4" animated />
      </div>
    </div>

    <el-empty v-else-if="shops.length === 0" description="该分类下暂无店铺">
      <template #extra>
        <el-button v-if="category" @click="resetCategory">查看全部分类</el-button>
      </template>
    </el-empty>

    <template v-else>
      <div class="card-grid">
        <article
          v-for="shop in shops"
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
