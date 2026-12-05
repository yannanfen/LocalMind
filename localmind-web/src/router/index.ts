import { createRouter, createWebHistory } from 'vue-router'
import type { RouteRecordRaw } from 'vue-router'
import { ElMessage } from 'element-plus'

import { useAuthStore } from '@/stores/auth'
import type { UserRole } from '@/types/api'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    requiresAuth?: boolean
    hideHeader?: boolean
    /** 允许访问该路由的角色；未设置表示登录即可访问。 */
    requiresRole?: UserRole
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/shops'
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { title: '登录 / 注册', hideHeader: true }
  },
  {
    path: '/shops',
    name: 'shops',
    component: () => import('@/views/ShopListView.vue'),
    meta: { title: '首页' }
  },
  {
    path: '/shops/:id',
    name: 'shop-detail',
    component: () => import('@/views/ShopDetailView.vue'),
    meta: { title: '店铺详情' }
  },
  {
    path: '/products/:id',
    name: 'product-detail',
    component: () => import('@/views/ProductDetailView.vue'),
    meta: { title: '商品详情', hideHeader: false }
  },
  {
    path: '/seckill',
    name: 'seckill',
    component: () => import('@/views/SeckillView.vue'),
    meta: { title: '秒杀专区', hideHeader: false }
  },
  {
    path: '/cart',
    name: 'cart',
    component: () => import('@/views/CartView.vue'),
    // 购物车允许游客浏览（数据存 localStorage），仅在提交订单时要求登录。
    meta: { title: '购物车' }
  },
  {
    path: '/orders',
    name: 'orders',
    component: () => import('@/views/OrderListView.vue'),
    meta: { title: '我的订单', requiresAuth: true }
  },
  {
    path: '/orders/:orderNo',
    name: 'order-detail',
    component: () => import('@/views/OrderDetailView.vue'),
    meta: { title: '订单详情', requiresAuth: true }
  },
  {
    path: '/ai',
    name: 'ai-chat',
    component: () => import('@/views/ChatView.vue'),
    meta: { title: 'AI 助手', requiresAuth: true }
  },
  {
    path: '/merchant',
    component: () => import('@/views/merchant/MerchantLayout.vue'),
    meta: { requiresAuth: true, requiresRole: 'MERCHANT' },
    children: [
      {
        path: '',
        name: 'merchant-dashboard',
        component: () => import('@/views/merchant/MerchantDashboardView.vue'),
        meta: { title: '商家工作台' }
      },
      {
        path: 'products',
        name: 'merchant-products',
        component: () => import('@/views/merchant/MerchantProductsView.vue'),
        meta: { title: '商品管理' }
      },
      {
        path: 'marketing',
        name: 'merchant-marketing',
        component: () => import('@/views/merchant/MerchantMarketingView.vue'),
        meta: { title: '营销中心' }
      },
      {
        path: 'kb',
        name: 'merchant-kb',
        component: () => import('@/views/merchant/MerchantKbView.vue'),
        meta: { title: '知识库' }
      }
    ]
  },
  {
    path: '/admin',
    name: 'admin-dashboard',
    component: () => import('@/views/admin/AdminDashboardView.vue'),
    meta: { title: '运营后台', requiresAuth: true, requiresRole: 'ADMIN' }
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/NotFoundView.vue'),
    meta: { title: '页面不存在', hideHeader: true }
  }
]

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!to.meta.requiresAuth) {
    return true
  }
  if (!auth.isAuthenticated) {
    return {
      name: 'login',
      query: { redirect: to.fullPath }
    }
  }

  const requiredRole = to.meta.requiresRole
  if (!requiredRole) {
    return true
  }

  // 用户资料只缓存在 localStorage，缺失时先补拉一次，避免把已登录用户误判为无权限。
  if (!auth.user) {
    try {
      await auth.fetchMe(true)
    } catch {
      return { name: 'login', query: { redirect: to.fullPath } }
    }
  }
  if (auth.user?.role !== requiredRole) {
    ElMessage.warning('当前账号无权访问该页面')
    return { name: 'shops' }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · LocalMind` : 'LocalMind 本地生活'
})

export default router
