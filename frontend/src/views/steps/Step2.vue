<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { deriveStageIndex, SCENARIO_LABEL, type Scenario } from '@/mock/jobMachine'
import { UI_STAGES, type JobStatus } from '@/mock/types'

const router = useRouter()
const { state, startJob, advanceJob } = useTripStore()

const scenario = ref<Scenario>('SUCCESS')
const scenarioOptions = (Object.keys(SCENARIO_LABEL) as Scenario[]).map(k => ({
  value: k,
  label: SCENARIO_LABEL[k],
}))

let timer: number | undefined
let jumpTimer: number | undefined

const job = computed(() => state.job)
const stageIndex = computed(() => (job.value ? deriveStageIndex(job.value) : 0))

const STATUS_TAG: Record<JobStatus, { label: string; type: 'info' | 'primary' | 'success' | 'warning' | 'danger' }> = {
  QUEUED: { label: '排队中', type: 'info' },
  RUNNING: { label: '运行中', type: 'primary' },
  PARTIAL: { label: '部分成功', type: 'warning' },
  DONE: { label: '已完成', type: 'success' },
  FAILED: { label: '失败', type: 'danger' },
  CANCELLED: { label: '已取消', type: 'info' },
}

const progressStatus = computed(() => {
  switch (job.value?.status) {
    case 'FAILED': return 'exception'
    case 'DONE': return 'success'
    case 'PARTIAL': return 'warning'
    default: return undefined
  }
})

function stopPolling() {
  if (timer !== undefined) {
    clearInterval(timer)
    timer = undefined
  }
}

function run() {
  stopPolling()
  if (jumpTimer !== undefined) clearTimeout(jumpTimer)
  startJob(scenario.value)
  timer = window.setInterval(() => {
    if (!advanceJob()) stopPolling()
  }, 1500)
}

watch(() => job.value?.status, (s) => {
  if (s === 'DONE') {
    stopPolling()
    ElMessage.success('校验完成，即将进入时间轴')
    jumpTimer = window.setTimeout(() => router.push('/workspace/step3'), 1500)
  } else if (s === 'FAILED' || s === 'CANCELLED' || s === 'PARTIAL') {
    stopPolling()
  }
})

onMounted(run)
onBeforeUnmount(() => {
  stopPolling()
  if (jumpTimer !== undefined) clearTimeout(jumpTimer)
})
</script>

<template>
  <div class="step2">
    <div class="panel-head">
      <h1>校验任务</h1>
      <p>mock 轮询演示，1.5s 一次；切换场景可查看不同任务状态</p>
    </div>

    <div class="toolbar">
      <el-select v-model="scenario" style="width: 160px" @change="run">
        <el-option v-for="o in scenarioOptions" :key="o.value" :label="o.label" :value="o.value" />
      </el-select>
      <el-button type="primary" @click="run">重新运行</el-button>
    </div>

    <div v-if="job" class="card">
      <div class="job-line">
        <span>任务 ID：<b>{{ job.jobId }}</b></span>
        <el-tag :type="STATUS_TAG[job.status].type" effect="dark">
          {{ STATUS_TAG[job.status].label }}
        </el-tag>
      </div>

      <el-steps :active="stageIndex" align-center finish-status="success" class="stages">
        <el-step v-for="s in UI_STAGES" :key="s" :title="s" />
      </el-steps>

      <el-progress :percentage="job.progress" :status="progressStatus" class="progress" />

      <p v-if="job.resultSummary" class="summary">{{ job.resultSummary }}</p>

      <el-alert
          v-if="job.status === 'FAILED'"
          type="error"
          :title="`错误码 ${job.errorCode ?? '未知'}`"
          :description="job.resultSummary ?? ''"
          show-icon
          class="alert"
      />

      <div class="actions">
        <el-button v-if="job.status === 'FAILED'" type="primary" @click="run">重试</el-button>
        <el-button v-if="job.runId" type="success" @click="router.push('/workspace/step3')">
          查看时间轴
        </el-button>
        <el-button v-if="job.runId" @click="router.push('/workspace/step4')">查看问题列表</el-button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.step2 { max-width: 900px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.toolbar { display: flex; gap: 10px; margin-bottom: 20px; }
.card { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 20px; }
.job-line { display: flex; justify-content: space-between; align-items: center; margin-bottom: 24px; }
.stages { margin-bottom: 24px; }
.progress { margin-bottom: 12px; }
.summary { color: var(--color-info, #909399); font-size: 13px; }
.alert { margin: 12px 0; }
.actions { margin-top: 16px; display: flex; gap: 10px; justify-content: flex-end; }
</style>