<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'

const route = useRoute()
const router = useRouter()

const steps = [
  { title: '行程输入', path: '/workspace/step1' },
  { title: '校验任务', path: '/workspace/step2' },
  { title: '时间轴', path: '/workspace/step3' },
  { title: '问题列表', path: '/workspace/step4' },
  { title: '评分与修正', path: '/workspace/step5' },
]

// 根据当前路由算 active step 号
const activeStep = steps.findIndex(s => route.path === s.path)
const currentStep = activeStep === -1 ? 0 : activeStep

function goto(index: number) {
  router.push(steps[index].path)
}
</script>

<template>
  <el-steps
      :active="currentStep"
      align-center
      class="step-nav"
  >
    <el-step
        v-for="(s, i) in steps"
        :key="s.path"
        :title="s.title"
        @click="goto(i)"
        :class="{ 'step-clickable': true }"
    />
  </el-steps>
</template>

<style scoped>
.step-nav {
  margin-bottom: 2rem;
}

:deep(.step-clickable) {
  cursor: pointer;
}
</style>