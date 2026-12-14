<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useTripStore } from '@/store/trip'
import { LEVEL_LABEL, LEVEL_TAG } from '@/constants'
import type { Finding, FindingLevel } from '@/constants'
import {
  ACTION_LABEL, DEMO_BASE_REPORT, actionResult, advancePhase, buildLedger,
  buildTop3, repairOutcomeByScenario, targetLabel,
} from '@/demo/phase4Mock'
import type { RepairPhase } from '@/demo/phase4Mock'
import type { components } from '@/api/types.gen'
type Report = components['schemas']['Report']

const router = useRouter()
const { state, ensureReport } = useTripStore()

// mock 模式显式标识（评审 P2-2/P2-5）：无真实报告时进入演示模式，不掩盖真实错误
const demoMode = ref(false)
const loadError = ref<string | null>(null)

const realReport = computed<Report | null>(() => state.report)
const demoReport = ref<Report | null>(null)
const baseReport = computed<Report | null>(() => realReport.value ?? demoReport.value)

onMounted(async () => {
  if (!state.tripId) {
    demoMode.value = true
    demoReport.value = DEMO_BASE_REPORT
    return
  }
  const ok = await ensureReport()
  if (!ok) {
    // 真实报告缺失：明确空态，不自动掩盖为示例（评审 P2-5）
    loadError.value = '暂无报告：请先在步骤 2 完成校验，或在步骤 1 创建行程'
    demoMode.value = true
    demoReport.value = null
  }
})

function loadDemo() {
  demoReport.value = DEMO_BASE_REPORT
  loadError.value = null
}

// ---------------------------------------------------------------- 数据源统一：base = 未修正，fixed = 修正后（评审 P1-1）

const repairedReport = ref<Report | null>(null)
const compareVersion = ref<'base' | 'fixed'>('base')
const displayReport = computed<Report | null>(() => {
  if (compareVersion.value === 'fixed' && repairedReport.value) return repairedReport.value
  return baseReport.value
})

const ledger = computed(() => buildLedger(displayReport.value?.findings ?? []))
const score = computed(() => displayReport.value?.score ?? null)
const runStatus = computed(() => displayReport.value?.status ?? null)
const scoreNull = computed(() => displayReport.value != null && score.value == null && runStatus.value == null)
const iterations = computed(() => displayReport.value?.iterations ?? 0)

// ---------------------------------------------------------------- Top3（同源 displayReport）

const top3 = computed(() => buildTop3(ledger.value))
const maxPenalty = computed(() => Math.max(1, ...top3.value.map(r => r.penalty)))

function goStep4ByRule(ruleCode: string) {
  router.push({ path: '/workspace/step4', query: { rule: ruleCode } })
}

// ---------------------------------------------------------------- 扣分账本

const showLedger = ref(true)
function placeOf(f: Finding) {
  if (!f.itemRef) return '行程级'
  if (f.itemRef.orderNo === 0) return `第 ${f.itemRef.dayNo} 天 · 日级`
  return `第 ${f.itemRef.dayNo} 天 · 第 ${f.itemRef.orderNo} 项`
}
function goStep4ByRow(f: Finding) {
  router.push({
    path: '/workspace/step4',
    query: { rule: f.ruleCode, ...(f.itemRef ? { day: String(f.itemRef.dayNo) } : { day: 'TRIP' }) },
  })
}

// ---------------------------------------------------------------- 一键修正（确定性 mock，评审 P1-3）

const repairPhase = ref<RepairPhase>('IDLE')
const scenario = ref<'CONVERGED' | 'NOT_CONVERGED' | 'FAILED'>('CONVERGED')
const trace = computed(() =>
  (compareVersion.value === 'fixed' && repairedReport.value) ? repairedReport.value.repairTrace ?? [] : [])
let timer: ReturnType<typeof setTimeout> | null = null

// 有效状态：修正完成看修复后报告；未修正看 base
const effectiveStatus = computed(() => {
  if (repairedReport.value) return repairedReport.value.status
  return baseReport.value?.status ?? null
})

// NOT_CONVERGED 后允许重新修正（换场景重试），CONVERGED 才禁用
const canRepair = computed(() =>
  baseReport.value != null
  && (repairPhase.value === 'IDLE' || repairPhase.value === 'NOT_CONVERGED')
  && effectiveStatus.value !== 'CONVERGED')

