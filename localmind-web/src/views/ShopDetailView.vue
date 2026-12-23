<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Location, Picture } from '@element-plus/icons-vue'

import { fetchShopProducts } from '@/api/product'
import { fetchShopDetail } from '@/api/shop'
import { useCartStore } from '@/stores/cart'
import type { EntityId, Product, Shop } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const cart = useCartStore()

const shopId = computed(() => String(route.params.id ?? ''))
const shop = ref<Shop | null>(null)
const products = ref<Product[]>([])
const loading = ref(true)
const loadFailed = ref(false)

async function load(): Promise<void> {
  if (!shopId.value) {
    loading.value = false
    loadFailed.value = true
    return
  }

  loading.value = true
  loadFailed.value = false
  try {
    const [shopResult, productResult] = await Promise.all([
      fetchShopDetail(shopId.value),
      fetchShopProducts(shopId.value, { page: 1, size: 50 })
    ])
    shop.value = shopResult
    products.value = productResult.records ?? []
  } catch {
    shop.value = null
    products.value = []
    loadFailed.value = true
  } finally {
    loading.value = false
  }
}

async function addToCart(product: Product): Promise<void> {
  if (!shop.value) {
    return
  }
  if (shop.value.status !== 1) {
    ElMessage.warning('店铺当前休息中，暂不可下单')
    return
  }
  if (product.status !== 1 || product.stock <= 0) {
    ElMessage.warning('该商品暂不可购买')
    return
  }

  const currentShop = shop.value
  const currentShopId = String(currentShop.id)

  if (cart.items.length > 0 && cart.shopId !== currentShopId) {
    try {
      await ElMessageBox.confirm(
        `购物车中已有「${cart.shopName || '其他店铺'}」的商品，添加「${product.name}」将清空购物车，是否继续？`,
        '切换店铺',
        {
          confirmButtonText: '清空并添加',
          cancelButtonText: '取消',
          type: 'warning'
        }
      )
    } catch {
      return
    }
    cart.clear()
  }

  cart.add({
    productId: String(product.id),
    shopId: currentShopId,
    shopName: currentShop.name,
    name: product.name,
    price: Number(product.price),
    stock: Number(product.stock)
  })
  ElMessage.success(`已将「${product.name}」加入购物车`)
}

function openProduct(productId: EntityId): void {
  void router.push({ name: 'product-detail', params: { id: String(productId) } })
}

watch(shopId, () => {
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
      v-else-if="loadFailed || !shop"
      icon="warning"
      title="店铺加载失败"
      sub-title="店铺可能不存在或网络异常，请稍后重试"
    >
      <template #extra>
        <el-button type="primary" @click="load">重新加载</el-button>
      </template>
    </el-result>

    <template v-else>
      <section class="detail-hero">
        <div class="detail-hero__info">
          <div class="detail-hero__title-row">
            <h1 class="page__title">{{ shop.name }}</h1>
            <el-tag :type="shop.status === 1 ? 'success' : 'info'">
              {{ shop.status === 1 ? '营业中' : '休息中' }}
            </el-tag>
          </div>
          <p class="detail-meta">
            <el-icon><Location /></el-icon>
            <span>{{ shop.address || '地址待补充' }}</span>
          </p>
          <p class="detail-meta">
            分类：{{ shop.category || '未分类' }} · 入驻时间：{{ formatDateTime(shop.createdAt) }}
          </p>
          <p v-if="shop.businessHours" class="detail-meta">营业时间：{{ shop.businessHours }}</p>
          <p v-if="shop.avgPrice" class="detail-meta">人均参考：{{ shop.avgPrice }}</p>
          <p v-if="shop.signatureDishes" class="detail-meta">招牌推荐：{{ shop.signatureDishes }}</p>
          <p v-if="shop.sourceUrl" class="detail-meta detail-source">
            <span v-if="shop.sourceCollectedAt">公开信息采集于 {{ shop.sourceCollectedAt }} · 来源：</span>
            <template v-for="(url, index) in shop.sourceUrl.split(/\s+/)" :key="url">
              <a :href="url" target="_blank" rel="noopener noreferrer">链接{{ index + 1 }}</a><span> </span>
            </template>
          </p>
          <p v-if="shop.sourceUrl" class="detail-disclaimer">
            以上公开信息由平台整理，仅供演示参考，不构成商家承诺；营业时间、价格等以门店实际为准。
          </p>
        </div>
        <div class="detail-hero__aside">
          <span class="muted">购物车</span>
          <strong class="detail-hero__count">{{ cart.totalQuantity }} 件</strong>
          <RouterLink :to="{ name: 'ai-chat', query: { shopId: String(shop.id) } }">
            <el-button type="success" plain>问 AI</el-button>
          </RouterLink>
          <RouterLink to="/cart">
            <el-button type="primary" plain>去购物车</el-button>
          </RouterLink>
        </div>
      </section>

      <section class="page__section">
        <div class="page__header">
          <div>
            <h2 class="page__title">在售商品</h2>
            <p class="page__desc">共 {{ products.length }} 件商品，价格以结算页为准</p>
          </div>
        </div>

        <el-empty v-if="products.length === 0" description="本店暂无商品" />

        <div v-else class="card-grid card-grid--products">
          <article
            v-for="product in products"
            :key="product.id"
            class="product-card product-card--clickable"
            role="link"
            tabindex="0"
            @click="openProduct(product.id)"
            @keyup.enter="openProduct(product.id)"
          >
            <div class="product-card__media" aria-hidden="true">
              <el-icon><Picture /></el-icon>
            </div>
            <div class="product-card__head">
              <h3 class="product-card__title">{{ product.name }}</h3>
              <el-tag
                :type="product.status === 1 ? 'success' : 'info'"
                size="small"
              >
                {{ product.status === 1 ? '在售' : '已下架' }}
              </el-tag>
            </div>
            <p class="product-card__desc">{{ product.description || '暂无描述' }}</p>
            <div class="product-card__foot">
              <div class="product-card__price">
                <span class="price">{{ formatMoney(product.price) }}</span>
                <span class="muted">库存 {{ product.stock }}</span>
              </div>
              <el-button
                type="primary"
                size="small"
                :disabled="product.status !== 1 || product.stock <= 0"
                @click.stop="addToCart(product)"
              >
                {{ product.stock <= 0 ? '已售罄' : '加入购物车' }}
              </el-button>
            </div>
          </article>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.product-card--clickable {
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease, border-color 0.18s ease;
}

.product-card--clickable:hover,
.product-card--clickable:focus-visible {
  transform: translateY(-2px);
  box-shadow: var(--lm-shadow-hover);
  border-color: #bfdbfe;
  outline: none;
}

.product-card__media {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 140px;
  border-radius: 10px;
  background: linear-gradient(135deg, #eff6ff, #e0f2fe);
  color: #93c5fd;
  font-size: 40px;
}

.product-card__title {
  font-size: 16px;
  font-weight: 600;
}

.product-card__desc {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-word;
}

.product-card--clickable:hover .product-card__title,
.product-card--clickable:focus-visible .product-card__title {
  color: var(--lm-primary);
}

.detail-source {
  font-size: 13px;
  word-break: break-all;
}

.detail-source a {
  color: var(--lm-primary);
  margin-right: 4px;
}

.detail-disclaimer {
  margin: 6px 0 0;
  padding: 6px 10px;
  border: 1px solid #fde68a;
  border-radius: 8px;
  background: #fffbeb;
  color: #92400e;
  font-size: 12px;
  line-height: 1.6;
}
</style>
