import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { RouteLocationNormalized } from 'vue-router'

import { authGuard } from '@/router/guard'

/**
 * 路由守卫用例（T-LM-WE-16）。
 *
 * 守卫被抽到 `router/guard.ts` 才能脱离 `createRouter()` 单测；这里替掉 auth store 与
 * element-plus 的提示，只断言“放行 / 重定向到哪里 / 是否提示”。
 *
 * `vi.mock` 会被 vitest 提升到文件顶部，所以上面先静态 import 守卫也不会绕过 mock。
 */
const mocks = vi.hoisted(() => ({
  useAuthStore: vi.fn(),
  warning: vi.fn()
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: mocks.useAuthStore
}))

vi.mock('element-plus', () => ({
  ElMessage: { warning: mocks.warning }
}))

type Role = 'USER' | 'MERCHANT' | 'ADMIN'

interface AuthStub {
  isAuthenticated: boolean
  user: { role: Role } | null
  fetchMe: ReturnType<typeof vi.fn>
}

interface RouteOptions {
  fullPath?: string
  requiresAuth?: boolean
  requiresRole?: Role
}

/** 只构造守卫会读到的字段，避免依赖真实路由表。 */
function makeRoute(options: RouteOptions = {}): RouteLocationNormalized {
  const { fullPath = '/orders', requiresAuth, requiresRole } = options
  const meta: Record<string, unknown> = {}
  if (requiresAuth !== undefined) {
    meta.requiresAuth = requiresAuth
  }
  if (requiresRole !== undefined) {
    meta.requiresRole = requiresRole
  }
  return { fullPath, meta } as unknown as RouteLocationNormalized
}

/** 安装一份假 store，`fetchMe` 默认返回 null（与真实实现“无 token 时返回 null”一致）。 */
function stubAuth(overrides: Partial<Omit<AuthStub, 'fetchMe'>> = {}): AuthStub {
  const state: AuthStub = {
    isAuthenticated: overrides.isAuthenticated ?? false,
    user: overrides.user ?? null,
    fetchMe: vi.fn().mockResolvedValue(null)
  }
  mocks.useAuthStore.mockReturnValue(state)
  return state
}

beforeEach(() => {
  mocks.useAuthStore.mockReset()
  mocks.warning.mockReset()
})

describe('authGuard', () => {
  it('未标记 requiresAuth 的游客路由直接放行', async () => {
    stubAuth({ isAuthenticated: false })

    await expect(authGuard(makeRoute({ fullPath: '/shops' }))).resolves.toBe(true)
  })

  it('未登录访问受保护路由跳 login 并带 redirect', async () => {
    stubAuth({ isAuthenticated: false })

    await expect(authGuard(makeRoute({ fullPath: '/orders?status=CREATED', requiresAuth: true }))).resolves.toEqual({
      name: 'login',
      query: { redirect: '/orders?status=CREATED' }
    })
  })

  it('已登录访问只要求登录的路由直接放行，且不补拉用户资料', async () => {
    const auth = stubAuth({ isAuthenticated: true, user: { role: 'USER' } })

    await expect(authGuard(makeRoute({ fullPath: '/orders', requiresAuth: true }))).resolves.toBe(true)
    expect(auth.fetchMe).not.toHaveBeenCalled()
    expect(mocks.warning).not.toHaveBeenCalled()
  })

  it('角色匹配时放行', async () => {
    stubAuth({ isAuthenticated: true, user: { role: 'MERCHANT' } })

    await expect(
      authGuard(makeRoute({ fullPath: '/merchant', requiresAuth: true, requiresRole: 'MERCHANT' }))
    ).resolves.toBe(true)
    expect(mocks.warning).not.toHaveBeenCalled()
  })

  it('本地没有用户资料时先 fetchMe(true) 补拉，再按补拉到的角色放行', async () => {
    const auth = stubAuth({ isAuthenticated: true, user: null })
    auth.fetchMe.mockImplementation(async () => {
      auth.user = { role: 'ADMIN' }
      return auth.user
    })

    await expect(
      authGuard(makeRoute({ fullPath: '/admin', requiresAuth: true, requiresRole: 'ADMIN' }))
    ).resolves.toBe(true)
    expect(auth.fetchMe).toHaveBeenCalledTimes(1)
    expect(auth.fetchMe).toHaveBeenCalledWith(true)
  })

  it('补拉用户资料失败时按未登录处理', async () => {
    const auth = stubAuth({ isAuthenticated: true, user: null })
    auth.fetchMe.mockRejectedValue(new Error('401'))

    await expect(
      authGuard(makeRoute({ fullPath: '/admin', requiresAuth: true, requiresRole: 'ADMIN' }))
    ).resolves.toEqual({ name: 'login', query: { redirect: '/admin' } })
    expect(mocks.warning).not.toHaveBeenCalled()
  })

  it('角色不符时提示并回首页，不进入目标页', async () => {
    stubAuth({ isAuthenticated: true, user: { role: 'USER' } })

    await expect(
      authGuard(makeRoute({ fullPath: '/admin', requiresAuth: true, requiresRole: 'ADMIN' }))
    ).resolves.toEqual({ name: 'shops' })
    expect(mocks.warning).toHaveBeenCalledTimes(1)
    expect(mocks.warning).toHaveBeenCalledWith('当前账号无权访问该页面')
  })

  it('补拉后角色仍不符同样提示并回首页', async () => {
    const auth = stubAuth({ isAuthenticated: true, user: null })
    auth.fetchMe.mockImplementation(async () => {
      auth.user = { role: 'USER' }
      return auth.user
    })

    await expect(
      authGuard(makeRoute({ fullPath: '/admin', requiresAuth: true, requiresRole: 'ADMIN' }))
    ).resolves.toEqual({ name: 'shops' })
    expect(auth.fetchMe).toHaveBeenCalledTimes(1)
    expect(mocks.warning).toHaveBeenCalledWith('当前账号无权访问该页面')
  })

  it('未登录时不补拉用户资料，直接跳 login', async () => {
    const auth = stubAuth({ isAuthenticated: false })

    await authGuard(makeRoute({ fullPath: '/admin', requiresAuth: true, requiresRole: 'ADMIN' }))

    expect(auth.fetchMe).not.toHaveBeenCalled()
  })
})
