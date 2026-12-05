import { request } from './http'

import type {
  LoginPayload,
  LoginUser,
  RefreshPayload,
  RegisterPayload,
  TokenResponse
} from '@/types/api'

export function login(payload: LoginPayload): Promise<TokenResponse> {
  return request<TokenResponse>({
    url: '/auth/login',
    method: 'post',
    data: payload
  })
}

export function register(payload: RegisterPayload): Promise<TokenResponse> {
  return request<TokenResponse>({
    url: '/auth/register',
    method: 'post',
    data: payload
  })
}

export function refreshAuthToken(payload: RefreshPayload): Promise<TokenResponse> {
  return request<TokenResponse>({
    url: '/auth/refresh',
    method: 'post',
    data: payload
  })
}

export function getMe(): Promise<LoginUser> {
  return request<LoginUser>({
    url: '/auth/me',
    method: 'get'
  })
}
