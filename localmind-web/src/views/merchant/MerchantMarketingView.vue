<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { Plus, Refresh, Timer } from '@element-plus/icons-vue'

import {
  createCouponTemplate,
  createSeckillActivity,
  fetchCouponTemplates,
  fetchMerchantProducts,
  fetchMerchantSeckillActivities,
  fetchMyShops,
  updateCouponTemplateStatus
} from '@/api/merchant'
import type {
  CouponTemplate,
  CouponTemplatePayload,
  CouponType,
  EntityId,
  Product,
  SeckillActivity,
  Shop
} from '@/types/api'
import { formatDateTime, formatMoney } from '@/utils/format'

const COUPON_PAGE_SIZE = 10
const SECKILL_PAGE_SIZE = 10

const shops = ref<Shop[]>([])
const selectedShopId = ref<EntityId | ''>('')

/** TabPaneName 是 string | number，v-model 的类型收窄需要显式兼容。 */
const activeTab = ref<string | number>('coupon')

/* ------------------------------ 优惠券 ------------------------------ */

const coupons = ref<CouponTemplate[]>([])
const couponTotal = ref(0)
const couponPage = ref(1)
const couponLoading = ref(false)
const couponDialogVisible = ref(false)
const couponSubmitting = ref(false)
const couponStatusChangingId = ref<EntityId | null>(null)

interface CouponFormState {
  name: string
  type: CouponType
  thresholdAmount: number
  discountAmount: number
  discountRate: number
  total: number
}

const couponForm = reactive<CouponFormState>({
  name: '',
  type: 'FULL_REDUCTION',
  thresholdAmount: 0,
  discountAmount: 5,
  discountRate: 0.9,
  total: 100
})

/** datetimerange 的值；清空时 Element Plus 会写回 null。 */
const couponValidRange = ref<string[] | null>([])

let couponLoadToken = 0

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

function formatPickerValue(date: Date): string {
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ` +
    `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  )
}

/** 把 picker 的 `YYYY-MM-DD HH:mm:ss` 转为后端 LocalDateTime 可解析的 ISO 形式。 */
function toIso(value: string): string {
  return value.replace(' ', 'T')
}

function couponTypeLabel(type: CouponType): string {
  return type === 'DISCOUNT' ? '折扣券' : '满减券'
}

function couponBenefit(coupon: CouponTemplate): string {
  const threshold = coupon.thresholdAmount ?? 0
  const prefix = threshold > 0 ? `满 ${formatMoney(threshold)} 可用` : '无门槛'
  if (coupon.type === 'DISCOUNT') {
    const rate = coupon.discountRate ?? 1
    return `${prefix}，${(rate * 10).toFixed(1)} 折`
  }
  return `${prefix}，减 ${formatMoney(coupon.discountAmount ?? 0)}`
}

async function loadCoupons(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    coupons.value = []
    couponTotal.value = 0
    return
  }
  const token = ++couponLoadToken
  couponLoading.value = true
  try {
    const result = await fetchCouponTemplates(shopId, couponPage.value, COUPON_PAGE_SIZE)
    if (token !== couponLoadToken) {
      return
    }
    coupons.value = result.records ?? []
    couponTotal.value = result.total ?? 0
  } catch {
    if (token === couponLoadToken) {
      coupons.value = []
      couponTotal.value = 0
    }
  } finally {
    if (token === couponLoadToken) {
      couponLoading.value = false
    }
  }
}

function openCouponCreate(): void {
  if (!selectedShopId.value) {
    ElMessage.warning('请先选择店铺')
    return
  }
  couponForm.name = ''
  couponForm.type = 'FULL_REDUCTION'
  couponForm.thresholdAmount = 0
  couponForm.discountAmount = 5
  couponForm.discountRate = 0.9
  couponForm.total = 100
  const now = new Date()
  const later = new Date(now.getTime() + 7 * 24 * 60 * 60 * 1000)
  couponValidRange.value = [formatPickerValue(now), formatPickerValue(later)]
  couponDialogVisible.value = true
}

function handleCouponNumber(field: keyof CouponFormState, value: number | undefined): void {
  if (field === 'name' || field === 'type') {
    return
  }
  couponForm[field] = value ?? 0
}

