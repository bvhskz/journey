<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { LEVEL_LABEL, LEVEL_TAG } from '@/constants'
import type { Finding, FindingLevel } from '@/constants'
import { submitRepair, getValidationJob } from '@/api/validation'
import { isBizError } from '@/api/http'
import { buildLedger, buildTop3 } from '@/utils/repair'
import RepairTraceTable from '@/components/RepairTraceTable.vue'
import type { components } from '@/api/types.gen'
type Report = components['schemas']['Report']
type JobStatusDto = components['schemas']['JobStatusDto']

const router = useRouter()
const { state, ensureReport, loadReport, setCurrentReport } = useTripStore()

const loadError = ref<string | null>(null)
const loading = ref(false)

// ---------------------------------------------------------------- 数据源

// 修正前 base 报告（本会话保存；runId 持久化到 sessionStorage 以便刷新恢复）
// 修正后报告完成后 store.state.report 切到最新 run，作为「当前报告」
const baseReport = ref<Report | null>(null)
const repairedReport = ref<Report | null>(null)
const compareVersion = ref<'base' | 'fixed'>('base')
const displayReport = computed<Report | null>(() => {
  if (compareVersion.value === 'fixed' && repairedReport.value) return repairedReport.value
  return baseReport.value
})

const BASE_RUN_KEY = 'journey.baseRunId'
const REPAIR_JOB_KEY = 'journey.repairJobId'

function saveBaseRunId(runId: number | null) {
  if (runId == null) sessionStorage.removeItem(BASE_RUN_KEY)
  else sessionStorage.setItem(BASE_RUN_KEY, String(runId))
}
function readBaseRunId(): number | null {
  const n = Number(sessionStorage.getItem(BASE_RUN_KEY))
  return Number.isFinite(n) && n > 0 ? n : null
}

onMounted(async () => {
  if (!state.tripId) {
    loadError.value = '请先在步骤 1 创建行程'
    return
  }
  loading.value = true
  try {
    const ok = await ensureReport()
    if (!ok) {
      loadError.value = '暂无报告：请先在步骤 2 完成校验'
      return
    }
    // base 判定：保存过 base runId 且最新 run 不是它 → base 可按 runId 恢复；
    // 否则最新 run 即未修正的 base
    const savedBase = readBaseRunId()
    if (savedBase != null && savedBase !== state.report!.runId) {
      // store 是最新 run（可能是修正后的 fixed），按 savedBase 恢复旧 run 作 base
      try {
        baseReport.value = await loadReportById(savedBase)
      } catch { baseReport.value = state.report }
      repairedReport.value = state.report
      compareVersion.value = 'fixed'
    } else {
      baseReport.value = state.report
      saveBaseRunId(state.report!.runId)
    }
    // 运行中任务恢复（独立 key，不覆盖校验任务的 state.jobId）
    const repairJobId = Number(sessionStorage.getItem(REPAIR_JOB_KEY))
    if (Number.isFinite(repairJobId) && repairJobId > 0 && !repairedReport.value) {
      startPolling(repairJobId)
    }
  } finally {
    loading.value = false
  }
})

async function loadReportById(runId: number): Promise<Report> {
  const { getReport } = await import('@/api/validation')
  return getReport(state.tripId!, runId)
}

// ---------------------------------------------------------------- 评分卡 / Top3 / 账本

const ledger = computed(() => buildLedger(displayReport.value?.findings ?? []))
const score = computed(() => displayReport.value?.score ?? null)
const runStatus = computed(() => displayReport.value?.status ?? null)
const scoreNull = computed(() => displayReport.value != null && score.value == null && runStatus.value == null)
const iterations = computed(() => displayReport.value?.iterations ?? 0)
const displayFailCount = computed(() =>
  (displayReport.value?.findings ?? []).filter(f => f.level === 'FAIL').length)
const displayWarnCount = computed(() =>
  (displayReport.value?.findings ?? []).filter(f => f.level === 'WARN').length)
const displayFindings = computed(() => displayReport.value?.findings ?? [])
const judgedCount = computed(() =>
  displayFindings.value.filter(f => f.level === 'PASS' || f.level === 'WARN' || f.level === 'FAIL').length)
const judgedRatio = computed(() =>
  displayFindings.value.length ? Math.round((judgedCount.value / displayFindings.value.length) * 100) : 0)
// 未判定项不扣分：可判定比例偏低时，不能给出“很从容”的结论，避免高分误导
const qualityLimited = computed(() =>
  displayFindings.value.length > 0 && judgedRatio.value < 70)
