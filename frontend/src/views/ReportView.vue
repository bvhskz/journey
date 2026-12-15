<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { components } from '@/api/types.gen'
import { getReport } from '@/api/validation'
import { useTripStore } from '@/store/trip'
import { LEVEL_LABEL, LEVEL_TAG } from '@/constants'
import type { Finding } from '@/constants'
import { MOCK_REPORT, SHOW_SAMPLE_REPORT } from '@/demo/samples'
import RepairTraceTable from '@/components/RepairTraceTable.vue'

type Report = components['schemas']['Report']

const route = useRoute()
const router = useRouter()
const { state, ensureReport } = useTripStore()

const mockReport = ref<Report | null>(null)
const queryReport = ref<Report | null>(null)
const loading = ref(false)

// 优先级：?runId= 指定的旧 run > store 当前报告（最新 run）> 示例兜底
const report = computed<Report | null>(() => queryReport.value ?? state.report ?? mockReport.value)

async function loadQueryRun(runId: number) {
  if (!state.tripId) return
  loading.value = true
  try {
    queryReport.value = await getReport(state.tripId, runId)
  } catch { /* http.ts 已 toast；落到空态 */ }
  loading.value = false
}

onMounted(async () => {
  // ?runId= 旧 run 查看：按 runId 拉取；同时初始化最新报告，
  // 保证「回到最新」时不落空态
  const qRunId = Number(route.query.runId)
  if (Number.isFinite(qRunId) && qRunId > 0 && state.tripId) {
    if (!state.report) await ensureReport()
    await loadQueryRun(qRunId)
    return
  }
  if (state.report) return
  loading.value = true
  try {
    await ensureReport()
  } finally {
    loading.value = false
  }
})

// 同一页面内 route.query.runId 变化时重新拉取
watch(() => route.query.runId, (v) => {
  const n = Number(v)
  if (Number.isFinite(n) && n > 0) {
    loadQueryRun(n)
  } else if (queryReport.value) {
    queryReport.value = null
  }
})

// 「回到最新」：清 query 并拉取最新 run（store 为空时兜底拉取），避免空态
async function backToLatest() {
  queryReport.value = null
  if (route.query.runId != null) {
    router.replace({ path: '/report' })
  }
  if (!state.report) {
    loading.value = true
    try { await ensureReport() } finally { loading.value = false }
  }
}

function loadMock() {
  mockReport.value = MOCK_REPORT
}

// ---------------------------------------------------------------- 版本块六项

const versionItems = computed(() => {
  const r = report.value
  if (!r) return []
  const days = r.reportSnapshot?.days ?? []
  const itemCount = days.reduce((n, d) => n + (d.items?.length ?? 0), 0)
  // 数据源版本连值一起展示（amap@live / six-prefix@v1）；configHash 上面已单列，这里排除
  const dsEntries = Object.entries(r.datasourceVersions ?? {})
      .filter(([k]) => k !== 'configHash')
  const inKeys = Object.keys(r.inputSnapshot ?? {})
  return [
    { key: 'rulesetVersion', label: '规则集版本', value: r.rulesetVersion },
    { key: 'configHash', label: '配置哈希', value: r.configHash },
    { key: 'datasourceVersions', label: '数据源版本', value: dsEntries.length ? dsEntries.map(([k, v]) => `${k}=${v}`).join(' / ') : '—' },
    { key: 'inputSnapshot', label: '输入快照', value: `已生成（${inKeys.length} 个字段）` },
    { key: 'reportSnapshot', label: '报告快照', value: `已生成（${days.length} 天 / ${itemCount} 项）` },
    { key: 'iterations', label: '修正迭代', value: `${r.iterations} 次` },
  ]
})

// 真实 ValidationJobService.buildInputSnapshot 是扁平结构：
// destination / startDate / pace 为字段，days 被覆写为「天数组」（天数 = days.length）
const tripSummary = computed(() => {
  const snap = (report.value?.inputSnapshot ?? {}) as Record<string, unknown>
  const text = (v: unknown) => {
    if (typeof v === 'string' && v) return v
    if (typeof v === 'number') return String(v)
    return '—'
  }
  const dayCount = Array.isArray(snap.days) ? snap.days.length : null
  return [
    { label: '目的地', value: text(snap.destination) },
    { label: '开始日期', value: text(snap.startDate) },
    { label: '天数', value: dayCount == null ? '—' : String(dayCount) },
    { label: '节奏', value: text(snap.pace) },
  ]
})

// ---------------------------------------------------------------- findings

