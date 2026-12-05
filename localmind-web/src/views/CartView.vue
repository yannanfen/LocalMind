<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'

import { createOrder } from '@/api/order'
import { useAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'
import type { CartItem } from '@/stores/cart'
import { formatMoney } from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const cart = useCartStore()
const submitting = ref(false)

function handleQtyChange(item: CartItem, value: number | undefined): void {
  cart.updateQty(item.productId, value ?? 1)
}

function removeItem(item: CartItem): void {
  cart.remove(item.productId)
  ElMessage.success(`已移除「${item.name}」`)
}

async function checkout(): Promise<void> {
  if (cart.isEmpty || submitting.value) {
    return
  }
  if (!auth.isAuthenticated) {
    ElMessage.warning('请先登录后再提交订单')
    await router.push({ name: 'login', query: { redirect: '/cart' } })
    return
  }

  submitting.value = true
  try {
    const order = await createOrder({
      shopId: cart.shopId,
      items: cart.items.map((item) => ({
        productId: item.productId,
        quantity: item.quantity
      }))
    })
    ElMessage.success(`订单提交成功，订单号 ${order.orderNo}`)
    cart.clear()
    await router.push({ name: 'orders' })
  } catch {
    // 错误提示已由 http 拦截器统一处理
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">购物车</h1>
        <p class="page__desc">
          {{ cart.isEmpty ? '还没有添加商品' : `共 ${cart.totalQuantity} 件商品` }}
        </p>
      </div>
      <RouterLink to="/shops">
        <el-button plain>继续购物</el-button>
      </RouterLink>
    </div>

    <el-empty v-if="cart.isEmpty" description="购物车还是空的">
      <template #extra>
        <RouterLink to="/shops">
          <el-button type="primary">去逛逛</el-button>
        </RouterLink>
      </template>
    </el-empty>

    <div v-else class="cart-layout">
      <section class="cart-items">
        <article v-for="item in cart.items" :key="item.productId" class="cart-item">
          <div class="cart-item__info">
            <h3>{{ item.name }}</h3>
            <p class="muted">{{ item.shopName || '未知店铺' }}</p>
          </div>
          <div class="cart-item__price">{{ formatMoney(item.price) }}</div>
          <el-input-number
            :model-value="item.quantity"
            :min="1"
            :max="item.stock"
            size="small"
            @update:model-value="handleQtyChange(item, $event)"
          />
          <div class="cart-item__subtotal">{{ formatMoney(item.price * item.quantity) }}</div>
          <el-button text type="danger" @click="removeItem(item)">删除</el-button>
        </article>
      </section>

      <aside class="cart-summary">
        <h2>订单摘要</h2>
        <div class="summary-row">
          <span>商品件数</span>
          <span>{{ cart.totalQuantity }} 件</span>
        </div>
        <div class="summary-row">
          <span>商品金额</span>
          <span>{{ formatMoney(cart.totalAmount) }}</span>
        </div>
        <div class="summary-row summary-row--total">
          <span>合计</span>
          <span class="price">{{ formatMoney(cart.totalAmount) }}</span>
        </div>
        <el-button
          type="primary"
          class="checkout-button"
          :loading="submitting"
          @click="checkout"
        >
          提交订单
        </el-button>
        <p class="muted cart-summary__hint">提交后由服务端重新计算金额并生成待支付订单。</p>
      </aside>
    </div>
  </div>
</template>
