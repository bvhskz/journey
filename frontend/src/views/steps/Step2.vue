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
  // N/A 是正常语义（如未声明通勤/无偏好），不参与可判定比例分母
  const applicable = total - counts.NA
  const hasGap = counts.UNKNOWN > 0 || missingOrigin
  return {
    ...counts,
    total,
    judged,
    applicable,
    ratio: applicable > 0 ? Math.round((judged / applicable) * 100) : (total > 0 ? 100 : 0),
    hasGap,
    missingOrigin,
    unknownReasons: [...reasons.entries()].map(([label, count]) => ({ label, count })),
  }
})

// 用分段条展示可判定构成，颜色与问题列表的级别语义保持一致
const qualitySegments = computed(() => {
  const q = reportQuality.value
  const base = q.total > 0 ? q.total : 1
  return [
    { key: 'PASS', count: q.PASS, color: 'var(--color-pass)' },
    { key: 'WARN', count: q.WARN, color: 'var(--color-warn)' },
    { key: 'FAIL', count: q.FAIL, color: 'var(--color-fail)' },
    { key: 'UNKNOWN', count: q.UNKNOWN, color: '#80918c' },
    { key: 'NA', count: q.NA, color: '#c5ccc9' },
  ]
    .filter(s => s.count > 0)
    .map(s => ({ ...s, width: `${(s.count / base) * 100}%` }))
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
  <div class="step2 page-enter">
    <div class="panel-head">
      <div class="head-copy">
        <span class="eyebrow">02 · 校验任务</span>
        <h1>校验任务</h1>
        <p>系统正在核对景点真实性、开放时间、通勤、预算与偏好。完成后会自动载入结果，无需停留刷新。</p>
      </div>
      <div v-if="state.tripId" class="context-chip">
        <span class="context-dot" aria-hidden="true" />
        当前行程 #{{ state.tripId }}
      </div>
    </div>

    <div v-if="hint" class="hint">
      <el-alert :title="hint" type="warning" :closable="false" show-icon />
    </div>

    <div class="check-grid">
      <section v-if="job" class="card job-card surface-card">
        <div class="job-top">
          <span class="job-symbol" :class="`is-${job.status.toLowerCase()}`" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <template v-if="job.status === 'FAILED' || job.status === 'CANCELLED'">
                <path d="M12 8v5M12 16.5v.1M10.2 4.3 2.9 17a2 2 0 0 0 1.7 3h14.8a2 2 0 0 0 1.7-3L13.8 4.3a2 2 0 0 0-3.6 0Z" />
              </template>
              <template v-else-if="job.status === 'DONE'">
                <path d="m5 12.5 4.2 4.2L19 6.8" />
              </template>
              <template v-else>
                <path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1" />
                <circle cx="12" cy="12" r="3.2" />
              </template>
            </svg>
          </span>
          <div class="job-copy">
            <h2>
              {{ job.status === 'FAILED' ? '校验未完成' : job.status === 'CANCELLED' ? '校验已取消' : job.status === 'DONE' ? '校验完成' : job.status === 'PARTIAL' ? '部分结果可用' : '正在检查这份行程' }}
            </h2>
            <p class="job-line">任务 ID：<b>{{ job.jobId }}</b> · 类型 {{ job.type }}</p>
          </div>
          <el-tag :type="JOB_STATUS_TAG[job.status]" effect="dark" round>
            {{ JOB_STATUS_LABEL[job.status] }}
          </el-tag>
        </div>

        <div class="progress-head">
          <div>
            <span class="stage-line">当前阶段：{{ JOB_STAGE_LABEL[job.stage] || job.stage }}</span>
            <p class="progress-note">结果会自动更新，完成后可直接查看时间轴与问题列表。</p>
          </div>
          <div class="progress-value" aria-label="校验进度">{{ job.progress }}<span>%</span></div>
        </div>

        <el-progress :percentage="job.progress" :status="progressStatus" :show-text="false" :stroke-width="10" class="progress" />

        <div class="stages-wrap">
          <el-steps :active="stageIndex" align-center finish-status="success" class="stages">
            <el-step v-for="s in UI_STAGES" :key="s" :title="s" />
          </el-steps>
        </div>

        <p v-if="job.resultSummary" class="summary">{{ job.resultSummary }}</p>

        <el-alert
            v-if="job.status === 'FAILED'"
            type="error"
            :title="`错误码 ${job.errorCode ?? '未知'}`"
            :description="job.resultSummary ?? ''"
            show-icon
            class="alert"
        />

        <div v-if="job.status === 'FAILED' || state.report" class="actions">
          <el-button v-if="job.status === 'FAILED'" type="primary" size="large" :loading="submitting" @click="submit(true)">
            重试
          </el-button>
          <template v-if="state.report">
            <el-button type="primary" size="large" @click="router.push('/workspace/step3')">查看时间轴</el-button>
            <el-button size="large" @click="router.push('/workspace/step4')">查看问题列表</el-button>
            <el-button text @click="router.push('/workspace/step5')">查看评分与修正 →</el-button>
          </template>
        </div>
      </section>

      <section v-else class="card job-card surface-card" aria-label="正在加载校验任务">
        <el-skeleton :rows="5" animated />
      </section>

      <aside class="card checks-card surface-card" aria-label="校验范围说明">
        <span class="eyebrow">校验范围</span>
        <h2>我们替你检查什么</h2>
        <ul class="check-list">
          <li>
            <span class="check-id">R1</span>
            <div><b>景点是否真实</b><p>核对名称、城市与基础信息，避免不存在的目的地。</p></div>
          </li>
          <li>
            <span class="check-id">R2</span>
            <div><b>时间是否可行</b><p>结合开放时间、通勤与游览时长，检查每天是否排得开。</p></div>
          </li>
          <li>
            <span class="check-id">R3</span>
            <div><b>路线是否顺路</b><p>识别不必要的绕行与折返，让一天的动线更顺畅。</p></div>
          </li>
          <li>
            <span class="check-id">R4</span>
            <div><b>是否符合偏好</b><p>对照偏好标签与预算范围，检查这趟行程是否适合你。</p></div>
          </li>
        </ul>
        <p class="checks-note">校验本身不会修改行程。发现问题时，你可以查看原因，再决定是否自动修正。</p>
      </aside>
    </div>

    <!-- 判定完整性：UNKNOWN/NA 过多时分数会虚高，明确提示可判定比例与原因 -->
    <section v-if="state.report && reportQuality.total" class="card quality-card surface-card">
      <div class="quality-head">
        <div class="quality-title">
          <span class="eyebrow">结果可信度</span>
          <h2>判定完整性</h2>
        </div>
        <el-tag :type="reportQuality.hasGap || reportQuality.ratio < 70 ? 'warning' : 'success'" effect="dark" round>
          可判定 {{ reportQuality.judged }}/{{ reportQuality.applicable }}（{{ reportQuality.ratio }}%）
        </el-tag>
      </div>
      <div class="quality-bar" role="img" :aria-label="`共 ${reportQuality.total} 条判定，可判定 ${reportQuality.judged} 条（不适用不计入）`">
        <div
            v-for="seg in qualitySegments"
            :key="seg.key"
            class="quality-bar-fill"
            :style="{ width: seg.width, background: seg.color }"
        />
      </div>
      <div class="quality-counts">
        <span><i class="count-dot pass" aria-hidden="true" />通过 {{ reportQuality.PASS }}</span>
        <span><i class="count-dot warn" aria-hidden="true" />警告 {{ reportQuality.WARN }}</span>
        <span><i class="count-dot fail" aria-hidden="true" />失败 {{ reportQuality.FAIL }}</span>
        <span><i class="count-dot unknown" aria-hidden="true" />未知 {{ reportQuality.UNKNOWN }}</span>
        <span><i class="count-dot na" aria-hidden="true" />不适用 {{ reportQuality.NA }}（不计入比例）</span>
      </div>
      <p v-if="reportQuality.hasGap" class="quality-hint">
        未知项不计分，当前分数不代表完整校验结果。请先补齐出发地或坐标等信息后重新校验。
      </p>
      <div v-if="reportQuality.missingOrigin" class="quality-warn">
        <el-alert
            type="warning"
            :closable="false"
            show-icon
            title="未填写出发地"
            description="通勤、单日跨度与时刻规则会记为未知 / 不适用；回步骤 1 填写出发地（如广州南站）后重新校验。"
            style="flex: 1"
        />
        <el-button type="warning" plain @click="router.push('/workspace/step1')">回步骤 1 补充</el-button>
      </div>
      <div v-if="reportQuality.unknownReasons.length" class="reason-row">
        <span class="muted">未知原因：</span>
        <el-tag v-for="r in reportQuality.unknownReasons" :key="r.label" size="small" type="info">
          {{ r.label }} × {{ r.count }}
        </el-tag>
      </div>
    </section>
  </div>
</template>

<style scoped>
.step2 {
  width: 100%;
}

.context-chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 12px;
  color: var(--ink-500);
  font-size: 12px;
  background: rgba(255, 254, 251, 0.7);
  border: 1px solid var(--line);
  border-radius: 999px;
  white-space: nowrap;
}

.context-dot {
  width: 6px;
  height: 6px;
  background: var(--brand-500);
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(36, 133, 115, 0.12);
}

.hint {
  margin-bottom: 16px;
}

.surface-card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.check-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(280px, 0.8fr);
  align-items: stretch;
  gap: 20px;
}

