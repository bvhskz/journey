<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { loadStaticMap } from '@/api/validation'
import { assetUrl } from '@/api/runtimeConfig'
import { LEVEL_LABEL, LEVEL_TAG, fmtClock, fmtSpan } from '@/constants'
import type { Finding, FindingLevel, ReportItemVm } from '@/constants'

const router = useRouter()
const { state, setHighlight, clearHighlight, ensureReport } = useTripStore()

const viewMode = ref<'list' | 'map'>('list')

const timelineStats = computed(() => ({
  days: state.days.length,
  items: state.days.reduce((n, d) => n + (d.items?.length ?? 0), 0),
  attention: state.findings.filter(f => f.level === 'FAIL' || f.level === 'WARN' || f.level === 'UNKNOWN').length,
}))

const ENV_LABEL: Record<string, string> = { INDOOR: '室内', OUTDOOR: '室外', UNKNOWN: '未知' }
const UNKNOWN_REASON_LABEL: Record<string, string> = {
  AMAP_TIMEOUT: '高德接口超时',
  AMAP_QUOTA: '高德配额用尽',
  RATE_LIMITED: '触发限流',
  MISSING_ORIGIN: '缺出发地',
  MISSING_COORDINATES: '缺 POI 坐标',
}
const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

function unknownReasonOf(f: Finding): string | null {
  if (f.level !== 'UNKNOWN') return null
  const ev = (f.evidence ?? {}) as Record<string, unknown>
  const raw = ev['unknownReason'] ?? ev['reason']
  if (typeof raw !== 'string' || !raw) return '原因未知'
  return UNKNOWN_REASON_LABEL[raw] ?? raw
}

function unknownSummary(fs: Finding[]): string {
  const labels = new Set<string>()
  for (const f of fs) {
    if (f.level === 'UNKNOWN') {
      const r = unknownReasonOf(f)
      if (r) labels.add(r)
    }
  }
  return [...labels].join(' / ')
}

function itemUnknownSummary(dayNo: number, orderNo: number): string {
  return unknownSummary(itemFindings(dayNo, orderNo))
}

function dayUnknownSummary(dayNo: number): string {
  return unknownSummary(dayFindings(dayNo))
}

function weekOf(date: string | null) {
  if (!date) return ''
  return WEEK[new Date(`${date}T00:00:00`).getDay()]
}

// itemRef 为空 = trip 级；orderNo 0 = 日级
const tripFindings = computed(() => state.findings.filter(f => !f.itemRef))

function dayFindings(dayNo: number) {
  return state.findings.filter(f => f.itemRef?.dayNo === dayNo && f.itemRef?.orderNo === 0)
}

function itemFindings(dayNo: number, orderNo: number) {
  return state.findings.filter(f => f.itemRef?.dayNo === dayNo && f.itemRef?.orderNo === orderNo)
}

const SEVERITY: FindingLevel[] = ['FAIL', 'WARN', 'UNKNOWN', 'NA', 'PASS']

function itemStatus(dayNo: number, orderNo: number): FindingLevel {
  const fs = itemFindings(dayNo, orderNo)
  if (!fs.length) return 'PASS'
  return SEVERITY.find(l => fs.some(f => f.level === l)) ?? 'PASS'
}

function isHighlight(dayNo: number, orderNo: number) {
  return state.highlight?.dayNo === dayNo && state.highlight?.orderNo === orderNo
}

// 行 class 不随 row-class-name 的输入变化重算，只能靠 :key 重挂载刷新高亮
function rowClassOf(dayNo: number) {
  return ({ row }: { row: ReportItemVm }) => {
    const hl = isHighlight(dayNo, row.orderNo) ? ' is-highlight' : ''
    return `item-${row.itemId}${hl}`
  }
}

// 点击 finding 定位并高亮对应行程项
function locate(dayNo: number, orderNo: number) {
  viewMode.value = 'list'
  setHighlight(dayNo, orderNo)
  const item = state.days.find(d => d.dayNo === dayNo)?.items.find(i => i.orderNo === orderNo)
  if (!item) return
  nextTick(() => {
    document.querySelector(`.item-${item.itemId}`)?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  })
}

