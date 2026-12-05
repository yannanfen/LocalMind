<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const props = defineProps<{ title?: string }>()

const route = useRoute()

const title = computed(() => props.title ?? route.meta.title ?? '功能建设中')

const description = computed(() => {
  if (props.title === '秒杀专区' || route.name === 'seckill') {
    return '秒杀专区将在后续迭代提供限时抢购、专属折扣与开抢提醒能力。'
  }
  if (route.name === 'merchant') {
    return '商家中心将在后续迭代提供店铺维护、商品上架与订单处理能力。'
  }
  return '订单中心将在后续迭代提供订单列表、详情查看与取消订单能力。'
})
</script>

<template>
  <div class="page container">
    <el-result icon="info" :title="title" :sub-title="description">
      <template #extra>
        <RouterLink to="/shops">
          <el-button type="primary">去逛逛</el-button>
        </RouterLink>
      </template>
    </el-result>
  </div>
</template>
