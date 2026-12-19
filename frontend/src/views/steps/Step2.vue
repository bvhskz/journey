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

const UNKNOWN_REASON_LABEL: Record<string, string> = {
  AMAP_TIMEOUT: '高德接口超时',
  AMAP_QUOTA: '高德配额用尽',
  RATE_LIMITED: '触发限流',
  MISSING_ORIGIN: '缺出发地',
  MISSING_COORDINATES: '缺 POI 坐标',
}

const reportQuality = computed(() => {
  const counts = { PASS: 0, WARN: 0, FAIL: 0, UNKNOWN: 0, NA: 0 }
  let missingOrigin = false
  const reasons = new Map<string, number>()
  for (const f of state.report?.findings ?? []) {
    if (f.level in counts) counts[f.level as keyof typeof counts]++
    if (f.ruleCode === 'MISSING_ORIGIN') missingOrigin = true
    if (f.level === 'UNKNOWN') {
      const ev = (f.evidence ?? {}) as Record<string, unknown>
      const raw = ev['unknownReason'] ?? ev['reason']
      if (raw === 'MISSING_ORIGIN') missingOrigin = true
      const label = typeof raw === 'string' && raw
        ? (UNKNOWN_REASON_LABEL[raw] ?? raw)
        : '未说明原因'
      reasons.set(label, (reasons.get(label) ?? 0) + 1)
    }
  }
  const total = state.report?.findings?.length ?? 0
  const judged = counts.PASS + counts.WARN + counts.FAIL
  return {
    ...counts,
    total,
    judged,
    ratio: total ? Math.round((judged / total) * 100) : 0,
    missingOrigin,
    unknownReasons: [...reasons.entries()].map(([label, count]) => ({ label, count })),
  }
})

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

    <!-- 判定完整性：UNKNOWN/NA 过多时分数会虚高，明确提示可判定比例与原因 -->
    <div v-if="state.report && reportQuality.total" class="card quality-card">
      <div class="quality-head">
        <b>判定完整性</b>
        <el-tag :type="reportQuality.ratio >= 70 ? 'success' : 'warning'" effect="dark" size="small">
          可判定 {{ reportQuality.judged }}/{{ reportQuality.total }}（{{ reportQuality.ratio }}%）
        </el-tag>
      </div>
      <div class="quality-bar">
        <div
            class="quality-bar-fill"
            :class="{ low: reportQuality.ratio < 70 }"
            :style="{ width: `${reportQuality.ratio}%` }"
        />
      </div>
      <p class="quality-counts">
        PASS {{ reportQuality.PASS }} · WARN {{ reportQuality.WARN }} · FAIL {{ reportQuality.FAIL }} ·
        UNKNOWN {{ reportQuality.UNKNOWN }} · N/A {{ reportQuality.NA }}
      </p>
      <p v-if="reportQuality.ratio < 70" class="quality-hint">
        未知/不适用项不计分，当前分数不代表完整校验结果，请先补齐出发地/坐标等信息后重新校验。
      </p>
      <div v-if="reportQuality.missingOrigin" class="quality-warn">
        <el-alert
            type="warning"
            :closable="false"
            show-icon
            title="未填写出发地"
            description="通勤、单日跨度与时刻规则会记为未知/不适用；回步骤 1 填写出发地（如广州南站）后重新校验。"
            style="flex:1"
        />
        <el-button type="warning" plain @click="router.push('/workspace/step1')">回步骤 1 补充</el-button>
      </div>
      <div v-if="reportQuality.unknownReasons.length" class="reason-row">
        <span class="muted">未知原因：</span>
        <el-tag v-for="r in reportQuality.unknownReasons" :key="r.label" size="small" type="info">
          {{ r.label }} × {{ r.count }}
        </el-tag>
      </div>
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
.quality-card { margin-top: 16px; }
.quality-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 10px; }
.quality-bar { height: 10px; background: #f0f2f5; border-radius: 5px; overflow: hidden; }
.quality-bar-fill { height: 100%; background: #67C23A; transition: width .3s; }
.quality-bar-fill.low { background: #E6A23C; }
.quality-counts { font-size: 13px; color: #606266; margin: 10px 0 0; }
.quality-hint { font-size: 12px; color: #E6A23C; margin: 6px 0 0; }
.quality-warn { display: flex; align-items: center; gap: 10px; margin-top: 12px; }
.reason-row { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-top: 10px; font-size: 12px; }
.muted { color: #909399; }
</style>