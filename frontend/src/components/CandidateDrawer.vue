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
      size="560px"
      @update:model-value="setOpen"
  >
    <div v-loading="loading" class="cand-body">
      <div v-if="prefSummary" class="cand-pref">本次生成偏好：{{ prefSummary }}</div>
      <div v-else class="cand-pref muted">
        未设置节奏/预算/偏好标签；可在步骤 1 的「偏好标签」或「补充偏好」填写后重新生成
      </div>
      <div class="cand-tip">
        提示：AI 候选尚未校验，请确认是真实景点；写入行程后会在步骤 2/3 校验 POI 真实性、开放时间与通勤。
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
        暂无候选，请点击下方按钮重新生成
      </div>

      <div v-for="g in grouped" :key="g.dayNo" class="day-group">
        <div class="day-head">
          <b>Day {{ g.dayNo }}</b>
          <span class="sub">{{ g.list.length }}/10</span>
          <el-button link type="primary" size="small" @click="addRow(g.dayNo)">添加一项</el-button>
        </div>

        <div v-for="(row, idx) in g.list" :key="row.key" class="cand-row">
          <el-checkbox v-model="row.checked" />
          <el-input v-model="row.name" size="small" placeholder="行程项名称" class="cand-name" />
          <el-tag v-if="row.cityHint" size="small" type="info">{{ row.cityHint }}</el-tag>
          <div class="cand-ops">
            <el-button link size="small" :disabled="idx === 0" @click="move(row, -1)">↑</el-button>
            <el-button link size="small" :disabled="idx === g.list.length - 1" @click="move(row, 1)">↓</el-button>
            <el-select
                :model-value="row.dayNo"
                size="small"
                style="width: 78px"
                @change="setRowDay(row, $event)"
            >
              <el-option v-for="d in dayOptions" :key="d" :label="`Day ${d}`" :value="d" />
            </el-select>
            <el-button link type="danger" size="small" @click="removeRow(row)">删除</el-button>
          </div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="cand-foot">
        <span class="sub">已选 {{ pickedCount }} 项</span>
        <div>
          <el-button :loading="loading" @click="load">重新生成</el-button>
          <el-button type="primary" :loading="saving" @click="onConfirm">确认并写入行程</el-button>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
.cand-body { min-height: 200px; }
.cand-pref { font-size: 13px; background: #f5f7fa; border-radius: 6px; padding: 8px 12px; margin-bottom: 12px; }
.cand-pref.muted { color: #e6a23c; }
.cand-tip { font-size: 12px; color: #909399; line-height: 1.6; margin: -4px 0 12px; }
.cand-empty { padding: 32px; text-align: center; color: var(--color-info, #909399); font-size: 13px; }
.day-group { margin-bottom: 16px; }
.day-head { display: flex; align-items: center; gap: 8px; padding: 6px 0; }
.day-head .sub { font-size: 12px; color: var(--color-info, #909399); }
.cand-row { display: flex; align-items: center; gap: 8px; padding: 4px 0; }
.cand-name { flex: 1; }
.cand-ops { display: flex; align-items: center; gap: 2px; }
.cand-foot { display: flex; align-items: center; justify-content: space-between; }
.cand-foot .sub { font-size: 12px; color: var(--color-info, #909399); }
</style>