const scorePercent = computed(() => score.value == null ? 0 : Math.max(0, Math.min(100, score.value)))
const scoreTone = computed(() => {
  if (score.value == null) return 'none'
  if (score.value >= 85) return 'good'
  if (score.value >= 70) return 'mid'
  return 'low'
})
const scoreLabel = computed(() => {
  if (score.value == null) return '评分尚未生成'
  if (qualityLimited.value) return '部分信息未能判定，评分仅供参考'
  if (score.value >= 90) return '这份安排很从容'
  if (score.value >= 75) return '整体可行，还可以更顺'
  if (score.value >= 60) return '有几处值得留意'
  return '建议先处理主要问题'
})
const scoreRing = computed(() => {
  const ringColor = scoreTone.value === 'good'
    ? '#8bd7ba'
    : scoreTone.value === 'mid'
      ? '#f0c37a'
      : scoreTone.value === 'low'
        ? '#f09a8f'
        : 'rgba(255, 255, 255, 0.28)'
  return `conic-gradient(${ringColor} ${scorePercent.value}%, rgba(255, 255, 255, 0.13) 0)`
})

const top3 = computed(() => buildTop3(ledger.value))
const maxPenalty = computed(() => Math.max(1, ...top3.value.map(r => r.penalty)))

function goStep4ByRule(ruleCode: string) {
  router.push({ path: '/workspace/step4', query: { rule: ruleCode } })
}

const showLedger = ref(true)
function placeOf(f: Finding) {
  if (!f.itemRef) return '行程级'
  if (f.itemRef.orderNo === 0) return `第 ${f.itemRef.dayNo} 天 · 日级`
  return `第 ${f.itemRef.dayNo} 天 · 第 ${f.itemRef.orderNo} 项`
}
function goStep4ByRow(f: Finding) {
  router.push({
    path: '/workspace/step4',
    query: { rule: f.ruleCode, ...(f.itemRef ? { day: String(f.itemRef.dayNo) } : { day: 'TRIP' }) },
  })
}

// ---------------------------------------------------------------- 一键修正（真实流程）

// 本地 repair phase；QUEUED/RUNNING 禁用按钮
const repairPhase = ref<'IDLE' | 'QUEUED' | 'RUNNING' | 'DONE' | 'NOT_CONVERGED' | 'FAILED'>('IDLE')
const errorCode = ref<string | null>(null)
let pollTimer: ReturnType<typeof setTimeout> | null = null
let pollSeq = 0

const effectiveStatus = computed(() => repairedReport.value?.status ?? baseReport.value?.status ?? null)
const failCount = computed(() =>
  (baseReport.value?.findings ?? []).filter(f => f.level === 'FAIL').length)
// 修正产出的未收敛 run（同会话或刷新恢复后 repairedReport 非空且状态为 NOT_CONVERGED）
const repairedNotConverged = computed(() =>
  repairedReport.value?.status === 'NOT_CONVERGED'
  && repairPhase.value !== 'QUEUED' && repairPhase.value !== 'RUNNING')

function notConvergedReason(r: Report | null): string {
  if (!r || r.status !== 'NOT_CONVERGED') return ''
  const n = r.iterations ?? 0
  const trace = r.repairTrace ?? []
  const last = trace[trace.length - 1]
  if (last && !last.accepted && (last.reason ?? '').includes('重复 stateHash')) {
    return `修正因重复状态回滚停止（${n} 轮），请人工调整剩余 fail 项`
  }
  if (n < 3) {
    return `修正执行 ${n} 轮后已无可执行动作，请人工调整剩余 fail 项`
  }
  return `已执行 ${n} 轮迭代仍未收敛，请人工调整剩余 fail 项`
}

const notConvergedText = computed(() => notConvergedReason(repairedReport.value))

// 前端无法知道「有无可执行动作」，服务端预检；42201 时提示并刷新报告
const canRepair = computed(() =>
  baseReport.value != null
  && (repairPhase.value === 'IDLE' || repairPhase.value === 'NOT_CONVERGED' || repairPhase.value === 'FAILED')
  && effectiveStatus.value !== 'CONVERGED'
  && (failCount.value > 0 || repairedNotConverged.value))

const repairButtonText = computed(() => {
  if (repairPhase.value === 'QUEUED') return '排队中…'
  if (repairPhase.value === 'RUNNING') return '修正中…'
  if (effectiveStatus.value === 'CONVERGED') return '已收敛 · 无剩余 fail'
  if (repairedNotConverged.value) return '未收敛 · 重新修正'
  return '一键修正'
})

