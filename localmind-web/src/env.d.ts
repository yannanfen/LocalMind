/// <reference types="vite/client" />
/// <reference types="element-plus/global" />

interface ImportMetaEnv {
  /** 演示部署的普通用户手机号（构建时注入，写入登录页提示） */
  readonly VITE_DEMO_PHONE?: string
  /** 演示部署的普通用户密码（构建时注入，写入登录页提示） */
  readonly VITE_DEMO_PASSWORD?: string
}
