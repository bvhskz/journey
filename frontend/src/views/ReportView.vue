<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { components } from '@/api/types.gen'
import { getReport, loadStaticMap } from '@/api/validation'
import { assetUrl } from '@/api/runtimeConfig'
import { useTripStore } from '@/store/trip'
import { LEVEL_LABEL, LEVEL_TAG } from '@/constants'
import type { Finding } from '@/constants'
import RepairTraceTable from '@/components/RepairTraceTable.vue'

type Report = components['schemas']['Report']

const route = useRoute()
const router = useRouter()
const { state, ensureReport } = useTripStore()

const queryReport = ref<Report | null>(null)
const loading = ref(false)

// 优先级：?runId= 指定的旧 run > store 当前报告（最新 run）
const report = computed<Report | null>(() => queryReport.value ?? state.report)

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

// 打印（M9）：浏览器打印预览，按钮本身打印时隐藏
function printReport() {
  window.print()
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

// 信息卡八项摘要：扁平 inputSnapshot（destination/startDate/pace/days/budget/transport/origin/tags）
const tripSummary = computed(() => {
  const snap = (report.value?.inputSnapshot ?? {}) as Record<string, unknown>
  const text = (v: unknown) => {
    if (typeof v === 'string' && v) return v
    if (typeof v === 'number') return String(v)
    return '—'
  }
  const dayCount = Array.isArray(snap.days) ? snap.days.length : null
  const origin = snap.origin as { name?: unknown } | null | undefined
  const tags = Array.isArray(snap.tags) && snap.tags.length ? snap.tags.join('、') : null
  const budget = snap.budgetMin != null && snap.budgetMax != null
      ? `${snap.budgetMin} ~ ${snap.budgetMax}`
      : null
  const TRANSPORT: Record<string, string> = { TRANSIT: '公共交通', DRIVING: '驾车', WALKING: '步行', ANY: '不限' }
  const transport = typeof snap.transportMode === 'string'
      ? (TRANSPORT[snap.transportMode] ?? snap.transportMode)
      : null
  const PACE: Record<string, string> = { EASY: '轻松（7h）', STANDARD: '标准（9h）', COMPACT: '紧凑（11h）' }
  const pace = typeof snap.pace === 'string' ? (PACE[snap.pace] ?? snap.pace) : null
  return [
    { label: '目的地', value: text(snap.destination) },
    { label: '开始日期', value: text(snap.startDate) },
    { label: '天数', value: dayCount == null ? '—' : String(dayCount) },
    { label: '节奏', value: pace ?? '—' },
    { label: '预算（人均）', value: budget ?? '—' },
    { label: '交通方式', value: transport ?? '—' },
    { label: '出发地', value: text(origin?.name) },
    { label: '偏好标签', value: tags ?? '—' },
  ]
})

const RULE_LABEL: Record<string, string> = {
  'R1.1': 'POI 真实性', 'R1.2': '城市一致性', 'R2.1': '声明通勤偏差', 'R2.2': '请求时刻可行性',
  'R2.3': '开放时间', 'R2.4': '单日跨度', 'R3.1': '绕行指数', 'R3.2': '折返检测',
  'R4.1': '偏好覆盖', 'R4.2': '预算区间', 'W1': '天气', 'MISSING_ORIGIN': '缺出发地',
  'UNKNOWN_CATEGORY': '类别未匹配', 'MISSING_MEAL': '缺餐饮',
}

function ruleName(code: string): string {
  return RULE_LABEL[code] ?? ''
}

const reportCounts = computed(() => {
  const counts = { PASS: 0, WARN: 0, FAIL: 0, UNKNOWN: 0, NA: 0 }
  for (const f of report.value?.findings ?? []) {
    if (f.level in counts) counts[f.level as keyof typeof counts]++
  }
  return counts
})

const reportScorePercent = computed(() => {
  const s = report.value?.score
  return s == null ? 0 : Math.max(0, Math.min(100, s))
})

const reportScoreTone = computed(() => {
  const s = report.value?.score
  if (s == null) return 'none'
  if (s >= 85) return 'good'
  if (s >= 70) return 'mid'
  return 'low'
})

const reportJudgedCount = computed(() => reportCounts.value.PASS + reportCounts.value.WARN + reportCounts.value.FAIL)
const reportTotalFindings = computed(() => report.value?.findings?.length ?? 0)
// N/A 是正常语义（未声明通勤/无偏好等），不参与可判定比例分母
const reportApplicableFindings = computed(() => Math.max(0, reportTotalFindings.value - reportCounts.value.NA))
const reportJudgedRatio = computed(() => {
  if (reportApplicableFindings.value > 0) {
    return Math.round((reportJudgedCount.value / reportApplicableFindings.value) * 100)
  }
  return reportTotalFindings.value > 0 ? 100 : 0
})
const reportQualityLimited = computed(() => {
  if (reportTotalFindings.value === 0) return false
  if (reportCounts.value.UNKNOWN > 0) return true
  return (report.value?.findings ?? []).some(f => {
    if (f.ruleCode === 'MISSING_ORIGIN') return true
    const ev = (f.evidence ?? {}) as Record<string, unknown>
    return ev['unknownReason'] === 'MISSING_ORIGIN' || ev['reason'] === 'MISSING_ORIGIN'
  })
})

const reportScoreLabel = computed(() => {
  const s = report.value?.score
  if (s == null) return '评分尚未生成'
  if (reportQualityLimited.value) return '部分信息未能判定，评分仅供参考'
  if (s >= 90) return '整体安排从容可行'
  if (s >= 75) return '整体可行，仍可优化'
  if (s >= 60) return '有几处值得留意'
  return '建议先处理主要问题'
})

const reportRingBg = computed(() => {
  const color = reportScoreTone.value === 'good'
    ? '#62b79c'
    : reportScoreTone.value === 'mid'
      ? '#e0ab5e'
      : reportScoreTone.value === 'low'
        ? '#df8376'
        : '#b9c8c2'
  return `conic-gradient(${color} ${reportScorePercent.value}%, var(--surface-muted) 0)`
})

// ---------------------------------------------------------------- 扣分明细

interface PenaltyRow {
  ruleCode: string
  level: Finding['level']
  raw: number
  actual: number
  capped: boolean
}

// 实际扣分：封顶行 / unknown / N-A 为 0，其余等于原始 penalty
function actualPenaltyOf(f: Finding): number {
  if (f.level === 'UNKNOWN' || f.level === 'NA') return 0
  if (f.capped === true) return 0
  return f.penalty ?? 0
}

const penaltyRows = computed<PenaltyRow[]>(() =>
  (report.value?.findings ?? []).map(f => ({
    ruleCode: f.ruleCode,
    level: f.level,
    raw: f.penalty ?? 0,
    actual: actualPenaltyOf(f),
    capped: f.level !== 'UNKNOWN' && f.level !== 'NA' && f.capped === true,
  })),
)

const totalRawPenalty = computed(() => penaltyRows.value.reduce((n, r) => n + r.raw, 0))
const totalActualPenalty = computed(() => penaltyRows.value.reduce((n, r) => n + r.actual, 0))

// ---------------------------------------------------------------- findings 筛选

// 筛选维度：按天（all/1..n）、按规则（all/规则码）、按级别（all/FAIL/WARN/...）
const filterDay = ref<string>('all')
const filterRule = ref<string>('all')
const filterLevel = ref<string>('all')

const allDays = computed(() => {
  const set = new Set<number>()
  for (const f of report.value?.findings ?? []) {
    if (f.itemRef?.dayNo != null) set.add(f.itemRef.dayNo)
  }
  return [...set].sort((a, b) => a - b)
})

const allRules = computed(() => {
  const set = new Set<string>()
  for (const f of report.value?.findings ?? []) set.add(f.ruleCode)
  return [...set].sort()
})

const LEVELS = ['FAIL', 'WARN', 'UNKNOWN', 'NA', 'PASS'] as const

function matchFilter(f: Finding): boolean {
  if (filterDay.value !== 'all' && f.itemRef?.dayNo !== Number(filterDay.value)) return false
  if (filterRule.value !== 'all' && f.ruleCode !== filterRule.value) return false
  if (filterLevel.value !== 'all' && f.level !== filterLevel.value) return false
  return true
}

const dayGroups = computed(() => {
  const map = new Map<number, Finding[]>()
  for (const f of report.value?.findings ?? []) {
    const dayNo = f.itemRef?.dayNo
    if (dayNo == null) continue
    if (!matchFilter(f)) continue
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

// trip 级（itemRef=null，如 R4.1）单独展示，同样受规则/级别筛选
const tripFindings = computed(() =>
    (report.value?.findings ?? []).filter(f => !f.itemRef && matchFilter(f)),
)

const filteredEmpty = computed(() => !dayGroups.value.length && !tripFindings.value.length)

// 展开证据：默认折叠，按 finding key 展开
const expanded = ref<Set<string>>(new Set())
function evidenceKey(f: Finding, i: number): string {
  return `${f.ruleCode}-${f.itemRef?.dayNo ?? 't'}-${f.itemRef?.orderNo ?? 't'}-${i}`
}
function toggleEvidence(key: string) {
  const next = new Set(expanded.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  expanded.value = next
}

// 打印（M9）：打印时证据总是展示（详设要求打印保留证据），打印结束恢复折叠态
const printing = ref(false)
const onBeforePrint = () => { printing.value = true }
const onAfterPrint = () => { printing.value = false }
onMounted(() => {
  window.addEventListener('beforeprint', onBeforePrint)
  window.addEventListener('afterprint', onAfterPrint)
})
onBeforeUnmount(() => {
  window.removeEventListener('beforeprint', onBeforePrint)
  window.removeEventListener('afterprint', onAfterPrint)
})

// 筛选变化时清空展开状态，避免残留
watch([filterDay, filterRule, filterLevel], () => { expanded.value = new Set() })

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

function evidenceText(f: Finding): string {
  try {
    return JSON.stringify(f.evidence ?? {})
  } catch {
    return '—'
  }
}

// ---------------------------------------------------------------- 静态地图

interface MapDayState {
  status: 'loading' | 'ready' | 'fallback' | 'unavailable'
  src: string | null
}

const mapDays = ref<Record<number, MapDayState>>({})

// 兜底 SVG 仅面向演示素材：C03（石室圣心 1 日）用 c03-day1；两日游需含演示 POI 才用 dayN；
// 其它行程无素材 → 空态「地图暂不可用」
function fallbackSrc(dayNo: number): string | null {
  const snap = (report.value?.reportSnapshot ?? null) as { days?: { dayNo: number; items?: { poiName?: string }[] }[] } | null
  const days = snap?.days ?? []
  if (days.length === 1) {
    const names = (days[0].items ?? []).map(i => i.poiName ?? '').join()
    if (names.includes('石室圣心')) return assetUrl('/demo/static-map-c03-day1.svg')
    return null
  }
  if (days.length === 2 && (dayNo === 1 || dayNo === 2)) {
    const names = days.map(d => (d.items ?? []).map(i => i.poiName ?? '').join()).join()
    // 演示两日游特征 POI（与 /demo 兜底 SVG 内容对应）
    if (names.includes('沙面') || names.includes('陈家祠') || names.includes('白云山')) {
      return assetUrl(`/demo/static-map-day${dayNo}.svg`)
    }
    return null
  }
  return null
}

async function loadMapFor(dayNo: number) {
  if (!state.tripId || mapDays.value[dayNo]) return
  mapDays.value[dayNo] = { status: 'loading', src: null }
  try {
    const src = await loadStaticMap(state.tripId, dayNo, report.value?.runId ?? undefined)
    mapDays.value[dayNo] = { status: 'ready', src }
  } catch {
    const fb = fallbackSrc(dayNo)
    mapDays.value[dayNo] = fb
      ? { status: 'fallback', src: fb }
      : { status: 'unavailable', src: null }
  }
}

// 释放 blob object URL，避免切换 run/降级时泄漏
function revokeMapSrc(dayNo: number) {
  const st = mapDays.value[dayNo]
  if (st?.status === 'ready' && st.src?.startsWith('blob:')) {
    URL.revokeObjectURL(st.src)
  }
}

// <img> 加载失败也降级（先释放 blob URL）
function onMapImgError(dayNo: number) {
  const st = mapDays.value[dayNo]
  if (st?.status !== 'ready') return
  revokeMapSrc(dayNo)
  const fb = fallbackSrc(dayNo)
  mapDays.value[dayNo] = fb
    ? { status: 'fallback', src: fb }
    : { status: 'unavailable', src: null }
}

// 切换 run（含回到最新）时地图随当前展示 report 重新加载；未开启地图时不预加载
watch(() => report.value?.runId, () => {
  for (const d of reportDays.value) revokeMapSrc(d.dayNo)
  mapDays.value = {}
  if (showMaps.value) for (const d of reportDays.value) loadMapFor(d.dayNo)
})

onBeforeUnmount(() => {
  for (const d of reportDays.value) revokeMapSrc(d.dayNo)
})

const reportDays = computed(() => {
  const snap = (report.value?.reportSnapshot ?? null) as { days?: { dayNo: number }[] } | null
  return (snap?.days ?? []).filter(d => typeof d.dayNo === 'number' && d.dayNo > 0)
})

const showMaps = ref(false)
watch(showMaps, (v) => {
  if (v) for (const d of reportDays.value) loadMapFor(d.dayNo)
})
</script>


<template>
  <div class="report-wrap page-enter" v-loading="loading">
    <div class="panel-head report-head">
      <div class="head-copy">
        <span class="eyebrow">REPORT · 校验报告</span>
        <h1>校验报告</h1>
        <p>
          这份报告是本次运行的只读快照，记录评分、扣分明细、修正轨迹与判定证据。
          <template v-if="queryReport">正在查看旧 Run #{{ queryReport.runId }}（<el-button class="no-print" link type="primary" size="small" @click="backToLatest">回到最新</el-button>）</template>
          <template v-else>当前为最新 run。</template>
        </p>
      </div>
      <el-button v-if="report" class="print-btn no-print" type="primary" plain round @click="printReport">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M7 8V4h10v4M7 17H5a2 2 0 0 1-2-2v-4a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2v4a2 2 0 0 1-2 2h-2" />
          <rect x="7" y="14" width="10" height="6" rx="1" />
        </svg>
        打印 / 导出 PDF
      </el-button>
    </div>

    <!-- 空态 -->
    <div v-if="!report" class="empty card surface-card">
      <span class="empty-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M7 3.5h7l4 4V20a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 20V5A1.5 1.5 0 0 1 7.5 3.5Z" />
          <path d="M14 3.5V8h4M9 12h6M9 16h4" />
        </svg>
      </span>
      <h2>还没有可查看的校验报告</h2>
      <p>完成一次行程校验后，这里会生成包含评分、扣分明细与证据的只读报告。</p>
      <div class="empty-ops">
        <el-button type="primary" size="large" @click="router.push('/workspace/step1')">返回工作区</el-button>
      </div>
    </div>

    <template v-else>
      <!-- 行程概览 + 评分 -->
      <section class="card run-head report-hero">
        <div class="hero-copy">
          <div class="hero-kicker">
            <span class="eyebrow">行程概览</span>
            <span class="run-title">Run #{{ report.runId }} <i aria-hidden="true">·</i> Trip #{{ report.tripId }}</span>
          </div>
          <h2 class="hero-title">{{ reportScoreLabel }}</h2>
          <p class="hero-sub">从出发日期、节奏到预算与标签，所有判定都基于下面这份输入快照。</p>
          <div v-if="reportQualityLimited" class="hero-caution" role="note">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 8v5M12 16.5v.1M10.2 4.3 2.9 17a2 2 0 0 0 1.7 3h14.8a2 2 0 0 0 1.7-3L13.8 4.3a2 2 0 0 0-3.6 0Z" />
            </svg>
            <span>当前可判定 {{ reportJudgedCount }}/{{ reportApplicableFindings }}（{{ reportJudgedRatio }}%，不适用项不计入）。未判定项不计分，评分仅供参考；补齐出发地或坐标信息后重新校验会更准确。</span>
          </div>
          <div class="run-meta">
            <div v-for="s in tripSummary" :key="s.label" class="meta-item">
              <span class="meta-label">{{ s.label }}</span>
              <span class="meta-value">{{ s.value }}</span>
            </div>
          </div>
        </div>

        <div class="hero-score">
          <div class="score-ring" :style="{ background: reportRingBg }">
            <div class="score-ring-inner">
              <div class="score-big">
                <template v-if="report.score == null">—</template>
                <template v-else>{{ report.score }}<span class="denom">/100</span></template>
              </div>
              <span class="score-caption">可行性评分</span>
            </div>
          </div>
          <div class="hero-status">
            <el-tag v-if="report.status === 'CONVERGED'" type="success" effect="dark" round>已收敛 CONVERGED</el-tag>
            <el-tag v-else-if="report.status === 'NOT_CONVERGED'" type="danger" effect="dark" round>未收敛 NOT_CONVERGED</el-tag>
            <el-tag v-else type="info" round>待评分</el-tag>
            <span class="sub">修正迭代 {{ report.iterations ?? 0 }} 次</span>
          </div>
        </div>
      </section>

      <!-- 评分与修正 -->
      <section class="card score-card">
        <div class="card-head-row">
          <div>
            <span class="eyebrow">评分构成</span>
            <h2 class="card-title">评分与修正</h2>
          </div>
          <div class="count-chips" aria-label="判定数量概览">
            <span class="count-chip pass">通过 {{ reportCounts.PASS }}</span>
            <span class="count-chip warn">警告 {{ reportCounts.WARN }}</span>
            <span class="count-chip fail">失败 {{ reportCounts.FAIL }}</span>
            <span class="count-chip unknown">未知 {{ reportCounts.UNKNOWN }}</span>
            <span class="count-chip na">不适用 {{ reportCounts.NA }}</span>
          </div>
        </div>

        <p class="formula-line">评分公式：score = clamp(100 − Σ实际扣分, 0, 100)；封顶 / UNKNOWN / NA 项实际扣 0。</p>

        <!-- 扣分明细：规则 × 原始扣分 × 实际扣分（封顶 0） -->
        <div class="penalty-block">
          <div class="trace-title">扣分明细</div>
          <div class="table-scroll">
            <el-table :data="penaltyRows" size="small">
              <el-table-column prop="ruleCode" label="规则" width="90" />
              <el-table-column label="级别" width="90">
                <template #default="{ row }: { row: PenaltyRow }">
                  <el-tag :type="LEVEL_TAG[row.level]" size="small">{{ LEVEL_LABEL[row.level] }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column prop="raw" label="原始扣分" width="90" />
              <el-table-column label="实际扣分" width="140">
                <template #default="{ row }">
                  <b>{{ row.actual }}</b><el-tag v-if="row.capped" size="small" type="info" style="margin-left:6px">已封顶</el-tag>
                </template>
              </el-table-column>
            </el-table>
          </div>
          <div class="penalty-total">
            <span>原始扣分合计 <b>{{ totalRawPenalty }}</b></span>
            <span>实际扣分合计 <b>{{ totalActualPenalty }}</b></span>
            <span v-if="totalRawPenalty !== totalActualPenalty" class="sub">（部分规则封顶，实际不扣）</span>
          </div>
          <p class="penalty-note sub">口径：按 finding 逐条展开；同一规则多次触发会分行显示，是否封顶以后端标记为准。</p>
        </div>

        <div class="trace-block">
          <div class="trace-title">自动修正轨迹</div>
          <RepairTraceTable :trace="report.repairTrace ?? []" />
        </div>
      </section>

      <!-- 次级信息：默认折叠版本细节，地图按需加载 -->
      <div class="secondary-grid">
        <section class="card version-card">
          <details class="version-details" :open="printing || undefined">
            <summary>
              <span class="summary-main">
                <span class="card-title">版本与快照</span>
                <span class="sub">规则集、数据源、输入与报告快照</span>
              </span>
              <span class="summary-toggle" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="m6 9 6 6 6-6" /></svg>
              </span>
            </summary>
            <div class="ver-grid">
              <div v-for="v in versionItems" :key="v.key" class="ver-item">
                <div class="ver-label">{{ v.label }}</div>
                <div class="ver-value">{{ v.value }}</div>
              </div>
            </div>
          </details>
        </section>

        <section class="card map-card">
          <div class="map-head">
            <div>
              <span class="eyebrow">地图视图</span>
              <div class="card-title">按天静态地图</div>
            </div>
            <el-switch v-model="showMaps" active-text="加载地图" class="no-print" />
          </div>
          <template v-if="showMaps">
            <div v-for="d in reportDays" :key="d.dayNo" class="map-day-block">
              <div class="map-day-title">Day {{ d.dayNo }}</div>
              <el-skeleton v-if="mapDays[d.dayNo]?.status === 'loading'" class="map-skeleton" :rows="4" animated />
              <div v-else-if="mapDays[d.dayNo]?.status === 'ready' || mapDays[d.dayNo]?.status === 'fallback'" class="map-frame">
                <img
                  v-if="mapDays[d.dayNo]?.src"
                  :src="mapDays[d.dayNo]?.src ?? undefined"
                  :alt="`Day ${d.dayNo} 静态地图`"
                  @error="onMapImgError(d.dayNo)"
                >
                <el-tag v-if="mapDays[d.dayNo]?.status === 'fallback'" size="small" type="info" class="map-fb-tag">示意地图（真实地图不可用）</el-tag>
              </div>
              <el-empty
                v-else-if="mapDays[d.dayNo]?.status === 'unavailable'"
                description="地图暂不可用"
                :image-size="72"
              />
            </div>
            <el-empty v-if="!reportDays.length" description="当前报告没有按天路线数据" :image-size="72" />
          </template>
          <div v-else class="map-off">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 21s6.5-5.5 6.5-11A6.5 6.5 0 0 0 5.5 10c0 5.5 6.5 11 6.5 11Z" />
              <circle cx="12" cy="10" r="2.2" />
            </svg>
            <span>打开「加载地图」后，将按当前 run 生成每天一张静态路线地图。</span>
          </div>
        </section>
      </div>

      <!-- 判定筛选 -->
      <section class="card filter-card no-print" aria-label="筛选判定">
        <div class="filter-row">
          <div class="filter-title">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M4 6h16M7 12h10M10 18h4" />
            </svg>
            <span>筛选判定</span>
          </div>
          <el-select v-model="filterDay" aria-label="按天筛选" placeholder="全部天" style="width: 120px">
            <el-option label="全部天" value="all" />
            <el-option v-for="d in allDays" :key="d" :label="`Day ${d}`" :value="String(d)" />
          </el-select>
          <el-select v-model="filterRule" aria-label="按规则筛选" placeholder="全部规则" style="width: 134px" class="filter-rule">
            <el-option label="全部规则" value="all" />
            <el-option v-for="r in allRules" :key="r" :label="r" :value="r" />
          </el-select>
          <el-select v-model="filterLevel" aria-label="按级别筛选" placeholder="全部级别" style="width: 134px" class="filter-level">
            <el-option label="全部级别" value="all" />
            <el-option v-for="l in LEVELS" :key="l" :label="LEVEL_LABEL[l]" :value="l" />
          </el-select>
          <el-button size="small" round @click="filterDay = 'all'; filterRule = 'all'; filterLevel = 'all'">重置</el-button>
        </div>
      </section>

      <!-- 筛选结果为空的空态 -->
      <div v-if="filteredEmpty && (report.findings ?? []).length" class="card empty filter-empty">
        <p>当前筛选条件下无判定</p>
        <el-button size="small" class="no-print" round @click="filterDay = 'all'; filterRule = 'all'; filterLevel = 'all'">清除筛选</el-button>
      </div>

      <section v-for="g in dayGroups" :key="g.dayNo" class="card finding-card">
        <div class="finding-card-head">
          <div class="finding-card-title"><span class="day-badge">Day {{ g.dayNo }}</span><span>判定 {{ g.list.length }} 条</span></div>
          <span class="sub">按行程顺序排列</span>
        </div>
        <div v-for="(f, i) in g.list" :key="`${f.ruleCode}-${i}`" class="finding">
          <div class="finding-head">
            <el-tag :type="LEVEL_TAG[f.level]" size="small">{{ LEVEL_LABEL[f.level] }}</el-tag>
            <span class="finding-rule"><b>{{ f.ruleCode }}</b><span v-if="ruleName(f.ruleCode)" class="rule-cn">{{ ruleName(f.ruleCode) }}</span></span>
            <span class="sub">v{{ f.ruleVersion }}</span>
            <span class="sub place">{{ itemLabel(f) }}</span>
            <span class="penalty">扣分 {{ actualPenaltyOf(f) }}<el-tag v-if="f.level !== 'UNKNOWN' && f.level !== 'NA' && f.capped === true" size="small" type="info" style="margin-left:6px">已封顶</el-tag></span>
          </div>
          <div v-if="unknownReason(f)" class="unknown">
            未知原因：{{ unknownReason(f) }}
          </div>
          <div class="finding-line no-print">
            <el-button link size="small" @click="toggleEvidence(evidenceKey(f, i))">
              {{ expanded.has(evidenceKey(f, i)) ? '收起证据' : '展开证据' }}
            </el-button>
          </div>
          <div v-if="expanded.has(evidenceKey(f, i)) || printing" class="finding-line finding-evidence">
            <span>证据：</span><code>{{ evidenceText(f) }}</code>
          </div>
          <div v-if="f.suggestion" class="finding-line finding-suggestion">
            <span class="line-label">建议</span>{{ f.suggestion }}
          </div>
        </div>
        <div v-if="!g.list.length" class="sub">该天无判定</div>
      </section>

      <section v-if="tripFindings.length" class="card finding-card">
        <div class="finding-card-head">
          <div class="finding-card-title"><span class="day-badge">全程</span><span>行程级判定</span></div>
        </div>
        <div v-for="(f, i) in tripFindings" :key="`trip-${f.ruleCode}-${i}`" class="finding">
          <div class="finding-head">
            <el-tag :type="LEVEL_TAG[f.level]" size="small">{{ LEVEL_LABEL[f.level] }}</el-tag>
            <span class="finding-rule"><b>{{ f.ruleCode }}</b><span v-if="ruleName(f.ruleCode)" class="rule-cn">{{ ruleName(f.ruleCode) }}</span></span>
            <span class="sub">v{{ f.ruleVersion }}</span>
            <span class="penalty">扣分 {{ actualPenaltyOf(f) }}<el-tag v-if="f.level !== 'UNKNOWN' && f.level !== 'NA' && f.capped === true" size="small" type="info" style="margin-left:6px">已封顶</el-tag></span>
          </div>
          <div v-if="unknownReason(f)" class="unknown">未知原因：{{ unknownReason(f) }}</div>
          <div class="finding-line no-print">
            <el-button link size="small" @click="toggleEvidence(evidenceKey(f, i))">
              {{ expanded.has(evidenceKey(f, i)) ? '收起证据' : '展开证据' }}
            </el-button>
          </div>
          <div v-if="expanded.has(evidenceKey(f, i)) || printing" class="finding-line finding-evidence">
            <span>证据：</span><code>{{ evidenceText(f) }}</code>
          </div>
          <div v-if="f.suggestion" class="finding-line finding-suggestion">
            <span class="line-label">建议</span>{{ f.suggestion }}
          </div>
        </div>
      </section>

      <div class="report-foot no-print">
        <el-button round @click="router.push('/workspace/step1')">返回工作区</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.report-wrap {
  width: 100%;
}

.report-head .head-copy {
  flex: 1;
  min-width: 0;
}

.print-btn {
  gap: 7px;
  flex: none;
}

.print-btn svg {
  width: 16px;
  height: 16px;
}

.surface-card,
.card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.card {
  padding: 22px 24px;
  margin-bottom: 18px;
}

.sub {
  color: var(--ink-400);
  font-size: 12px;
}

.empty {
  padding: 54px 20px;
  text-align: center;
}

.empty-icon {
  display: grid;
  width: 54px;
  height: 54px;
  margin: 0 auto 14px;
  color: var(--brand-600);
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 17px;
  place-items: center;
}

.empty-icon svg {
  width: 27px;
  height: 27px;
}

.empty h2 {
  margin: 0 0 6px;
  color: var(--ink-900);
  font-size: 21px;
  font-weight: 750;
}

.empty p {
  margin: 0 auto 16px;
  max-width: 48ch;
  color: var(--ink-500);
  font-size: 13px;
  line-height: 1.7;
}

.empty-ops {
  display: flex;
  justify-content: center;
  gap: 8px;
  margin-top: 12px;
}

/* 概览主卡 */
.report-hero {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 28px;
  padding: 26px 28px;
  background:
    radial-gradient(560px 280px at 100% 0%, rgba(183, 226, 214, 0.48), transparent 70%),
    linear-gradient(130deg, #fffdf8 0%, #f8f5ec 100%);
}

.hero-copy {
  min-width: 0;
}

.hero-kicker {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin-bottom: 9px;
}

.run-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

.run-title i {
  color: var(--ink-300);
  font-style: normal;
}

.hero-title {
  margin: 0 0 4px;
  color: var(--ink-900);
  font-family: var(--font-display);
  font-size: clamp(24px, 2.7vw, 34px);
  font-weight: 700;
  letter-spacing: -0.025em;
  line-height: 1.3;
  text-wrap: balance;
}

.hero-sub {
  margin: 0 0 18px;
  color: var(--ink-500);
  font-size: 12.5px;
  line-height: 1.65;
}

.hero-caution {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  max-width: 620px;
  padding: 9px 11px;
  margin: -8px 0 16px;
  color: var(--accent-700);
  font-size: 11.5px;
  line-height: 1.6;
  background: var(--accent-50);
  border: 1px solid var(--accent-100);
  border-radius: 10px;
}

.hero-caution svg {
  width: 16px;
  height: 16px;
  flex: 0 0 16px;
  margin-top: 1px;
  color: var(--accent-600);
}

.run-meta {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px 12px;
}

.meta-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
  padding: 9px 11px;
  background: rgba(255, 254, 251, 0.72);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
}

.meta-label {
  color: var(--ink-400);
  font-size: 11px;
}

.meta-value {
  overflow: hidden;
  color: var(--ink-800);
  font-size: 12.5px;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.hero-score {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 11px;
  min-width: 176px;
}

.score-ring {
  display: grid;
  width: 146px;
  height: 146px;
  padding: 8px;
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
  background: var(--surface);
  border-radius: 50%;
  box-shadow: inset 0 2px 10px rgba(23, 39, 36, 0.06);
}

.score-big {
  display: flex;
  align-items: baseline;
  color: var(--ink-900);
  font-size: 40px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.045em;
  line-height: 1.08;
}

.denom {
  margin-left: 2px;
  color: var(--ink-400);
  font-size: 12px;
  font-weight: 650;
  letter-spacing: 0;
}

.score-caption {
  margin-top: 3px;
  color: var(--ink-400);
  font-size: 10.5px;
}

.hero-status {
  display: flex;
  align-items: center;
  flex-direction: column;
  gap: 5px;
}

.card-head-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 20px;
  margin-bottom: 10px;
}

.card-title {
  margin: 3px 0 0;
  color: var(--ink-900);
  font-size: 17px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.count-chips {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 6px;
  padding-top: 2px;
}

.count-chip {
  display: inline-flex;
  align-items: center;
  padding: 3px 9px;
  color: var(--ink-500);
  font-size: 11px;
  font-weight: 650;
  background: var(--surface-muted);
  border-radius: 999px;
  white-space: nowrap;
}

.count-chip.pass { color: var(--color-pass); background: var(--color-pass-weak); }
.count-chip.warn { color: var(--color-warn); background: var(--color-warn-weak); }
.count-chip.fail { color: var(--color-fail); background: var(--color-fail-weak); }
.count-chip.unknown { color: var(--color-info); background: var(--color-info-weak); }
.count-chip.na { color: var(--ink-500); background: var(--surface-muted); }

.formula-line {
  padding: 10px 12px;
  margin: 0 0 18px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 1.6;
  background: var(--surface-subtle);
  border-radius: var(--radius-sm);
}

.penalty-block {
  padding-top: 2px;
  padding-bottom: 18px;
  margin-bottom: 18px;
  border-bottom: 1px dashed var(--line);
}

.trace-title {
  margin-bottom: 10px;
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.table-scroll {
  width: 100%;
  overflow-x: auto;
}

.penalty-total {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 18px;
  margin-top: 12px;
  color: var(--ink-500);
  font-size: 12px;
}

.penalty-total b {
  margin-left: 2px;
  color: var(--ink-800);
  font-size: 14px;
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.penalty-note {
  margin: 6px 0 0;
  line-height: 1.6;
}

.trace-block {
  min-width: 0;
}

.secondary-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  align-items: start;
  gap: 18px;
  margin-bottom: 18px;
}

.secondary-grid > .card {
  margin-bottom: 0;
}

.version-card {
  padding: 0;
  overflow: hidden;
}

.version-details {
  padding: 0;
}

.version-details summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 22px;
  cursor: pointer;
  list-style: none;
}

.version-details summary::-webkit-details-marker {
  display: none;
}

.version-details summary:hover {
  background: var(--surface-subtle);
}

.summary-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.summary-main .card-title {
  margin: 0;
}

.summary-toggle {
  display: grid;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  color: var(--ink-500);
  background: var(--surface-subtle);
  border-radius: 9px;
  place-items: center;
}

.summary-toggle svg {
  width: 16px;
  height: 16px;
  transition: transform 0.2s ease;
}

.version-details[open] .summary-toggle svg {
  transform: rotate(180deg);
}

.ver-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
  padding: 0 22px 20px;
}

.ver-item {
  padding: 9px 11px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
}

.ver-label {
  margin-bottom: 3px;
  color: var(--ink-400);
  font-size: 11px;
}

.ver-value {
  color: var(--ink-700);
  font-size: 12px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}

.map-card {
  min-width: 0;
}

.map-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.map-head .card-title {
  margin-top: 2px;
}

.map-off {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  padding: 14px;
  color: var(--ink-400);
  font-size: 12px;
  line-height: 1.65;
  background: var(--surface-subtle);
  border-radius: var(--radius-md);
}

.map-off svg {
  width: 19px;
  height: 19px;
  flex: 0 0 19px;
  margin-top: 1px;
  color: var(--brand-500);
}

.map-day-block {
  margin-top: 14px;
}

.map-day-title {
  margin-bottom: 8px;
  color: var(--ink-700);
  font-size: 12.5px;
  font-weight: 700;
}

.map-frame {
  position: relative;
  width: 100%;
  overflow: hidden;
  aspect-ratio: 800 / 560;
  background: var(--surface-muted);
  border-radius: var(--radius-md);
}

.map-frame img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.map-fb-tag {
  position: absolute;
  top: 8px;
  right: 8px;
}

.map-skeleton {
  aspect-ratio: 800 / 560;
}

/* 筛选 */
.filter-card {
  padding: 13px 16px;
}

.filter-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
}

.filter-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-right: 3px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.filter-title svg {
  width: 15px;
  height: 15px;
  color: var(--brand-600);
}

.filter-empty {
  padding: 32px 16px;
}

.filter-empty p {
  margin: 0 0 12px;
}

/* 判定卡片 */
.finding-card {
  padding: 0;
  overflow: hidden;
}

.finding-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 15px 22px 12px;
  background: linear-gradient(100deg, var(--brand-50), transparent 60%);
}

.finding-card-title {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--ink-800);
  font-size: 14px;
  font-weight: 750;
}

.day-badge {
  padding: 3px 9px;
  color: #fff;
  font-size: 11.5px;
  font-weight: 750;
  background: var(--brand-700);
  border-radius: 8px;
  white-space: nowrap;
}

.finding {
  padding: 14px 22px;
  border-top: 1px solid var(--line-soft);
}

.finding-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px 9px;
}

.finding-rule {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
}

.finding-rule b {
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.rule-cn {
  color: var(--ink-500);
  font-size: 12px;
}

.finding-head .place {
  white-space: nowrap;
}

.penalty {
  display: inline-flex;
  align-items: center;
  margin-left: auto;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.unknown {
  display: inline-block;
  padding: 4px 9px;
  margin-top: 8px;
  color: var(--ink-500);
  font-size: 11.5px;
  background: var(--color-info-weak);
  border-radius: 7px;
}

.finding-line {
  margin-top: 7px;
  color: var(--ink-600);
  font-size: 12.5px;
  line-height: 1.65;
}

.finding-line :deep(.el-button) {
  margin: 0;
  padding: 0;
  font-weight: 650;
}

.finding-evidence {
  padding: 10px 12px;
  background: var(--surface-subtle);
  border-radius: var(--radius-sm);
}

.finding-evidence code {
  padding: 1px 4px;
  color: var(--ink-700);
  font-size: 12px;
  line-height: 1.65;
  word-break: break-all;
  overflow-wrap: anywhere;
  background: var(--surface);
  border-radius: 4px;
}

.finding-suggestion {
  padding-left: 10px;
  color: var(--ink-600);
  border-left: 2px solid var(--accent-200);
}

.line-label {
  display: inline-block;
  margin-right: 6px;
  color: var(--accent-700);
  font-size: 11.5px;
  font-weight: 700;
}

.report-foot {
  display: flex;
  justify-content: flex-end;
  padding-top: 4px;
}

@media (max-width: 1000px) {
  .report-hero {
    grid-template-columns: minmax(0, 1fr);
  }

  .hero-score {
    flex-direction: row;
    justify-content: flex-start;
    gap: 18px;
  }

  .hero-status {
    align-items: flex-start;
  }

  .run-meta {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 820px) {
  .secondary-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .run-meta {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .count-chips {
    justify-content: flex-start;
  }

  .table-scroll :deep(.el-table),
  .trace-block :deep(.el-table) {
    min-width: 600px;
  }

  .filter-row > :deep(.el-select) {
    flex: 1 1 calc(50% - 5px);
    width: calc(50% - 5px) !important;
  }

  .filter-row > .filter-title {
    flex-basis: 100%;
  }
}

@media (max-width: 600px) {
  .card {
    padding: 18px 16px;
  }

  .report-hero {
    padding: 20px 16px;
    gap: 20px;
  }

  .hero-sub {
    margin-bottom: 14px;
  }

  .hero-score {
    flex-direction: column;
    align-items: flex-start;
  }

  .hero-status {
    align-items: flex-start;
  }

  .score-ring {
    width: 126px;
    height: 126px;
  }

  .score-big {
    font-size: 34px;
  }

  .run-meta {
    gap: 7px 8px;
  }

  .meta-item {
    padding: 7px 9px;
  }

  .meta-value {
    font-size: 12px;
  }

  .finding-card-head,
  .finding {
    padding-right: 16px;
    padding-left: 16px;
  }

  .penalty {
    margin-left: 0;
    flex-basis: 100%;
  }

  .ver-grid {
    padding: 0 16px 16px;
  }

  .version-details summary {
    padding: 16px;
  }

  .formula-line {
    font-size: 11.5px;
  }

  .filter-row > :deep(.el-select) {
    flex-basis: 100%;
    width: 100% !important;
  }

  .print-btn {
    margin-left: 0;
  }
}

/* 打印：A4 黑白友好，隐藏交互控件，保留报告主体 */
@media print {
  .no-print,
  .no-print * {
    display: none !important;
  }

  .report-wrap {
    max-width: 100%;
  }

  .card {
    border: 1px solid #ccc;
    box-shadow: none;
    break-inside: avoid;
    page-break-inside: avoid;
  }

  .report-hero {
    background: #fff;
  }

  .finding {
    break-inside: avoid;
    page-break-inside: avoid;
  }

  .el-tag {
    color: #333;
    background: #fff;
    border: 1px solid #666;
  }

  .score-ring {
    background: #fff !important;
    border: 1px solid #999;
  }

  .score-big {
    color: #000;
  }

  .map-frame img {
    max-height: 12cm;
    object-fit: contain;
  }

  .table-scroll,
  .trace-block,
  .table-scroll :deep(.el-table),
  .trace-block :deep(.el-table) {
    overflow: visible !important;
    min-width: 0 !important;
  }
}
</style>
