<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadRawFile, UploadRequestOptions } from 'element-plus'
import { Delete, DocumentAdd, Refresh, UploadFilled } from '@element-plus/icons-vue'

import {
  deleteKbDocument,
  fetchKbDocuments,
  fetchMyShops,
  reindexKbDocument,
  uploadKbDocument
} from '@/api/merchant'
import type { EntityId, KbDocument, KbDocumentStatus, Shop } from '@/types/api'

const PAGE_SIZE = 10
const POLL_INTERVAL = 3000
const MAX_FILE_SIZE = 20 * 1024 * 1024
const ALLOWED_EXTENSIONS = ['.pdf', '.docx', '.md', '.txt']

const DOC_TYPES = [
  { value: 'FAQ', label: '常见问题' },
  { value: 'PRODUCT', label: '商品资料' },
  { value: 'POLICY', label: '店铺政策' },
  { value: 'ORDER_RULE', label: '订单规则' }
]

const STATUS_OPTIONS: Array<{ value: KbDocumentStatus; label: string }> = [
  { value: 'PENDING', label: '待处理' },
  { value: 'PARSING', label: '解析中' },
  { value: 'INDEXING', label: '索引中' },
  { value: 'READY', label: '已就绪' },
  { value: 'FAILED', label: '失败' }
]

const shops = ref<Shop[]>([])
const selectedShopId = ref<EntityId | ''>('')
const docType = ref('FAQ')
const documents = ref<KbDocument[]>([])
const total = ref(0)
const page = ref(1)
const statusFilter = ref<KbDocumentStatus | ''>('')
const loading = ref(false)
const uploading = ref(false)
const actionId = ref<EntityId | null>(null)

let loadToken = 0
let pollTimer: ReturnType<typeof setInterval> | null = null

function docTypeLabel(value: string): string {
  return DOC_TYPES.find((item) => item.value === value)?.label ?? value
}

function statusMeta(status: KbDocumentStatus): {
  label: string
  type: 'success' | 'info' | 'warning' | 'danger'
} {
  switch (status) {
    case 'READY':
      return { label: '已就绪', type: 'success' }
    case 'FAILED':
      return { label: '失败', type: 'danger' }
    case 'PARSING':
      return { label: '解析中', type: 'warning' }
    case 'INDEXING':
      return { label: '索引中', type: 'warning' }
    case 'PENDING':
    default:
      return { label: '待处理', type: 'info' }
  }
}

function isProcessing(status: KbDocumentStatus): boolean {
  return status === 'PENDING' || status === 'PARSING' || status === 'INDEXING'
}

