<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Location } from '@element-plus/icons-vue'

import { fetchShopProducts } from '@/api/product'
import { fetchShopDetail } from '@/api/shop'
import { useCartStore } from '@/stores/cart'
import type { Product, Shop } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'

const route = useRoute()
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
        </div>
        <div class="detail-hero__aside">
          <span class="muted">购物车</span>
          <strong class="detail-hero__count">{{ cart.totalQuantity }} 件</strong>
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
          <article v-for="product in products" :key="product.id" class="product-card">
            <div class="product-card__head">
              <h3>{{ product.name }}</h3>
              <el-tag v-if="product.status !== 1" type="info" size="small">已下架</el-tag>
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
                @click="addToCart(product)"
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
