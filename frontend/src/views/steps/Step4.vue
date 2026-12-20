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

const activeFilterCount = computed(() =>
  (level.value !== 'ALL' ? 1 : 0)
  + (day.value !== 'ALL' ? 1 : 0)
  + (rule.value !== 'ALL' ? 1 : 0))

function resetFilters() {
  level.value = 'ALL'
  day.value = 'ALL'
  rule.value = 'ALL'
  hidePass.value = true
}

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
  <div class="step4 page-enter">
    <div class="panel-head">
      <div class="head-copy">
        <span class="eyebrow">04 · 问题列表</span>
        <h1>问题列表</h1>
        <p>按级别查看校验结果，展开任意一项了解判定依据与修正建议。点「定位」可回到时间轴并高亮对应行程项。</p>
      </div>
      <div class="result-chip" aria-live="polite">
        <span>当前显示</span>
        <b>{{ filtered.length }}</b>
        <span>/ {{ state.findings.length }} 条</span>
      </div>
    </div>

    <!-- 五统计卡：点击即可按级别筛选 -->
    <div class="stat-grid" role="group" aria-label="按判定级别筛选">
      <button
          v-for="l in LEVELS" :key="l"
          type="button"
          class="stat-card"
          :class="{ active: level === l }"
          :style="{ '--level-color': LEVEL_COLOR[l] }"
          :aria-pressed="level === l"
          @click="toggleLevel(l)"
      >
        <span class="stat-bar" aria-hidden="true" />
        <span class="stat-num">{{ stats[l] }}</span>
        <span class="stat-label">{{ LEVEL_LABEL[l] }}</span>
      </button>
    </div>

    <section class="issues-card surface-card" aria-label="校验问题明细">
      <!-- 筛选 -->
      <div class="filters">
        <div class="filter-lead">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M4 6h16M7 12h10M10 18h4" />
          </svg>
          <span>筛选条件</span>
          <em v-if="activeFilterCount">{{ activeFilterCount }}</em>
        </div>
        <el-select v-model="level" class="filter-select" aria-label="按级别筛选" style="width: 132px">
          <el-option label="全部级别" value="ALL" />
          <el-option v-for="l in LEVELS" :key="l" :label="LEVEL_LABEL[l]" :value="l" />
        </el-select>
        <el-select v-model="day" class="filter-select" aria-label="按位置筛选" style="width: 132px">
          <el-option v-for="o in dayOptions" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-select v-model="rule" class="filter-select filter-rule" aria-label="按规则筛选" style="width: 220px">
          <el-option
              v-for="r in ruleOptions" :key="r"
              :label="r === 'ALL' ? '全部规则' : `${r}${ruleLabel(r) ? ' ' + ruleLabel(r) : ''}`"
              :value="r"
          />
        </el-select>
        <el-checkbox v-model="hidePass" class="hide-pass">隐藏通过（PASS）</el-checkbox>
        <el-button class="reset-btn" :disabled="activeFilterCount === 0 && hidePass" @click="resetFilters">重置筛选</el-button>
      </div>

      <div class="issues-table">
        <el-table :data="filtered" size="default" :empty-text="emptyText">
          <el-table-column type="expand" width="42">
            <template #default="{ row }">
              <div class="detail">
                <div class="detail-block">
                  <div class="detail-title">
                    <span>判定证据</span>
                    <small>facts</small>
                  </div>
                  <div v-if="Object.keys(row.evidence ?? {}).length" class="fact-list">
                    <div v-for="(v, k) in row.evidence" :key="k" class="fact">
                      <span class="fact-key" :title="String(k)">{{ factLabel(String(k)) }}</span>
                      <span class="fact-val">{{ factValue(String(k), v) }}</span>
                    </div>
                  </div>
                  <p v-else class="muted">这条判定没有附加证据字段。</p>
                </div>
                <div class="detail-block advice-block">
                  <div class="detail-title">
                    <span>修正建议</span>
                  </div>
                  <p v-if="row.suggestion" class="suggestion-text">{{ row.suggestion }}</p>
                  <p v-else class="muted">无需修正，保持当前安排即可。</p>
                </div>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="级别" width="92">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[row.level as FindingLevel]" size="small" effect="dark">
                {{ LEVEL_LABEL[row.level as FindingLevel] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="规则" width="212">
            <template #default="{ row }">
              <span class="rule-cell">
                <b>{{ row.ruleCode }}</b>
                <span v-if="ruleLabel(row.ruleCode)" class="rule-name">{{ ruleLabel(row.ruleCode) }}</span>
              </span>
            </template>
          </el-table-column>
          <el-table-column label="位置" min-width="150">
            <template #default="{ row }">
              <span class="place-text">{{ placeOf(row) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="扣分" width="122">
            <template #default="{ row }">
              <span class="penalty-cell" :class="{ zero: !row.penalty }">{{ row.penalty }}</span>
              <el-tag v-if="row.capped" size="small" type="info">已封顶</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="104" align="right" fixed="right">
            <template #default="{ row }">
              <el-button
                  size="small"
                  :type="canLocate(row) ? 'primary' : 'default'"
                  plain
                  :disabled="!canLocate(row)"
                  @click="locate(row)"
              >定位</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <!-- 手机端用卡片替代宽表：证据与定位始终触手可及 -->
      <div class="mobile-issue-list">
        <div v-if="!filtered.length" class="mobile-empty">{{ emptyText }}</div>
        <article
            v-for="(f, idx) in filtered"
            :key="`m-${f.ruleCode}-${f.itemRef?.dayNo ?? 't'}-${f.itemRef?.orderNo ?? 't'}-${idx}`"
            class="mobile-issue"
        >
          <div class="mobile-issue-head">
            <el-tag :type="LEVEL_TAG[f.level as FindingLevel]" size="small" effect="dark">
              {{ LEVEL_LABEL[f.level as FindingLevel] }}
            </el-tag>
            <div class="mobile-rule">
              <b>{{ f.ruleCode }}</b>
              <span v-if="ruleLabel(f.ruleCode)">{{ ruleLabel(f.ruleCode) }}</span>
            </div>
          </div>
          <div class="mobile-issue-meta">
            <span>{{ placeOf(f) }}</span>
            <span class="mobile-penalty" :class="{ zero: !f.penalty }">扣分 {{ f.penalty }}<template v-if="f.capped"> · 已封顶</template></span>
          </div>
          <p v-if="f.suggestion" class="mobile-suggestion">{{ f.suggestion }}</p>
          <details class="mobile-details">
            <summary>查看判定证据与建议</summary>
            <div class="mobile-detail-body">
              <div v-if="Object.keys(f.evidence ?? {}).length" class="mobile-facts">
                <div v-for="(v, k) in f.evidence" :key="k" class="fact">
                  <span class="fact-key" :title="String(k)">{{ factLabel(String(k)) }}</span>
                  <span class="fact-val">{{ factValue(String(k), v) }}</span>
                </div>
              </div>
              <p v-else class="muted">这条判定没有附加证据字段。</p>
              <p class="mobile-detail-advice">
                <b>修正建议：</b>{{ f.suggestion || '无需修正，保持当前安排即可。' }}
              </p>
            </div>
          </details>
          <div class="mobile-actions">
            <el-button
                size="small"
                type="primary"
                plain
                round
                :disabled="!canLocate(f)"
                @click="locate(f)"
            >{{ canLocate(f) ? '在时间轴中定位' : '无可定位的项目' }}</el-button>
          </div>
        </article>
      </div>

      <div class="table-foot">
        <span>点击左侧箭头查看证据与修正建议；无具体项目的问题（行程级 / 日级）不能定位到单个地点。</span>
      </div>
    </section>
  </div>
</template>

<style scoped>
.step4 {
  width: 100%;
}

.result-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 8px 14px;
  color: var(--ink-500);
  font-size: 12px;
  background: rgba(255, 254, 251, 0.74);
  border: 1px solid var(--line);
  border-radius: 999px;
  white-space: nowrap;
}

.result-chip b {
  color: var(--brand-700);
  font-size: 20px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  line-height: 1;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 18px;
}

.stat-card {
  position: relative;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  min-width: 0;
  padding: 15px 16px 13px;
  overflow: hidden;
  color: var(--ink-700);
  text-align: left;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
  cursor: pointer;
  transition: border-color 0.18s ease, box-shadow 0.18s ease, transform 0.18s ease;
}

.stat-card:hover {
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
  transform: translateY(-1px);
}

.stat-card.active {
  border-color: var(--level-color);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--level-color) 16%, transparent), var(--shadow-sm);
}

.stat-bar {
  position: absolute;
  top: 0;
  right: 0;
  left: 0;
  height: 3px;
  background: var(--level-color);
  opacity: 0.85;
}

.stat-num {
  color: var(--ink-900);
  font-size: 27px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.03em;
  line-height: 1.15;
}

.stat-label {
  margin-top: 3px;
  color: var(--ink-500);
  font-size: 12.5px;
  font-weight: 600;
}

.stat-card.active .stat-num,
.stat-card.active .stat-label {
  color: var(--ink-900);
}

.surface-card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.issues-card {
  overflow: hidden;
}

.filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 9px;
  padding: 15px 18px;
  background: var(--surface-subtle);
  border-bottom: 1px solid var(--line-soft);
}

