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
  if (level.value !== 'ALL' && f.level !== level.value) return false
  if (rule.value !== 'ALL' && f.ruleCode !== rule.value) return false
  if (day.value === 'TRIP' && f.itemRef) return false
  if (day.value !== 'ALL' && day.value !== 'TRIP') {
    if (String(f.itemRef?.dayNo ?? '') !== day.value) return false
  }
  return true
}))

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
      <el-select v-model="rule" style="width: 200px">
        <el-option v-for="r in ruleOptions" :key="r" :label="r === 'ALL' ? '全部规则' : r" :value="r" />
      </el-select>
      <el-button @click="level = 'ALL'; day = 'ALL'; rule = 'ALL'">重置</el-button>
    </div>

    <el-table :data="filtered" size="default" empty-text="未发现问题">
      <el-table-column type="expand">
        <template #default="{ row }">
          <div class="detail">
            <div class="detail-block">
              <b>判定证据 facts</b>
              <div v-for="(v, k) in row.evidence" :key="k" class="fact">
                <span class="fact-key">{{ k }}</span>
                <span>{{ fmt(v) }}</span>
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
      <el-table-column prop="ruleCode" label="规则" width="170" />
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
.filters { display: flex; gap: 10px; margin-bottom: 16px; }
.detail { padding: 8px 16px; display: grid; grid-template-columns: 1fr 1fr; gap: 20px; }
.detail-block b { display: block; margin-bottom: 6px; color: #303133; }
.fact { display: flex; gap: 8px; font-size: 13px; line-height: 1.8; }
.fact-key { color: #909399; min-width: 140px; }
.muted { color: #909399; }
</style>