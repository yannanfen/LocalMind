<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import axios from 'axios'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Picture } from '@element-plus/icons-vue'

import { fetchProductDetail } from '@/api/product'
import { fetchShopDetail } from '@/api/shop'
import { useCartStore } from '@/stores/cart'
import type { Product, Shop } from '@/types/api'
import { formatMoney } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const cart = useCartStore()

const productId = computed(() => String(route.params.id ?? ''))
const product = ref<Product | null>(null)
const shop = ref<Shop | null>(null)
const loading = ref(true)
const loadFailed = ref(false)
const notFound = ref(false)
const adding = ref(false)
const buying = ref(false)
const quantity = ref(1)

const purchasable = computed(() => {
  const current = product.value
  return Boolean(current && current.status === 1 && current.stock > 0)
})

const maxQuantity = computed(() => Math.max(1, Math.min(product.value?.stock ?? 0, 99)))

function isNotFound(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 404
}

async function load(): Promise<void> {
  const id = productId.value
  if (!id) {
    loading.value = false
    notFound.value = true
    return
  }

  loading.value = true
  loadFailed.value = false
  notFound.value = false
  product.value = null
  shop.value = null
  quantity.value = 1
  try {
    const detail = await fetchProductDetail(id)
    product.value = detail
  } catch (error) {
    product.value = null
    if (isNotFound(error)) {
      notFound.value = true
    } else {
      loadFailed.value = true
    }
    loading.value = false
    return
  }

  const detail = product.value
  if (detail) {
    loading.value = false
    try {
      shop.value = await fetchShopDetail(String(detail.shopId))
    } catch {
      // 店铺信息仅用于展示与加购，获取失败不影响商品本身浏览
      shop.value = null
    }
    return
  }
  loading.value = false
}

function handleQuantityChange(value: number | undefined): void {
  const raw = typeof value === 'number' && Number.isFinite(value) ? Math.floor(value) : 1
  quantity.value = Math.min(Math.max(raw, 1), maxQuantity.value)
}

async function addToCart(count: number): Promise<boolean> {
  const current = product.value
  if (!current || !purchasable.value) {
    return false
  }

  const currentShopId = String(current.shopId)

  if (cart.items.length > 0 && cart.shopId !== currentShopId) {
    try {
      await ElMessageBox.confirm(
        `购物车中已有「${cart.shopName || '其他店铺'}」的商品，添加「${current.name}」将清空购物车，是否继续？`,
        '切换店铺',
        {
          confirmButtonText: '清空并添加',
          cancelButtonText: '取消',
          type: 'warning'
        }
      )
    } catch {
      return false
    }
    cart.clear()
  }

  const safeCount = Math.min(Math.max(1, Math.floor(count)), maxQuantity.value)
  cart.add({
    productId: String(current.id),
    shopId: currentShopId,
    shopName: shop.value?.name ?? '',
    name: current.name,
    price: Number(current.price),
    stock: Number(current.stock),
    quantity: safeCount
  })
  ElMessage.success(`已将「${current.name}」加入购物车`)
  return true
}

async function handleAddToCart(): Promise<void> {
  if (adding.value) {
    return
  }
  adding.value = true
  try {
    await addToCart(quantity.value)
  } finally {
    adding.value = false
  }
}

async function handleBuyNow(): Promise<void> {
  if (buying.value) {
    return
  }
  buying.value = true
  try {
    const added = await addToCart(quantity.value)
    if (added) {
      await router.push({ name: 'cart' })
    }
  } finally {
    buying.value = false
  }
}

watch(productId, () => {
  void load()
}, { immediate: true })
</script>

<template>
  <div class="page container">
    <div class="page__bar">
      <RouterLink to="/shops" class="back-link">
        <el-icon><ArrowLeft /></el-icon>
        <span>返回店铺列表</span>
      </RouterLink>
    </div>

    <div v-if="loading" class="detail-loading">
      <el-skeleton :rows="6" animated />
    </div>

    <el-result
      v-else-if="notFound"
      icon="warning"
      title="404"
      sub-title="商品不存在或已下架"
    >
      <template #extra>
        <RouterLink to="/shops">
          <el-button type="primary">返回首页</el-button>
        </RouterLink>
      </template>
    </el-result>

    <el-result
      v-else-if="loadFailed || !product"
      icon="warning"
      title="商品加载失败"
      sub-title="网络异常或商品已下架，请稍后重试"
    >
      <template #extra>
        <el-button type="primary" @click="load">重新加载</el-button>
      </template>
    </el-result>

    <section v-else class="product-detail">
      <div class="product-detail__media" aria-hidden="true">
        <el-icon><Picture /></el-icon>
      </div>

      <div class="product-detail__info">
        <div class="detail-hero__title-row">
          <h1 class="page__title">{{ product.name }}</h1>
          <el-tag :type="product.status === 1 ? 'success' : 'info'">
            {{ product.status === 1 ? '在售' : '已下架' }}
          </el-tag>
        </div>

        <p class="detail-meta product-detail__shop">
          <span>所属店铺：</span>
          <RouterLink
            :to="{ name: 'shop-detail', params: { id: product.shopId } }"
            class="product-detail__shop-link"
          >
            {{ shop?.name || '查看所属店铺' }}
          </RouterLink>
        </p>

        <p class="product-detail__price price">{{ formatMoney(product.price) }}</p>
        <p class="muted">库存 {{ product.stock }} 件</p>

        <p class="product-detail__desc">{{ product.description || '暂无描述' }}</p>

        <div class="product-detail__actions">
          <el-input-number
            :model-value="quantity"
            :min="1"
            :max="maxQuantity"
            :disabled="!purchasable"
            @update:model-value="handleQuantityChange"
          />
          <el-button
            type="primary"
            :disabled="!purchasable"
            :loading="adding"
            @click="handleAddToCart"
          >
            加入购物车
          </el-button>
          <el-button
            type="danger"
            :disabled="!purchasable"
            :loading="buying"
            @click="handleBuyNow"
          >
            立即购买
          </el-button>
        </div>

        <p v-if="!purchasable" class="muted">该商品暂不可购买</p>
      </div>
    </section>
  </div>
</template>

<style scoped>
.product-detail {
  display: grid;
  grid-template-columns: 320px minmax(0, 1fr);
  gap: 28px;
  margin-top: 8px;
  padding: 24px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.product-detail__media {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 260px;
  border-radius: 12px;
  background: linear-gradient(135deg, #eff6ff, #e0f2fe);
  color: #93c5fd;
  font-size: 64px;
}

.product-detail__info {
  min-width: 0;
}

.product-detail__shop {
  margin-top: 12px;
}

.product-detail__shop-link {
  color: var(--lm-primary);
}

.product-detail__shop-link:hover {
  text-decoration: underline;
}

.product-detail__price {
  margin: 14px 0 4px;
  font-size: 30px;
  line-height: 1.2;
}

.product-detail__desc {
  margin-top: 18px;
  color: var(--lm-text);
  font-size: 14px;
  line-height: 1.8;
  white-space: pre-wrap;
  word-break: break-word;
}

.product-detail__actions {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 24px;
}

@media (max-width: 900px) {
  .product-detail {
    grid-template-columns: 1fr;
    gap: 18px;
  }

  .product-detail__media {
    min-height: 180px;
  }
}
</style>