function handleCouponTypeChange(value: string | number | boolean | undefined): void {
  if (value === 'FULL_REDUCTION' || value === 'DISCOUNT') {
    couponForm.type = value
  }
}

function handleCouponPageChange(value: number): void {
  couponPage.value = value
  void loadCoupons()
}

async function submitCoupon(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    return
  }
  const name = couponForm.name.trim()
  if (!name) {
    ElMessage.warning('请填写券名称')
    return
  }
  if (name.length > 50) {
    ElMessage.warning('券名称不能超过 50 个字符')
    return
  }
  if (!Number.isInteger(couponForm.total) || couponForm.total < 1) {
    ElMessage.warning('发放数量必须是不小于 1 的整数')
    return
  }
  if (couponForm.type === 'FULL_REDUCTION') {
    if (!(couponForm.discountAmount > 0)) {
      ElMessage.warning('满减金额必须大于 0')
      return
    }
    if (couponForm.thresholdAmount < 0) {
      ElMessage.warning('使用门槛不能为负数')
      return
    }
  } else if (!(couponForm.discountRate > 0) || couponForm.discountRate > 1) {
    ElMessage.warning('折扣率必须在 0 到 1 之间（如 0.9 表示 9 折）')
    return
  }

  const range = couponValidRange.value
  if (!range || range.length < 2) {
    ElMessage.warning('请选择有效期')
    return
  }
  const [validFrom, validTo] = range
  if (!validFrom || !validTo) {
    ElMessage.warning('请选择有效期')
    return
  }
  if (validFrom >= validTo) {
    ElMessage.warning('结束时间必须晚于开始时间')
    return
  }

  const payload: CouponTemplatePayload = {
    shopId,
    name,
    type: couponForm.type,
    thresholdAmount: couponForm.thresholdAmount,
    discountAmount: couponForm.type === 'FULL_REDUCTION' ? couponForm.discountAmount : null,
    discountRate: couponForm.type === 'DISCOUNT' ? couponForm.discountRate : null,
    total: couponForm.total,
    validFrom: toIso(validFrom),
    validTo: toIso(validTo)
  }

  couponSubmitting.value = true
  try {
    await createCouponTemplate(payload)
    ElMessage.success('券模板已创建')
    couponDialogVisible.value = false
    couponPage.value = 1
    await loadCoupons()
  } catch {
    // 错误提示由 http 拦截器统一处理，保留弹窗便于修正后重试。
  } finally {
    couponSubmitting.value = false
  }
}

async function handleCouponStatus(
  coupon: CouponTemplate,
  value: boolean | string | number
): Promise<void> {
  if (couponStatusChangingId.value) {
    return
  }
  const enabled = value === true
  couponStatusChangingId.value = coupon.id
  try {
    await updateCouponTemplateStatus(coupon.id, enabled)
    coupon.status = enabled ? 1 : 0
    ElMessage.success(enabled ? '券模板已启用' : '券模板已停用')
  } catch {
    // 失败时不改本地状态，开关保持原值；错误提示由 http 拦截器统一处理。
  } finally {
    couponStatusChangingId.value = null
  }
}

/* ------------------------------ 秒杀 ------------------------------ */

const seckills = ref<SeckillActivity[]>([])
const seckillTotal = ref(0)
const seckillPage = ref(1)
const seckillLoading = ref(false)
let seckillLoadToken = 0
const seckillDialogVisible = ref(false)
const seckillSubmitting = ref(false)
const seckillProducts = ref<Product[]>([])

interface SeckillFormState {
  productId: EntityId | ''
  seckillPrice: number
  stock: number
  startAt: string
  endAt: string
}

const seckillForm = reactive<SeckillFormState>({
  productId: '',
  seckillPrice: 0.01,
  stock: 1,
  startAt: '',
  endAt: ''
})

function seckillStatusLabel(status: number): string {
  if (status === 1) {
    return '进行中'
  }
  if (status === 2) {
    return '已结束'
  }
  return '已下线'
}

function seckillStatusType(status: number): 'success' | 'warning' | 'info' {
  if (status === 1) {
    return 'success'
  }
  if (status === 2) {
    return 'warning'
  }
  return 'info'
}