async function startRepair() {
  if (!state.tripId) return
  if (effectiveStatus.value === 'CONVERGED') return
  errorCode.value = null
  // 重修正基线：优先用最新 run（上次修正产出的 NOT_CONVERGED run），
  // 同会话与刷新恢复（repairPhase 回到 IDLE）都以有效状态判断，避免对已受理过的 base 重复提交
  const latest = repairedReport.value ?? state.report ?? null
  const latestNonConverged = effectiveStatus.value === 'NOT_CONVERGED'
    && latest != null && latest.runId !== baseReport.value?.runId
  const baseRunId = latestNonConverged ? latest.runId : baseReport.value?.runId
  if (baseRunId == null) return
  if (repairPhase.value === 'NOT_CONVERGED' || repairPhase.value === 'FAILED' || latestNonConverged) {
    // 上一次未收敛的 run 成为新的对比 base
    const nextBase = latestNonConverged ? latest : repairedReport.value
    if (nextBase) {
      baseReport.value = nextBase
      saveBaseRunId(nextBase.runId)
    }
    repairedReport.value = null
    compareVersion.value = 'base'
    repairPhase.value = 'IDLE'
  }
  try {
    const accepted = await submitRepair(state.tripId, baseRunId)
    // 独立 sessionStorage key，不覆盖校验任务的 state.jobId
    sessionStorage.setItem(REPAIR_JOB_KEY, String(accepted.jobId))
    repairPhase.value = 'QUEUED'
    startPolling(accepted.jobId)
  } catch (e) {
    handleRepairError(e)
  }
}

function startPolling(jobId: number) {
  const seq = ++pollSeq
  repairPhase.value = 'QUEUED'
  let consecutiveFailures = 0
  const tick = () => {
    pollTimer = setTimeout(async () => {
      if (seq !== pollSeq) return
      try {
        const job = await getValidationJob(jobId)
        consecutiveFailures = 0
        applyJob(job)
        // 仅非终态继续轮询；DONE/FAILED/CANCELLED 由 finishRepair/applyJob 收尾，
        // 避免 finishRepair 异步未完成时继续 tick 重复消费任务
        if (job.status === 'QUEUED' || job.status === 'RUNNING') tick()
      } catch (e) {
        if (seq !== pollSeq) return
        // 429 限流：按 Retry-After 等待后重试，不计入连续失败
        if (isBizError(e) && e.code === 'HTTP_429') {
          const waitSec = e.retryAfterSec ?? 5
          pollTimer = setTimeout(tick, waitSec * 1000)
          return
        }
        // 任务不存在（404）等不可恢复错误终止轮询，避免永久「修正中…」；
        // 网络抖动最多连续重试 5 次后终止并提示
        consecutiveFailures++
        if (seq !== pollSeq) return
        if (isBizError(e) && e.code === 'HTTP_404') {
          sessionStorage.removeItem(REPAIR_JOB_KEY)
          repairPhase.value = 'FAILED'
          errorCode.value = 'JOB_NOT_FOUND'
          ElMessage.error('修正任务不存在（可能已被清理），请重新发起修正')
          return
        }
        if (consecutiveFailures >= 5) {
          sessionStorage.removeItem(REPAIR_JOB_KEY)
          repairPhase.value = 'FAILED'
          errorCode.value = 'POLL_FAILED'
          ElMessage.error('轮询任务状态连续失败，请点击重试')
          return
        }
        tick()
      }
    }, 1500)
  }
  tick()
}

function applyJob(job: JobStatusDto) {
  if (job.status === 'RUNNING') { repairPhase.value = 'RUNNING'; return }
  if (job.status === 'QUEUED') { repairPhase.value = 'QUEUED'; return }
  sessionStorage.removeItem(REPAIR_JOB_KEY)
  // 后端修正任务成功结束一律 markDone（JobStatus 无 NOT_CONVERGED）；
  // 未收敛与否以新 run 的 report.status 为准，在 finishRepair 中判定
  if (job.status === 'DONE' || job.status === 'PARTIAL') {
    finishRepair(job.runId ?? undefined)
  } else if (job.status === 'FAILED') {
    repairPhase.value = 'FAILED'
    errorCode.value = (job as unknown as { errorCode?: string }).errorCode ?? 'REPAIR_FAILED'
    ElMessage.error(`修正任务失败（${errorCode.value}），可点击重试`)
  } else if (job.status === 'CANCELLED') {
    repairPhase.value = 'FAILED'
    errorCode.value = 'CANCELLED'
    ElMessage.warning('修正任务已取消，可重新发起')
  }
}

// 终态后拉修正后报告设为 fixed；按新 run 状态判定收敛与否；
// store 当前报告切到最新 run（同会话报告页 / 重挂载均指向最新 run）
async function finishRepair(newRunId?: number) {
  if (!state.tripId) return
  try {
    let newReport: Report | null = null
    if (newRunId != null) {
      newReport = await loadReportById(newRunId)
    } else {
      await loadReport()
      newReport = state.report
    }
    if (!newReport) return
    repairedReport.value = newReport
    compareVersion.value = 'fixed'
    // store 当前报告同步为最新 run；base 报告保留在 baseReport
    setCurrentReport(newReport)
    repairPhase.value = newReport.status === 'CONVERGED' ? 'DONE' : 'NOT_CONVERGED'
    if (repairPhase.value === 'NOT_CONVERGED') {
      ElMessage.warning(notConvergedReason(newReport) || '修正未收敛，请人工调整剩余 fail 项')
    }
  } catch {
    // 报告读取失败：回退 phase 允许重试，避免按钮禁用卡住
    repairPhase.value = 'FAILED'
    errorCode.value = 'REPORT_LOAD_FAILED'
    ElMessage.error('修正后报告读取失败，可点击重试')
  }
}

