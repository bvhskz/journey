<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import StepNav from './StepNav.vue'
import InviteSessionBadge from './InviteSessionBadge.vue'
import BackendSettingsBadge from './BackendSettingsBadge.vue'
import BrandMark from './BrandMark.vue'
import { useTripStore } from '@/store/trip'
import { paceLabels, transportLabels } from '@/constants'

const route = useRoute()
const { state } = useTripStore()

const currentTitle = computed(() => (route.meta?.title as string | undefined) ?? '行程工作台')

const tripSummary = computed(() => {
  const t = state.trip
  if (t) {
    const pace = paceLabels[t.pace as keyof typeof paceLabels] ?? t.pace
    const transport = transportLabels[t.transportMode as keyof typeof transportLabels] ?? t.transportMode
    return {
      place: t.destinationCity || `行程 #${t.id}`,
      meta: `${t.days ?? '—'} 天 · ${pace ?? '—'} · ${transport ?? '—'}`,
    }
  }
  if (state.tripId) return { place: `行程 #${state.tripId}`, meta: '载入后自动更新行程摘要' }
  return null
})
</script>

<template>
  <div class="app-shell">
    <header class="topbar">
      <div class="topbar-inner">
        <BrandMark />
        <div class="topbar-actions">
          <div v-if="tripSummary" class="topbar-trip">
            <span class="trip-dot" aria-hidden="true" />
            <span class="trip-place">{{ tripSummary.place }}</span>
            <span class="trip-meta">{{ tripSummary.meta }}</span>
          </div>
          <router-link to="/report" class="topbar-link">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M7 3.5h7l4 4V20a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 20V5A1.5 1.5 0 0 1 7.5 3.5Z" />
              <path d="M14 3.5V8h4M9 12h6M9 16h4" />
            </svg>
            <span>校验报告</span>
          </router-link>
          <BackendSettingsBadge />
          <InviteSessionBadge />
        </div>
      </div>
    </header>

    <div class="workspace-bar">
      <StepNav />
    </div>

    <main class="app-main" :aria-label="currentTitle">
      <router-view />
    </main>

    <footer class="app-footer">
      <span>智能行程助手 · 第十一组</span>
      <span>课程项目，非商业用途</span>
    </footer>
  </div>
</template>

<style scoped>
.app-shell {
  position: relative;
  min-height: 100vh;
  overflow-x: clip;
  background:
    radial-gradient(1000px 480px at 88% -8%, rgba(196, 229, 219, 0.55), transparent 68%),
    radial-gradient(720px 360px at -5% 22%, rgba(245, 224, 198, 0.42), transparent 70%),
    var(--surface-page);
}

.workspace-bar {
  width: 100%;
  max-width: var(--content-max);
  padding: 22px 24px 0;
  margin: 0 auto;
}

.app-main {
  width: 100%;
  max-width: var(--content-max);
  padding: 24px 24px 72px;
  margin: 0 auto;
}

.topbar-trip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  max-width: 300px;
  padding: 7px 12px;
  margin-right: 4px;
  color: var(--ink-600);
  font-size: 12px;
  line-height: 1.4;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: 999px;
}

.trip-dot {
  width: 6px;
  height: 6px;
  flex: none;
  background: var(--brand-500);
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(36, 133, 115, 0.12);
}

.trip-place {
  overflow: hidden;
  color: var(--ink-800);
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.trip-meta {
  overflow: hidden;
  color: var(--ink-400);
  text-overflow: ellipsis;
  white-space: nowrap;
}

@media (max-width: 1100px) {
  .topbar-trip {
    display: none;
  }
}

@media (max-width: 720px) {
  .workspace-bar {
    padding: 14px 14px 0;
  }

  .app-main {
    padding: 18px 14px 52px;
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
</style>