.card {
  padding: 24px 26px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.job-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.job-top {
  display: flex;
  align-items: center;
  gap: 13px;
}

.job-symbol {
  display: grid;
  width: 46px;
  height: 46px;
  flex: 0 0 46px;
  color: var(--brand-700);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 14px;
  place-items: center;
}

.job-symbol svg {
  width: 24px;
  height: 24px;
}

.job-symbol.is-running,
.job-symbol.is-queued {
  color: var(--brand-600);
  background: var(--brand-50);
}

.job-symbol.is-done,
.job-symbol.is-partial {
  color: var(--color-pass);
  background: var(--color-pass-weak);
  border-color: #d6eadb;
}

.job-symbol.is-failed,
.job-symbol.is-cancelled {
  color: var(--color-fail);
  background: var(--color-fail-weak);
  border-color: #f1d7d3;
}

.job-copy {
  flex: 1;
  min-width: 0;
}

.job-copy h2 {
  margin: 0 0 2px;
  color: var(--ink-900);
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.025em;
  line-height: 1.35;
}

.job-line {
  margin: 0;
  color: var(--ink-400);
  font-size: 12px;
}

.job-line b {
  color: var(--ink-500);
  font-weight: 650;
}

.progress-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-top: 28px;
  margin-bottom: 12px;
}

