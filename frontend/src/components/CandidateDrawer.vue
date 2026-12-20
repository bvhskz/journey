<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { components } from '@/api/types.gen'
import { updateTripItems } from '@/api/validation'
import { generateCandidates } from '@/api/generation'

type TripDto = components['schemas']['TripDto']
type PreferencesOverride = components['schemas']['PreferencesOverride']
type TripDayInput = components['schemas']['TripDayInput']
type TripItemInput = components['schemas']['TripItemInput']

const props = defineProps<{
  open: boolean
  tripId: number
  days: number
  preferences?: PreferencesOverride | null
}>()

const emit = defineEmits<{
  'update:open': [boolean]
  saved: [TripDto]
}>()

interface Row {
  key: string
  dayNo: number
  name: string
  cityHint: string | null
  checked: boolean
}

const rows = ref<Row[]>([])
const loading = ref(false)
const saving = ref(false)
const degraded = ref(false)
let seq = 0

// 按天分组；组内顺序 = rows 数组内的顺序，移位只动数组不重排显式 orderNo
const grouped = computed(() => {
  const map = new Map<number, Row[]>()
  for (const r of rows.value) {
    const list = map.get(r.dayNo) ?? []
    list.push(r)
    map.set(r.dayNo, list)
  }
  return [...map.entries()]
      .sort((a, b) => a[0] - b[0])
      .map(([dayNo, list]) => ({ dayNo, list }))
})

const dayOptions = computed(() =>
    Array.from({ length: Math.max(1, props.days) }, (_, i) => i + 1),
)

const pickedCount = computed(() =>
    rows.value.filter(r => r.checked).length,
)

const paceLabels: Record<string, string> = { EASY: '轻松', STANDARD: '标准', COMPACT: '紧凑' }
const prefSummary = computed(() => {
  const p = props.preferences
  if (!p) return ''
  const parts: string[] = []
  if (p.pace) parts.push(paceLabels[p.pace] ?? p.pace)
  if (p.budgetMin != null && p.budgetMax != null) parts.push(`人均 ${p.budgetMin}–${p.budgetMax} 元/天`)
  if (p.tags?.length) parts.push(`偏好：${p.tags.join('、')}`)
  return parts.join(' · ')
})

async function load() {
  loading.value = true
  try {
    const resp = await generateCandidates(props.tripId,props.preferences ?? null)
    degraded.value = resp.degraded
    // 只取契约字段：durationMin / environment / startTime 等模型越权输出在这里丢弃
    rows.value = resp.candidates.map(c => ({
      key: `cand-${++seq}`,
      dayNo: c.dayNo,
      name: c.name,
      cityHint: c.cityHint ?? null,
      checked: true,
    }))
  }catch {
    //3.8 真实生成失败时 http.ts 已 toast，这里保证不再冒出未处理rejection
    rows. value = []
  } finally {
    loading.value = false
  }
}

// 打开时按需生成一次；关闭再打开保留用户已做的编辑
watch(
    () => props.open,
    v => {
      if (v && !rows.value.length) void load()
    },
)

// 上限只统计勾选项：取消行不占名额，也不会被提交
function dayCount(dayNo: number) {
  return rows.value.filter(r => r.dayNo === dayNo && r.checked).length
}

function addRow(dayNo: number) {
  if (dayCount(dayNo) >= 10) {
    ElMessage.warning(`Day ${dayNo} 每天最多 10 项`)
    return
  }
  rows.value.push({ key: `new-${++seq}`, dayNo, name: '', cityHint: null, checked: true })
}

function removeRow(row: Row) {
  const i = rows.value.indexOf(row)
  if (i >= 0) rows.value.splice(i, 1)
}

function move(row: Row, delta: 1 | -1) {
  const list = grouped.value.find(g => g.dayNo === row.dayNo)?.list ?? []
  const at = list.indexOf(row)
  const target = at + delta
  if (at < 0 || target < 0 || target >= list.length) return
  const from = rows.value.indexOf(row)
  const to = rows.value.indexOf(list[target])
  if (from < 0 || to < 0) return
  const [moved] = rows.value.splice(from, 1)
  rows.value.splice(to, 0, moved)
}

function moveToDay(row: Row, dayNo: number) {
  if (row.dayNo === dayNo) return
  if (dayCount(dayNo) >= 10) {
    ElMessage.warning(`Day ${dayNo} 每天最多 10 项`)
    return
  }
  row.dayNo = dayNo
}

function setOpen(v:boolean){
  emit('update:open',v)
}

function setRowDay(row:Row,v:number){
  moveToDay(row, v)
}