watch(() => state.highlight, (hl) => {
  if (hl) locate(hl.dayNo, hl.orderNo)
})

onMounted(async () => {
  if (!state.tripId) {
    ElMessage.warning('请先在步骤 1 创建行程')
    router.replace('/workspace/step1')
    return
  }
  await ensureReport()
  if (state.highlight) locate(state.highlight.dayNo, state.highlight.orderNo)
})

function switchMode(mode: 'list' | 'map') {
  viewMode.value = mode
}

// ---------------------------------------------------------------- 静态地图（真实 /static-map + 兜底）

interface MapDayState {
  status: 'loading' | 'ready' | 'fallback' | 'unavailable'
  src: string | null
}

const mapDays = ref<Record<number, MapDayState>>({})

// 兜底 SVG 仅面向演示素材：C03（石室圣心 1 日）用 c03-day1；两日游需含演示 POI 才用 dayN；
// 其它行程无素材 → 空态「地图暂不可用」
function fallbackSrc(dayNo: number): string | null {
  const days = state.days
  if (days.length === 1) {
    const names = days[0].items.map(i => i.poiName).join()
    if (names.includes('石室圣心')) return assetUrl('/demo/static-map-c03-day1.svg')
    return null
  }
  if (days.length === 2 && (dayNo === 1 || dayNo === 2)) {
    const names = days.map(d => d.items.map(i => i.poiName).join()).join()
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
    const src = await loadStaticMap(state.tripId, dayNo, state.report?.runId ?? undefined)
    mapDays.value[dayNo] = { status: 'ready', src }
  } catch {
    const fb = fallbackSrc(dayNo)
    mapDays.value[dayNo] = fb
      ? { status: 'fallback', src: fb }
      : { status: 'unavailable', src: null }
  }
}

// 释放 blob object URL，避免切换/卸载时泄漏
function revokeMapSrc(dayNo: number) {
  const st = mapDays.value[dayNo]
  if (st?.status === 'ready' && st.src?.startsWith('blob:')) {
    try {
      URL.revokeObjectURL(st.src)
    } catch { /* ignore */ }
  }
}

// <img> 加载失败（如 blob 过期）也降级（先释放 blob URL）
function onMapImgError(dayNo: number) {
  const st = mapDays.value[dayNo]
  if (st?.status !== 'ready') return
  revokeMapSrc(dayNo)
  const fb = fallbackSrc(dayNo)
  mapDays.value[dayNo] = fb
    ? { status: 'fallback', src: fb }
    : { status: 'unavailable', src: null }
}

function retryMap(dayNo: number) {
  revokeMapSrc(dayNo)
  const next = { ...mapDays.value }
  delete next[dayNo]
  mapDays.value = next
  void loadMapFor(dayNo)
}

onBeforeUnmount(() => {
  for (const key of Object.keys(mapDays.value)) revokeMapSrc(Number(key))
})

watch(viewMode, (mode) => {
  if (mode === 'map') {
    for (const d of state.days) loadMapFor(d.dayNo)
  }
})
</script>


