<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { DataAnalysis, Files, Refresh, TrendCharts } from '@element-plus/icons-vue'

import { approveMerchant, fetchMerchants, rejectMerchant } from '@/api/admin'
import type { AdminMerchantQuery, EntityId, MerchantProfile } from '@/types/api'
import { formatDateTime } from '@/utils/format'

const PAGE_SIZE = 10
const REJECT_REASON_MAX = 200

interface StatusOption {
  label: string
  value: number | 'all'
}

const STATUS_OPTIONS: StatusOption[] = [
  { label: '全部状态', value: 'all' },
  { label: '待审核', value: 0 },
  { label: '已通过', value: 1 },
  { label: '已驳回', value: 2 }
]

const merchants = ref<MerchantProfile[]>([])
const total = ref(0)
const page = ref(1)
const statusFilter = ref<number | 'all'>('all')
const loading = ref(false)
const loadFailed = ref(false)
const approvingId = ref<EntityId | null>(null)

const rejectVisible = ref(false)
const rejectTarget = ref<MerchantProfile | null>(null)
const rejectReason = ref('')
const rejectSubmitting = ref(false)

let loadToken = 0

function statusMeta(status: number): {
  label: string
  type: 'warning' | 'success' | 'danger'
} {
  if (status === 1) {
    return { label: '已通过', type: 'success' }
  }
  if (status === 2) {
    return { label: '已驳回', type: 'danger' }
  }
  return { label: '待审核', type: 'warning' }
}

