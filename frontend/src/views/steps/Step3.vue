<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { loadStaticMap } from '@/api/validation'
import { LEVEL_LABEL, LEVEL_TAG, fmtClock, fmtSpan } from '@/constants'
import type { Finding, FindingLevel, ReportItemVm } from '@/constants'

const router = useRouter()
const { state, setHighlight, clearHighlight, ensureReport } = useTripStore()

const viewMode = ref<'list' | 'map'>('list')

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
    if (names.includes('石室圣心')) return '/demo/static-map-c03-day1.svg'
    return null
  }
  if (days.length === 2 && (dayNo === 1 || dayNo === 2)) {
    const names = days.map(d => d.items.map(i => i.poiName).join()).join()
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
  <div class="step3">
    <div class="panel-head">
      <h1>时间轴</h1>
      <p>点击规则标签可定位并高亮对应行程项</p>
    </div>

    <el-radio-group :model-value="viewMode" class="switch" @change="switchMode">
      <el-radio-button value="list">列表</el-radio-button>
      <el-radio-button value="map">地图</el-radio-button>
    </el-radio-group>

    <!-- 地图：真实 /static-map，失败按场景降级 /demo SVG 或「地图暂不可用」 -->
    <template v-if="viewMode === 'map'">
      <div v-for="d in state.days" :key="d.dayNo" class="card map-box">
        <div class="map-day-head">
          <b>Day {{ d.dayNo }}</b>
          <span v-for="i in d.items" :key="i.itemId" class="poi-dot" @click="locate(d.dayNo, i.orderNo)">
            {{ i.orderNo }}. {{ i.poiName }}
          </span>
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
        />
      </div>
      <el-empty v-if="!state.days.length" description="暂无报告数据，无法生成地图" />
    </template>

    <template v-else>
      <div v-if="tripFindings.length" class="card trip-rules">
        <b>行程级规则：</b>
        <el-tag v-for="(f, i) in tripFindings" :key="i" :type="LEVEL_TAG[f.level]" size="small" effect="dark">
          {{ f.ruleCode }} · {{ LEVEL_LABEL[f.level] }}
        </el-tag>
      </div>

      <el-empty v-if="!state.days.length" description="暂无报告数据，请先完成步骤 2 的校验" />

      <div v-for="d in state.days" :key="d.dayNo" class="card day-card">
        <div class="day-head">
          <span class="day-title">Day {{ d.dayNo }} · {{ d.date ?? '—' }} {{ weekOf(d.date) }}</span>
          <span class="day-span">总跨度 {{ fmtSpan(d.daySpanMin) }}</span>
        </div>

        <div v-if="dayFindings(d.dayNo).length" class="day-rules">
          日级规则：
          <el-tag v-for="(f, i) in dayFindings(d.dayNo)" :key="i" :type="LEVEL_TAG[f.level]" size="small" effect="dark">
            {{ f.ruleCode }} · {{ LEVEL_LABEL[f.level] }}
          </el-tag>
          <span v-if="dayUnknownSummary(d.dayNo)" class="unknown-reason-inline">
            未知原因：{{ dayUnknownSummary(d.dayNo) }}
          </span>
        </div>

        <!-- key 里拼 highlight：el-table 的行 class 不会随 row-class-name 的输入变化重算，
             只能靠重挂载强制刷新高亮，勿删 -->
        <el-table
            :data="d.items"
            :key="`${d.dayNo}-${state.highlight?.dayNo ?? 0}-${state.highlight?.orderNo ?? 0}`"
            :row-class-name="rowClassOf(d.dayNo)"
            size="small">
          <el-table-column prop="orderNo" label="#" width="50" />
          <el-table-column prop="poiName" label="名称" min-width="140" />
          <el-table-column label="起止时刻" width="120">
            <template #default="{ row }">
              {{ fmtClock(row.computedStartTime) }} ~ {{ fmtClock(row.computedEndTime) }}
            </template>
          </el-table-column>
          <el-table-column label="通勤/声明" width="110">
            <template #default="{ row }">{{ row.commuteMin ?? '—' }} / {{ row.declaredCommuteMin ?? '—' }} 分</template>
          </el-table-column>
          <el-table-column label="游览" width="80">
            <template #default="{ row }">{{ row.durationMin }} 分</template>
          </el-table-column>
          <el-table-column label="环境" width="80">
            <template #default="{ row }">{{ ENV_LABEL[row.environment ?? 'UNKNOWN'] }}</template>
          </el-table-column>
          <el-table-column label="预约" width="110">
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

      <el-button class="clear-btn" size="small" @click="clearHighlight">清除高亮</el-button>
    </template>
  </div>
</template>

<style scoped>
.step3 { max-width: 1100px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.switch { margin-bottom: 16px; }
.card { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 16px; margin-bottom: 16px; }
.trip-rules { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.day-head { display: flex; justify-content: space-between; margin-bottom: 10px; }
.day-title { font-weight: 600; color: #303133; }
.day-span { color: var(--color-info, #909399); font-size: 13px; }
.day-rules { margin-bottom: 10px; font-size: 13px; display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
.rule-chip { cursor: pointer; margin-right: 4px; }
.unknown-reason { font-size: 11px; color: #909399; line-height: 1.4; margin-top: 3px; }
.unknown-reason-inline { font-size: 12px; color: #909399; }
.map-retry { margin-left: auto; }
.map-day-head { margin-bottom: 10px; display: flex; gap: 10px; flex-wrap: wrap; align-items: center; }
.poi-dot { background: var(--color-bg, #f5f7fa); padding: 4px 10px; border-radius: 12px; font-size: 13px; cursor: pointer; }
.map-frame { position: relative; aspect-ratio: 800 / 560; width: 100%; }
.map-frame img { width: 100%; height: 100%; display: block; object-fit: contain; background: #f5f7fa; }
.map-fb-tag { position: absolute; right: 8px; top: 8px; }
.map-skeleton { aspect-ratio: 800 / 560; }
.map-failed { text-align: center; }
:deep(.is-highlight) td { background: #ffe1a8 !important; }
:deep(.is-highlight) td:first-child { box-shadow: inset 3px 0 0 #e6a23c; }
:deep(.el-table th) { color: #303133; font-weight: 600; }
:deep(.el-table td) { color: #303133; }
</style>