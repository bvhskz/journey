<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { isBizError } from '@/api/http'
import {
  DONE_HOLD_MS,
  JOB_STAGE_LABEL,
  JOB_STATUS_LABEL,
  JOB_STATUS_TAG,
  POLL_INTERVAL_MS,
  TERMINAL_STATUSES,
  UI_STAGES,
  deriveStageIndex,
} from '@/constants'

const router = useRouter()
const { state, startValidation, pollJob, ensureTrip } = useTripStore()

const submitting = ref(false)
const pollingBusy = ref(false)
const hint = ref('')

let timer: number | undefined
let jumpTimer: number | undefined
let retryTimer: number | undefined

const job = computed(() => state.job)
const stageIndex = computed(() => deriveStageIndex(job.value))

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

function stopJump() {
  if (jumpTimer !== undefined) {
    clearTimeout(jumpTimer)
    jumpTimer = undefined
  }
}

function stopRetry() {
  if (retryTimer !== undefined) {
    clearTimeout(retryTimer)
    retryTimer = undefined
  }
}

async function tick() {
  if (pollingBusy.value) return
  pollingBusy.value = true
  try {
    const j = await pollJob()
    if (!TERMINAL_STATUSES.includes(j.status)) return

    stopPolling()
    if (j.status === 'DONE') {
      // 后端真实验证约 75ms，1s 轮询通常只看到 QUEUED→DONE。
      // 这里用「DONE 后停留 1.2s + 五节点全绿」保证演示可读性，不伪造中间阶段。
      ElMessage.success('校验完成，即将进入时间轴')
      stopJump()
      jumpTimer = window.setTimeout(() => router.push('/workspace/step3'), DONE_HOLD_MS)
    } else if (j.status === 'PARTIAL') {
      ElMessage.warning('部分结果可用，可查看时间轴/问题列表')
    }
  } catch (e) {
    // 404 = 任务不存在；网络抖动容忍，下一拍继续
    if (isBizError(e) && e.code === 'HTTP_404') {
      stopPolling()
      hint.value = '校验任务不存在，请重新提交'
    }
  } finally {
    pollingBusy.value = false
  }
}

function startPolling() {
  stopPolling()
  timer = window.setInterval(tick, POLL_INTERVAL_MS)
  void tick()
}

async function submit(force = false, auto = false) {
  if (!state.tripId) {
    ElMessage.warning('请先在步骤 1 创建行程')
    router.replace('/workspace/step1')
    return
  }
  submitting.value = true
  hint.value = ''
  stopJump()
  stopRetry()
  try {
    await startValidation(force)
  } catch (e) {
    if (isBizError(e) && e.code === 'HTTP_409') {
      // 后端 409 响应不带 jobId，无法直接复用；本地有 jobId 就续轮询
      if (state.jobId) {
        startPolling()
        return
      }
      hint.value = '该行程已有运行中的校验任务，请稍后重试'
      return
    }
    if (isBizError(e) && e.code === 'HTTP_422') {
      hint.value = '行程没有可校验的项目，请回步骤 1 载入演示行程'
      return
    }
    if (isBizError(e) && e.code === 'HTTP_429') {
      if (auto) {
        hint.value = '仍被限流，请稍后手动重试'
        return
      }
      const wait = e.retryAfterSec && e.retryAfterSec > 0 ? e.retryAfterSec : 5
      hint.value = `请求过于频繁，${wait} 秒后自动重试`
      stopRetry()
      retryTimer = window.setTimeout(() => {
        retryTimer = undefined
        void submit(false, true)
      }, wait * 1000)
      return
    }
    return
  } finally {
    submitting.value = false
  }
  startPolling()
}

onMounted(async () => {
  if (!state.tripId) {
    ElMessage.warning('请先在步骤 1 创建行程')
    router.replace('/workspace/step1')
    return
  }
  await ensureTrip().catch(() => undefined)

  if (state.jobId) {
    // 刷新/返回：有 jobId 先查一次，非终态续轮询，终态不重复提交
    try {
      const j = await pollJob()
      if (!TERMINAL_STATUSES.includes(j.status)) startPolling()
    } catch {
      startPolling()
    }
    return
  }
  await submit(false)
})

onBeforeUnmount(() => {
  stopPolling()
  stopJump()
  stopRetry()
})
</script>

<template>
  <div class="step2">
    <div class="panel-head">
      <h1>校验任务</h1>
      <p>提交后每 1s 轮询任务状态；已完成或部分成功会自动加载报告</p>
    </div>

    <div v-if="hint" class="hint">
      <el-alert :title="hint" type="warning" :closable="false" show-icon />
    </div>

    <div v-if="job" class="card">
      <div class="job-line">
        <span>任务 ID：<b>{{ job.jobId }}</b> · 类型 {{ job.type }}</span>
        <el-tag :type="JOB_STATUS_TAG[job.status]" effect="dark">
          {{ JOB_STATUS_LABEL[job.status] }}
        </el-tag>
      </div>

      <p class="stage-line">阶段：{{ JOB_STAGE_LABEL[job.stage] }} · 进度 {{ job.progress }}%</p>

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
        <el-button v-if="job.status === 'FAILED'" type="primary" :loading="submitting" @click="submit(true)">
          重试（force）
        </el-button>
        <el-button v-if="state.report" type="success" @click="router.push('/workspace/step3')">
          查看时间轴
        </el-button>
        <el-button v-if="state.report" @click="router.push('/workspace/step4')">查看问题列表</el-button>
      </div>
    </div>

    <div v-else class="card">
      <el-skeleton :rows="3" animated />
    </div>
  </div>
</template>

<style scoped>
.step2 { max-width: 900px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.hint { margin-bottom: 16px; }
.card { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 20px; }
.job-line { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.stage-line { font-size: 13px; color: var(--color-info, #909399); margin: 0 0 16px; }
.stages { margin-bottom: 24px; }
.progress { margin-bottom: 12px; }
.summary { color: var(--color-info, #909399); font-size: 13px; }
.alert { margin: 12px 0; }
.actions { margin-top: 16px; display: flex; gap: 10px; justify-content: flex-end; }
</style>