<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { Plus, Refresh } from '@element-plus/icons-vue'

import {
  createProduct,
  fetchMerchantProducts,
  fetchMyShops,
  updateProduct,
  updateProductStatus
} from '@/api/merchant'
import type { EntityId, MerchantProductPayload, Product, Shop } from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'

const PAGE_SIZE = 10

const shops = ref<Shop[]>([])
const selectedShopId = ref<EntityId | ''>('')
const products = ref<Product[]>([])
const total = ref(0)
const page = ref(1)
const loading = ref(false)
const dialogVisible = ref(false)
const editingProduct = ref<Product | null>(null)
const submitting = ref(false)
const statusChangingId = ref<EntityId | null>(null)

const form = reactive({
  name: '',
  description: '',
  price: 0.01,
  stock: 0
})

const dialogTitle = computed(() => (editingProduct.value ? '编辑商品' : '新增商品'))

let loadToken = 0

function isConflict(error: unknown): boolean {
  return axios.isAxiosError(error) && error.response?.status === 409
}

async function loadProducts(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    products.value = []
    total.value = 0
    return
  }
  const token = ++loadToken
  loading.value = true
  try {
    const result = await fetchMerchantProducts(shopId, page.value, PAGE_SIZE)
    if (token !== loadToken) {
      return
    }
    products.value = result.records ?? []
    total.value = result.total ?? 0
  } catch {
    if (token === loadToken) {
      products.value = []
      total.value = 0
    }
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

async function loadShops(): Promise<void> {
  try {
    shops.value = await fetchMyShops()
    if (!selectedShopId.value && shops.value.length > 0) {
      selectedShopId.value = shops.value[0].id
      await loadProducts()
    }
  } catch {
    shops.value = []
  }
}

function handleShopChange(): void {
  page.value = 1
  void loadProducts()
}

function handlePageChange(value: number): void {
  page.value = value
  void loadProducts()
}

function resetForm(): void {
  form.name = ''
  form.description = ''
  form.price = 0.01
  form.stock = 0
}

function openCreate(): void {
  if (!selectedShopId.value) {
    ElMessage.warning('请先选择店铺')
    return
  }
  editingProduct.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(product: Product): void {
  editingProduct.value = product
  form.name = product.name
  form.description = product.description ?? ''
  form.price = product.price
  form.stock = product.stock
  dialogVisible.value = true
}

function handlePriceChange(value: number | undefined): void {
  form.price = typeof value === 'number' ? value : 0
}

function handleStockChange(value: number | undefined): void {
  form.stock = typeof value === 'number' ? value : 0
}

function validate(): string | null {
  const name = form.name.trim()
  if (!name) {
    return '请填写商品名称'
  }
  if (name.length > 60) {
    return '商品名称不能超过 60 个字符'
  }
  if (form.description.trim().length > 500) {
    return '商品描述不能超过 500 个字符'
  }
  if (!(form.price > 0)) {
    return '价格必须大于 0'
  }
  if (!Number.isInteger(form.stock) || form.stock < 0) {
    return '库存必须是非负整数'
  }
  return null
}

async function handleSubmit(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    return
  }
  const message = validate()
  if (message) {
    ElMessage.warning(message)
    return
  }

  const payload: MerchantProductPayload = {
    name: form.name.trim(),
    description: form.description.trim() || null,
    price: form.price,
    stock: form.stock
  }

  submitting.value = true
  try {
    if (editingProduct.value) {
      await updateProduct(editingProduct.value.id, payload)
      ElMessage.success('商品已更新')
    } else {
      await createProduct(shopId, payload)
      ElMessage.success('商品已创建')
    }
    dialogVisible.value = false
    await loadProducts()
  } catch (error) {
    // 后端用版本号做乐观锁，并发修改时返回 HTTP 409。
    // http 拦截器已弹出「商品已被修改，请刷新后重试」，这里只需要同步最新列表。
    if (isConflict(error)) {
      dialogVisible.value = false
      await loadProducts()
    }
  } finally {
    submitting.value = false
  }
}

async function handleStatusChange(
  product: Product,
  value: boolean | string | number
): Promise<void> {
  if (statusChangingId.value) {
    return
  }
  const on = value === true
  statusChangingId.value = product.id
  try {
    await updateProductStatus(product.id, on)
    product.status = on ? 1 : 0
    ElMessage.success(on ? '商品已上架' : '商品已下架')
  } catch {
    // 失败时不改本地状态，开关保持原值；错误提示由 http 拦截器统一处理。
  } finally {
    statusChangingId.value = null
  }
}

onMounted(() => {
  void loadShops()
})
</script>

<template>
  <div class="page">
    <div class="page__header">
      <div>
        <h1 class="page__title">商品管理</h1>
        <p class="page__desc">维护店铺商品的价格、库存与上下架状态</p>
      </div>
      <el-button type="primary" :icon="Plus" :disabled="!selectedShopId" @click="openCreate">
        新增商品
      </el-button>
    </div>

    <div class="filter-bar page__bar">
      <el-select
        v-model="selectedShopId"
        class="filter-bar__select"
        placeholder="选择店铺"
        :disabled="shops.length <= 1"
        @change="handleShopChange"
      >
        <el-option v-for="shop in shops" :key="shop.id" :label="shop.name" :value="shop.id" />
      </el-select>
      <el-button :icon="Refresh" :loading="loading" @click="loadProducts">刷新</el-button>
      <span class="muted">共 {{ total }} 件商品</span>
    </div>

    <el-empty v-if="shops.length === 0" description="暂无店铺，请联系运营开通后管理商品" />

    <template v-else>
      <el-table v-loading="loading" :data="products" empty-text="暂无商品" row-key="id">
        <el-table-column label="商品" min-width="240">
          <template #default="{ row }">
            <div class="product-cell">
              <span class="product-cell__name">{{ row.name }}</span>
              <span class="product-cell__desc">{{ row.description || '暂无描述' }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="价格" width="120">
          <template #default="{ row }">
            <span class="price">{{ formatMoney(row.price) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="stock" label="库存" width="100" />
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? '在售' : '已下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="创建时间" width="160">
          <template #default="{ row }">
            <span class="muted">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="190" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row as Product)">编辑</el-button>
            <el-switch
              :model-value="row.status === 1"
              :loading="statusChangingId === row.id"
              :disabled="statusChangingId !== null && statusChangingId !== row.id"
              inline-prompt
              active-text="上架"
              inactive-text="下架"
              @change="handleStatusChange(row as Product, $event)"
            />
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

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="520px" destroy-on-close>
      <el-form label-width="80px" @submit.prevent>
        <el-form-item label="名称" required>
          <el-input v-model="form.name" maxlength="60" show-word-limit placeholder="商品名称" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="选填，最多 500 字"
          />
        </el-form-item>
        <el-form-item label="价格" required>
          <el-input-number
            :model-value="form.price"
            :min="0.01"
            :precision="2"
            :step="1"
            controls-position="right"
            @update:model-value="handlePriceChange"
          />
        </el-form-item>
        <el-form-item label="库存" required>
          <el-input-number
            :model-value="form.stock"
            :min="0"
            :precision="0"
            :step="1"
            controls-position="right"
            @update:model-value="handleStockChange"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.product-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.product-cell__name {
  font-weight: 600;
}

.product-cell__desc {
  color: var(--lm-muted);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