function handleRepairError(e: unknown) {
  if (isBizError(e)) {
    if (e.code === 'HTTP_409') {
      ElMessage.warning('当前已有运行中的任务，或该 run 已受理修正，已刷新报告')
      refreshCurrent()
    } else if (e.code === 'HTTP_422') {
      ElMessage.info('无可执行修正动作（已收敛或无剩余 fail），已刷新报告')
      refreshCurrent()
    } else if (e.code === 'HTTP_429') {
      const sec = e.retryAfterSec ?? 5
      ElMessage.warning(`触发限流，${sec} 秒后自动重试`)
      setTimeout(() => { if (repairPhase.value === 'IDLE') startRepair() }, sec * 1000)
    } else if (e.code === 'HTTP_404') {
      ElMessage.error('行程或运行不存在，请重新校验后再试')
    }
    // 其它错误 http.ts 已 toast；网络错误不清空当前报告
  }
}

async function refreshCurrent() {
  if (!state.tripId) return
  try {
    await loadReport()
    // 若 409/422 时已处于修正后对比态且最新 run 与 base 不同，则最新 run 收编为新 base
    if (baseReport.value && repairedReport.value && state.report
      && state.report.runId !== baseReport.value.runId) {
      baseReport.value = state.report
      saveBaseRunId(state.report.runId)
      repairedReport.value = null
      compareVersion.value = 'base'
      repairPhase.value = 'IDLE'
    } else if (state.report) {
      baseReport.value = state.report
      saveBaseRunId(state.report.runId)
    }
  } catch { /* 保持当前视图 */ }
}

function retryRepair() {
  repairPhase.value = 'IDLE'
  // REPORT_LOAD_FAILED（修正已产出新 run）时先刷新最新报告，避免以旧 base 重提（409）：
  // 把最新 run 收编为新 base 后再发起重试
  if (errorCode.value === 'REPORT_LOAD_FAILED') {
    refreshCurrentAfterFailedLoad()
    return
  }
  startRepair()
}

// REPORT_LOAD_FAILED 重试入口：拉最新报告并把最新 run 设为 base（新 run 已产出、尚未确认状态）
async function refreshCurrentAfterFailedLoad() {
  try {
    await loadReport()
  } catch {
    // 拉取失败保持 FAILED 态允许再次重试
    repairPhase.value = 'FAILED'
    return
  }
  if (state.report) {
    baseReport.value = state.report
    saveBaseRunId(state.report.runId)
    repairedReport.value = null
    compareVersion.value = 'base'
  }
  repairPhase.value = 'IDLE'
  startRepair()
}

// ---------------------------------------------------------------- 前后对比

function switchVersion(v: 'base' | 'fixed') {
  if (v === 'fixed' && !repairedReport.value) return
  compareVersion.value = v
}

// 轨迹口径：本次修正的轨迹只在 fixed 版本展示；base 视图回退显示 base run 自带的
// 历史轨迹（若 base 本身是历史修正产物，其轨迹为上一轮修正记录，非本次修正）
const trace = computed(() =>
  (compareVersion.value === 'fixed' && repairedReport.value) ? repairedReport.value.repairTrace ?? [] : baseReport.value?.repairTrace ?? [])

onBeforeUnmount(() => {
  pollSeq++
  if (pollTimer) { clearTimeout(pollTimer); pollTimer = null }
})
</script>