.filter-lead {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-right: 3px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}

.filter-lead svg {
  width: 15px;
  height: 15px;
  color: var(--brand-600);
}

.filter-lead em {
  display: grid;
  width: 17px;
  height: 17px;
  color: var(--brand-700);
  font-size: 10px;
  font-style: normal;
  background: var(--brand-100);
  border-radius: 50%;
  place-items: center;
}

.filter-select {
  flex: none;
}

.hide-pass {
  margin: 0 2px 0 3px;
}

.hide-pass :deep(.el-checkbox__label) {
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 600;
}

.reset-btn {
  margin-left: auto;
}

.issues-table {
  width: 100%;
  overflow-x: auto;
}

.issues-table :deep(.el-table) {
  border-radius: 0;
}

.issues-table :deep(.el-table th.el-table__cell) {
  border-radius: 0 !important;
}

.issues-table :deep(.el-table__body .el-table-fixed-column--right) {
  background: var(--surface) !important;
  box-shadow: -6px 0 12px -10px rgba(23, 39, 36, 0.25);
}

.issues-table :deep(.el-table__header .el-table-fixed-column--right) {
  background: var(--surface-subtle) !important;
}

.mobile-issue-list {
  display: none;
}

.mobile-empty {
  padding: 28px 16px;
  color: var(--ink-400);
  font-size: 12.5px;
  text-align: center;
}

