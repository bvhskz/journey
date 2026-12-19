<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { LEVEL_COLOR, LEVEL_LABEL, LEVEL_TAG } from '@/constants'
import type { Finding, FindingLevel } from '@/constants'

const router = useRouter()
const { state, setHighlight, ensureReport } = useTripStore()

onMounted(async () => {
  if (!state.tripId) {
    ElMessage.warning('请先在步骤 1 创建行程')
    router.replace('/workspace/step1')
    return
  }
  await ensureReport()
})

const LEVELS: FindingLevel[] = ['FAIL', 'WARN', 'UNKNOWN', 'NA', 'PASS']


const level = ref<'ALL' | FindingLevel>('ALL')
const day = ref<string>('ALL')
const rule = ref<string>('ALL')
// 默认隐藏 PASS，减少噪音；显式选 PASS 筛选时仍可查看
const hidePass = ref(true)

const RULE_LABEL: Record<string, string> = {
  'R1.1': 'POI 真实性',
  'R1.2': '城市一致性',
  'R2.1': '声明通勤偏差',
  'R2.2': '请求时刻可行性',
  'R2.3': '开放时间',
  'R2.4': '单日跨度',
  'R3.1': '绕行指数',
  'R3.2': '折返检测',
  'R4.1': '偏好覆盖',
  'R4.2': '预算区间',
  'W1': '天气',
  'MISSING_ORIGIN': '缺出发地',
  'UNKNOWN_CATEGORY': '类别未匹配',
  'MISSING_MEAL': '缺餐饮',
}

const FACT_LABEL: Record<string, string> = {
  inputName: '输入名称', normalizedInput: '规范化名称', similarity: '相似度', threshold: '阈值',
  candidateName: '候选名称', topCandidates: 'Top 候选', amapPoiId: '高德 POI ID',
  cityName: '城市', unknownReason: '未知原因', reason: '原因', tripCity: '行程城市',
  candidateCity: '候选城市', daySpan: '当日跨度（分）', paceBudget: '节奏预算（分）',
  commuteTotal: '通勤合计（分）', durationTotal: '游览合计（分）', bufferTotal: '缓冲合计（分）',
  idleMin: '空闲（分）', dayStart: '开始时刻', lastEnd: '结束时刻', start: '开始', end: '结束',
  closed: '是否闭馆', poiName: 'POI 名称', openSegments: '开放时段',
  requestedStartTime: '请求时刻', earliestStartTime: '最早可行时刻',
  declaredCommuteMin: '声明通勤（分）', actualCommuteMin: '实算通勤（分）',
  actualMode: '实际交通方式', hitTags: '命中标签', missedTags: '未命中标签',
  coverage: '覆盖率', preferenceCount: '偏好数', budgetMin: '预算下限', budgetMax: '预算上限',
  perCapita: '人均估算', itemCount: '项数', index: '绕行指数', best: '最优距离',
  actual: '实际距离', triplets: '折返三元组', dayNo: '天序号', orderNo: '序号',
}

const REASON_LABEL: Record<string, string> = {
  AMAP_TIMEOUT: '高德接口超时', AMAP_QUOTA: '高德配额用尽', RATE_LIMITED: '触发限流',
  MISSING_ORIGIN: '缺出发地', MISSING_COORDINATES: '缺 POI 坐标', NO_REQUEST: '无请求时刻',
  NO_DECLARATION: '无通勤声明', NO_CANDIDATE: '无候选', PRICE_MISSING: '缺少价格',
  EMPTY_DAY: '空日', NO_PREFERENCES: '无偏好', LESS_THAN_3_POINTS: '不足 3 个点',
}

// 支持步骤 5 账本/Top3 携 query 跳转筛选（?rule=R3.1&day=2|TRIP）
const route = useRoute()
if (typeof route.query.rule === 'string' && route.query.rule) rule.value = route.query.rule
if (typeof route.query.day === 'string' && route.query.day) day.value = route.query.day
  const dayOptions = computed(() => [
  { value: 'ALL', label: '全部位置' },
  { value: 'TRIP', label: '行程级' },
  ...state.days.map(d => ({ value: String(d.dayNo), label: `第 ${d.dayNo} 天` })),
  ])

const ruleOptions = computed(() => ['ALL', ...new Set(state.findings.map(f => f.ruleCode))])

const stats = computed(() => {
  const map: Record<FindingLevel, number> = { PASS: 0, WARN: 0, FAIL: 0, UNKNOWN: 0, NA: 0 }
  state.findings.forEach(f => { map[f.level] += 1 })
  return map
})

const filtered = computed(() => state.findings.filter(f => {
  if (hidePass.value && level.value === 'ALL' && f.level === 'PASS') return false
  if (level.value !== 'ALL' && f.level !== level.value) return false
  if (rule.value !== 'ALL' && f.ruleCode !== rule.value) return false
  if (day.value === 'TRIP' && f.itemRef) return false
  if (day.value !== 'ALL' && day.value !== 'TRIP') {
    if (String(f.itemRef?.dayNo ?? '') !== day.value) return false
  }
  return true
}))

const emptyText = computed(() =>
  hidePass.value && level.value === 'ALL'
    ? '未发现 FAIL / WARN / UNKNOWN / N/A 问题（PASS 已隐藏）'
    : '未发现问题')

