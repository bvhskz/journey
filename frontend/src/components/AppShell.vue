<script setup lang="ts">
import StepNav from './StepNav.vue'
import InviteSessionBadge from './InviteSessionBadge.vue'
</script>

<template>
  <div class="app-shell">
    <header class="app-header">
      <h1>智能行程助手</h1>
      <div class="header-right">
        <el-link type="primary" href="#/report">校验报告</el-link>
        <InviteSessionBadge />
      </div>
    </header>
    <nav class="app-nav">
      <StepNav />
    </nav>
    <main class="app-main">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  min-height: 100vh;
  background: var(--color-bg);
  padding: 2rem;
}

.app-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 1rem;
}

.app-header h1 {
  margin: 0;
  font-size: 1.5rem;
}

.app-main {
  background: var(--color-card);
  border-radius: 8px;
  padding: 2rem;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.08);
}
</style>