.stage-line {
  color: var(--ink-700);
  font-size: 14px;
  font-weight: 700;
}

.progress-note {
  margin: 4px 0 0;
  color: var(--ink-400);
  font-size: 12px;
  line-height: 1.55;
}

.progress-value {
  color: var(--brand-700);
  font-size: 38px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.04em;
  line-height: 1;
}

.progress-value span {
  margin-left: 2px;
  color: var(--ink-400);
  font-size: 15px;
  font-weight: 650;
  letter-spacing: 0;
}

.progress {
  margin-bottom: 24px;
}

.progress :deep(.el-progress-bar__outer) {
  height: 10px !important;
  background: var(--surface-muted);
}

.progress :deep(.el-progress-bar__inner) {
  border-radius: 999px;
}

.stages-wrap {
  padding: 16px 6px 12px;
  margin-bottom: 8px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}

.stages {
  margin: 0;
}

.stages :deep(.el-step__title) {
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 600;
}

.stages :deep(.el-step__title.is-process) {
  color: var(--brand-700);
  font-weight: 750;
}

.stages :deep(.el-step__title.is-success) {
  color: var(--brand-600);
}

.stages :deep(.el-step__icon) {
  width: 26px;
  height: 26px;
  font-size: 11px;
  background: var(--surface);
}

.stages :deep(.el-step__head.is-wait .el-step__icon) {
  color: var(--ink-400);
  border-color: var(--line-strong);
}

.stages :deep(.el-step__line) {
  background: var(--line);
}

.stages :deep(.el-step__head.is-success .el-step__line) {
  background: var(--brand-300);
}

.summary {
  padding: 12px 14px;
  margin: 12px 0 0;
  color: var(--ink-500);
  font-size: 13px;
  line-height: 1.6;
  background: var(--surface-subtle);
  border-radius: var(--radius-md);
}

