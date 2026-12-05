import axios from 'axios'
import type { AxiosRequestConfig } from 'axios'
import { ElMessage } from 'element-plus'

import type { ApiResponse } from '@/types/api'

export const ACCESS_TOKEN_KEY = 'localmind.accessToken'
export const REFRESH_TOKEN_KEY = 'localmind.refreshToken'

/** 业务错误（HTTP 200 但 `code != 0`）或响应格式异常时抛出。 */
export class ApiError extends Error {
  readonly code: number
  readonly traceId?: string

  constructor(code: number, message: string, traceId?: string) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.traceId = traceId
  }
}

function readStorage(key: string): string {
  try {
    return localStorage.getItem(key) ?? ''
  } catch {
    return ''
  }
}

export function getAccessToken(): string {
  return readStorage(ACCESS_TOKEN_KEY)
}

export function getRefreshToken(): string {
  return readStorage(REFRESH_TOKEN_KEY)
}

export function saveTokens(accessToken: string, refreshToken: string): void {
  localStorage.setItem(ACCESS_TOKEN_KEY, accessToken)
  localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken)
}

export function clearTokens(): void {
  localStorage.removeItem(ACCESS_TOKEN_KEY)
  localStorage.removeItem(REFRESH_TOKEN_KEY)
}

function redirectToLogin(): void {
  const loginPath = `${import.meta.env.BASE_URL}login`
  if (window.location.pathname === loginPath) {
    return
  }
  const current = `${window.location.pathname}${window.location.search}${window.location.hash}`
  const redirect = encodeURIComponent(current)
  window.location.assign(`${loginPath}?redirect=${redirect}`)
}

export const http = axios.create({
  baseURL: '/api/v1',
  timeout: 15000
})

http.interceptors.request.use((config) => {
  const token = getAccessToken()
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

http.interceptors.response.use(
  (response) => {
    const body: Partial<ApiResponse<unknown>> | null = response.data
    if (!body || typeof body.code !== 'number') {
      ElMessage.error('服务响应格式异常')
      return Promise.reject(new ApiError(-1, '服务响应格式异常'))
    }
    if (body.code !== 0) {
      const message = body.message || '请求失败'
      ElMessage.error(message)
      return Promise.reject(new ApiError(body.code, message, body.traceId))
    }
    return response
  },
  (error: unknown) => {
    if (!axios.isAxiosError(error)) {
      ElMessage.error('网络异常，请稍后重试')
      return Promise.reject(error)
    }

    const status = error.response?.status
    const payload = error.response?.data as Partial<ApiResponse<unknown>> | undefined
    const serverMessage = typeof payload?.message === 'string' ? payload.message : ''
    const configUrl = error.config?.url ?? ''
    const isLoginRequest = configUrl.endsWith('/auth/login')

    if (status === 401) {
      if (!isLoginRequest) {
        clearTokens()
        ElMessage.error('登录已过期，请重新登录')
        redirectToLogin()
      } else {
        ElMessage.error(serverMessage || '登录失败，请检查手机号或密码')
      }
    } else if (error.code === 'ECONNABORTED') {
      ElMessage.error('请求超时，请稍后重试')
    } else {
      ElMessage.error(serverMessage || '网络异常，请稍后重试')
    }

    return Promise.reject(error)
  }
)

/**
 * 统一请求入口：成功时只返回 `data`，失败时由拦截器弹提示并 reject。
 */
export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  const response = await http.request<ApiResponse<T>>(config)
  return response.data.data
}
