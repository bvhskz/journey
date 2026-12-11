<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { LEVEL_LABEL, LEVEL_TAG, fmtClock, fmtSpan } from '@/constants'
import type { FindingLevel, ReportItemVm } from '@/constants'

const router = useRouter()
const { state, setHighlight, clearHighlight, ensureReport } = useTripStore()

const viewMode = ref<'list' | 'map'>('list')
const mapState = ref<'loading' | 'ready' | 'failed'>('ready')

const ENV_LABEL: Record<string, string> = { INDOOR: '室内', OUTDOOR: '室外', UNKNOWN: '未知' }
const WEEK = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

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
  if (mode === 'map') {
    mapState.value = 'loading'
    window.setTimeout(() => { mapState.value = 'ready' }, 800)
  }
}

function hasPoint(i: ReportItemVm) {
  return typeof i.lng === 'number' && typeof i.lat === 'number'
}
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

    <!-- 地图：本阶段只做降级占位 -->
    <div v-if="viewMode === 'map'" class="card map-box">
      <el-skeleton v-if="mapState === 'loading'" :rows="4" animated />
      <template v-else-if="mapState === 'ready'">
        <el-alert type="info" title="交互地图为 P1，本阶段展示静态示意" show-icon :closable="false" />
        <div v-for="d in state.days" :key="d.dayNo" class="map-day">
          <b>Day {{ d.dayNo }}</b>
          <span v-for="i in d.items" :key="i.itemId" class="poi-dot" @click="locate(d.dayNo, i.orderNo)">
            {{ i.orderNo }}. {{ i.poiName }}
            <template v-if="hasPoint(i)">（{{ i.lng }}, {{ i.lat }}）</template>
          </span>
        </div>
        <el-button size="small" @click="mapState = 'failed'">模拟加载失败</el-button>
      </template>
      <div v-else class="map-failed">
        <el-empty description="地图加载失败，已降级为列表视图" />
        <el-button type="primary" @click="switchMode('list')">返回列表</el-button>
        <el-button @click="switchMode('map')">重试</el-button>
      </div>
    </div>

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
          <!-- declaredCommuteMin 不在 reportSnapshot（R2.1 属阶段三），声明值固定显示 — -->
          <el-table-column label="通勤/声明" width="110">
            <template #default="{ row }">{{ row.commuteMin ?? '—' }} / — 分</template>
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
          <el-table-column label="状态" width="90">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[itemStatus(d.dayNo, row.orderNo)]" size="small" effect="dark">
                {{ LEVEL_LABEL[itemStatus(d.dayNo, row.orderNo)] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="项级规则" min-width="170">
            <template #default="{ row }">
              <el-tag
                  v-for="(f, i) in itemFindings(d.dayNo, row.orderNo)" :key="i"
                  :type="LEVEL_TAG[f.level]" size="small" class="rule-chip" effect="dark"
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
.map-day { margin: 12px 0; display: flex; gap: 10px; flex-wrap: wrap; }
.poi-dot { background: var(--color-bg, #f5f7fa); padding: 4px 10px; border-radius: 12px; font-size: 13px; cursor: pointer; }
.map-failed { text-align: center; }
:deep(.is-highlight) td { background: #ffe1a8 !important; }
:deep(.is-highlight) td:first-child { box-shadow: inset 3px 0 0 #e6a23c; }
:deep(.el-table th) { color: #303133; font-weight: 600; }
:deep(.el-table td) { color: #303133; }
</style>