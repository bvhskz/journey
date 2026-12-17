<script setup lang="ts">
import InviteSessionBadge from './InviteSessionBadge.vue'
</script>

<template>
  <div class="report-shell">
    <header class="report-header no-print">
      <h1>智能行程助手</h1>
      <div class="header-right">
        <el-link type="primary" href="#/workspace/step1">返回工作区</el-link>
        <InviteSessionBadge />
      </div>
    </header>
    <main class="report-main">
      <router-view />
    </main>
  </div>
</template>

<style scoped>
.report-shell {
  min-height: 100vh;
  background: var(--color-bg);
  padding: 2rem;
}
.report-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 1rem;
}
.report-header h1 {
  margin: 0;
  font-size: 1.5rem;
}
.header-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.report-main {
  background: var(--color-card);
  border-radius: 8px;
  padding: 2rem;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.08);
}

/* 打印（M9）：隐藏页头导航与邀请码控件，只保留报告主体 */
@media print {
  .report-header, .report-header * { display: none !important; }
  .report-shell { padding: 0; background: #fff; }
  .report-main { box-shadow: none; border-radius: 0; padding: 0; }
}
</style>