const repairButtonText = computed(() => {
  if (repairPhase.value === 'QUEUED') return '排队中…'
  if (repairPhase.value === 'RUNNING') return '修正中…'
  if (effectiveStatus.value === 'CONVERGED') return '已收敛 · 无剩余 fail'
  if (repairPhase.value === 'NOT_CONVERGED') return '未收敛 · 重新修正'
  return '一键修正'
})

function startRepair() {
  if (!baseReport.value) return
  // 未收敛后重新修正：回到 QUEUED 继续流转
  if (repairPhase.value === 'NOT_CONVERGED') {
    repairedReport.value = null
    compareVersion.value = 'base'
    repairPhase.value = 'IDLE'
  }
  repairPhase.value = advancePhase(repairPhase.value)
  tick()
}
function tick() {
  timer = setTimeout(() => {
    repairPhase.value = advancePhase(repairPhase.value)
    if (repairPhase.value === 'RUNNING') {
      const outcome = repairOutcomeByScenario(scenario.value)
      if (outcome.report) {
        repairedReport.value = outcome.report
        compareVersion.value = 'fixed'
        // 未收敛场景 phase 落 NOT_CONVERGED（持久提示可达），收敛/其余落 DONE
        repairPhase.value = outcome.report.status === 'NOT_CONVERGED' ? 'NOT_CONVERGED' : 'DONE'
        if (outcome.report.status === 'NOT_CONVERGED') {
          ElMessage.warning('3 轮迭代未收敛，请人工调整剩余 fail 项')
        } else {
          ElMessage.success(`修正完成：${baseReport.value?.score} → ${outcome.report.score} 分`)
        }
      } else {
        repairPhase.value = 'FAILED'
        ElMessage.error(`修正任务失败（错误码 ${outcome.error}），可点击重试`)
      }
    } else {
      tick()
    }
  }, 1000)
}
function retryRepair() {
  repairedReport.value = null
  repairPhase.value = 'IDLE'
  startRepair()
}

// 4.7 接线点（届时替换 startRepair/tick 与 repairOutcomeByScenario）：
// POST /api/trips/{id}/repair → 轮询 GET /api/validation-jobs/{jobId}（REPAIR 类型）
// → 终态后 GET /api/trips/{id}/report?runId=<新 run> 刷新报告

// ---------------------------------------------------------------- 前后对比

function switchVersion(v: 'base' | 'fixed') {
  if (v === 'fixed' && !repairedReport.value) return
  compareVersion.value = v
}

// ---------------------------------------------------------------- 恢复演示

function resetDemo() {
  if (timer) { clearTimeout(timer); timer = null }
  repairPhase.value = 'IDLE'
  repairedReport.value = null
  compareVersion.value = 'base'
  scenario.value = 'CONVERGED'
  demoReport.value = state.tripId ? null : DEMO_BASE_REPORT
  loadError.value = null
  ElMessage.success('步骤 5 mock 状态已重置')
}

onBeforeUnmount(() => { if (timer) clearTimeout(timer) })

function setScenario(v: 'CONVERGED' | 'NOT_CONVERGED' | 'FAILED') {
  scenario.value = v
}

defineExpose({ setScenario, switchVersion })
</script>

