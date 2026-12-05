<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown } from '@element-plus/icons-vue'

import { useAuthStore } from '@/stores/auth'
import { useCartStore } from '@/stores/cart'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const cart = useCartStore()

const activeMenu = computed(() => {
  if (route.path.startsWith('/shops')) {
    return '/shops'
  }
  if (route.path.startsWith('/merchant')) {
    return '/merchant'
  }
  if (route.path.startsWith('/admin')) {
    return '/admin'
  }
  return route.path
})

/** 商家中心只对商家角色展示，运营后台只对运营角色展示。 */
const isMerchant = computed(() => auth.role === 'MERCHANT')
const isAdmin = computed(() => auth.role === 'ADMIN')

const avatarText = computed(() => auth.displayName.slice(0, 2))

const roleLabel = computed(() => {
  const labels: Record<string, string> = {
    USER: '普通用户',
    MERCHANT: '商家',
    ADMIN: '管理员'
  }
  return labels[auth.role] ?? '普通用户'
})

function goLogin(): void {
  void router.push({ name: 'login' })
}

function handleCommand(command: string | number | object): void {
  if (command === 'logout') {
    auth.logout()
    ElMessage.success('已退出登录')
    void router.push({ name: 'login' })
    return
  }
  if (command === 'orders') {
    void router.push({ name: 'orders' })
  }
  if (command === 'cart') {
    void router.push({ name: 'cart' })
  }
  if (command === 'merchant') {
    void router.push({ name: 'merchant-dashboard' })
  }
  if (command === 'admin') {
    void router.push({ name: 'admin-dashboard' })
  }
}
</script>

<template>
  <header class="app-header">
    <div class="app-header__inner container">
      <RouterLink to="/shops" class="brand">
        <span class="brand__mark">LM</span>
        <span class="brand__text">LocalMind</span>
      </RouterLink>

      <el-menu
        :default-active="activeMenu"
        class="app-nav"
        mode="horizontal"
        :ellipsis="false"
        router
      >
        <el-menu-item index="/shops">首页</el-menu-item>
        <el-menu-item index="/cart">
          <span class="nav-label">购物车</span>
          <el-badge
            v-if="cart.totalQuantity > 0"
            :value="cart.totalQuantity"
            :max="99"
            class="cart-badge"
          />
        </el-menu-item>
        <el-menu-item index="/orders">订单</el-menu-item>
        <el-menu-item index="/ai">AI 助手</el-menu-item>
        <el-menu-item v-if="isMerchant" index="/merchant">商家中心</el-menu-item>
        <el-menu-item v-if="isAdmin" index="/admin">运营后台</el-menu-item>
      </el-menu>

      <div class="app-header__user">
        <el-dropdown v-if="auth.isAuthenticated" @command="handleCommand">
          <span class="user-trigger">
            <el-avatar :size="28" class="user-avatar">{{ avatarText }}</el-avatar>
            <span class="user-name">{{ auth.displayName }}</span>
            <el-icon class="user-arrow"><ArrowDown /></el-icon>
          </span>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>{{ roleLabel }}</el-dropdown-item>
              <el-dropdown-item command="cart">购物车</el-dropdown-item>
              <el-dropdown-item command="orders">我的订单</el-dropdown-item>
              <el-dropdown-item v-if="isMerchant" command="merchant">商家中心</el-dropdown-item>
              <el-dropdown-item v-if="isAdmin" command="admin">运营后台</el-dropdown-item>
              <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
        <el-button v-else type="primary" plain @click="goLogin">登录 / 注册</el-button>
      </div>
    </div>
  </header>
</template>
