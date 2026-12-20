<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'

const route = useRoute()
const router = useRouter()

const steps = [
  { title: '行程输入', desc: '目的地与偏好', path: '/workspace/step1' },
  { title: '校验任务', desc: '核对真实性与可行性', path: '/workspace/step2' },
  { title: '时间轴', desc: '查看每日安排', path: '/workspace/step3' },
  { title: '问题列表', desc: '定位待处理问题', path: '/workspace/step4' },
  { title: '评分与修正', desc: '看评分并自动优化', path: '/workspace/step5' },
]

const currentStep = computed(() => {
  const i = steps.findIndex(s => route.path === s.path)
  return i === -1 ? 0 : i
})

function goto(index: number) {
  router.push(steps[index].path)
}

// 窄屏下步骤条横向滚动；路由切换时把当前步骤滚到可视区域中央
const navRef = ref<HTMLElement | null>(null)
async function revealCurrentStep() {
  await nextTick()
  const scroller = navRef.value?.querySelector('.el-steps') as HTMLElement | null
  const current = navRef.value?.querySelector('.el-step.is-current') as HTMLElement | null
  if (!scroller || !current || scroller.scrollWidth <= scroller.clientWidth + 1) return
  if (typeof current.scrollIntoView === 'function') {
    current.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'center' })
  }
}

watch(currentStep, () => { void revealCurrentStep() }, { flush: 'post' })
onMounted(() => { void revealCurrentStep() })
</script>

<template>
  <nav ref="navRef" class="step-navigation" aria-label="行程规划步骤">
    <el-steps :active="currentStep" align-center class="step-nav">
      <el-step
        v-for="(s, i) in steps"
        :key="s.path"
        :title="s.title"
        :description="s.desc"
        :class="['step-clickable', { 'is-current': i === currentStep, 'is-complete': i < currentStep }]"
        :aria-current="i === currentStep ? 'step' : undefined"
        @click="goto(i)"
      />
    </el-steps>
  </nav>
</template>

<style scoped>
.step-navigation {
  width: 100%;
}

.step-nav {
  display: flex;
  width: 100%;
  padding: 10px;
  margin: 0;
  background: rgba(255, 254, 251, 0.92);
  border: 1px solid var(--line);
  border-radius: 22px;
  box-shadow: var(--shadow-sm);
  gap: 6px;
}

.step-nav :deep(.el-step.is-horizontal) {
  position: relative;
  display: flex;
  flex: 1 1 0;
  align-items: center;
  min-width: 0;
  padding: 10px 12px;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  cursor: pointer;
  transition: background 0.2s ease, border-color 0.2s ease, box-shadow 0.2s ease;
}

.step-nav :deep(.el-step.is-horizontal:hover) {
  background: var(--surface-subtle);
  border-color: var(--line-soft);
}

.step-nav :deep(.el-step__head) {
  width: auto;
  flex: 0 0 auto;
}

.step-nav :deep(.el-step__line) {
  display: none;
}

.step-nav :deep(.el-step__icon) {
  width: 32px;
  height: 32px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 750;
  background: var(--surface-muted);
  border: 1px solid var(--line);
  transition: background 0.2s ease, color 0.2s ease, border-color 0.2s ease;
}

.step-nav :deep(.el-step__main) {
  flex: 1;
  min-width: 0;
  padding-left: 10px !important;
  text-align: left;
  white-space: normal;
}

.step-nav :deep(.el-step__title) {
  padding-bottom: 2px !important;
  margin: 0;
  color: var(--ink-700);
  font-size: 13.5px;
  font-weight: 700;
  line-height: 1.35;
}

.step-nav :deep(.el-step__description) {
  padding: 0 !important;
  margin: 0;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.45;
}

.step-nav :deep(.el-step.is-complete .el-step__icon) {
  color: var(--brand-700);
  background: var(--brand-50);
  border-color: var(--brand-200);
}

.step-nav :deep(.el-step.is-complete .el-step__title) {
  color: var(--brand-700);
}

.step-nav :deep(.el-step.is-current) {
  background: var(--brand-700);
  border-color: var(--brand-700);
  box-shadow: 0 8px 20px rgba(16, 63, 56, 0.2);
}

.step-nav :deep(.el-step.is-current:hover) {
  background: var(--brand-700);
  border-color: var(--brand-700);
}

.step-nav :deep(.el-step.is-current .el-step__icon) {
  color: #fff;
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.36);
}

.step-nav :deep(.el-step.is-current .el-step__main),
.step-nav :deep(.el-step.is-current .el-step__title),
.step-nav :deep(.el-step.is-current .el-step__description) {
  color: #fff;
}

.step-nav :deep(.el-step.is-current .el-step__description) {
  color: rgba(255, 255, 255, 0.7);
}

@media (max-width: 960px) {
  .step-nav {
    justify-content: flex-start;
    padding: 8px;
    overflow-x: auto;
    scroll-snap-type: x proximity;
    scrollbar-width: none;
  }

  .step-nav::-webkit-scrollbar {
    display: none;
  }

  .step-nav :deep(.el-step.is-horizontal) {
    flex: 0 0 auto;
    min-width: 128px;
    padding: 8px 10px;
    scroll-snap-align: start;
  }

  .step-nav :deep(.el-step__icon) {
    width: 26px;
    height: 26px;
    font-size: 11px;
  }

  .step-nav :deep(.el-step__main) {
    padding-left: 8px !important;
  }

  .step-nav :deep(.el-step__title) {
    font-size: 12.5px;
    white-space: nowrap;
  }

  .step-nav :deep(.el-step__description) {
    display: none;
  }
}
</style>
