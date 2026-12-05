<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

import AppHeader from '@/components/AppHeader.vue'

const route = useRoute()
const showHeader = computed(() => route.meta.hideHeader !== true)
</script>

<template>
  <div class="app-shell">
    <AppHeader v-if="showHeader" />
    <main class="app-main" :class="{ 'app-main--bare': !showHeader }">
      <RouterView />
    </main>
    <footer v-if="showHeader" class="app-footer">
      LocalMind · 本地生活服务演示 · 前端骨架
    </footer>
  </div>
</template>