.alert {
  margin-top: 12px;
}

.actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding-top: 18px;
  margin-top: auto;
}

.actions :deep(.el-button) {
  margin: 0;
}

.checks-card {
  min-width: 0;
  background: linear-gradient(160deg, rgba(240, 248, 245, 0.92), var(--surface) 65%);
}

.checks-card h2 {
  margin: 5px 0 16px;
  color: var(--ink-900);
  font-size: 19px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.check-list {
  display: flex;
  flex-direction: column;
  gap: 15px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.check-list li {
  display: flex;
  align-items: flex-start;
  gap: 11px;
}

.check-id {
  display: grid;
  width: 31px;
  height: 31px;
  flex: 0 0 31px;
  color: var(--brand-700);
  font-size: 11px;
  font-weight: 800;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 9px;
  place-items: center;
}

.check-list b {
  display: block;
  color: var(--ink-700);
  font-size: 13px;
  font-weight: 700;
}

.check-list p {
  margin: 2px 0 0;
  color: var(--ink-400);
  font-size: 12px;
  line-height: 1.6;
}

.checks-note {
  padding-top: 14px;
  margin: 18px 0 0;
  color: var(--ink-500);
  font-size: 11.5px;
  line-height: 1.65;
  border-top: 1px dashed var(--line);
}

.quality-card {
  margin-top: 20px;
}

.quality-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 18px;
  margin-bottom: 14px;
}

.quality-title h2 {
  margin: 3px 0 0;
  color: var(--ink-900);
  font-size: 19px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.quality-bar {
  display: flex;
  height: 10px;
  overflow: hidden;
  background: var(--surface-muted);
  border-radius: 999px;
}

.quality-bar-fill {
  height: 100%;
  transition: width 0.35s ease;
}

.quality-bar-fill:first-child {
  border-radius: 999px 0 0 999px;
}

.quality-bar-fill:last-child {
  border-radius: 0 999px 999px 0;
}

.quality-bar-fill:only-child {
  border-radius: 999px;
}

.quality-counts {
  display: flex;
  flex-wrap: wrap;
  gap: 7px 18px;
  margin-top: 12px;
  color: var(--ink-500);
  font-size: 12px;
}

.quality-counts span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.count-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.count-dot.pass { background: var(--color-pass); }
.count-dot.warn { background: var(--color-warn); }
.count-dot.fail { background: var(--color-fail); }
.count-dot.unknown { background: #80918c; }
.count-dot.na { background: #c5ccc9; }

.quality-hint {
  margin: 10px 0 0;
  color: var(--color-warn);
  font-size: 12px;
  line-height: 1.6;
}

.quality-warn {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 14px;
}

.quality-warn :deep(.el-button) {
  flex: none;
  margin: 0;
}

.reason-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
  font-size: 12px;
}

.muted {
  color: var(--ink-400);
}

@media (max-width: 920px) {
  .check-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .check-list {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .card {
    padding: 18px 16px;
  }

  .context-chip {
    display: none;
  }

  .job-top {
    gap: 10px;
  }

  .job-symbol {
    width: 40px;
    height: 40px;
    flex-basis: 40px;
    border-radius: 12px;
  }

  .job-copy h2 {
    font-size: 18px;
  }

  .progress-head {
    align-items: flex-start;
    margin-top: 22px;
  }

  .progress-value {
    font-size: 32px;
  }

  .progress-note {
    max-width: 22ch;
  }

  .stages-wrap {
    padding: 14px 2px 8px;
    overflow: visible;
  }

  .stages {
    width: 100%;
    min-width: 0;
  }

  .stages :deep(.el-step__title) {
    font-size: 9.5px;
    line-height: 1.8;
    white-space: normal;
  }

  .stages :deep(.el-step__icon) {
    width: 23px;
    height: 23px;
    font-size: 10px;
  }

  .check-list {
    grid-template-columns: minmax(0, 1fr);
  }

  .actions {
    align-items: stretch;
    flex-direction: column;
  }

  .actions :deep(.el-button) {
    width: 100%;
  }

  .quality-warn {
    align-items: stretch;
    flex-direction: column;
  }

  .quality-warn :deep(.el-button) {
    width: 100%;
  }
}
</style>
