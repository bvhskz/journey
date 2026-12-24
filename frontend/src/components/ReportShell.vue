<script setup lang="ts">
import InviteSessionBadge from './InviteSessionBadge.vue'
import BackendSettingsBadge from './BackendSettingsBadge.vue'
import BrandMark from './BrandMark.vue'
</script>

<template>
  <div class="report-shell">
    <header class="topbar no-print">
      <div class="topbar-inner">
        <BrandMark />
        <div class="topbar-actions">
          <router-link to="/workspace/step1" class="topbar-link">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M19 12H5M11 18l-6-6 6-6" />
            </svg>
            <span>返回工作区</span>
          </router-link>
          <BackendSettingsBadge />
          <InviteSessionBadge />
        </div>
      </div>
    </header>

    <main class="report-main">
      <router-view />
    </main>

    <footer class="app-footer no-print">
      <span>智能行程助手 · 第十一组</span>
      <span>课程项目，非商业用途</span>
    </footer>
  </div>
</template>

<style scoped>
.report-shell {
  position: relative;
  min-height: 100vh;
  overflow-x: clip;
  background:
    radial-gradient(1040px 500px at 92% -12%, rgba(196, 229, 219, 0.6), transparent 68%),
    radial-gradient(720px 360px at -6% 20%, rgba(245, 224, 198, 0.38), transparent 70%),
    var(--surface-page);
}

.report-main {
  width: 100%;
  max-width: var(--content-max);
  padding: 30px 24px 72px;
  margin: 0 auto;
}

@media (max-width: 720px) {
  .report-main {
    padding: 20px 14px 52px;
  }
}

.app-footer {
  display: flex;
  justify-content: center;
  gap: 8px 18px;
  flex-wrap: wrap;
  width: 100%;
  max-width: var(--content-max);
  padding: 0 24px 22px;
  margin: 0 auto;
  color: var(--ink-500);
  font-size: 12px;
}

@media print {
  .no-print,
  .no-print * {
    display: none !important;
  }

  .report-shell {
    min-height: auto;
    background: #fff;
  }

  .report-main {
    max-width: none;
    padding: 0;
  }
}
</style>