const dayGroups = computed(() => {
  const map = new Map<number, Finding[]>()
  for (const f of report.value?.findings ?? []) {
    const dayNo = f.itemRef?.dayNo
    if (dayNo == null) continue
    const list = map.get(dayNo) ?? []
    list.push(f)
    map.set(dayNo, list)
  }
  return [...map.entries()]
      .sort((a, b) => a[0] - b[0])
      .map(([dayNo, list]) => ({
        dayNo,
        list: list.slice().sort((a, b) => (a.itemRef?.orderNo ?? 0) - (b.itemRef?.orderNo ?? 0)),
      }))
})

// trip 级（itemRef=null，如 R4.1）单独展示
const tripFindings = computed(() =>
    (report.value?.findings ?? []).filter(f => !f.itemRef),
)

const UNKNOWN_REASON_LABEL: Record<string, string> = {
  AMAP_TIMEOUT: '高德接口超时',
  AMAP_QUOTA: '高德配额用尽',
  RATE_LIMITED: '触发限流',
  MISSING_ORIGIN: '缺出发地',
  MISSING_COORDINATES: '缺 POI 坐标',
}

// 后端有两种键：外部调用失败用 unknownReason，数据缺失用 reason；只在 UNKNOWN 级别展示，
// WARN/NA 的 reason（如 MISSING_ORIGIN）属于规则语义，不是未知原因
function unknownReason(f: Finding): string | null {
  if (f.level !== 'UNKNOWN') return null
  const raw = f.evidence?.['unknownReason'] ?? f.evidence?.['reason']
  if (typeof raw !== 'string' || !raw) return null
  return UNKNOWN_REASON_LABEL[raw] ?? raw
}

function itemLabel(f: Finding): string {
  const orderNo = f.itemRef?.orderNo ?? 0
  return orderNo === 0 ? '当天整体' : `第 ${orderNo} 项`
}

// 实际扣分：封顶行 / unknown / N-A 为 0，其余等于原始 penalty
function actualPenaltyOf(f: Finding): number {
  if (f.level === 'UNKNOWN' || f.level === 'NA') return 0
  if (f.capped === true) return 0
  return f.penalty ?? 0
}

function evidenceText(f: Finding): string {
  try {
    return JSON.stringify(f.evidence ?? {})
  } catch {
    return '—'
  }
}
</script>

