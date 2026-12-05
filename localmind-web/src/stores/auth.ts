import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { getMe, login as loginApi, register as registerApi } from '@/api/auth'
import { clearTokens, getAccessToken, saveTokens } from '@/api/http'
import type { LoginPayload, LoginUser, RegisterPayload } from '@/types/api'

const USER_KEY = 'localmind.user'

function readStoredUser(): LoginUser | null {
  try {
    const raw = localStorage.getItem(USER_KEY)
    if (!raw) {
      return null
    }
    return JSON.parse(raw) as LoginUser
  } catch {
    localStorage.removeItem(USER_KEY)
    return null
  }
}

function persistUser(user: LoginUser | null): void {
  if (user) {
    localStorage.setItem(USER_KEY, JSON.stringify(user))
  } else {
    localStorage.removeItem(USER_KEY)
  }
}

export const useAuthStore = defineStore('auth', () => {
  const accessToken = ref(getAccessToken())
  const user = ref<LoginUser | null>(readStoredUser())

  const isAuthenticated = computed(() => Boolean(accessToken.value))
  const displayName = computed(() => user.value?.nickname || user.value?.phone || '未登录')
  const role = computed(() => user.value?.role ?? '')

  async function login(payload: LoginPayload): Promise<LoginUser> {
    const result = await loginApi(payload)
    saveTokens(result.accessToken, result.refreshToken)
    accessToken.value = result.accessToken
    user.value = result.user
    persistUser(result.user)
    return result.user
  }

  async function register(payload: RegisterPayload): Promise<LoginUser> {
    const result = await registerApi(payload)
    saveTokens(result.accessToken, result.refreshToken)
    accessToken.value = result.accessToken
    user.value = result.user
    persistUser(result.user)
    return result.user
  }

  /**
   * 拉取当前用户资料。已有缓存时默认直接返回，force=true 时强制刷新。
   */
  async function fetchMe(force = false): Promise<LoginUser | null> {
    if (!accessToken.value) {
      return null
    }
    if (user.value && !force) {
      return user.value
    }
    const profile = await getMe()
    user.value = profile
    persistUser(profile)
    return profile
  }

  /**
   * 退出登录：清理 token 与用户缓存。路由跳转由调用方决定。
   */
  function logout(): void {
    clearTokens()
    accessToken.value = ''
    user.value = null
    persistUser(null)
  }

  return {
    accessToken,
    user,
    isAuthenticated,
    displayName,
    role,
    login,
    register,
    fetchMe,
    logout
  }
})
