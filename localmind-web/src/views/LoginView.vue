<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'

import { useAuthStore } from '@/stores/auth'

type AuthMode = 'login' | 'register'

interface AuthForm {
  phone: string
  password: string
  confirmPassword: string
  nickname: string
}

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const mode = ref<AuthMode>('login')
const submitting = ref(false)
const formRef = ref<FormInstance>()
const form = reactive<AuthForm>({
  phone: '',
  password: '',
  confirmPassword: '',
  nickname: ''
})

const isRegister = computed(() => mode.value === 'register')

// 演示部署的普通用户账号提示：构建时由 VITE_DEMO_PHONE / VITE_DEMO_PASSWORD 注入；
// 开发模式回退到本地种子账号，生产构建未注入时不显示，避免泄露过期密码。
const demoPhone = import.meta.env.VITE_DEMO_PHONE ?? (import.meta.env.DEV ? '13700000001' : '')
const demoPassword = import.meta.env.VITE_DEMO_PASSWORD ?? (import.meta.env.DEV ? 'User@12345' : '')
const showDemoHint = computed(() => Boolean(demoPhone && demoPassword))

const rules = computed<FormRules>(() => {
  const next: FormRules = {
    phone: [
      { required: true, message: '请输入手机号', trigger: 'blur' },
      { pattern: /^1[3-9]\d{9}$/, message: '请输入正确的 11 位手机号', trigger: 'blur' }
    ],
    password: [
      { required: true, message: '请输入密码', trigger: 'blur' },
      {
        min: isRegister.value ? 8 : 6,
        max: 64,
        message: isRegister.value ? '密码长度为 8-64 位' : '密码长度为 6-64 位',
        trigger: 'blur'
      }
    ]
  }

  if (isRegister.value) {
    next.nickname = [{ max: 30, message: '昵称不超过 30 个字符', trigger: 'blur' }]
    next.confirmPassword = [{ required: true, message: '请再次输入密码', trigger: 'blur' }]
  }

  return next
})

function setField(field: keyof AuthForm, value: string | number): void {
  form[field] = String(value ?? '')
}

function switchMode(next: AuthMode): void {
  if (mode.value === next) {
    return
  }
  mode.value = next
  form.password = ''
  form.confirmPassword = ''
  formRef.value?.clearValidate()
}

function resolveRedirect(): string {
  const query = route.query.redirect
  const raw = typeof query === 'string' ? query : ''
  if (raw.startsWith('/') && !raw.startsWith('//') && raw !== '/login') {
    return raw
  }
  return '/shops'
}

async function handleSubmit(): Promise<void> {
  if (!formRef.value || submitting.value) {
    return
  }
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) {
    return
  }
  if (isRegister.value && form.password !== form.confirmPassword) {
    ElMessage.warning('两次输入的密码不一致')
    return
  }

  submitting.value = true
  try {
    if (mode.value === 'login') {
      await auth.login({ phone: form.phone.trim(), password: form.password })
      ElMessage.success('登录成功')
    } else {
      const nickname = form.nickname.trim()
      await auth.register({
        phone: form.phone.trim(),
        password: form.password,
        nickname: nickname || undefined
      })
      ElMessage.success('注册成功，已自动登录')
    }
    await router.replace(resolveRedirect())
  } catch {
    // 错误提示已由 http 拦截器统一处理
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-card">
      <div class="login-brand">
        <span class="brand__mark brand__mark--lg">LM</span>
        <div>
          <h1>LocalMind</h1>
          <p class="muted">本地生活，一键直达</p>
        </div>
      </div>

      <div class="login-switch" role="tablist" aria-label="登录或注册">
        <button
          type="button"
          role="tab"
          :aria-selected="mode === 'login'"
          :class="['login-switch__btn', { 'is-active': mode === 'login' }]"
          @click="switchMode('login')"
        >
          登录
        </button>
        <button
          type="button"
          role="tab"
          :aria-selected="mode === 'register'"
          :class="['login-switch__btn', { 'is-active': mode === 'register' }]"
          @click="switchMode('register')"
        >
          注册
        </button>
      </div>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="handleSubmit"
      >
        <el-form-item label="手机号" prop="phone">
          <el-input
            :model-value="form.phone"
            placeholder="请输入 11 位手机号"
            maxlength="11"
            clearable
            @update:model-value="setField('phone', $event)"
          />
        </el-form-item>

        <el-form-item v-if="isRegister" label="昵称（选填）" prop="nickname">
          <el-input
            :model-value="form.nickname"
            placeholder="给自己起个昵称"
            maxlength="30"
            clearable
            @update:model-value="setField('nickname', $event)"
          />
        </el-form-item>

        <el-form-item label="密码" prop="password">
          <el-input
            :model-value="form.password"
            type="password"
            show-password
            placeholder="请输入密码"
            @update:model-value="setField('password', $event)"
          />
        </el-form-item>

        <el-form-item v-if="isRegister" label="确认密码" prop="confirmPassword">
          <el-input
            :model-value="form.confirmPassword"
            type="password"
            show-password
            placeholder="请再次输入密码"
            @update:model-value="setField('confirmPassword', $event)"
          />
        </el-form-item>

        <el-button class="login-submit" type="primary" native-type="submit" :loading="submitting">
          {{ isRegister ? '注册并登录' : '登录' }}
        </el-button>
      </el-form>

      <p v-if="showDemoHint" class="login-hint">演示账号：{{ demoPhone }} / {{ demoPassword }}</p>
    </div>
  </div>
</template>
