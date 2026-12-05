import { ElMessage } from 'element-plus'
import type { RouteLocationNormalized, RouteLocationRaw } from 'vue-router'

import { useAuthStore } from '@/stores/auth'

/**
 * 全局前置守卫（T-LM-WE-16）：登录校验 + 角色校验。
 *
 * <p>从 `router/index.ts` 抽出来的原因只有一个：能脱离 vue-router 实例单测。
 * 判定顺序与抽取前一致：
 * <ol>
 *   <li>路由没标 `requiresAuth`：直接放行（首页、店铺、商品、购物车等游客可看）；</li>
 *   <li>未登录：跳转 `login` 并带上 `redirect=当前 fullPath`；</li>
 *   <li>没标 `requiresRole`：登录即可访问；</li>
 *   <li>标了角色但本地没有用户资料：先 `fetchMe(true)` 补拉一次，失败按未登录处理；</li>
 *   <li>角色不匹配：提示后回首页（不跳 403 页，项目没有 403 路由）。</li>
 * </ol>
 *
 * @param to 目标路由
 * @returns `true` 表示放行，否则为要重定向到的路由
 */
export async function authGuard(to: RouteLocationNormalized): Promise<true | RouteLocationRaw> {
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
}