<template>
  <div class="report-wrap" v-loading="loading">
    <div class="panel-head">
      <h1>校验报告</h1>
      <p>本次运行的只读快照；<template v-if="queryReport">正在查看旧 Run #{{ queryReport.runId }}（<el-button link type="primary" size="small" @click="backToLatest">回到最新</el-button>）</template><template v-else>当前为最新 run</template></p>
    </div>

    <!-- 空态 -->
    <div v-if="!report" class="empty card">
      <p>还没有可查看的校验报告</p>
      <div class="empty-ops">
        <el-button type="primary" @click="router.push('/workspace/step1')">返回工作区</el-button>
        <el-button v-if="SHOW_SAMPLE_REPORT" @click="loadMock">载入示例报告</el-button>
      </div>
    </div>

    <template v-else>
      <div class="card run-head">
        <div class="run-title">
          <span>Run #{{ report.runId }}</span>
          <span class="sub">Trip #{{ report.tripId }}</span>
        </div>
        <div class="run-meta">
          <div v-for="s in tripSummary" :key="s.label" class="meta-item">
            <span class="meta-label">{{ s.label }}</span>
            <span class="meta-value">{{ s.value }}</span>
          </div>
          <div class="meta-item">
            <span class="meta-label">可行性评分</span>
            <span class="meta-value">{{ report.score ?? '—' }}</span>
          </div>
          <div class="meta-item">
            <span class="meta-label">收敛状态</span>
            <span class="meta-value">{{ report.status ?? '—' }}</span>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">版本块</div>
        <div class="ver-grid">
          <div v-for="v in versionItems" :key="v.key" class="ver-item">
            <div class="ver-label">{{ v.label }}</div>
            <div class="ver-value">{{ v.value }}</div>
          </div>
        </div>
      </div>

      <div class="card">
        <div class="card-title">评分与修正</div>
        <div class="score-line">
          <span class="score-big">{{ report.score ?? '—' }}<span class="denom">/100</span></span>
          <el-tag v-if="report.status === 'CONVERGED'" type="success" effect="dark">已收敛 CONVERGED</el-tag>
          <el-tag v-else-if="report.status === 'NOT_CONVERGED'" type="danger" effect="dark">未收敛 NOT_CONVERGED</el-tag>
          <el-tag v-else type="info">待评分</el-tag>
          <span class="sub">修正迭代 {{ report.iterations ?? 0 }} 次</span>
        </div>
        <div class="trace-block">
          <div class="trace-title">自动修正轨迹</div>
          <RepairTraceTable :trace="report.repairTrace ?? []" />
        </div>
      </div>

      <div v-for="g in dayGroups" :key="g.dayNo" class="card">
        <div class="card-title">Day {{ g.dayNo }} · 判定 {{ g.list.length }} 条</div>
        <div v-for="(f, i) in g.list" :key="`${f.ruleCode}-${i}`" class="finding">
          <div class="finding-head">
            <el-tag :type="LEVEL_TAG[f.level]" size="small">{{ LEVEL_LABEL[f.level] }}</el-tag>
            <b>{{ f.ruleCode }}</b>
            <span class="sub">v{{ f.ruleVersion }}</span>
            <span class="sub">{{ itemLabel(f) }}</span>
            <span class="penalty">扣分 {{ actualPenaltyOf(f) }}<el-tag v-if="f.level !== 'UNKNOWN' && f.level !== 'NA' && f.capped === true" size="small" type="info" style="margin-left:6px">已封顶</el-tag></span>
          </div>
          <div v-if="unknownReason(f)" class="unknown">
            未知原因：{{ unknownReason(f) }}
          </div>
          <div class="finding-line">证据：<code>{{ evidenceText(f) }}</code></div>
          <div v-if="f.suggestion" class="finding-line">建议：{{ f.suggestion }}</div>
        </div>
        <div v-if="!g.list.length" class="sub">该天无判定</div>
      </div>

      <div v-if="tripFindings.length" class="card">
        <div class="card-title">行程级判定</div>
        <div v-for="(f, i) in tripFindings" :key="`trip-${f.ruleCode}-${i}`" class="finding">
          <div class="finding-head">
            <el-tag :type="LEVEL_TAG[f.level]" size="small">{{ LEVEL_LABEL[f.level] }}</el-tag>
            <b>{{ f.ruleCode }}</b>
            <span class="sub">v{{ f.ruleVersion }}</span>
            <span class="penalty">扣分 {{ actualPenaltyOf(f) }}<el-tag v-if="f.level !== 'UNKNOWN' && f.level !== 'NA' && f.capped === true" size="small" type="info" style="margin-left:6px">已封顶</el-tag></span>
          </div>
          <div v-if="unknownReason(f)" class="unknown">未知原因：{{ unknownReason(f) }}</div>
          <div class="finding-line">证据：<code>{{ evidenceText(f) }}</code></div>
          <div v-if="f.suggestion" class="finding-line">建议：{{ f.suggestion }}</div>
        </div>
      </div>

      <div class="report-foot">
        <el-button @click="router.push('/workspace/step1')">返回工作区</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.report-wrap { max-width: 900px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.card { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 16px; margin-bottom: 16px; }
.card-title { font-weight: 600; font-size: 14px; margin-bottom: 12px; }
.sub { font-size: 12px; color: var(--color-info, #909399); }
.empty { text-align: center; padding: 48px 16px; }
.empty-ops { display: flex; gap: 8px; justify-content: center; margin-top: 12px; }
.run-head { display: flex; flex-direction: column; gap: 12px; }
.run-title { font-size: 16px; font-weight: 600; display: flex; gap: 10px; align-items: baseline; }
.run-meta { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
.meta-item { display: flex; flex-direction: column; gap: 2px; }
.meta-label { font-size: 12px; color: var(--color-info, #909399); }
.meta-value { font-size: 14px; }
.ver-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
.ver-item { background: var(--color-bg, #F5F7FA); border-radius: 6px; padding: 10px 12px; }
.ver-label { font-size: 12px; color: var(--color-info, #909399); margin-bottom: 4px; }
.ver-value { font-size: 13px; word-break: break-all; }
.placeholder-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; }
.ph { border: 1px dashed var(--el-border-color, #dcdfe6); border-radius: 6px; padding: 24px 12px; text-align: center; font-size: 12px; color: var(--color-info, #909399); }
.score-line { display: flex; align-items: center; gap: 14px; margin-bottom: 12px; }
.score-big { font-size: 32px; font-weight: 700; }
.denom { font-size: 14px; color: var(--color-info, #909399); margin-left: 2px; }
.trace-block { border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); padding-top: 12px; }
.trace-title { font-weight: 600; font-size: 13px; margin-bottom: 8px; }
.finding { border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); padding: 10px 0; }
.finding:first-of-type { border-top: none; }
.finding-head { display: flex; align-items: center; gap: 8px; }
.penalty { margin-left: auto; font-size: 12px; color: var(--color-info, #909399); }
.unknown { margin-top: 6px; font-size: 12px; color: #909399; }
.finding-line { margin-top: 6px; font-size: 13px; }
.finding-line code { font-size: 12px; background: var(--color-bg, #F5F7FA); padding: 1px 4px; border-radius: 4px; word-break: break-all; }
.report-foot { display: flex; justify-content: flex-end; }
</style>