// 只写契约允许的字段，进入 PUT /items；越权字段一律不进 payload
function buildReq(): {days: TripDayInput[]; items: TripItemInput[] } {
   const picked = grouped.value.flatMap(g =>g.list.filter(r => r.checked))
   const total =Math.max(1, props.days)
   const days: TripDayInput[] = Array.from({ length:total},(_,i)=>({dayNo:i+1}))
   const items: TripItemInput[] = []
   for (let dayNo = 1; dayNo <= total; dayNo++){
     picked
         .filter(r => r.dayNo === dayNo)
         .forEach((r,i)=>{
           items.push({dayNo,orderNo:i+1,poiName:r.name.trim()})
         })
   }
   return {days,items}
}

async function onConfirm() {
  if (!props.tripId) {
    ElMessage.warning('请先创建行程')
    return
  }
  const picked = rows.value.filter(r => r.checked)
  if (!picked.length) {
    ElMessage.warning('请至少保留一个候选')
    return
  }
  if (picked.some(r => !r.name.trim())) {
    ElMessage.warning('存在空名称的候选，请填写或删除')
    return
  }
  for ( const g of grouped. value ) { const n = g. list . filter ( r => r. checked ). length
    if (n > 10 ) {
      ElMessage . warning ( `Day ${g.dayNo} 超过 10 项` )
    return
    }
  }

  saving.value = true
  try {
    const trip = await updateTripItems(props.tripId, { ...buildReq(), lock: true })
    ElMessage.success('候选已写入行程')
    emit('saved', trip)
  } catch {
    // http.ts 已 toast
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-drawer
      :model-value="open"
      title="AI 生成候选"
      size="600px"
      class="cand-drawer"
      @update:model-value="setOpen"
  >
    <template #header>
      <div class="cand-drawer-head">
        <span class="cand-eyebrow">AI 行程候选</span>
        <h2>AI 生成候选</h2>
        <p>逐项确认想保留的地点，也可以调整顺序或更换所属天。</p>
      </div>
    </template>

    <div v-loading="loading" class="cand-body">
      <div v-if="prefSummary" class="cand-pref">
        <span class="cand-pref-label">本次生成偏好：</span>{{ prefSummary }}
      </div>
      <div v-else class="cand-pref muted">
        未设置节奏/预算/偏好标签；可在步骤 1 的「偏好标签」或「补充偏好」填写后重新生成
      </div>
      <div class="cand-tip">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 10.5v5M12 7.5v.1" />
        </svg>
        <span>AI 候选尚未校验，请确认是真实景点；写入行程后会在步骤 2/3 校验 POI 真实性、开放时间与通勤。</span>
      </div>
      <el-alert
          v-if="degraded"
          type="warning"
          :closable="false"
          show-icon
          title="模型不可用，已使用模板候选"
          description="可以继续编辑并确认，不影响后续流程"
          style="margin-bottom: 12px"
      />

      <div v-if="!loading && !rows.length" class="cand-empty">
        <span class="cand-empty-icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 7.5h16M4 12h16M4 16.5h10" />
          </svg>
        </span>
        <strong>还没有生成出候选</strong>
        <p>可以调整偏好后，点击下方「重新生成」再试一次。</p>
      </div>

      <div v-for="g in grouped" :key="g.dayNo" class="day-group">
        <div class="day-head">
          <span class="day-pill">Day {{ g.dayNo }}</span>
          <span class="sub">{{ g.list.length }}/10</span>
          <span class="day-head-line" aria-hidden="true" />
          <el-button link type="primary" size="small" class="add-btn" @click="addRow(g.dayNo)">＋ 添加一项</el-button>
        </div>

        <div v-for="(row, idx) in g.list" :key="row.key" class="cand-row">
          <el-checkbox v-model="row.checked" class="cand-check" :aria-label="`保留 ${row.name || '这一项'}`" />
          <div class="cand-main">
            <el-input v-model="row.name" size="default" placeholder="行程项名称" class="cand-name" />
            <div class="cand-sub">
              <el-tag v-if="row.cityHint" size="small" type="info">{{ row.cityHint }}</el-tag>
              <span v-else class="cand-sub-empty">来自 AI 候选</span>
              <div class="cand-ops">
                <button
                  type="button"
                  class="move-btn"
                  :disabled="idx === 0"
                  title="上移"
                  aria-label="上移这一项"
                  @click="move(row, -1)"
                >↑</button>
                <button
                  type="button"
                  class="move-btn"
                  :disabled="idx === g.list.length - 1"
                  title="下移"
                  aria-label="下移这一项"
                  @click="move(row, 1)"
                >↓</button>
                <el-select
                    :model-value="row.dayNo"
                    size="small"
                    class="day-select"
                    style="width: 86px"
                    @change="setRowDay(row, $event)"
                >
                  <el-option v-for="d in dayOptions" :key="d" :label="`Day ${d}`" :value="d" />
                </el-select>
                <el-button link type="danger" size="small" @click="removeRow(row)">删除</el-button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="cand-foot">
        <span class="cand-picked"><b>{{ pickedCount }}</b> 项已选择</span>
        <div class="cand-foot-actions">
          <el-button :loading="loading" @click="load">重新生成</el-button>
          <el-button type="primary" :loading="saving" @click="onConfirm">确认并写入行程</el-button>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
.cand-drawer-head { min-width: 0; }
.cand-eyebrow {
  color: var(--brand-600);
  font-size: 11px;
  font-weight: 800;
  letter-spacing: 0.12em;
}
.cand-drawer-head h2 {
  margin: 3px 0 3px;
  color: var(--ink-900);
  font-size: 20px;
  font-weight: 800;
  letter-spacing: -0.02em;
  line-height: 1.35;
}
.cand-drawer-head p {
  margin: 0;
  color: var(--ink-500);
  font-size: 12.5px;
  font-weight: 400;
  line-height: 1.55;
}
.cand-body { min-height: 240px; }
.cand-pref {
  padding: 10px 12px;
  margin-bottom: 12px;
  color: var(--ink-700);
  font-size: 12.5px;
  line-height: 1.6;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: var(--radius-md);
}
.cand-pref-label { color: var(--brand-700); font-weight: 700; }
.cand-pref.muted { color: var(--accent-700); background: var(--accent-50); border-color: var(--accent-100); }
.cand-tip {
  display: flex;
  align-items: flex-start;
  gap: 7px;
  margin: 0 0 16px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 1.65;
}
.cand-tip svg { width: 16px; height: 16px; flex: 0 0 16px; margin-top: 2px; color: var(--brand-600); }
.cand-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 36px 16px;
  color: var(--ink-500);
  text-align: center;
  background: var(--surface-subtle);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-md);
}
.cand-empty-icon {
  display: grid;
  width: 44px;
  height: 44px;
  margin-bottom: 10px;
  color: var(--brand-600);
  background: var(--brand-50);
  border-radius: 13px;
  place-items: center;
}
.cand-empty-icon svg { width: 23px; height: 23px; }
.cand-empty strong { color: var(--ink-800); font-size: 13.5px; }
.cand-empty p { margin: 3px 0 0; color: var(--ink-400); font-size: 12px; }
.day-group {
  margin-bottom: 18px;
  padding: 12px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
}
.day-head { display: flex; align-items: center; gap: 8px; padding: 1px 2px 10px; }
.day-pill {
  padding: 4px 10px;
  color: var(--brand-700);
  font-size: 12px;
  font-weight: 800;
  background: var(--brand-50);
  border-radius: 999px;
}
.day-head .sub { color: var(--ink-400); font-size: 11.5px; }
.day-head-line { flex: 1; height: 1px; margin: 0 2px; background: var(--line); }
.add-btn { margin: 0 !important; font-size: 12px; }
.cand-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px;
  margin-top: 8px;
  background: var(--surface);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-xs);
}
.cand-check { height: 36px; margin-right: 0; }
.cand-main { flex: 1; min-width: 0; }
.cand-name { width: 100%; }
.cand-sub {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 8px;
  margin-top: 7px;
}
.cand-sub-empty { color: var(--ink-400); font-size: 11px; }
.cand-ops { display: flex; align-items: center; gap: 2px; margin-left: auto; }
.move-btn {
  display: grid;
  width: 28px;
  height: 28px;
  padding: 0;
  color: var(--ink-500);
  font-size: 14px;
  line-height: 1;
  background: transparent;
  border: 1px solid transparent;
  border-radius: 8px;
  cursor: pointer;
  place-items: center;
  transition: color 0.18s ease, background 0.18s ease, border-color 0.18s ease;
}
.move-btn:hover:not(:disabled) { color: var(--brand-700); background: var(--brand-50); border-color: var(--brand-100); }
.move-btn:disabled { color: var(--ink-300); cursor: not-allowed; opacity: 0.55; }
.day-select { margin: 0 4px; }
.cand-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.cand-picked { color: var(--ink-500); font-size: 12px; white-space: nowrap; }
.cand-picked b { color: var(--brand-700); font-size: 15px; }
.cand-foot-actions { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; }
.cand-foot-actions :deep(.el-button) { margin: 0; }

@media (max-width: 560px) {
  .cand-foot { flex-direction: column; align-items: stretch; }
  .cand-foot-actions { justify-content: stretch; }
  .cand-foot-actions :deep(.el-button) { flex: 1; }
  .cand-row { padding: 8px; }
  .cand-ops { width: 100%; margin-top: 2px; }
}
</style>
