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
  <div class="step5" v-loading="loading">
    <div class="panel-head">
      <h1>评分与修正</h1>
      <p>score = round(clamp(100 − ΣcappedPenalty, 0, 100))；封顶：同一规则同一天最多计 2 次，trip 级规则最多 1 次；第 3 条起仅展示不扣分；unknown / N-A 不扣</p>
    </div>

    <!-- 无报告/未校验空态 -->
    <div v-if="!displayReport" class="section empty-state">
      <p>{{ loadError ?? '暂无报告：请先完成校验' }}</p>
      <el-button type="primary" @click="router.push('/workspace/step1')">返回步骤 1</el-button>
    </div>

    <template v-else>
      <!-- 评分卡 -->
      <div class="score-card">
        <div class="score-num">
          <template v-if="scoreNull">待评分</template>
          <template v-else>{{ score ?? '—' }}<span class="score-denom">/100</span></template>
        </div>
        <div class="score-side">
          <el-tag v-if="runStatus === 'CONVERGED'" type="success" effect="dark">已收敛 CONVERGED</el-tag>
          <el-tag v-else-if="runStatus === 'NOT_CONVERGED'" type="danger" effect="dark">未收敛 NOT_CONVERGED</el-tag>
          <el-tag v-else type="info">—</el-tag>
          <div class="muted">迭代次数：{{ iterations }}</div>
          <div class="muted small">当前 Run #{{ displayReport.runId }}</div>
        </div>
      </div>

      <!-- 主要扣分 Top3 -->
      <div class="section">
        <h2>主要扣分 Top3</h2>
        <div v-if="top3.length === 0" class="empty">满分 🎉 无实际扣分项</div>
        <div
          v-for="row in top3" :key="row.ruleCode"
          class="top3-row" @click="goStep4ByRule(row.ruleCode)"
        >
          <span class="top3-rule">{{ row.ruleCode }}</span>
          <div class="top3-bar-wrap">
            <div class="top3-bar" :style="{ width: `${(row.penalty / maxPenalty) * 100}%` }" />
          </div>
          <span class="top3-penalty">-{{ row.penalty }}（{{ row.count }} 次）</span>
        </div>
        <div class="muted small">点击横条跳转步骤 4 并按该规则筛选</div>
      </div>

      <!-- 扣分账本 -->
      <div class="section">
        <div class="section-head">
          <h2>扣分账本</h2>
          <el-button size="small" @click="showLedger = !showLedger">{{ showLedger ? '收起' : '展开' }}</el-button>
        </div>
        <el-table
          v-if="showLedger" :data="ledger" size="small" empty-text="账本为空：无扣分项"
          @row-click="goStep4ByRow"
        >
          <el-table-column label="级别" width="90">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[row.entry.level as FindingLevel]" size="small" effect="dark">
                {{ LEVEL_LABEL[row.entry.level as FindingLevel] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="entry.ruleCode" label="规则" width="120" />
          <el-table-column label="位置" min-width="160">
            <template #default="{ row }">{{ placeOf(row.entry) }}</template>
          </el-table-column>
          <el-table-column label="原始 penalty" width="110">
            <template #default="{ row }">{{ row.entry.penalty ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="封顶" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.capped" size="small" type="info">已封顶</el-tag>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="实际扣分" width="100">
            <template #default="{ row }">{{ row.actualPenalty }}</template>
          </el-table-column>
        </el-table>
        <div class="muted small">账本逐条对应步骤 4 的 findings，点击行可追溯筛选；封顶以后端 capped 标记为准</div>
      </div>

      <!-- 一键修正（真实流程） -->
      <div class="section repair-section">
        <h2>一键修正</h2>
        <div class="repair-row">
          <el-button
            type="primary" size="large"
            :disabled="!canRepair"
            :loading="repairPhase === 'QUEUED' || repairPhase === 'RUNNING'"
            @click="startRepair"
          >{{ repairButtonText }}</el-button>
          <el-button v-if="repairPhase === 'FAILED'" @click="retryRepair">重试</el-button>
          <span v-if="repairedNotConverged" class="warn-text">{{ notConvergedText }}</span>
          <span v-if="repairPhase === 'FAILED'" class="fail-text">任务失败（错误码 {{ errorCode }}）</span>
        </div>
        <div class="muted small">修正将创建新的 run；未收敛的新 run 可再次作为修正起点</div>
      </div>

      <!-- 前后对比 -->
      <div class="section" v-if="repairedReport">
        <div class="section-head">
          <h2>修正前后对比</h2>
          <el-radio-group :model-value="compareVersion" @update:model-value="switchVersion($event as 'base' | 'fixed')">
            <el-radio-button value="base">修正前（Run #{{ baseReport?.runId }}）</el-radio-button>
            <el-radio-button value="fixed">修正后版本（Run #{{ repairedReport.runId }}）</el-radio-button>
          </el-radio-group>
        </div>
        <div class="compare-grid">
          <div class="compare-item"><span class="muted">score</span><b>{{ baseReport?.score }} → {{ repairedReport.score }}</b></div>
          <div class="compare-item"><span class="muted">剩余 fail</span><b>{{ baseReport?.findings.filter(f => f.level === 'FAIL').length ?? 0 }} → {{ repairedReport.findings.filter(f => f.level === 'FAIL').length }}</b></div>
          <div class="compare-item"><span class="muted">+分</span><b class="plus">+{{ (repairedReport.score ?? 0) - (baseReport?.score ?? 0) }}</b></div>
          <div class="compare-item"><span class="muted">状态</span><b>{{ repairedReport.status === 'CONVERGED' ? '已收敛' : '未收敛' }}</b></div>
        </div>
      </div>

      <!-- 迭代轨迹：仅修正后版本展示 -->
      <div class="section">
        <h2>迭代轨迹</h2>
        <RepairTraceTable :trace="trace" />
      </div>
    </template>
  </div>
</template>

<style scoped>
.step5 { max-width: 1100px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.score-card { display: flex; align-items: center; gap: 20px; background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 18px 24px; margin-bottom: 20px; }
.score-num { font-size: 44px; font-weight: 700; color: #303133; }
.score-denom { font-size: 18px; color: #909399; margin-left: 4px; }
.score-side { display: flex; flex-direction: column; gap: 6px; }
.section { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 16px 20px; margin-bottom: 16px; }
.section h2 { font-size: 16px; margin: 0 0 12px; }
.section-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.section-head h2 { margin: 0; }
.empty-state { text-align: center; padding: 32px; }
.top3-row { display: flex; align-items: center; gap: 12px; padding: 8px 0; cursor: pointer; }
.top3-row:hover .top3-rule { color: #409eff; }
.top3-rule { width: 60px; font-weight: 600; }
.top3-bar-wrap { flex: 1; background: #f0f2f5; border-radius: 4px; height: 16px; overflow: hidden; }
.top3-bar { height: 100%; background: linear-gradient(90deg, #f56c6c, #e6a23c); border-radius: 4px; transition: width .3s; }
.top3-penalty { width: 110px; text-align: right; font-size: 13px; color: #606266; }
.repair-row { display: flex; align-items: center; gap: 14px; flex-wrap: wrap; }
.warn-text { color: #e6a23c; font-size: 13px; }
.fail-text { color: #f56c6c; font-size: 13px; }
.compare-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; }
.compare-item { background: #f8f9fb; border-radius: 6px; padding: 10px 14px; display: flex; flex-direction: column; gap: 4px; font-size: 14px; }
.compare-item .plus { color: #67c23a; }
.empty { color: #909399; font-size: 13px; padding: 12px 0; }
.muted { color: #909399; }
.small { font-size: 12px; margin-top: 8px; }
@media (max-width: 1366px) { .compare-grid { grid-template-columns: repeat(2, 1fr); } }
</style>