async function loadSeckills(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    seckills.value = []
    seckillTotal.value = 0
    return
  }
  const token = ++seckillLoadToken
  seckillLoading.value = true
  try {
    const result = await fetchMerchantSeckillActivities(
      shopId,
      seckillPage.value,
      SECKILL_PAGE_SIZE
    )
    if (token !== seckillLoadToken) {
      return
    }
    seckills.value = result.records ?? []
    seckillTotal.value = result.total ?? 0
  } catch {
    if (token === seckillLoadToken) {
      seckills.value = []
      seckillTotal.value = 0
    }
  } finally {
    if (token === seckillLoadToken) {
      seckillLoading.value = false
    }
  }
}

async function loadSeckillProducts(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    seckillProducts.value = []
    return
  }
  try {
    const result = await fetchMerchantProducts(shopId, 1, 100)
    seckillProducts.value = result.records ?? []
  } catch {
    seckillProducts.value = []
  }
}

function openSeckillCreate(): void {
  if (!selectedShopId.value) {
    ElMessage.warning('请先选择店铺')
    return
  }
  seckillForm.productId = ''
  seckillForm.seckillPrice = 0.01
  seckillForm.stock = 1
  seckillForm.startAt = ''
  seckillForm.endAt = ''
  seckillDialogVisible.value = true
}

function handleSeckillNumber(field: 'seckillPrice' | 'stock', value: number | undefined): void {
  seckillForm[field] = value ?? 0
}

function handleSeckillPageChange(value: number): void {
  seckillPage.value = value
  void loadSeckills()
}

function selectedProduct(): Product | undefined {
  return seckillProducts.value.find((item) => item.id === seckillForm.productId)
}

async function submitSeckill(): Promise<void> {
  const shopId = selectedShopId.value
  if (!shopId) {
    return
  }
  if (!seckillForm.productId) {
    ElMessage.warning('请选择参与秒杀的商品')
    return
  }
  const product = selectedProduct()
  if (!product) {
    ElMessage.warning('商品信息已失效，请刷新后重试')
    return
  }
  if (!(seckillForm.seckillPrice > 0)) {
    ElMessage.warning('秒杀价必须大于 0')
    return
  }
  if (seckillForm.seckillPrice >= product.price) {
    ElMessage.warning('秒杀价必须低于商品原价')
    return
  }
  if (!Number.isInteger(seckillForm.stock) || seckillForm.stock < 1) {
    ElMessage.warning('秒杀库存必须是不小于 1 的整数')
    return
  }
  if (!seckillForm.startAt || !seckillForm.endAt) {
    ElMessage.warning('请选择活动开始与结束时间')
    return
  }
  if (seckillForm.startAt >= seckillForm.endAt) {
    ElMessage.warning('结束时间必须晚于开始时间')
    return
  }

  seckillSubmitting.value = true
  try {
    await createSeckillActivity(shopId, {
      productId: seckillForm.productId,
      seckillPrice: seckillForm.seckillPrice,
      stock: seckillForm.stock,
      startAt: toIso(seckillForm.startAt),
      endAt: toIso(seckillForm.endAt)
    })
    ElMessage.success('秒杀活动已创建，上线后可在公开列表查看')
    seckillDialogVisible.value = false
    seckillPage.value = 1
    await loadSeckills()
  } catch {
    // 错误提示由 http 拦截器统一处理，保留弹窗便于修正后重试。
  } finally {
    seckillSubmitting.value = false
  }
}

/* ------------------------------ 店铺切换 ------------------------------ */

function handleShopChange(): void {
  couponPage.value = 1
  seckillPage.value = 1
  void loadCoupons()
  void loadSeckills()
  void loadSeckillProducts()
}