function formatSize(size: number | null): string {
  if (!size || size <= 0) {
    return '-'
  }
  if (size < 1024) {
    return `${size} B`
  }
  if (size < 1024 * 1024) {
    return `${(size / 1024).toFixed(1)} KB`
  }
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

function stopPolling(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

/** 只要列表中还有未处理完的文档，就每 3 秒静默刷新一次。 */
function ensurePolling(): void {
  const processing = documents.value.some((doc) => isProcessing(doc.status))
  if (!processing) {
    stopPolling()
    return
  }
  if (pollTimer !== null) {
    return
  }
  pollTimer = setInterval(() => {
    void load(true)
  }, POLL_INTERVAL)
}

async function load(silent = false): Promise<void> {
  const token = ++loadToken
  if (!silent) {
    loading.value = true
  }
  try {
    const result = await fetchKbDocuments({
      page: page.value,
      size: PAGE_SIZE,
      status: statusFilter.value || undefined
    })
    if (token !== loadToken) {
      return
    }
    documents.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token === loadToken && !silent) {
      documents.value = []
      total.value = 0
    }
  } finally {
    if (token === loadToken) {
      if (!silent) {
        loading.value = false
      }
      ensurePolling()
    }
  }
}

function beforeUpload(file: UploadRawFile): boolean {
  const name = file.name.toLowerCase()
  if (!ALLOWED_EXTENSIONS.some((extension) => name.endsWith(extension))) {
    ElMessage.error('仅支持 pdf / docx / md / txt 文件')
    return false
  }
  if (file.size > MAX_FILE_SIZE) {
    ElMessage.error('文件大小不能超过 20MB')
    return false
  }
  return true
}

async function handleUpload(options: UploadRequestOptions): Promise<void> {
  uploading.value = true
  try {
    const document = await uploadKbDocument(options.file, {
      title: options.file.name,
      shopId: selectedShopId.value || undefined,
      docType: docType.value
    })
    ElMessage.success(`「${document.title}」已上传，正在后台解析`)
    page.value = 1
    await load()
  } catch {
    // 错误提示由 http 拦截器统一处理，保留上传面板便于重试。
  } finally {
    uploading.value = false
  }
}

function handleStatusFilter(): void {
  page.value = 1
  void load()
}

function handlePageChange(value: number): void {
  page.value = value
  void load()
}

async function handleReindex(document: KbDocument): Promise<void> {
  try {
    await ElMessageBox.confirm(`确定重建「${document.title}」的索引？`, '重建索引', {
      type: 'warning',
      confirmButtonText: '重建',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  actionId.value = document.id
  try {
    await reindexKbDocument(document.id)
    ElMessage.success('已提交重建索引，完成后状态会自动刷新')
    await load()
  } catch {
    // 错误提示由 http 拦截器统一处理。
  } finally {
    actionId.value = null
  }
}

async function handleDelete(document: KbDocument): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定删除「${document.title}」？分块与索引会一并清理。`,
      '删除文档',
      {
        type: 'warning',
        confirmButtonText: '删除',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  actionId.value = document.id
  try {
    await deleteKbDocument(document.id)
    ElMessage.success('文档已删除')
    if (documents.value.length === 1 && page.value > 1) {
      page.value -= 1
    }
    await load()
  } catch {
    // 错误提示由 http 拦截器统一处理。
  } finally {
    actionId.value = null
  }
}

async function loadShops(): Promise<void> {
  try {
    shops.value = await fetchMyShops()
  } catch {
    shops.value = []
  }
}

onMounted(() => {
  void loadShops()
  void load()
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<template>
  <div class="page">
    <div class="page__header">
      <div>
        <h1 class="page__title">知识库</h1>
        <p class="page__desc">上传店铺资料，供 AI 客服检索；解析与索引在后台异步完成</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="load()">刷新</el-button>
    </div>

    <section v-loading="uploading" class="upload-panel">
      <div class="upload-panel__form">
        <div class="upload-panel__field">
          <span class="upload-panel__label">关联店铺</span>
          <el-select
            v-model="selectedShopId"
            class="upload-panel__select"
            placeholder="不关联店铺"
            clearable
          >
            <el-option v-for="shop in shops" :key="shop.id" :label="shop.name" :value="shop.id" />
          </el-select>
        </div>
        <div class="upload-panel__field">
          <span class="upload-panel__label">文档类型</span>
          <el-select v-model="docType" class="upload-panel__select">
            <el-option
              v-for="item in DOC_TYPES"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </div>
      </div>

      <el-upload
        drag
        class="upload-drop"
        accept=".pdf,.docx,.md,.txt"
        :show-file-list="false"
        :disabled="uploading"
        :before-upload="beforeUpload"
        :http-request="handleUpload"
      >
        <el-icon class="el-icon--upload"><UploadFilled /></el-icon>
        <div class="el-upload__text">拖拽文件到此处，或 <em>点击上传</em></div>
        <template #tip>
          <div class="el-upload__tip">支持 pdf / docx / md / txt，单个文件不超过 20MB</div>
        </template>
      </el-upload>
    </section>

    <div class="filter-bar page__bar">
      <el-select
        v-model="statusFilter"
        class="filter-bar__select"
        placeholder="全部状态"
        clearable
        @change="handleStatusFilter"
      >
        <el-option
          v-for="item in STATUS_OPTIONS"
          :key="item.value"
          :label="item.label"
          :value="item.value"
        />
      </el-select>
      <span class="muted">共 {{ total }} 份文档</span>
    </div>

    <el-table v-loading="loading" :data="documents" empty-text="暂无文档" row-key="id">
      <el-table-column label="标题" min-width="220">
        <template #default="{ row }">
          <div class="doc-cell">
            <el-icon class="doc-cell__icon"><DocumentAdd /></el-icon>
            <div class="doc-cell__body">
              <span class="doc-cell__title">{{ row.title }}</span>
              <span class="doc-cell__path">{{ row.filePath }}</span>
            </div>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="110">
        <template #default="{ row }">{{ docTypeLabel(row.docType) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="120">
        <template #default="{ row }">
          <el-tooltip
            v-if="row.status === 'FAILED' && row.errorMsg"
            :content="row.errorMsg"
            placement="top"
          >
            <el-tag :type="statusMeta(row.status).type" size="small">
              {{ statusMeta(row.status).label }}
            </el-tag>
          </el-tooltip>
          <el-tag v-else :type="statusMeta(row.status).type" size="small">
            {{ statusMeta(row.status).label }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="分块" width="90">
        <template #default="{ row }">{{ row.chunkCount ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="大小" width="100">
        <template #default="{ row }">{{ formatSize(row.size) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="180" fixed="right">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :loading="actionId === row.id"
            :disabled="actionId !== null && actionId !== row.id"
            @click="handleReindex(row as KbDocument)"
          >
            重建索引
          </el-button>
          <el-button
            link
            type="danger"
            :icon="Delete"
            :disabled="actionId !== null && actionId !== row.id"
            @click="handleDelete(row as KbDocument)"
          >
            删除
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
  </div>
</template>

<style scoped>
.upload-panel {
  padding: 18px;
  margin-bottom: 18px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
}

.upload-panel__form {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  margin-bottom: 14px;
}

.upload-panel__field {
  display: flex;
  align-items: center;
  gap: 8px;
}

.upload-panel__label {
  color: var(--lm-muted);
  font-size: 13px;
}

.upload-panel__select {
  width: 180px;
}

.upload-drop {
  display: block;
}

.doc-cell {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
}

.doc-cell__icon {
  margin-top: 2px;
  color: var(--lm-primary);
}

.doc-cell__body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.doc-cell__title {
  font-weight: 600;
}

.doc-cell__path {
  color: var(--lm-muted);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