<template>
  <div class="step5 page-enter" v-loading="loading">
    <div class="panel-head">
      <div class="head-copy">
        <span class="eyebrow">05 · 评分与修正</span>
        <h1>评分与修正</h1>
        <p>先看整体得分和主要扣分项，再决定是否自动修正。每一步调整都会保留在轨迹中，方便你随时比较和回看。</p>
      </div>
      <el-button
          v-if="displayReport"
          class="report-jump"
          round
          @click="router.push('/report')"
      >
        查看完整报告
        <svg class="jump-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M5 12h14M13 6l6 6-6 6" />
        </svg>
      </el-button>
    </div>

    <!-- 无报告/未校验空态 -->
    <div v-if="!displayReport" class="section empty-state surface-card">
      <span class="empty-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M5 19V9M12 19V5M19 19v-8" />
          <path d="M3 19h18" />
        </svg>
      </span>
      <h2>暂无报告</h2>
      <p>{{ loadError ?? '暂无报告：请先完成校验，再回来查看评分与修正建议。' }}</p>
      <el-button type="primary" size="large" @click="router.push('/workspace/step1')">返回步骤 1</el-button>
    </div>

    <template v-else>
      <!-- 评分主卡 -->
      <section class="score-card" :class="`score-${scoreTone}`" aria-label="综合评分">
        <div class="score-ring-wrap">
          <div class="score-ring" :style="{ background: scoreRing }">
            <div class="score-ring-inner">
              <div class="score-num">
                <template v-if="scoreNull">待评分</template>
                <template v-else>{{ score ?? '—' }}<span class="score-denom">/100</span></template>
              </div>
              <span class="score-caption">{{ scoreNull ? '历史报告暂无评分' : '综合可行性评分' }}</span>
            </div>
          </div>
        </div>

        <div class="score-main">
          <span class="score-eyebrow">当前版本 · Run #{{ displayReport.runId }}</span>
          <h2>{{ scoreLabel }}</h2>
          <div class="score-tags">
            <el-tag v-if="runStatus === 'CONVERGED'" type="success" effect="dark" round>已收敛 CONVERGED</el-tag>
            <el-tag v-else-if="runStatus === 'NOT_CONVERGED'" type="danger" effect="dark" round>未收敛 NOT_CONVERGED</el-tag>
            <el-tag v-else type="info" round>—</el-tag>
            <span class="score-run-meta">修正迭代 {{ iterations }} 次</span>
          </div>
          <div v-if="qualityLimited" class="score-caution" role="note">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 8v5M12 16.5v.1M10.2 4.3 2.9 17a2 2 0 0 0 1.7 3h14.8a2 2 0 0 0 1.7-3L13.8 4.3a2 2 0 0 0-3.6 0Z" />
            </svg>
            <span>可判定 {{ judgedCount }}/{{ displayFindings.length }}（{{ judgedRatio }}%）。未判定 / 不适用项不计分，建议先补齐出发地、地图或坐标信息，再重新校验。</span>
          </div>
          <div class="score-stats">
            <div>
              <span>剩余失败项</span>
              <b class="stat-danger">{{ displayFailCount }}</b>
            </div>
            <div>
              <span>警告</span>
              <b class="stat-warn">{{ displayWarnCount }}</b>
            </div>
            <div>
              <span>修正迭代</span>
              <b>{{ iterations }} <small>次</small></b>
            </div>
          </div>
        </div>

        <p class="score-formula">
          评分口径：score = clamp(100 − Σ实际扣分, 0, 100)。封顶项、UNKNOWN 与 NA 项实际扣 0。
        </p>
      </section>

      <div class="insight-grid">
        <!-- 主要扣分 Top3 -->
        <section class="section top3-card surface-card">
          <div class="section-head">
            <div>
              <span class="eyebrow">优先处理</span>
              <h2>主要扣分 Top3</h2>
            </div>
            <span class="section-note">点击横条可查看对应规则的问题</span>
          </div>
          <div v-if="top3.length === 0" class="top3-empty">
            <span aria-hidden="true">{{ qualityLimited ? '!' : '✓' }}</span>
            <div>
              <b>{{ qualityLimited ? '暂无实际扣分项' : '满分，无实际扣分项' }}</b>
              <p v-if="qualityLimited">未判定项不计分，暂不能据此判断行程质量；建议补齐出发地或坐标信息后重新校验。</p>
              <p v-else>这份行程在当前规则下表现很好，可以直接查看报告。</p>
            </div>
          </div>
          <button
              v-for="(row, i) in top3" :key="row.ruleCode"
              type="button"
              class="top3-row"
              @click="goStep4ByRule(row.ruleCode)"
          >
            <span class="top3-rank">{{ i + 1 }}</span>
            <span class="top3-rule">{{ row.ruleCode }}</span>
            <span class="top3-bar-wrap" aria-hidden="true">
              <span class="top3-bar" :style="{ width: `${(row.penalty / maxPenalty) * 100}%` }" />
            </span>
            <span class="top3-penalty">−{{ row.penalty }}<small>{{ row.count }} 次</small></span>
          </button>
        </section>

        <!-- 一键修正（真实流程） -->
        <section class="section repair-section surface-card">
          <div class="repair-head">
            <span class="repair-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                <path d="m12 3 1.7 5.3L19 10l-5.3 1.7L12 17l-1.7-5.3L5 10l5.3-1.7L12 3Z" />
                <path d="m19 15 .8 2.2L22 18l-2.2.8L19 21l-.8-2.2L16 18l2.2-.8L19 15Z" />
              </svg>
            </span>
            <div>
              <span class="eyebrow">自动优化</span>
              <h2>一键修正</h2>
            </div>
          </div>
          <p class="repair-desc">系统会按规则尝试替换、调整时段或重新排序，并只保留更优的结果。修正会创建一个新的 Run，不会覆盖原版本。</p>
          <div class="repair-row">
            <el-button
              type="primary" size="large"
              :disabled="!canRepair"
              :loading="repairPhase === 'QUEUED' || repairPhase === 'RUNNING'"
              @click="startRepair"
            >{{ repairButtonText }}</el-button>
            <el-button v-if="repairPhase === 'FAILED'" @click="retryRepair">重试</el-button>
          </div>
          <p v-if="repairedNotConverged" class="warn-text">{{ notConvergedText }}</p>
          <p v-if="repairPhase === 'FAILED'" class="fail-text">任务失败（错误码 {{ errorCode }}）</p>
          <p class="repair-foot">未收敛的新版本可以再次作为修正起点；也可以先到问题列表查看具体原因。</p>
        </section>
      </div>

      <!-- 扣分账本 -->
      <section class="section ledger-section surface-card">
        <div class="section-head">
          <div>
            <span class="eyebrow">每一分的去向</span>
            <h2>扣分账本</h2>
          </div>
          <el-button size="small" round @click="showLedger = !showLedger">{{ showLedger ? '收起账本' : '展开账本' }}</el-button>
        </div>
        <el-table
          v-if="showLedger" :data="ledger" size="small" empty-text="账本为空：无扣分项"
          class="ledger-table"
          @row-click="goStep4ByRow"
        >
          <el-table-column label="级别" width="92">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[row.entry.level as FindingLevel]" size="small" effect="dark">
                {{ LEVEL_LABEL[row.entry.level as FindingLevel] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="entry.ruleCode" label="规则" width="112" />
          <el-table-column label="位置" min-width="160">
            <template #default="{ row }">{{ placeOf(row.entry) }}</template>
          </el-table-column>
          <el-table-column label="原始 penalty" width="120">
            <template #default="{ row }">{{ row.entry.penalty ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="封顶" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.capped" size="small" type="info">已封顶</el-tag>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="实际扣分" width="100">
            <template #default="{ row }"><b class="ledger-actual">{{ row.actualPenalty }}</b></template>
          </el-table-column>
        </el-table>
        <p class="ledger-note">账本逐条对应步骤 4 的判定，点击任意一行可带着规则和位置跳转查看；是否封顶以后端标记为准。</p>
      </section>

      <!-- 前后对比 -->
      <section class="section compare-section surface-card" v-if="repairedReport">
        <div class="section-head">
          <div>
            <span class="eyebrow">修正效果</span>
            <h2>修正前后对比</h2>
          </div>
          <el-radio-group :model-value="compareVersion" @update:model-value="switchVersion($event as 'base' | 'fixed')">
            <el-radio-button value="base">修正前（Run #{{ baseReport?.runId }}）</el-radio-button>
            <el-radio-button value="fixed">修正后版本（Run #{{ repairedReport.runId }}）</el-radio-button>
          </el-radio-group>
        </div>
        <div class="compare-grid">
          <div class="compare-item compare-emphasis">
            <span class="muted">分数变化</span>
            <b>{{ baseReport?.score }} <i>→</i> {{ repairedReport.score }}</b>
          </div>
          <div class="compare-item">
            <span class="muted">剩余失败项</span>
            <b>{{ baseReport?.findings.filter(f => f.level === 'FAIL').length ?? 0 }} <i>→</i> {{ repairedReport.findings.filter(f => f.level === 'FAIL').length }}</b>
          </div>
          <div class="compare-item">
            <span class="muted">提升</span>
            <b class="plus">+{{ (repairedReport.score ?? 0) - (baseReport?.score ?? 0) }}</b>
          </div>
          <div class="compare-item">
            <span class="muted">收敛状态</span>
            <b>{{ repairedReport.status === 'CONVERGED' ? '已收敛' : '未收敛' }}</b>
          </div>
        </div>
      </section>

      <!-- 迭代轨迹：仅修正后版本展示 -->
      <section class="section trace-section surface-card">
        <div class="section-head">
          <div>
            <span class="eyebrow">过程可追溯</span>
            <h2>迭代轨迹</h2>
          </div>
          <span class="section-note">{{ compareVersion === 'fixed' ? '本次修正记录' : '当前版本自带记录' }}</span>
        </div>
        <RepairTraceTable :trace="trace" />
      </section>
    </template>
  </div>
</template>

<style scoped>
.step5 {
  width: 100%;
}

.report-jump {
  gap: 5px;
  background: rgba(255, 254, 251, 0.78);
  border-color: var(--line);
}

.jump-icon {
  width: 15px;
  height: 15px;
  margin-left: 5px;
}

.surface-card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 46px 24px;
  text-align: center;
}

.empty-icon {
  display: grid;
  width: 54px;
  height: 54px;
  margin-bottom: 14px;
  color: var(--brand-600);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 17px;
  place-items: center;
}

.empty-icon svg {
  width: 28px;
  height: 28px;
}

.empty-state h2 {
  margin: 0 0 6px;
  color: var(--ink-900);
  font-size: 21px;
  font-weight: 750;
}

.empty-state p {
  max-width: 46ch;
  margin: 0 0 18px;
  color: var(--ink-500);
  font-size: 13.5px;
  line-height: 1.7;
}

/* 评分主卡：深松石绿背景 + 环形分数 */
.score-card {
  position: relative;
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 28px;
  padding: 28px 30px 46px;
  margin-bottom: 18px;
  overflow: hidden;
  color: #fff;
  background:
    radial-gradient(560px 260px at 88% 0%, rgba(125, 202, 179, 0.28), transparent 70%),
    linear-gradient(125deg, #0f3a34 0%, #14564a 58%, #1b6c5b 100%);
  border: 1px solid rgba(255, 255, 255, 0.08);
  border-radius: 22px;
  box-shadow: 0 18px 40px rgba(15, 58, 52, 0.2);
}

.score-card::after {
  position: absolute;
  top: -42px;
  right: -20px;
  width: 210px;
  height: 210px;
  content: '';
  border: 1px solid rgba(255, 255, 255, 0.09);
  border-radius: 50%;
  box-shadow: 0 0 0 28px rgba(255, 255, 255, 0.035), 0 0 0 62px rgba(255, 255, 255, 0.02);
  pointer-events: none;
}

.score-ring-wrap {
  position: relative;
  z-index: 1;
}

.score-ring {
  display: grid;
  width: 154px;
  height: 154px;
  padding: 9px;
  border-radius: 50%;
  place-items: center;
}

.score-ring-inner {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  background: #123f38;
  border: 1px solid rgba(255, 255, 255, 0.1);
  border-radius: 50%;
  box-shadow: inset 0 4px 18px rgba(0, 0, 0, 0.24);
}

.score-num {
  color: #fff;
  font-size: 44px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.05em;
  line-height: 1.05;
  white-space: nowrap;
}

.score-denom {
  margin-left: 3px;
  color: rgba(255, 255, 255, 0.58);
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0;
}

.score-caption {
  margin-top: 4px;
  color: rgba(255, 255, 255, 0.58);
  font-size: 10.5px;
  letter-spacing: 0.04em;
}

.score-main {
  position: relative;
  z-index: 1;
  min-width: 0;
}

.score-eyebrow {
  color: rgba(255, 255, 255, 0.6);
  font-size: 11px;
  font-weight: 650;
  letter-spacing: 0.08em;
}

.score-main h2 {
  margin: 5px 0 10px;
  color: #fff;
  font-family: var(--font-display);
  font-size: clamp(23px, 2.7vw, 31px);
  font-weight: 700;
  letter-spacing: -0.025em;
  line-height: 1.3;
  text-wrap: balance;
}

.score-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 18px;
}

.score-tags :deep(.el-tag) {
  border-color: rgba(255, 255, 255, 0.2);
}

.score-run-meta {
  color: rgba(255, 255, 255, 0.6);
  font-size: 12px;
}

.score-caution {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  max-width: 550px;
  padding: 8px 11px;
  margin: -4px 0 14px;
  color: #ffe0ad;
  font-size: 11.5px;
  line-height: 1.6;
  background: rgba(240, 176, 94, 0.15);
  border: 1px solid rgba(247, 205, 146, 0.26);
  border-radius: 10px;
}

.score-caution svg {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  margin-top: 1px;
}

.score-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 28px;
}

