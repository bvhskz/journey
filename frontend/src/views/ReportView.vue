<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { components } from '@/api/types.gen'
import { getReport, loadStaticMap } from '@/api/validation'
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
  return [
    { label: '目的地', value: text(snap.destination) },
    { label: '开始日期', value: text(snap.startDate) },
    { label: '天数', value: dayCount == null ? '—' : String(dayCount) },
    { label: '节奏', value: text(snap.pace) },
    { label: '预算（人均）', value: budget ?? '—' },
    { label: '交通方式', value: transport ?? '—' },
    { label: '出发地', value: text(origin?.name) },
    { label: '偏好标签', value: tags ?? '—' },
  ]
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
    if (names.includes('石室圣心')) return '/demo/static-map-c03-day1.svg'
    return null
  }
  if (days.length === 2 && (dayNo === 1 || dayNo === 2)) {
    const names = days.map(d => (d.items ?? []).map(i => i.poiName ?? '').join()).join()
    // 演示两日游特征 POI（与 /demo 兜底 SVG 内容对应）
    if (names.includes('沙面') || names.includes('陈家祠') || names.includes('白云山')) {
      return `/demo/static-map-day${dayNo}.svg`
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
  <div class="report-wrap" v-loading="loading">
    <div class="panel-head">
      <h1>校验报告</h1>
      <p>
        本次运行的只读快照；
        <template v-if="queryReport">正在查看旧 Run #{{ queryReport.runId }}（<el-button class="no-print" link type="primary" size="small" @click="backToLatest">回到最新</el-button>）</template>
        <template v-else>当前为最新 run</template>
      </p>
      <el-button v-if="report" class="print-btn no-print" type="primary" plain size="small" @click="printReport">打印 / 导出 PDF</el-button>
    </div>

    <!-- 空态 -->
    <div v-if="!report" class="empty card">
      <p>还没有可查看的校验报告</p>
      <div class="empty-ops">
        <el-button type="primary" @click="router.push('/workspace/step1')">返回工作区</el-button>
      </div>
    </div>

    <template v-else>
      <!-- 信息卡：八项摘要 + 评分/收敛 -->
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

      <!-- 评分与修正 -->
      <div class="card">
        <div class="card-title">评分与修正</div>
        <div class="score-line">
          <span class="score-big">{{ report.score ?? '—' }}<span class="denom">/100</span></span>
          <el-tag v-if="report.status === 'CONVERGED'" type="success" effect="dark">已收敛 CONVERGED</el-tag>
          <el-tag v-else-if="report.status === 'NOT_CONVERGED'" type="danger" effect="dark">未收敛 NOT_CONVERGED</el-tag>
          <el-tag v-else type="info">待评分</el-tag>
          <span class="sub">修正迭代 {{ report.iterations ?? 0 }} 次</span>
        </div>
        <div class="formula sub">评分公式：score = clamp(100 − Σ实际扣分, 0, 100)；封顶/UNKNOWN/NA 项实际扣 0</div>

        <!-- 扣分明细：规则 × 原始扣分 × 实际扣分（封顶 0） -->
        <div class="penalty-block">
          <div class="trace-title">扣分明细</div>
          <el-table :data="penaltyRows" size="small">
            <el-table-column prop="ruleCode" label="规则" width="90" />
            <el-table-column label="级别" width="90">
              <template #default="{ row }: { row: PenaltyRow }">
                <el-tag :type="LEVEL_TAG[row.level]" size="small">{{ LEVEL_LABEL[row.level] }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="raw" label="原始扣分" width="90" />
            <el-table-column label="实际扣分" width="120">
              <template #default="{ row }">
                {{ row.actual }}<el-tag v-if="row.capped" size="small" type="info" style="margin-left:6px">已封顶</el-tag>
              </template>
            </el-table-column>
          </el-table>
          <div class="penalty-total">
            口径：按 finding 逐条展开（同一规则多次触发分行）；原始扣分合计 {{ totalRawPenalty }}；实际扣分合计 {{ totalActualPenalty }}
            <span v-if="totalRawPenalty !== totalActualPenalty" class="sub">（部分规则封顶，实际不扣）</span>
          </div>
        </div>

        <div class="trace-block">
          <div class="trace-title">自动修正轨迹</div>
          <RepairTraceTable :trace="report.repairTrace ?? []" />
        </div>
      </div>

      <!-- 按天静态地图（M7）：按需展开，随当前 run -->
      <div class="card">
        <div class="map-head">
          <div class="card-title">按天静态地图</div>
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
              :image-size="80"
            />
          </div>
        </template>
        <div v-else class="sub">打开「加载地图」后按当前 run 请求 /static-map（800×560）</div>
      </div>

      <!-- 筛选（按天 / 按规则 / 按级别） -->
      <div class="card filter-card">
        <div class="card-title">判定筛选</div>
        <div class="filters no-print">
          <el-select v-model="filterDay" placeholder="全部天" style="width: 120px">
            <el-option label="全部天" value="all" />
            <el-option v-for="d in allDays" :key="d" :label="`Day ${d}`" :value="String(d)" />
          </el-select>
          <el-select v-model="filterRule" placeholder="全部规则" style="width: 130px" class="filter-rule">
            <el-option label="全部规则" value="all" />
            <el-option v-for="r in allRules" :key="r" :label="r" :value="r" />
          </el-select>
          <el-select v-model="filterLevel" placeholder="全部级别" style="width: 130px" class="filter-level">
            <el-option label="全部级别" value="all" />
            <el-option v-for="l in LEVELS" :key="l" :label="LEVEL_LABEL[l]" :value="l" />
          </el-select>
          <el-button size="small" @click="filterDay = 'all'; filterRule = 'all'; filterLevel = 'all'">重置</el-button>
        </div>
      </div>

      <!-- 筛选结果为空的空态 -->
      <div v-if="filteredEmpty && (report.findings ?? []).length" class="card empty">
        <p>当前筛选条件下无判定</p>
        <el-button size="small" class="no-print" @click="filterDay = 'all'; filterRule = 'all'; filterLevel = 'all'">清除筛选</el-button>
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
          <div class="finding-line no-print">
            <el-button link size="small" @click="toggleEvidence(evidenceKey(f, i))">
              {{ expanded.has(evidenceKey(f, i)) ? '收起证据' : '展开证据' }}
            </el-button>
          </div>
          <div v-if="expanded.has(evidenceKey(f, i)) || printing" class="finding-line">证据：<code>{{ evidenceText(f) }}</code></div>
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
          <div class="finding-line no-print">
            <el-button link size="small" @click="toggleEvidence(evidenceKey(f, i))">
              {{ expanded.has(evidenceKey(f, i)) ? '收起证据' : '展开证据' }}
            </el-button>
          </div>
          <div v-if="expanded.has(evidenceKey(f, i)) || printing" class="finding-line">证据：<code>{{ evidenceText(f) }}</code></div>
          <div v-if="f.suggestion" class="finding-line">建议：{{ f.suggestion }}</div>
        </div>
      </div>

      <div class="report-foot no-print">
        <el-button @click="router.push('/workspace/step1')">返回工作区</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.report-wrap { max-width: 900px; }
.panel-head { position: relative; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.print-btn { position: absolute; right: 0; top: 4px; }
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
.score-line { display: flex; align-items: center; gap: 14px; margin-bottom: 12px; }
.score-big { font-size: 32px; font-weight: 700; }
.denom { font-size: 14px; color: var(--color-info, #909399); margin-left: 2px; }
.penalty-block { border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); padding-top: 12px; margin-bottom: 12px; }
.penalty-total { margin-top: 8px; font-size: 13px; }
.trace-block { border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); padding-top: 12px; }
.trace-title { font-weight: 600; font-size: 13px; margin-bottom: 8px; }
.map-head { display: flex; justify-content: space-between; align-items: center; }
.map-head .card-title { margin-bottom: 0; }
.map-day-block { margin-top: 12px; }
.map-day-title { font-weight: 600; font-size: 13px; margin-bottom: 8px; }
.map-frame { position: relative; aspect-ratio: 800 / 560; width: 100%; }
.map-frame img { width: 100%; height: 100%; display: block; object-fit: contain; background: #f5f7fa; }
.map-fb-tag { position: absolute; right: 8px; top: 8px; }
.map-skeleton { aspect-ratio: 800 / 560; }
.filters { display: flex; gap: 8px; flex-wrap: wrap; }
.finding { border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); padding: 10px 0; }
.finding:first-of-type { border-top: none; }
.finding-head { display: flex; align-items: center; gap: 8px; }
.penalty { margin-left: auto; font-size: 12px; color: var(--color-info, #909399); }
.unknown { margin-top: 6px; font-size: 12px; color: #909399; }
.finding-line { margin-top: 6px; font-size: 13px; }
.finding-line code { font-size: 12px; background: var(--color-bg, #F5F7FA); padding: 1px 4px; border-radius: 4px; word-break: break-all; }
.report-foot { display: flex; justify-content: flex-end; }

/* 1366×768：筛选行换行兜底，卡片不留白过多 */
@media (max-width: 1366px) {
  .run-meta, .ver-grid { grid-template-columns: repeat(2, 1fr); }
}

/* 打印（M9）：A4 黑白友好，隐藏交互控件，保留报告主体 */
@media print {
  .no-print, .no-print * { display: none !important; }
  .report-wrap { max-width: 100%; }
  .card { border: 1px solid #ccc; box-shadow: none; break-inside: avoid; page-break-inside: avoid; }
  .finding { break-inside: avoid; page-break-inside: avoid; }
  .el-tag { border: 1px solid #666; color: #333; background: #fff; }
  .score-big { color: #000; }
  .map-frame img { max-height: 12cm; object-fit: contain; }
}
</style>
