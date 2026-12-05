<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { DataBoard, Document, Goods, Present } from '@element-plus/icons-vue'

import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const auth = useAuthStore()

const activeMenu = computed(() => {
  if (route.path.startsWith('/merchant/products')) {
    return '/merchant/products'
  }
  if (route.path.startsWith('/merchant/marketing')) {
    return '/merchant/marketing'
  }
  if (route.path.startsWith('/merchant/kb')) {
    return '/merchant/kb'
  }
  return '/merchant'
})
</script>

<template>
  <div class="merchant-shell container">
    <aside class="merchant-aside">
      <div class="merchant-aside__head">
        <span class="merchant-aside__badge">商家</span>
        <p class="merchant-aside__name">{{ auth.displayName }}</p>
        <p class="merchant-aside__hint">店铺经营与内容管理中心</p>
      </div>

      <el-menu :default-active="activeMenu" class="merchant-menu" router>
        <el-menu-item index="/merchant">
          <el-icon><DataBoard /></el-icon>
          <span>工作台</span>
        </el-menu-item>
        <el-menu-item index="/merchant/products">
          <el-icon><Goods /></el-icon>
          <span>商品管理</span>
        </el-menu-item>
        <el-menu-item index="/merchant/marketing">
          <el-icon><Present /></el-icon>
          <span>营销中心</span>
        </el-menu-item>
        <el-menu-item index="/merchant/kb">
          <el-icon><Document /></el-icon>
          <span>知识库</span>
        </el-menu-item>
      </el-menu>
    </aside>

    <section class="merchant-main">
      <RouterView />
    </section>
  </div>
</template>

<style scoped>
.merchant-shell {
  display: grid;
  grid-template-columns: 216px minmax(0, 1fr);
  gap: 24px;
  align-items: start;
  padding-top: 8px;
}

.merchant-aside {
  position: sticky;
  top: 88px;
  background: var(--lm-surface);
  border: 1px solid var(--lm-border);
  border-radius: var(--lm-radius);
  box-shadow: var(--lm-shadow);
  overflow: hidden;
}

.merchant-aside__head {
  padding: 18px 18px 14px;
  border-bottom: 1px solid var(--lm-border);
  background: linear-gradient(135deg, #eff6ff, #ffffff);
}

.merchant-aside__badge {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--lm-primary-soft);
  color: var(--lm-primary);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.merchant-aside__name {
  margin-top: 8px;
  font-size: 15px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.merchant-aside__hint {
  margin-top: 2px;
  color: var(--lm-muted);
  font-size: 12px;
}

.merchant-menu {
  border-right: none;
  padding: 8px;
}

.merchant-menu .el-menu-item {
  height: 42px;
  line-height: 42px;
  margin-bottom: 4px;
  border-radius: 8px;
  color: var(--lm-muted);
}

.merchant-menu .el-menu-item.is-active {
  background: var(--lm-primary-soft);
  color: var(--lm-primary);
  font-weight: 600;
}

.merchant-main {
  min-width: 0;
}

@media (max-width: 900px) {
  .merchant-shell {
    grid-template-columns: 1fr;
  }

  .merchant-aside {
    position: static;
  }

  .merchant-menu {
    display: flex;
    overflow-x: auto;
    padding: 6px;
  }

  .merchant-menu .el-menu-item {
    flex-shrink: 0;
    margin-bottom: 0;
  }
}
</style>