.score-stats > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.score-stats span {
  color: rgba(255, 255, 255, 0.56);
  font-size: 11px;
}

.score-stats b {
  color: #fff;
  font-size: 18px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
  line-height: 1.3;
}

.score-stats b.stat-danger { color: #ffb4a9; }
.score-stats b.stat-warn { color: #f4cd8c; }
.score-stats small { color: rgba(255, 255, 255, 0.55); font-size: 11px; font-weight: 500; }

.score-formula {
  position: absolute;
  right: 30px;
  bottom: 15px;
  left: 30px;
  z-index: 1;
  padding-top: 11px;
  margin: 0;
  color: rgba(255, 255, 255, 0.48);
  font-size: 11px;
  line-height: 1.5;
  border-top: 1px solid rgba(255, 255, 255, 0.11);
}

.insight-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.03fr) minmax(0, 0.97fr);
  align-items: stretch;
  gap: 18px;
  margin-bottom: 18px;
}

.section {
  padding: 22px 24px;
  margin-bottom: 18px;
}

.insight-grid .section {
  height: 100%;
  margin-bottom: 0;
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  margin-bottom: 14px;
}

.section-head h2 {
  margin: 3px 0 0;
  color: var(--ink-900);
  font-size: 18px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.section-note {
  padding-top: 3px;
  color: var(--ink-400);
  font-size: 11.5px;
}

.top3-card {
  display: flex;
  flex-direction: column;
}

.top3-row {
  display: flex;
  align-items: center;
  gap: 11px;
  width: 100%;
  padding: 11px 10px;
  color: var(--ink-700);
  text-align: left;
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-md);
  cursor: pointer;
  transition: background 0.18s ease, border-color 0.18s ease;
}