.mobile-issue {
  padding: 14px 16px;
  border-bottom: 1px solid var(--line-soft);
}

.mobile-issue:last-child {
  border-bottom: 0;
}

.mobile-issue-head {
  display: flex;
  align-items: flex-start;
  gap: 9px;
}

.mobile-rule {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  gap: 1px;
}

.mobile-rule b {
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.mobile-rule span {
  color: var(--ink-500);
  font-size: 11.5px;
}

.mobile-issue-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 7px;
  color: var(--ink-500);
  font-size: 11.5px;
}

.mobile-penalty {
  color: var(--color-fail);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.mobile-penalty.zero {
  color: var(--ink-400);
  font-weight: 500;
}

.mobile-suggestion {
  padding: 8px 10px;
  margin: 9px 0 0;
  color: var(--ink-600);
  font-size: 12px;
  line-height: 1.65;
  background: var(--brand-50);
  border-radius: 8px;
}

.mobile-details {
  margin-top: 8px;
  border: 1px solid var(--line-soft);
  border-radius: 9px;
}

.mobile-details summary {
  padding: 9px 10px;
  color: var(--brand-700);
  font-size: 12px;
  font-weight: 650;
  cursor: pointer;
  list-style: none;
}

.mobile-details summary::-webkit-details-marker {
  display: none;
}

.mobile-details summary::after {
  float: right;
  color: var(--ink-400);
  content: '＋';
}

.mobile-details[open] summary::after {
  content: '－';
}

.mobile-detail-body {
  padding: 0 10px 10px;
  font-size: 12px;
  line-height: 1.65;
}

.mobile-facts {
  padding: 8px 9px;
  background: var(--surface-subtle);
  border-radius: 7px;
}

.mobile-detail-advice {
  margin: 8px 0 0;
  color: var(--ink-600);
}

.mobile-detail-advice b {
  color: var(--accent-700);
  font-weight: 700;
}

.mobile-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 9px;
}