async function loadShops(): Promise<void> {
  try {
    shops.value = await fetchMyShops()
    if (!selectedShopId.value && shops.value.length > 0) {
      selectedShopId.value = shops.value[0].id
      await Promise.all([loadCoupons(), loadSeckills(), loadSeckillProducts()])
    }
  } catch {
    shops.value = []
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
        <h1 class="page__title">营销中心</h1>
        <p class="page__desc">配置优惠券模板，创建限时秒杀活动</p>
      </div>
      <el-button
        type="primary"
        :icon="Plus"
        :disabled="!selectedShopId"
        @click="activeTab === 'coupon' ? openCouponCreate() : openSeckillCreate()"
      >
        {{ activeTab === 'coupon' ? '新建券模板' : '新建秒杀' }}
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
      <el-button :icon="Refresh" :loading="couponLoading || seckillLoading" @click="handleShopChange">
        刷新
      </el-button>
    </div>

    <el-empty v-if="shops.length === 0" description="暂无店铺，请联系运营开通后配置营销活动" />

    <el-tabs v-else v-model="activeTab" class="marketing-tabs">
      <el-tab-pane label="优惠券模板" name="coupon">
        <el-table v-loading="couponLoading" :data="coupons" empty-text="暂无券模板" row-key="id">
          <el-table-column prop="name" label="名称" min-width="150" />
          <el-table-column label="类型" width="100">
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{ couponTypeLabel(row.type) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="优惠" min-width="170">
            <template #default="{ row }">{{ couponBenefit(row as CouponTemplate) }}</template>
          </el-table-column>
          <el-table-column label="剩余 / 总量" width="120">
            <template #default="{ row }">{{ row.remaining }} / {{ row.total }}</template>
          </el-table-column>
          <el-table-column label="有效期" min-width="210">
            <template #default="{ row }">
              <span class="muted">
                {{ formatDateTime(row.validFrom) }} ~ {{ formatDateTime(row.validTo) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="启用" width="100" fixed="right">
            <template #default="{ row }">
              <el-switch
                :model-value="row.status === 1"
                :loading="couponStatusChangingId === row.id"
                :disabled="couponStatusChangingId !== null && couponStatusChangingId !== row.id"
                @change="handleCouponStatus(row as CouponTemplate, $event)"
              />
            </template>
          </el-table-column>
        </el-table>

        <div v-if="couponTotal > 0" class="pagination-bar">
          <el-pagination
            v-model:current-page="couponPage"
            :page-size="COUPON_PAGE_SIZE"
            :total="couponTotal"
            background
            layout="prev, pager, next, total"
            @current-change="handleCouponPageChange"
          />
        </div>
      </el-tab-pane>

      <el-tab-pane label="秒杀活动" name="seckill">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="商家侧暂无活动列表与下线接口，下表复用公开接口，只展示「已上线且未结束」的活动。"
          class="marketing-note"
        />

        <!-- 预热接口后端尚未提供（MerchantSeckillController 只有创建接口），暂无按钮可挂；
             接口就绪后在此处恢复「预热」按钮并调用对应 API。 -->

        <el-table
          v-loading="seckillLoading"
          :data="seckills"
          empty-text="暂无进行中的秒杀活动"
          row-key="id"
        >
          <el-table-column label="商品" min-width="180">
            <template #default="{ row }">
              {{ row.productName || row.name || '商品 #' + row.productId }}
            </template>
          </el-table-column>
          <el-table-column label="秒杀价" width="120">
            <template #default="{ row }">
              <span class="price">{{ formatMoney(row.seckillPrice) }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="stock" label="库存" width="90" />
          <el-table-column label="时间窗" min-width="260">
            <template #default="{ row }">
              <span class="muted">
                {{ formatDateTime(row.startAt) }} ~ {{ formatDateTime(row.endAt) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="seckillStatusType(row.status)" size="small">
                {{ seckillStatusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
        </el-table>

        <div v-if="seckillTotal > 0" class="pagination-bar">
          <el-pagination
            v-model:current-page="seckillPage"
            :page-size="SECKILL_PAGE_SIZE"
            :total="seckillTotal"
            background
            layout="prev, pager, next, total"
            @current-change="handleSeckillPageChange"
          />
        </div>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="couponDialogVisible" title="新建券模板" width="560px" destroy-on-close>
      <el-form label-width="90px" @submit.prevent>
        <el-form-item label="名称" required>
          <el-input
            v-model="couponForm.name"
            maxlength="50"
            show-word-limit
            placeholder="如：满 100 减 10"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-radio-group
            :model-value="couponForm.type"
            @update:model-value="handleCouponTypeChange"
          >
            <el-radio-button value="FULL_REDUCTION">满减券</el-radio-button>
            <el-radio-button value="DISCOUNT">折扣券</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="使用门槛">
          <el-input-number
            :model-value="couponForm.thresholdAmount"
            :min="0"
            :precision="2"
            :step="10"
            controls-position="right"
            @update:model-value="handleCouponNumber('thresholdAmount', $event)"
          />
          <span class="form-hint">满多少元可用，0 表示无门槛</span>
        </el-form-item>
        <el-form-item v-if="couponForm.type === 'FULL_REDUCTION'" label="满减金额" required>
          <el-input-number
            :model-value="couponForm.discountAmount"
            :min="0.01"
            :precision="2"
            :step="1"
            controls-position="right"
            @update:model-value="handleCouponNumber('discountAmount', $event)"
          />
        </el-form-item>
        <el-form-item v-else label="折扣率" required>
          <el-input-number
            :model-value="couponForm.discountRate"
            :min="0.01"
            :max="1"
            :precision="2"
            :step="0.05"
            controls-position="right"
            @update:model-value="handleCouponNumber('discountRate', $event)"
          />
          <span class="form-hint">0.9 表示 9 折</span>
        </el-form-item>
        <el-form-item label="发放数量" required>
          <el-input-number
            :model-value="couponForm.total"
            :min="1"
            :precision="0"
            :step="10"
            controls-position="right"
            @update:model-value="handleCouponNumber('total', $event)"
          />
        </el-form-item>
        <el-form-item label="有效期" required>
          <el-date-picker
            v-model="couponValidRange"
            type="datetimerange"
            value-format="YYYY-MM-DD HH:mm:ss"
            start-placeholder="开始时间"
            end-placeholder="结束时间"
            range-separator="至"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="couponDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="couponSubmitting" @click="submitCoupon">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="seckillDialogVisible" title="新建秒杀活动" width="560px" destroy-on-close>
      <el-form label-width="90px" @submit.prevent>
        <el-form-item label="商品" required>
          <el-select
            v-model="seckillForm.productId"
            placeholder="选择在售商品"
            filterable
            class="seckill-product-select"
          >
            <el-option
              v-for="product in seckillProducts"
              :key="product.id"
              :label="`${product.name} · ${formatMoney(product.price)}`"
              :value="product.id"
            />
          </el-select>
          <span v-if="seckillProducts.length === 0" class="form-hint">该店铺暂无可选商品</span>
        </el-form-item>
        <el-form-item label="秒杀价" required>
          <el-input-number
            :model-value="seckillForm.seckillPrice"
            :min="0.01"
            :precision="2"
            :step="1"
            controls-position="right"
            @update:model-value="handleSeckillNumber('seckillPrice', $event)"
          />
        </el-form-item>
        <el-form-item label="秒杀库存" required>
          <el-input-number
            :model-value="seckillForm.stock"
            :min="1"
            :precision="0"
            :step="1"
            controls-position="right"
            @update:model-value="handleSeckillNumber('stock', $event)"
          />
        </el-form-item>
        <el-form-item label="开始时间" required>
          <el-date-picker
            v-model="seckillForm.startAt"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="选择开始时间"
          />
        </el-form-item>
        <el-form-item label="结束时间" required>
          <el-date-picker
            v-model="seckillForm.endAt"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="选择结束时间"
          />
        </el-form-item>
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          title="秒杀价必须低于商品原价，且商品需在本店在售；后端会再次校验。"
        />
      </el-form>
      <template #footer>
        <el-button @click="seckillDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="seckillSubmitting" @click="submitSeckill">
          创建
        </el-button>
      </template>
    </el-dialog>

    <p class="muted marketing-foot">
      <el-icon><Timer /></el-icon>
      秒杀活动开始前建议提前预热；当前后端未开放预热接口。
    </p>
  </div>
</template>

<style scoped>
.marketing-tabs {
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  padding: 8px 18px 18px;
}

.marketing-note {
  margin-bottom: 12px;
}

.form-hint {
  margin-left: 10px;
  color: var(--lm-muted);
  font-size: 12px;
}

.seckill-product-select {
  width: 100%;
}

.marketing-foot {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 14px;
}

@media (max-width: 600px) {
  .marketing-tabs {
    padding: 8px 10px 14px;
  }
}
</style>