.top3-row + .top3-row {
  margin-top: 5px;
}

.top3-row:hover {
  background: var(--brand-50);
  border-color: var(--brand-100);
}

.top3-rank {
  display: grid;
  width: 23px;
  height: 23px;
  flex: 0 0 23px;
  color: var(--brand-700);
  font-size: 11px;
  font-weight: 800;
  background: var(--brand-50);
  border-radius: 7px;
  place-items: center;
}

.top3-row:hover .top3-rank {
  color: #fff;
  background: var(--brand-600);
}

.top3-rule {
  width: 46px;
  flex: 0 0 46px;
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.top3-bar-wrap {
  flex: 1;
  height: 13px;
  overflow: hidden;
  background: var(--surface-muted);
  border-radius: 999px;
}

.top3-bar {
  display: block;
  height: 100%;
  background: linear-gradient(90deg, #e6a657, #d4755e);
  border-radius: 999px;
  transition: width 0.3s ease;
}

.top3-penalty {
  display: flex;
  align-items: baseline;
  justify-content: flex-end;
  gap: 5px;
  width: 88px;
  flex: 0 0 88px;
  color: var(--ink-700);
  font-size: 13px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.top3-penalty small {
  color: var(--ink-400);
  font-size: 10.5px;
  font-weight: 500;
}

.top3-empty {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 16px;
  color: var(--ink-600);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: var(--radius-md);
}

.top3-empty > span {
  display: grid;
  width: 30px;
  height: 30px;
  flex: 0 0 30px;
  color: var(--brand-700);
  font-weight: 800;
  background: var(--surface);
  border-radius: 50%;
  place-items: center;
}

.top3-empty b {
  display: block;
  color: var(--brand-700);
  font-size: 13px;
  font-weight: 700;
}

.top3-empty p {
  margin: 2px 0 0;
  color: var(--ink-500);
  font-size: 11.5px;
}

.repair-section {
  position: relative;
  overflow: hidden;
  background: linear-gradient(150deg, #fffaf3 0%, var(--surface) 70%);
  border-color: #eee1cf;
}

.repair-head {
  display: flex;
  align-items: center;
  gap: 11px;
  margin-bottom: 12px;
}

.repair-head h2 {
  margin: 2px 0 0;
  color: var(--ink-900);
  font-size: 18px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.repair-icon {
  display: grid;
  width: 42px;
  height: 42px;
  flex: 0 0 42px;
  color: var(--accent-600);
  background: var(--accent-100);
  border: 1px solid var(--accent-200);
  border-radius: 13px;
  place-items: center;
}

.repair-icon svg {
  width: 22px;
  height: 22px;
}

.repair-desc {
  margin: 0 0 16px;
  color: var(--ink-500);
  font-size: 12.5px;
  line-height: 1.7;
}

.repair-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.repair-row :deep(.el-button:first-child) {
  min-width: 148px;
  margin: 0;
}

.repair-row :deep(.el-button) {
  margin: 0;
}

.warn-text,
.fail-text {
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.6;
}

.warn-text { color: var(--color-warn); }
.fail-text { color: var(--color-fail); }

.repair-foot {
  margin: 13px 0 0;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.6;
}

.ledger-table :deep(tbody tr) {
  cursor: pointer;
}

.ledger-actual {
  color: var(--ink-800);
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.ledger-note {
  margin: 11px 0 0;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.6;
}

.compare-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.compare-item {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 13px 15px;
  font-size: 14px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}

.compare-item b {
  color: var(--ink-800);
  font-size: 18px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.compare-item b i {
  color: var(--ink-300);
  font-style: normal;
  font-weight: 400;
}

.compare-item .plus { color: var(--brand-600); }

.compare-emphasis {
  background: var(--brand-50);
  border-color: var(--brand-100);
}

.muted {
  color: var(--ink-400);
  font-size: 11.5px;
}

.trace-section :deep(.trace-foot) {
  line-height: 1.6;
}

@media (max-width: 1060px) {
  .score-card {
    grid-template-columns: auto minmax(0, 1fr);
  }

  .insight-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .score-formula {
    position: static;
    grid-column: 1 / -1;
    padding-top: 13px;
    margin-top: -4px;
  }

  .score-card {
    padding-bottom: 26px;
  }
}

@media (max-width: 760px) {
  .report-jump {
    display: none;
  }

  .score-card {
    grid-template-columns: minmax(0, 1fr);
    justify-items: center;
    gap: 18px;
    padding: 24px 20px 22px;
    text-align: center;
  }

  .score-main h2 {
    margin-top: 4px;
  }

  .score-eyebrow {
    display: block;
  }

  .score-tags,
  .score-stats {
    justify-content: center;
  }

  .score-formula {
    text-align: left;
  }

  .section {
    padding: 18px 16px;
  }

  .top3-row {
    gap: 8px;
    padding: 10px 6px;
  }

  .top3-bar-wrap {
    min-width: 48px;
  }

  .top3-penalty {
    width: 76px;
    flex-basis: 76px;
    font-size: 12px;
  }

  .ledger-section {
    overflow-x: auto;
  }

  .ledger-table {
    min-width: 680px;
  }

  .compare-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