function placeOf(f: Finding) {
  if (!f.itemRef) return '行程级'
  if (f.itemRef.orderNo === 0) return `第 ${f.itemRef.dayNo} 天 · 日级`
  return `第 ${f.itemRef.dayNo} 天 · 第 ${f.itemRef.orderNo} 项`
}

function canLocate(f: Finding) {
  return !!f.itemRef && f.itemRef.orderNo > 0
}

// 跳转时间轴并定位高亮
function locate(f: Finding) {
  if (!f.itemRef) return
  setHighlight(f.itemRef.dayNo, f.itemRef.orderNo)
  router.push('/workspace/step3')
}

function toggleLevel(l: FindingLevel) {
  level.value = level.value === l ? 'ALL' : l
}

function fmt(v: unknown) {
  return typeof v === 'object' ? JSON.stringify(v) : String(v)
}

function factLabel(key: string) {
  return FACT_LABEL[key] ?? key
}

function factValue(key: string, v: unknown) {
  if ((key === 'reason' || key === 'unknownReason') && typeof v === 'string') {
    return REASON_LABEL[v] ?? v
  }
  return fmt(v)
}

function ruleLabel(code: string) {
  return RULE_LABEL[code] ?? ''
}
</script>

<template>
  <div class="step4">
    <div class="panel-head">
      <h1>问题列表</h1>
      <p>点击统计卡可按级别筛选；点「定位」跳到时间轴并高亮对应行程项</p>
    </div>

    <!-- 五统计卡 -->
    <div class="stat-grid">
      <div
          v-for="l in LEVELS" :key="l"
          class="stat-card"
          :class="{ active: level === l }"
          :style="{ borderTopColor: LEVEL_COLOR[l] }"
          @click="toggleLevel(l)"
      >
        <div class="stat-num">{{ stats[l] }}</div>
        <div class="stat-label">{{ LEVEL_LABEL[l] }}</div>
      </div>
    </div>

    <!-- 筛选 -->
    <div class="filters">
      <el-select v-model="level" style="width: 140px">
        <el-option label="全部级别" value="ALL" />
        <el-option v-for="l in LEVELS" :key="l" :label="LEVEL_LABEL[l]" :value="l" />
      </el-select>
      <el-select v-model="day" style="width: 140px">
        <el-option v-for="o in dayOptions" :key="o.value" :label="o.label" :value="o.value" />
      </el-select>
      <el-select v-model="rule" style="width: 220px">
        <el-option
            v-for="r in ruleOptions" :key="r"
            :label="r === 'ALL' ? '全部规则' : `${r}${ruleLabel(r) ? ' ' + ruleLabel(r) : ''}`"
            :value="r"
        />
      </el-select>
      <el-checkbox v-model="hidePass" class="hide-pass">隐藏 PASS</el-checkbox>
      <el-button @click="level = 'ALL'; day = 'ALL'; rule = 'ALL'">重置</el-button>
    </div>

    <el-table :data="filtered" size="default" :empty-text="emptyText">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="detail">
            <div class="detail-block">
              <b>判定证据 facts</b>
              <div v-for="(v, k) in row.evidence" :key="k" class="fact">
                <span class="fact-key" :title="String(k)">{{ factLabel(String(k)) }}</span>
                <span>{{ factValue(String(k), v) }}</span>
              </div>
            </div>
            <div class="detail-block">
              <b>修正建议</b>
              <p v-if="row.suggestion">{{ row.suggestion }}</p>
              <p v-else class="muted">无需修正</p>
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="级别" width="90">
        <template #default="{ row }">
          <el-tag :type="LEVEL_TAG[row.level as FindingLevel]" size="small" effect="dark">
            {{ LEVEL_LABEL[row.level as FindingLevel] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="规则" width="190">
        <template #default="{ row }">
          <b>{{ row.ruleCode }}</b>
          <span v-if="ruleLabel(row.ruleCode)" class="rule-name">{{ ruleLabel(row.ruleCode) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="位置" min-width="150">
        <template #default="{ row }">{{ placeOf(row) }}</template>
      </el-table-column>
      <el-table-column label="扣分" width="110">
        <template #default="{ row }">
          {{ row.penalty }}
          <el-tag v-if="row.capped" size="small" type="info">已封顶</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="100">
        <template #default="{ row }">
          <el-button size="small" :disabled="!canLocate(row)" @click="locate(row)">定位</el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.step4 { max-width: 1100px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.stat-grid { display: grid; grid-template-columns: repeat(5, 1fr); gap: 12px; margin-bottom: 16px; }
.stat-card { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-top: 3px solid; border-radius: 6px; padding: 14px; text-align: center; cursor: pointer; }
.stat-card.active { box-shadow: 0 0 0 2px #409eff33; }
.stat-num { font-size: 24px; font-weight: 600; color: #303133; }
.stat-label { font-size: 13px; color: #606266; margin-top: 4px; }
.filters { display: flex; align-items: center; gap: 10px; margin-bottom: 16px; flex-wrap: wrap; }
.hide-pass { margin-left: 2px; }
.rule-name { font-size: 12px; color: #909399; margin-left: 6px; }
.detail { padding: 8px 16px; display: grid; grid-template-columns: 1fr 1fr; gap: 20px; }
.detail-block b { display: block; margin-bottom: 6px; color: #303133; }
.fact { display: flex; gap: 8px; font-size: 13px; line-height: 1.8; }
.fact-key { color: #909399; min-width: 140px; }
.muted { color: #909399; }
</style>