.mobile-actions :deep(.el-button) {
  margin: 0;
}

.rule-cell {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.rule-cell b {
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.rule-name {
  color: var(--ink-400);
  font-size: 11.5px;
}

.place-text {
  color: var(--ink-600);
}

.penalty-cell {
  margin-right: 6px;
  color: var(--color-fail);
  font-weight: 750;
  font-variant-numeric: tabular-nums;
}

.penalty-cell.zero {
  color: var(--ink-400);
  font-weight: 500;
}

.detail {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(0, 0.85fr);
  gap: 24px;
  padding: 8px 18px 14px 46px;
}

.detail-title {
  display: flex;
  align-items: baseline;
  gap: 7px;
  margin-bottom: 8px;
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.detail-title small {
  color: var(--ink-400);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.05em;
  text-transform: uppercase;
}

.fact-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 10px 12px;
  background: var(--surface);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
}

.fact {
  display: grid;
  grid-template-columns: 132px minmax(0, 1fr);
  gap: 10px;
  font-size: 12.5px;
  line-height: 1.6;
}

.fact-key {
  color: var(--ink-400);
  overflow-wrap: anywhere;
}

.fact-val {
  color: var(--ink-700);
  word-break: break-word;
}

.advice-block {
  padding: 12px 14px;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: var(--radius-md);
}

.advice-block .detail-title {
  margin-bottom: 5px;
  color: var(--brand-700);
}

.suggestion-text {
  margin: 0;
  color: var(--ink-700);
  font-size: 12.5px;
  line-height: 1.7;
}

.muted {
  color: var(--ink-400);
}

.table-foot {
  padding: 11px 18px 13px;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.55;
  background: var(--surface-subtle);
  border-top: 1px solid var(--line-soft);
}

@media (max-width: 860px) {
  .stat-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .filters {
    padding: 13px 14px;
  }

  .reset-btn {
    margin-left: 0;
  }

  .issues-table :deep(.el-table) {
    min-width: 840px;
  }

  .detail {
    grid-template-columns: minmax(0, 1fr);
    gap: 14px;
    padding-left: 18px;
  }
}

@media (max-width: 560px) {
  .result-chip {
    display: none;
  }

  .stat-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }

  .stat-card {
    padding: 11px 11px 10px;
  }

  .stat-num {
    font-size: 24px;
  }

  .filter-lead {
    flex-basis: 100%;
    margin-bottom: 2px;
  }

  .filter-select {
    flex: 1 1 calc(50% - 5px);
    width: calc(50% - 5px) !important;
  }

  .filter-rule {
    flex-basis: 100%;
    width: 100% !important;
  }

  .hide-pass {
    flex: 1;
  }

  .fact {
    grid-template-columns: 108px minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .issues-table,
  .table-foot {
    display: none;
  }

  .mobile-issue-list {
    display: block;
  }
}
</style>