async function load(): Promise<void> {
  const token = ++loadToken
  loading.value = true
  loadFailed.value = false
  const query: AdminMerchantQuery = {
    status: statusFilter.value === 'all' ? undefined : statusFilter.value,
    page: page.value,
    size: PAGE_SIZE
  }
  try {
    const result = await fetchMerchants(query)
    if (token !== loadToken) {
      return
    }
    merchants.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token === loadToken) {
      merchants.value = []
      total.value = 0
      loadFailed.value = true
    }
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

function handleFilter(): void {
  page.value = 1
  void load()
}

function handlePageChange(value: number): void {
  page.value = value
  void load()
}

async function handleApprove(merchant: MerchantProfile): Promise<void> {
  if (approvingId.value) {
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认通过商家「${merchant.name}」的入驻申请吗？`,
      '通过审核',
      { type: 'warning', confirmButtonText: '通过', cancelButtonText: '取消' }
    )
  } catch {
    return
  }

  approvingId.value = merchant.id
  try {
    await approveMerchant(merchant.id)
    ElMessage.success('已通过该商家申请')
    await load()
  } catch {
    // 错误提示由 http 拦截器统一处理。
  } finally {
    approvingId.value = null
  }
}

function openRejectDialog(merchant: MerchantProfile): void {
  rejectTarget.value = merchant
  rejectReason.value = ''
  rejectVisible.value = true
}

async function submitReject(): Promise<void> {
  const target = rejectTarget.value
  if (!target) {
    return
  }
  const reason = rejectReason.value.trim()
  if (!reason) {
    ElMessage.warning('请填写驳回原因')
    return
  }
  if (reason.length > REJECT_REASON_MAX) {
    ElMessage.warning(`驳回原因不能超过 ${REJECT_REASON_MAX} 个字符`)
    return
  }

  rejectSubmitting.value = true
  try {
    await rejectMerchant(target.id, reason)
    ElMessage.success('已驳回该商家申请')
    rejectVisible.value = false
    await load()
  } catch {
    // 错误提示由 http 拦截器统一处理，保留弹窗便于修改原因后重试。
  } finally {
    rejectSubmitting.value = false
  }
}

onMounted(() => {
  void load()
})
</script>

<template>
  <div class="page container">
    <div class="page__header">
      <div>
        <h1 class="page__title">运营后台</h1>
        <p class="page__desc">商家入驻审核与平台运营概览</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      class="admin-note"
      title="AI 用量接口尚未提供：localmind-admin 目前只有商家审核相关接口，以下指标卡为占位展示。"
    />

    <section class="stat-grid">
      <el-card shadow="hover" class="stat-card">
        <div class="stat-card__head">
          <span class="stat-card__label">对话次数</span>
          <el-icon class="stat-card__icon"><DataAnalysis /></el-icon>
        </div>
        <p class="stat-card__value">--</p>
        <p class="stat-card__hint">待接入：后端尚未提供 /api/v1/admin/ai/usage</p>
      </el-card>
      <el-card shadow="hover" class="stat-card">
        <div class="stat-card__head">
          <span class="stat-card__label">Token 消耗</span>
          <el-icon class="stat-card__icon"><TrendCharts /></el-icon>
        </div>
        <p class="stat-card__value">--</p>
        <p class="stat-card__hint">待接入：后端尚未提供 /api/v1/admin/ai/usage</p>
      </el-card>
      <el-card shadow="hover" class="stat-card">
        <div class="stat-card__head">
          <span class="stat-card__label">知识库检索</span>
          <el-icon class="stat-card__icon"><Files /></el-icon>
        </div>
        <p class="stat-card__value">--</p>
        <p class="stat-card__hint">待接入：后端尚未提供 /api/v1/admin/ai/usage</p>
      </el-card>
    </section>

    <section class="review">
      <div class="review__header">
        <h2 class="review__title">商家审核</h2>
        <el-select
          v-model="statusFilter"
          class="filter-bar__select"
          placeholder="按状态筛选"
          @change="handleFilter"
        >
          <el-option
            v-for="option in STATUS_OPTIONS"
            :key="String(option.value)"
            :label="option.label"
            :value="option.value"
          />
        </el-select>
      </div>

      <el-result
        v-if="loadFailed"
        icon="error"
        title="商家列表加载失败"
        sub-title="请稍后重试，若持续失败请检查登录状态与后端服务。"
      >
        <template #extra>
          <el-button type="primary" @click="load">重新加载</el-button>
        </template>
      </el-result>

      <template v-else>
        <el-table
          v-loading="loading"
          :data="merchants"
          empty-text="暂无待处理的商家申请"
          row-key="id"
        >
          <el-table-column label="商家" min-width="170">
            <template #default="{ row }">
              <div class="merchant-cell">
                <span class="merchant-cell__name">{{ row.name }}</span>
                <span class="muted merchant-cell__id">ID: {{ row.id }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column prop="licenseNo" label="营业执照号" min-width="190" />
          <el-table-column label="提交时间" width="170">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="statusMeta(row.status).type" size="small">
                {{ statusMeta(row.status).label }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="驳回原因" min-width="180">
            <template #default="{ row }">
              <span v-if="row.rejectReason" class="muted">{{ row.rejectReason }}</span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="160" fixed="right">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :loading="approvingId === row.id"
                :disabled="row.status === 1"
                @click="handleApprove(row as MerchantProfile)"
              >
                通过
              </el-button>
              <el-button
                link
                type="danger"
                :disabled="row.status === 2"
                @click="openRejectDialog(row as MerchantProfile)"
              >
                驳回
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <div v-if="total > 0" class="pagination-bar">
          <el-pagination
            v-model:current-page="page"
            :page-size="PAGE_SIZE"
            :total="total"
            background
            layout="prev, pager, next, total"
            @current-change="handlePageChange"
          />
        </div>
      </template>
    </section>

    <el-dialog v-model="rejectVisible" title="驳回商家申请" width="520px" destroy-on-close>
      <p v-if="rejectTarget" class="reject-target">
        商家：{{ rejectTarget.name }}<span class="muted">（ID: {{ rejectTarget.id }}）</span>
      </p>
      <el-input
        v-model="rejectReason"
        type="textarea"
        :rows="4"
        :maxlength="REJECT_REASON_MAX"
        show-word-limit
        placeholder="请填写驳回原因，例如：营业执照信息不清晰，请重新上传。"
      />
      <template #footer>
        <el-button @click="rejectVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejectSubmitting" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.admin-note {
  margin-bottom: 16px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 22px;
}

.stat-card {
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
}

.stat-card__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.stat-card__label {
  color: var(--lm-muted);
  font-size: 13px;
}

.stat-card__icon {
  color: var(--lm-primary);
  font-size: 18px;
}

.stat-card__value {
  margin: 10px 0 6px;
  font-size: 30px;
  font-weight: 600;
  line-height: 1.1;
}

.stat-card__hint {
  margin: 0;
  color: var(--lm-muted);
  font-size: 12px;
}

.review {
  padding: 18px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.review__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.review__title {
  margin: 0;
  font-size: 17px;
}

.merchant-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.merchant-cell__name {
  font-weight: 500;
}

.merchant-cell__id {
  font-size: 12px;
}

.reject-target {
  margin: 0 0 12px;
  font-weight: 500;
}

@media (max-width: 900px) {
  .stat-grid {
    grid-template-columns: 1fr;
  }

  .review__header {
    flex-direction: column;
    align-items: stretch;
  }
}
</style>