<template>
  <div class="step3 page-enter">
    <div class="panel-head">
      <div class="head-copy">
        <span class="eyebrow">03 · 时间轴</span>
        <h1>时间轴</h1>
        <p>按天查看出发时刻、游览时长与通勤安排。点击规则标签，可以直接定位到对应行程项。</p>
      </div>
      <div class="view-tools">
        <div v-if="state.days.length" class="timeline-summary" aria-label="时间轴摘要">
          <span><b>{{ timelineStats.days }}</b> 天</span>
          <i aria-hidden="true" />
          <span><b>{{ timelineStats.items }}</b> 个地点</span>
          <i aria-hidden="true" />
          <span :class="{ attention: timelineStats.attention > 0 }"><b>{{ timelineStats.attention }}</b> 条待关注</span>
        </div>
        <el-radio-group :model-value="viewMode" class="switch view-switch" aria-label="时间轴显示方式" @change="switchMode">
          <el-radio-button value="list">列表</el-radio-button>
          <el-radio-button value="map">地图</el-radio-button>
        </el-radio-group>
      </div>
    </div>

    <!-- 地图：真实 /static-map，失败按场景降级 /demo SVG 或「地图暂不可用」 -->
    <template v-if="viewMode === 'map'">
      <div v-for="d in state.days" :key="d.dayNo" class="card map-box">
        <div class="map-day-head">
          <div class="map-day-title">
            <span class="day-number">Day {{ d.dayNo }}</span>
            <span v-if="d.date" class="map-date">{{ d.date }} {{ weekOf(d.date) }}</span>
          </div>
          <div class="poi-list">
            <button
                v-for="i in d.items"
                :key="i.itemId"
                type="button"
                class="poi-dot"
                @click="locate(d.dayNo, i.orderNo)"
            >
              <span>{{ i.orderNo }}</span>{{ i.poiName }}
            </button>
          </div>
          <el-button
              v-if="mapDays[d.dayNo]?.status === 'fallback' || mapDays[d.dayNo]?.status === 'unavailable'"
              size="small"
              class="map-retry"
              @click="retryMap(d.dayNo)"
          >
            重试加载地图
          </el-button>
        </div>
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
        >
          <template #extra>
            <p class="map-empty-tip">可以重试加载，或切回列表查看完整的行程信息。</p>
          </template>
        </el-empty>
        <p v-if="mapDays[d.dayNo]?.status === 'ready'" class="map-caption">点击上方地点名称可回到列表并定位到对应行程项。</p>
      </div>
      <el-empty v-if="!state.days.length" description="暂无报告数据，无法生成地图">
        <el-button type="primary" @click="router.push('/workspace/step2')">去步骤 2 校验</el-button>
      </el-empty>
    </template>

    <template v-else>
      <div v-if="tripFindings.length" class="card trip-rules">
        <span class="rules-label">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M4 7h16M4 12h16M4 17h10" />
          </svg>
          行程级规则
        </span>
        <el-tag v-for="(f, i) in tripFindings" :key="i" :type="LEVEL_TAG[f.level]" size="small" effect="dark">
          {{ f.ruleCode }} · {{ LEVEL_LABEL[f.level] }}
        </el-tag>
      </div>

      <el-empty v-if="!state.days.length" description="暂无报告数据，请先完成步骤 2 的校验">
        <el-button type="primary" @click="router.push('/workspace/step2')">去步骤 2 校验</el-button>
      </el-empty>

      <div v-for="d in state.days" :key="d.dayNo" class="card day-card">
        <div class="day-head">
          <div class="day-heading">
            <span class="day-number">第 {{ d.dayNo }} 天</span>
            <div class="day-heading-copy">
              <span class="day-title">{{ d.date ?? '—' }} {{ weekOf(d.date) }}</span>
              <span class="day-start">开始 {{ fmtClock(d.dayStartTime) }}</span>
            </div>
          </div>
          <span class="day-span">总跨度 {{ fmtSpan(d.daySpanMin) }}</span>
        </div>

        <div v-if="dayFindings(d.dayNo).length" class="day-rules">
          <span class="rules-label">日级规则</span>
          <el-tag v-for="(f, i) in dayFindings(d.dayNo)" :key="i" :type="LEVEL_TAG[f.level]" size="small" effect="dark">
            {{ f.ruleCode }} · {{ LEVEL_LABEL[f.level] }}
          </el-tag>
          <span v-if="dayUnknownSummary(d.dayNo)" class="unknown-reason-inline">
            未知原因：{{ dayUnknownSummary(d.dayNo) }}
          </span>
        </div>

        <div class="mobile-scroll-hint" aria-hidden="true">
          <span>左右滑动查看完整信息</span>
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 12h16M8 8l-4 4 4 4M16 8l4 4-4 4" />
          </svg>
        </div>

        <!-- key 里拼 highlight：el-table 的行 class 不会随 row-class-name 的输入变化重算，
             只能靠重挂载强制刷新高亮，勿删 -->
        <el-table
            :data="d.items"
            :key="`${d.dayNo}-${state.highlight?.dayNo ?? 0}-${state.highlight?.orderNo ?? 0}`"
            :row-class-name="rowClassOf(d.dayNo)"
            size="small">
          <el-table-column prop="orderNo" label="#" width="50" />
          <el-table-column prop="poiName" label="名称" min-width="150">
            <template #default="{ row }">
              <span class="poi-name">{{ row.poiName }}</span>
            </template>
          </el-table-column>
          <el-table-column label="起止时刻" width="128">
            <template #default="{ row }">
              <span class="clock-text">{{ fmtClock(row.computedStartTime) }} ~ {{ fmtClock(row.computedEndTime) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="通勤 / 声明" width="116">
            <template #default="{ row }">{{ row.commuteMin ?? '—' }} / {{ row.declaredCommuteMin ?? '—' }} 分</template>
          </el-table-column>
          <el-table-column label="游览" width="84">
            <template #default="{ row }">{{ row.durationMin }} 分</template>
          </el-table-column>
          <el-table-column label="环境" width="80">
            <template #default="{ row }">{{ ENV_LABEL[row.environment ?? 'UNKNOWN'] }}</template>
          </el-table-column>
          <el-table-column label="预约" width="118">
            <template #default="{ row }">
              <el-tag v-if="row.fixedBooking" type="danger" size="small">固定预约</el-tag>
              <span v-if="row.requestedStartTime">{{ row.requestedStartTime }}</span>
              <span v-if="!row.fixedBooking && !row.requestedStartTime">—</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="150">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[itemStatus(d.dayNo, row.orderNo)]" size="small" effect="dark">
                {{ LEVEL_LABEL[itemStatus(d.dayNo, row.orderNo)] }}
              </el-tag>
              <div
                  v-if="itemStatus(d.dayNo, row.orderNo) === 'UNKNOWN'"
                  class="unknown-reason"
              >
                {{ itemUnknownSummary(d.dayNo, row.orderNo) || '原因未知' }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="项级规则" min-width="170">
            <template #default="{ row }">
              <el-tag
                  v-for="(f, i) in itemFindings(d.dayNo, row.orderNo)" :key="i"
                  :type="LEVEL_TAG[f.level]" size="small" class="rule-chip" effect="dark"
                  :title="f.level === 'UNKNOWN' ? (unknownReasonOf(f) ?? undefined) : undefined"
                  @click="locate(d.dayNo, row.orderNo)"
              >
                {{ f.ruleCode }}
              </el-tag>
              <span v-if="!itemFindings(d.dayNo, row.orderNo).length">—</span>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div v-if="state.days.length" class="timeline-foot">
        <span>共 {{ state.days.length }} 天 · {{ timelineStats.items }} 个地点</span>
        <el-button class="clear-btn" size="small" :disabled="!state.highlight" @click="clearHighlight">清除高亮</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.step3 {
  width: 100%;
}

.view-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.timeline-summary {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 8px 13px;
  color: var(--ink-500);
  font-size: 12px;
  background: rgba(255, 254, 251, 0.72);
  border: 1px solid var(--line);
  border-radius: 999px;
  white-space: nowrap;
}

.timeline-summary b {
  color: var(--ink-800);
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.timeline-summary i {
  width: 1px;
  height: 11px;
  background: var(--line-strong);
}

.timeline-summary .attention,
.timeline-summary .attention b {
  color: var(--color-warn);
}

.view-switch {
  padding: 4px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 999px;
  box-shadow: var(--shadow-xs);
}

.view-switch :deep(.el-radio-button__inner) {
  min-width: 64px;
  padding: 7px 14px;
  color: var(--ink-500);
  font-size: 12.5px;
  background: transparent;
  border: 0;
  border-radius: 999px !important;
  box-shadow: none !important;
}

.view-switch :deep(.el-radio-button__original-radio:checked + .el-radio-button__inner) {
  color: #fff;
  font-weight: 700;
  background: var(--brand-600);
  box-shadow: 0 4px 10px rgba(23, 107, 90, 0.22) !important;
}

.card {
  padding: 20px 22px;
  margin-bottom: 16px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.trip-rules {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 13px 16px;
}

.rules-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-right: 2px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.rules-label svg {
  width: 15px;
  height: 15px;
  color: var(--brand-600);
}

.day-card {
  padding: 0;
  overflow: hidden;
}

.day-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px 16px;
  padding: 17px 22px 14px;
  background: linear-gradient(100deg, var(--brand-50), transparent 58%);
}

.day-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.day-number {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 5px 10px;
  color: #fff;
  font-size: 12px;
  font-weight: 800;
  line-height: 1.3;
  background: var(--brand-700);
  border-radius: 9px;
  white-space: nowrap;
}

.day-heading-copy {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.day-title {
  overflow: hidden;
  color: var(--ink-800);
  font-size: 14px;
  font-weight: 750;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.day-start {
  color: var(--ink-400);
  font-size: 11.5px;
}

.day-span {
  flex: none;
  padding: 4px 10px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 650;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 999px;
  white-space: nowrap;
}

.day-rules {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  padding: 11px 22px;
  margin-bottom: 0;
  font-size: 12px;
  border-top: 1px solid var(--line-soft);
}

.poi-name {
  color: var(--ink-800);
  font-weight: 650;
}

.clock-text {
  color: var(--ink-700);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.mobile-scroll-hint {
  display: none;
}

.day-card :deep(.el-table) {
  border-radius: 0;
}

.day-card :deep(.el-table th.el-table__cell) {
  background: var(--surface-subtle);
  border-radius: 0 !important;
}

.day-card :deep(.el-table td.el-table__cell),
.day-card :deep(.el-table th.el-table__cell) {
  padding-left: 8px;
  padding-right: 8px;
}

.rule-chip {
  cursor: pointer;
  margin: 1px 4px 2px 0;
  transition: transform 0.16s ease, filter 0.16s ease;
}

.rule-chip:hover {
  filter: brightness(0.96);
  transform: translateY(-1px);
}

.unknown-reason {
  margin-top: 3px;
  color: var(--ink-400);
  font-size: 11px;
  line-height: 1.45;
}

.unknown-reason-inline {
  color: var(--ink-400);
  font-size: 11.5px;
}

.timeline-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 2px 0;
}

.timeline-foot > span {
  color: var(--ink-400);
  font-size: 12px;
}

.map-box {
  overflow: hidden;
}

.map-day-head {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 10px 12px;
  margin-bottom: 14px;
}

.map-day-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.map-date {
  color: var(--ink-400);
  font-size: 12px;
}

.poi-list {
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 200px;
}

.poi-dot {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px 4px 5px;
  color: var(--ink-600);
  font-size: 12px;
  line-height: 1.45;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: 999px;
  cursor: pointer;
  transition: color 0.18s ease, background 0.18s ease, border-color 0.18s ease;
}

.poi-dot span {
  display: grid;
  width: 19px;
  height: 19px;
  color: var(--brand-700);
  font-size: 10px;
  font-weight: 750;
  background: var(--brand-50);
  border-radius: 50%;
  place-items: center;
}

.poi-dot:hover {
  color: var(--brand-700);
  background: var(--brand-50);
  border-color: var(--brand-200);
}

.map-retry {
  margin-left: auto;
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
  top: 10px;
  right: 10px;
}

.map-skeleton {
  aspect-ratio: 800 / 560;
}

.map-empty-tip {
  margin: 0;
  color: var(--ink-400);
  font-size: 12px;
}

.map-caption {
  margin: 10px 0 0;
  color: var(--ink-400);
  font-size: 11.5px;
}

:deep(.is-highlight) td {
  background: #fff4d9 !important;
}

:deep(.is-highlight) td:first-child {
  box-shadow: inset 4px 0 0 var(--color-warn);
}

@media (max-width: 820px) {
  .timeline-summary {
    display: none;
  }

  .view-tools {
    width: 100%;
  }

  .day-card {
    overflow-x: auto;
  }

  .mobile-scroll-hint {
    display: flex;
    align-items: center;
    justify-content: flex-end;
    gap: 5px;
    padding: 8px 16px 0;
    color: var(--ink-400);
    font-size: 10.5px;
  }

  .mobile-scroll-hint svg {
    width: 14px;
    height: 14px;
    color: var(--brand-500);
  }

  .day-head {
    padding: 15px 16px 12px;
  }

  .day-rules {
    padding: 10px 16px;
  }

  .day-card :deep(.el-table) {
    min-width: 880px;
  }

  .map-box {
    padding: 16px;
  }
}
</style>