<template>
  <div class="step5">
    <div class="panel-head">
      <h1>评分与修正 <el-tag v-if="demoMode" size="small" type="warning">演示模式（mock）</el-tag></h1>
      <p>score = round(clamp(100 − ΣcappedPenalty, 0, 100))；封顶：同一规则同一天最多计 2 次，trip 级规则最多 1 次；第 3 条起仅展示不扣分；unknown / N-A 不扣</p>
    </div>

    <!-- 无报告/未校验空态（评审 P2-2） -->
    <div v-if="!baseReport" class="section empty-state">
      <p>{{ loadError ?? '暂无报告：请先完成校验' }}</p>
      <el-button type="primary" @click="loadDemo">载入演示报告（mock）</el-button>
    </div>

    <template v-else>
      <!-- 评分卡：统一绑定 displayReport -->
      <div class="score-card">
        <div class="score-num">
          <template v-if="scoreNull">待评分</template>
          <template v-else>{{ score ?? '—' }}<span class="score-denom">/100</span></template>
        </div>
        <div class="score-side">
          <el-tag v-if="runStatus === 'CONVERGED'" type="success" effect="dark">已收敛 CONVERGED</el-tag>
          <el-tag v-else-if="runStatus === 'NOT_CONVERGED'" type="danger" effect="dark">未收敛 NOT_CONVERGED</el-tag>
          <el-tag v-else type="info">—</el-tag>
          <div class="muted">迭代次数：{{ iterations }}</div>
        </div>
      </div>

      <!-- 主要扣分 Top3：同源 displayReport -->
      <div class="section">
        <h2>主要扣分 Top3</h2>
        <div v-if="top3.length === 0" class="empty">满分 🎉 无实际扣分项</div>
        <div
          v-for="row in top3" :key="row.ruleCode"
          class="top3-row" @click="goStep4ByRule(row.ruleCode)"
        >
          <span class="top3-rule">{{ row.ruleCode }}</span>
          <div class="top3-bar-wrap">
            <div class="top3-bar" :style="{ width: `${(row.penalty / maxPenalty) * 100}%` }" />
          </div>
          <span class="top3-penalty">-{{ row.penalty }}（{{ row.count }} 次）</span>
        </div>
        <div class="muted small">点击横条跳转步骤 4 并按该规则筛选</div>
      </div>

      <!-- 扣分账本 -->
      <div class="section">
        <div class="section-head">
          <h2>扣分账本</h2>
          <el-button size="small" @click="showLedger = !showLedger">{{ showLedger ? '收起' : '展开' }}</el-button>
        </div>
        <el-table
          v-if="showLedger" :data="ledger" size="small" empty-text="账本为空：无扣分项"
          @row-click="goStep4ByRow"
        >
          <el-table-column label="级别" width="90">
            <template #default="{ row }">
              <el-tag :type="LEVEL_TAG[row.entry.level as FindingLevel]" size="small" effect="dark">
                {{ LEVEL_LABEL[row.entry.level as FindingLevel] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="entry.ruleCode" label="规则" width="120" />
          <el-table-column label="位置" min-width="160">
            <template #default="{ row }">{{ placeOf(row.entry) }}</template>
          </el-table-column>
          <el-table-column label="原始 penalty" width="110">
            <template #default="{ row }">{{ row.entry.penalty ?? 0 }}</template>
          </el-table-column>
          <el-table-column label="封顶" width="110">
            <template #default="{ row }">
              <el-tag v-if="row.capped" size="small" type="info">同日封顶</el-tag>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="实际扣分" width="100">
            <template #default="{ row }">{{ row.actualPenalty }}</template>
          </el-table-column>
        </el-table>
        <div class="muted small">账本逐条对应步骤 4 的 findings，点击行可追溯筛选</div>
      </div>

      <!-- 一键修正：确定性场景下拉（演示可复现） -->
      <div class="section repair-section">
        <h2>一键修正（mock）</h2>
        <div class="repair-row">
          <el-button
            type="primary" size="large"
            :disabled="!canRepair"
            :loading="repairPhase === 'QUEUED' || repairPhase === 'RUNNING'"
            @click="startRepair"
          >{{ repairButtonText }}</el-button>
          <el-radio-group
            v-if="repairPhase === 'IDLE' || repairPhase === 'NOT_CONVERGED'" :model-value="scenario" size="small"
            @update:model-value="setScenario($event as 'CONVERGED' | 'NOT_CONVERGED' | 'FAILED')"
          >
            <el-radio-button value="CONVERGED">收敛</el-radio-button>
            <el-radio-button value="NOT_CONVERGED">未收敛</el-radio-button>
            <el-radio-button value="FAILED">失败</el-radio-button>
          </el-radio-group>
          <el-button v-if="repairPhase === 'FAILED'" @click="retryRepair">重试</el-button>
          <span v-if="repairPhase === 'NOT_CONVERGED'" class="warn-text">3 轮迭代未收敛，请人工调整剩余 fail 项</span>
          <span v-if="repairPhase === 'FAILED'" class="fail-text">任务失败（错误码 AMAP_TIMEOUT）</span>
        </div>
      </div>

      <!-- 前后对比 -->
      <div class="section" v-if="repairedReport">
        <div class="section-head">
          <h2>修正前后对比</h2>
          <el-radio-group :model-value="compareVersion" @update:model-value="switchVersion($event as 'base' | 'fixed')">
            <el-radio-button value="base">修正前（v1）</el-radio-button>
            <el-radio-button value="fixed">修正后版本（v2）</el-radio-button>
          </el-radio-group>
        </div>
        <div class="compare-grid">
          <div class="compare-item"><span class="muted">score</span><b>{{ baseReport?.score }} → {{ repairedReport.score }}</b></div>
          <div class="compare-item"><span class="muted">剩余 fail</span><b>{{ baseReport?.findings.filter(f => f.level === 'FAIL').length ?? 0 }} → {{ repairedReport.findings.filter(f => f.level === 'FAIL').length }}</b></div>
          <div class="compare-item"><span class="muted">+分</span><b class="plus">+{{ (repairedReport.score ?? 0) - (baseReport?.score ?? 0) }}</b></div>
          <div class="compare-item"><span class="muted">状态</span><b>{{ repairedReport.status === 'CONVERGED' ? '已收敛' : '未收敛' }}</b></div>
        </div>
      </div>

      <!-- 迭代轨迹：仅修正后版本展示 -->
      <div class="section">
        <h2>迭代轨迹</h2>
        <div v-if="trace.length === 0" class="empty">本次校验未执行自动修正（未触发一键修正或无可用动作）</div>
        <el-table v-else :data="trace" size="small">
          <el-table-column prop="iteration" label="迭代" width="60" />
          <el-table-column label="动作" min-width="150">
            <template #default="{ row }">
              {{ ACTION_LABEL[row.actionCode as keyof typeof ACTION_LABEL] }}
              <el-tag v-if="actionResult(row) === '建议'" size="small" type="warning">建议</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="目标" width="150">
            <template #default="{ row }">{{ targetLabel(row) }}</template>
          </el-table-column>
          <el-table-column label="fail 数" width="90">
            <template #default="{ row }">{{ row.failCountBefore }} → {{ row.failCountAfter }}</template>
          </el-table-column>
          <el-table-column label="未封顶惩罚和" width="110">
            <template #default="{ row }">{{ row.weightedPenaltyBefore }} → {{ row.weightedPenaltyAfter }}</template>
          </el-table-column>
          <el-table-column label="score" width="80">
            <template #default="{ row }">{{ row.scoreBefore }} → {{ row.scoreAfter }}</template>
          </el-table-column>
          <el-table-column label="结果" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="actionResult(row) === '接受' ? 'success' : actionResult(row) === '回滚' ? 'danger' : 'warning'">
                {{ actionResult(row) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="reason" label="说明" min-width="200" show-overflow-tooltip />
        </el-table>
        <div class="muted small">脚注：stateHash 重复检测防重放；迭代上限 3 次；接受采用字典序比较（fail 数 → 未封顶惩罚和 → score）</div>
      </div>

      <!-- 恢复演示 -->
      <div class="section">
        <el-button @click="resetDemo">恢复演示（重置 mock 状态）</el-button>
        <span class="muted small"> 仅重置步骤 5 的 mock 状态，不触碰真实接口与 store 数据</span>
      </div>
    </template>
  </div>
</template>

<style scoped>
.step5 { max-width: 1100px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 16px; }
.score-card { display: flex; align-items: center; gap: 20px; background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 18px 24px; margin-bottom: 20px; }
.score-num { font-size: 44px; font-weight: 700; color: #303133; }
.score-denom { font-size: 18px; color: #909399; margin-left: 4px; }
.score-side { display: flex; flex-direction: column; gap: 6px; }
.section { background: #fff; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 8px; padding: 16px 20px; margin-bottom: 16px; }
.section h2 { font-size: 16px; margin: 0 0 12px; }
.section-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px; }
.section-head h2 { margin: 0; }
.empty-state { text-align: center; padding: 32px; }
.top3-row { display: flex; align-items: center; gap: 12px; padding: 8px 0; cursor: pointer; }
.top3-row:hover .top3-rule { color: #409eff; }
.top3-rule { width: 60px; font-weight: 600; }
.top3-bar-wrap { flex: 1; background: #f0f2f5; border-radius: 4px; height: 16px; overflow: hidden; }
.top3-bar { height: 100%; background: linear-gradient(90deg, #f56c6c, #e6a23c); border-radius: 4px; transition: width .3s; }
.top3-penalty { width: 110px; text-align: right; font-size: 13px; color: #606266; }
.repair-row { display: flex; align-items: center; gap: 14px; flex-wrap: wrap; }
.warn-text { color: #e6a23c; font-size: 13px; }
.fail-text { color: #f56c6c; font-size: 13px; }
.compare-grid { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; }
.compare-item { background: #f8f9fb; border-radius: 6px; padding: 10px 14px; display: flex; flex-direction: column; gap: 4px; font-size: 14px; }
.compare-item .plus { color: #67c23a; }
.empty { color: #909399; font-size: 13px; padding: 12px 0; }
.muted { color: #909399; }
.small { font-size: 12px; margin-top: 8px; }
@media (max-width: 1366px) { .compare-grid { grid-template-columns: repeat(2, 1fr); } }
</style>
