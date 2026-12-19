<script setup lang="ts">
import { computed, reactive, ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import type { components } from '@/api/types.gen'
import { createTrip, getTrip } from '@/api/trips'
import { useTripStore } from '@/store/trip'
import type { RecentTrip } from '@/store/trip'
import { PASTE_MAX_LEN, PASTE_SAMPLE } from '@/demo/samples'
import { importTrip, parsePreferencesText, extractPasteLineError, updateTripPreferences } from "@/api/generation"
import { isBizError} from "@/api/http"

import { updateTripItems } from '@/api/validation'
import CandidateDrawer from "@/components/CandidateDrawer.vue";

type TripDto = components['schemas']['TripDto']
type TripCreateReq = components['schemas']['TripCreateReq']
type Pace = components['schemas']['Pace']
type TransportMode = components['schemas']['TransportMode']
type PreferencesOverride = components['schemas']['PreferencesOverride']
type TripItemInput = components['schemas']['TripItemInput']

const router = useRouter()
const { loadDemoTrip, setTrip, listRecentTrips } = useTripStore()
const loadingDemo = ref(false)
const recentTrips = ref<RecentTrip[]>([])
function refreshRecentTrips() {
  recentTrips.value = listRecentTrips()
}
const formRef = ref<FormInstance>()
const submitting = ref(false)
const currentTrip = ref<TripDto | null>(null)
// 是否已点「开始校验」：只由它控制表单/草稿卡切换，草稿存在不代表要隐藏表单
const committed = ref ( false )
const parsingPref = ref(false)
const prefHint =ref('')
const parsedPrefText = ref('')
const generating = ref(false)
const candidateOpen=ref(false)
const inputTab = ref<'manual' | 'paste'>('manual')
const pasteText = ref('')
const pasteError = ref('')
const parsingPaste = ref(false)
const savingImport = ref(false)

interface ImportRow {
  key: string
  dayNo: number
  name: string
  requestedStartTime: string | null
  fixedBooking: boolean
  mustVisit: boolean
  declaredCommuteMin: number | null
  transportMode: string | null
}

// import 返回 HH:mm:ss（如 10:00:00），PUT /items 只收 HH:mm
function normalizeTime(t: string | null): string | null {
  if (!t) return null
  return /^\d{2}:\d{2}/.test(t) ? t.slice(0, 5) : t
}

const importRows = ref<ImportRow[]>([])

const importGrouped = computed(() => {
  const map = new Map<number, ImportRow[]>()
  for (const r of importRows.value) {
    const list = map.get(r.dayNo) ?? []
    list.push(r)
    map.set(r.dayNo, list)
  }
  return [...map.entries()]
      .sort((a, b) => a[0] - b[0])
      .map(([dayNo, list]) => ({ dayNo, list }))
})


const paceLabels: Record<Pace, string> = {
  EASY: '轻松（7h）',
  STANDARD: '标准（9h）',
  COMPACT: '紧凑（11h）',
}
const paceOptions: Pace[] = ['EASY', 'STANDARD', 'COMPACT']

const transportLabels: Record<TransportMode, string> = {
  TRANSIT: '公共交通',
  DRIVING: '驾车',
  WALKING: '步行',
}
const transportOptions: TransportMode[] = ['TRANSIT', 'DRIVING', 'WALKING']

const form = reactive({
  destinationCity: '广州',
  startDate: '',
  days: 2 as number,
  pace: 'STANDARD' as Pace,
  budgetMin: 100,
  budgetMax: 300,
  origin: '',
  transportMode: 'TRANSIT' as TransportMode,
  tags: [] as string[],
  extraPref: '',
})

// 生成候选一律用表单当前值（解析回填后的值才算数），行程默认值只作后端兜底
const genPreferences = computed<PreferencesOverride>(() => ({
  pace: form.pace,
  budgetMin: form.budgetMin,
  budgetMax: form.budgetMax,
  tags: form.tags ?? [],
}))

// 只写回解析出的字段；未解析字段保持草稿原值
function overrideFromParse(r: {
  pace?: Pace | null
  budgetMin?: number | null
  budgetMax?: number | null
  tags: string[]
}): PreferencesOverride {
  const prefs: PreferencesOverride = {}
  if (r.pace) prefs.pace = form.pace
  if (r.budgetMin != null) prefs.budgetMin = form.budgetMin
  if (r.budgetMax != null) prefs.budgetMax = form.budgetMax
  if (r.tags.length) prefs.tags = form.tags.slice(0, 5)
  return prefs
}

const presetTags = ['历史街区', '博物馆', '亲子', '自然风光', '美食']

function formatDate(d: Date) {
  const y = d.getFullYear()
  const m = String(d.getMonth() + 1).padStart(2, '0')
  const day = String(d.getDate()).padStart(2, '0')
  return `${y}-${m}-${day}`
}

// 可选日期：今天 ~ +90 天
function disabledDate(d: Date) {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  const max = new Date(today)
  max.setDate(max.getDate() + 90)
  return d < today || d > max
}

onMounted(() => {
  form.startDate = formatDate(new Date())
  refreshRecentTrips()
})

const rules: FormRules = {
  destinationCity: [
    { required: true, message: '请填写目的地城市', trigger: 'blur' },
    { max: 64, message: '目的地不超过 64 字', trigger: 'blur' },
  ],
  startDate: [{ required: true, message: '请选择开始日期', trigger: 'change' }],
  days: [{ required: true, type: 'number', min: 1, max: 7, trigger: 'change' }],
  budgetMin: [{ required: true, type: 'number', message: '请填写预算下限', trigger: 'change' }],
  budgetMax: [{ required: true, type: 'number', message: '请填写预算上限', trigger: 'change' }],
}

function validateBudget() {
  if (form.budgetMin > form.budgetMax) {
    ElMessage.warning('预算下限不能高于上限')
    return false
  }
  return true
}

// 粘贴导入需要 tripId；还没有行程时先建 DRAFT（表单校验失败则抛错中断）。
// 解析偏好已切独立端点，不再经过这里。
async function ensureDraftTrip(): Promise<TripDto> {
  if (currentTrip.value) return currentTrip.value
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) throw new Error('FORM_INVALID')
  if (!validateBudget()) throw new Error('BUDGET_INVALID')
  const trip = await createTrip(buildCreatePayload())
  setTrip(trip)
  currentTrip.value = trip
  refreshRecentTrips()
  return trip
}

// LLM 不可用时的本地关键词兜底（仅用于回填表单，最终仍由用户确认）
function keywordFallbackFromText(text: string): {
  pace?: Pace | null
  budgetMin?: number | null
  budgetMax?: number | null
  tags: string[]
} {
  const out: { pace?: Pace; budgetMin?: number; budgetMax?: number; tags: string[] } = { tags: [] }
  if (/轻松|悠闲|别太赶|休闲|慢点/.test(text)) out.pace = 'EASY'
  else if (/紧凑|特种兵|多跑|赶一点/.test(text)) out.pace = 'COMPACT'
  else if (/正常|标准|适中/.test(text)) out.pace = 'STANDARD'

  const range = /(\d{2,4})\s*(?:元)?\s*(?:到|至|-|~|–|—)\s*(\d{2,4})/.exec(text)
  if (range) {
    let a = Number(range[1])
    let b = Number(range[2])
    if (a > b) [a, b] = [b, a]
    if (a <= 5000 && b <= 5000) {
      out.budgetMin = a
      out.budgetMax = b
    }
  } else {
    const around = /(?:人均|预算|每人)[^\d]{0,4}(\d{2,4})/.exec(text)
    if (around) {
      const c = Number(around[1])
      if (c <= 5000) {
        out.budgetMin = Math.max(0, Math.floor(c * 0.75))
        out.budgetMax = Math.min(5000, Math.ceil(c * 1.25))
      }
    }
  }
  const words = ['博物馆', '历史街区', '历史建筑', '宗教', '园林', '自然风光', '公园', '美食',
    '亲子', '观景', '城市地标', '夜游', '购物', '古镇', '寺庙', '美术馆', '艺术', '摄影']
  for (const w of words) {
    if (text.includes(w) && out.tags.length < 5) out.tags.push(w)
  }
  return out
}

function hasAnyPreference(p: { pace?: Pace | null; budgetMin?: number | null; budgetMax?: number | null; tags: string[] }) {
  return !!p.pace || p.budgetMin != null || p.budgetMax != null || p.tags.length > 0
}

function applyParsedToForm(r: {
  pace?: Pace | null
  budgetMin?: number | null
  budgetMax?: number | null
  tags: string[]
}) {
  if (r.pace) form.pace = r.pace
  if (r.budgetMin != null) form.budgetMin = r.budgetMin
  if (r.budgetMax != null) form.budgetMax = r.budgetMax
  if (form.budgetMin > form.budgetMax) {
    const t = form.budgetMin
    form.budgetMin = form.budgetMax
    form.budgetMax = t
  }
  if (r.tags.length) form.tags = r.tags.slice(0, 5)
}

async function writePreferencesToDraft() {
  if (!currentTrip.value || currentTrip.value.status === 'READY') return
  const updated = await updateTripPreferences(currentTrip.value.id, genPreferences.value)
  setTrip(updated)
  currentTrip.value = updated
  refreshRecentTrips()
}

// 点「AI 生成行程」/「AI 生成候选」时自动解析尚未解析的补充偏好，保证爱好能进入生成提示词
async function ensurePreferencesParsedForGeneration() {
  const text = form.extraPref.trim()
  if (!text || text === parsedPrefText.value) return
  parsingPref.value = true
  try {
    const r = await parsePreferencesText(text)
    if (r.degraded) {
      const fb = keywordFallbackFromText(text)
      if (hasAnyPreference(fb)) {
        applyParsedToForm(fb)
        parsedPrefText.value = text
        ElMessage.warning('模型不可用，已按关键词回填部分偏好，请确认后再生成')
      } else {
        ElMessage.warning('补充偏好未能解析，将按当前表单的节奏/预算/标签生成')
      }
      return
    }
    applyParsedToForm(r)
    parsedPrefText.value = text
  } catch {
    // http.ts 已 toast；继续按当前表单偏好生成
  } finally {
    parsingPref.value = false
  }
}

async function onOpenCandidates() {
  if (!currentTrip.value) return
  generating.value = true
  try {
    await ensurePreferencesParsedForGeneration()
    await writePreferencesToDraft()
    candidateOpen.value = true
  } catch {
    // http.ts 已 toast
  } finally {
    generating.value = false
  }
}

function warnIfOriginMissing() {
  if (!form.origin.trim()) {
    ElMessage.warning('未填写出发地：通勤、单日跨度与时刻可能记为未知；建议填写出发地（如广州南站）')
  }
}

async function onGenerateCandidates() {
  if (!formRef.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  if (!validateBudget()) return
  const tooLong = form.tags.find(t => t.length > 32)
  if (tooLong) {
    ElMessage.warning('单个标签不超过 32 字')
    return
  }
  generating.value = true
  try {
    warnIfOriginMissing()
    await ensurePreferencesParsedForGeneration()
    if (!currentTrip.value) {
      const trip = await createTrip(buildCreatePayload())
      setTrip(trip)
      currentTrip.value = trip
      refreshRecentTrips()
    } else {
      await writePreferencesToDraft()
    }
    committed.value = true
    candidateOpen.value = true
  } catch {
    // http.ts 已 toast
  } finally {
    generating.value = false
  }
}

// 解析偏好走独立端点：不建草稿、不动 currentTrip，只回填表单；
// 用户点「保存草稿」或「AI 生成行程」时才用解析后的表单创建行程
async function onParsePreferences() {
  if (!form.extraPref.trim()) {
    ElMessage.warning('请先填写补充偏好')
    return
  }
  parsingPref.value = true
  prefHint.value = ''
  try {
    const r = await parsePreferencesText(form.extraPref)
    if (r.degraded) {
      // degraded：先尝试本地关键词回填；仍无结果则保留原文，不写回任何字段
      const fb = keywordFallbackFromText(form.extraPref)
      if (hasAnyPreference(fb)) {
        applyParsedToForm(fb)
        parsedPrefText.value = form.extraPref.trim()
        prefHint.value = '模型不可用，已按关键词回填，请确认'
        ElMessage.warning(prefHint.value)
      } else {
        ElMessage.warning('解析失败，请手动选择节奏、预算与标签')
      }
      return
    }
    applyParsedToForm(r)
    parsedPrefText.value = form.extraPref.trim()

    // 已有 import 草稿：把解析结果写回 DRAFT，保证校验/报告使用新偏好
    if (currentTrip.value && currentTrip.value.status !== 'READY') {
      const prefs = overrideFromParse(r)
      if (Object.keys(prefs).length) {
        const updated = await updateTripPreferences(currentTrip.value.id, prefs)
        setTrip(updated)
        currentTrip.value = updated
      }
    }

    prefHint.value = '已回填，请确认或修改后生成/保存'
    ElMessage.success(prefHint.value)
  } catch {
    // 其余错误 http.ts 已 toast
  } finally {
    parsingPref.value = false
  }
}

async function onSubmit() {
  if (!formRef.value) return

  // 表单校验失败时阻断提交
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return

  if (!validateBudget()) return

  const tooLong = form.tags.find(t => t.length > 32)
  if (tooLong) {
    ElMessage.warning('单个标签不超过 32 字')
    return
  }

  submitting.value = true
  try {
    warnIfOriginMissing()
    // 解析/导入可能已建过草稿：直接复用，避免出现两个行程
    const hadDraft = !!currentTrip.value
    let trip = currentTrip.value
    if (!trip) {
      trip = await createTrip(buildCreatePayload())
      setTrip(trip)
      currentTrip.value = trip
      refreshRecentTrips()
      ElMessage.success('行程创建成功')
    } else {
      ElMessage.success(`已复用草稿行程（ID ${trip.id}）`)
    }
    // 已有草稿时，把表单里的 pace/budget/tags 写回，确保校验使用最新偏好
    if (hadDraft && trip) {
      const updated = await updateTripPreferences(trip.id, {
        pace: form.pace,
        budgetMin: form.budgetMin,
        budgetMax: form.budgetMax,
        tags: form.tags.slice(0, 5),
      })
      setTrip(updated)
      currentTrip.value = updated
    }
    committed.value = true
  } catch {
    // http.ts 已经 toast 了
  } finally {
    submitting.value = false
  }
}

async function refreshCurrent() {
  if (!currentTrip.value) return
  const id = currentTrip.value.id
  try {
    currentTrip.value = await getTrip(id)
  } catch {
    // http.ts 已经 toast 了
  }
}

async function onOpenRecent(id: number) {
  try {
    const trip = await getTrip(id)
    setTrip(trip)
    currentTrip.value = trip
    committed.value = true
    candidateOpen.value = false
    refreshRecentTrips()
    ElMessage.success(`已载入行程 #${trip.id}`)
  } catch {
    // http.ts 已 toast
  }
}

async function onLoadDemo() {
  loadingDemo.value = true
  try {
    const trip = await loadDemoTrip()
    currentTrip.value = trip
    refreshRecentTrips()
    ElMessage.success(`演示行程已就绪（ID ${trip.id}），共 ${trip.dayPlans.length} 天`)
    router.push('/workspace/step2')
  } catch {
    // http.ts 已 toast
  } finally {
    loadingDemo.value = false
  }
}

function onCandidatesSaved(trip: TripDto) {
  setTrip(trip)
  currentTrip.value = trip
  candidateOpen.value = false
  refreshRecentTrips()
  ElMessage.success('候选已写入行程，即将进入步骤 2')
  router.push('/workspace/step2')
}

// 抽出来给「开始校验」和「粘贴导入」共用，避免两份 payload 漂移
function buildCreatePayload(): TripCreateReq {
  return {
    destinationCity: form.destinationCity,
    startDate: form.startDate,
    days: form.days,
    pace: form.pace,
    budgetMin: form.budgetMin,
    budgetMax: form.budgetMax,
    tags: form.tags.length ? form.tags : undefined,
    origin: form.origin ? { name: form.origin } : null,
    transportMode: form.transportMode,
  }
}

function fillSample() {
  pasteText.value = PASTE_SAMPLE
}

function removeImportRow(row: ImportRow) {
  const i = importRows.value.indexOf(row)
  if (i >= 0) importRows.value.splice(i, 1)
}

async function onParsePaste() {
  pasteError.value = ''
  const text = pasteText.value.trim()
  if (!text) {
    ElMessage.warning('请先粘贴行程文本')
    return
  }
  // 前端本地就拦超长，不发请求
  if (text.length > PASTE_MAX_LEN) {
    ElMessage.warning(`文本超过 ${PASTE_MAX_LEN} 字，请精简后重试`)
    return
  }
  parsingPaste.value = true
  try {
    warnIfOriginMissing()
    const trip = await ensureDraftTrip()
    const dto = await importTrip(trip.id, text)
    // 把 TripDto.dayPlans 展平成可编辑的 importRows；说明行解析的时刻/预约由后端带回
    importRows.value = (dto.dayPlans ?? [])
        .flatMap(d => (d.items ?? []).map(it => ({
          dayNo: d.orderNo,
          name: it.poiName,
          requestedStartTime: normalizeTime(it.requestedStartTime ?? null),
          fixedBooking: it.fixedBooking === true,
          mustVisit: it.mustVisit === true,
          declaredCommuteMin: typeof it.declaredCommuteMin === 'number' ? it.declaredCommuteMin : null,
          transportMode: typeof it.transportMode === 'string' ? it.transportMode : null,
        })))
        .map((r, i) => ({...r, key: `imp-${i}`}))
    ElMessage.success('解析成功，请确认或修改后写入')
  } catch (e) {
    if (e instanceof Error && (e.message === 'FORM_INVALID' || e.message === 'BUDGET_INVALID')) return
    // 后端 42201：从 message 提取行号与原因，行内显示，原文保留不丢
    if (isBizError(e)) {
      const lineErr = extractPasteLineError(e.message)
      pasteError.value = lineErr
          ? `第 ${lineErr.lineNo} 行：${lineErr.field}`
          : (e.message || '解析失败，请检查粘贴格式')
      importRows.value = []
      return
    }
  } finally {
    parsingPaste.value = false
  }
  // 其余错误 http.ts 已 toast
}

async function onConfirmImport() {
  if (!importRows.value.length) {
    ElMessage.warning('请先解析出可写入的行程项')
    return
  }
  if (importRows.value.some(r => !r.name.trim())) {
    ElMessage.warning('存在空名称的行程项，请填写或删除')
    return
  }
  for (const g of importGrouped.value) {
    if (g.list.length > 10) {
      ElMessage.warning(`Day ${g.dayNo} 每天最多 10 项`)
      return
    }
  }
  for (const r of importRows.value) {
    if (r.requestedStartTime && !/^([01]\d|2[0-3]):[0-5]\d$/.test(r.requestedStartTime.trim())) {
      ElMessage.warning(`「${r.name}」的请求时刻格式应为 HH:mm`)
      return
    }
    if (r.declaredCommuteMin != null
        && (!Number.isFinite(Number(r.declaredCommuteMin)) || Number(r.declaredCommuteMin) < 0 || Number(r.declaredCommuteMin) > 600)) {
      ElMessage.warning(`「${r.name}」的声明通勤时长应在 0–600 分钟`)
      return
    }
  }

  savingImport.value = true
  try {
    const total = Math.max(1, currentTrip.value?.days ?? form.days)
    // 粘贴的 Day N 超出本次行程天数时后端会 42201，先在前端拦下并给出可读提示
    const maxDay = importRows.value.reduce((m, r) => Math.max(m, r.dayNo), 0)
    if (maxDay > total) {
      ElMessage.warning(`Day ${maxDay} 超出本次行程的 ${total} 天，请调整天数或粘贴内容`)
      return
    }

    // 还没有行程时先建 DRAFT，再写 items（与 3.8 真实 /import 需要的 tripId 对齐）
    let trip = currentTrip.value
    if (!trip) {
      const valid = await formRef.value?.validate().catch(() => false)
      if (!valid) return
      if (!validateBudget()) return
      trip = await createTrip(buildCreatePayload())
      currentTrip.value = trip
    }

    // days 覆盖 1..total，只粘贴 Day 1 也要带上 Day 2 的空天，否则 42201
    const days = Array.from({length: total}, (_, i) => ({dayNo: i + 1}))
    const items: TripItemInput[] = []
    for (let dayNo = 1; dayNo <= total; dayNo++) {
      importRows.value
          .filter(r => r.dayNo === dayNo)
          .forEach((r, i) => {
            const node: TripItemInput = { dayNo, orderNo: i + 1, poiName: r.name.trim() }
            if (r.requestedStartTime?.trim()) node.requestedStartTime = r.requestedStartTime.trim()
            if (r.fixedBooking) node.fixedBooking = true
            if (r.mustVisit) node.mustVisit = true
            if (r.declaredCommuteMin != null) node.declaredCommuteMin = Number(r.declaredCommuteMin)
            if (r.transportMode) node.transportMode = r.transportMode as TripItemInput['transportMode']
            items.push(node)
          })
    }

    const locked = await updateTripItems(trip.id, {days, items, lock: true})
    setTrip(locked)
    currentTrip.value = locked
    refreshRecentTrips()
    ElMessage.success('已写入行程，即将进入步骤 2')
    router.push('/workspace/step2')
  } catch {
    // http.ts 已 toast
  } finally {
    savingImport.value = false
  }
}

function nextStep() {
  router.push('/workspace/step2')
}

</script>

<template>
  <div class="step1-wrap">
    <div class="panel-head">
      <h1>行程输入</h1>
      <p>填写目的地与偏好，生成一份待校验的行程草稿</p>
    </div>

    <!-- 草稿预览区 -->
    <div v-if="currentTrip && committed" class="card draft-card">
      <div class="card-h">
        <span>草稿预览</span>
        <span class="sub">ID: {{ currentTrip.id }} · 状态: {{ currentTrip.status }}</span>
      </div>
      <div class="card-b">
        <p><b>{{ currentTrip.destinationCity }}</b> · {{ currentTrip.startDate }} · {{ currentTrip.days }} 天</p>
        <p>节奏: {{ paceLabels[currentTrip.pace as Pace] || currentTrip.pace }} ·
          预算: {{ currentTrip.budgetMin }}–{{ currentTrip.budgetMax }}</p>
        <p>交通: {{ transportLabels[currentTrip.transportMode as TransportMode] || currentTrip.transportMode }}</p>
        <p v-if="currentTrip.tags?.length">标签: {{ currentTrip.tags.join(', ') }}</p>
        <p v-else>标签: 无</p>

        <el-alert
            v-if="!currentTrip.dayPlans?.some(d => d.items?.length)"
            type="warning"
            :closable="false"
            show-icon
            title="当前行程没有行程项"
            description="校验前需要先保存行程项；演示请用上方「载入演示行程」"
        />

        <h4 style="margin-top:14px">天计划</h4>
        <div v-for="dp in currentTrip.dayPlans" :key="dp.orderNo" class="day-brief">
          <div>Day {{ dp.orderNo }} · {{ dp.date }} · 开始 {{ dp.dayStartTime || '—' }}</div>
          <div class="hint">项目数: {{ dp.items?.length ?? 0 }}</div>
        </div>
      </div>
      <div class="card-f">
        <el-button type="primary" :loading="generating" @click="onOpenCandidates">AI 生成候选</el-button>
        <el-button @click="refreshCurrent">刷新</el-button>
        <el-button @click="nextStep">进入步骤 2 →</el-button>
      </div>
    </div>

    <div class="demo-bar">
      <el-button type="success" :loading="loadingDemo" @click="onLoadDemo">
        载入演示行程（广州两日游）
      </el-button>
      <span class="demo-hint">使用 2.6 基线数据（含坐标），保存成功后直接进入步骤 2</span>
    </div>

    <div v-if="recentTrips.length" class="recent-bar">
      <span class="recent-title">最近行程：</span>
      <el-tag
          v-for="r in recentTrips"
          :key="r.id"
          class="recent-item"
          effect="plain"
          @click="onOpenRecent(r.id)"
      >
        #{{ r.id }} {{ r.destinationCity }} · {{ r.startDate }} · {{ r.days }} 天
      </el-tag>
    </div>

    <!-- 表单：手动填写 / 粘贴导入 -->
    <el-tabs v-model="inputTab" class="input-tabs">
      <el-tab-pane label="手动填写" name="manual">
        <el-alert
            v-if="currentTrip"
            type="info"
            :closable="false"
            show-icon
            :title="`草稿已生成（ID ${currentTrip.id}）`"
            description="目的地/日期/天数/出发地/交通已固定；节奏、预算、标签的修改会写回草稿并用于校验与报告。"
            style="margin-bottom:12px"
        />
        <el-form
            v-show="!committed"
            ref="formRef"
            :model="form"
            :rules="rules"
            label-position="top"
            class="input-form"
        >
          <div class="row2">
            <el-form-item label="目的地" prop="destinationCity">
              <el-input v-model="form.destinationCity" maxlength="64" placeholder="例如：广州" :disabled="!!currentTrip"/>
            </el-form-item>
            <el-form-item label="开始日期" prop="startDate"
            :disable="!!currentTrip">
              <el-date-picker
                  v-model="form.startDate"
                  type="date"
                  :disabled-date="disabledDate"
                  format="YYYY-MM-DD"
                  value-format="YYYY-MM-DD"
                  placeholder="选择日期"
                  style="width:100%"
              />
            </el-form-item>
          </div>

          <div class="row2">
            <el-form-item label="天数" prop="days">
              <el-select v-model="form.days" style="width:100%" :disabled="!!currentTrip">
                <el-option v-for="d in 7" :key="d" :label="d" :value="d" />
              </el-select>
            </el-form-item>
            <el-form-item label="节奏">
              <el-radio-group v-model="form.pace">
                <el-radio-button v-for="p in paceOptions" :key="p" :value="p">
                  {{ paceLabels[p] }}
                </el-radio-button>
              </el-radio-group>
            </el-form-item>
          </div>

          <div class="row2">
            <el-form-item label="预算下限（元/天·人）" prop="budgetMin">
              <el-input-number v-model="form.budgetMin" :min="0" :max="5000" :step="50" style="width:100%" />
            </el-form-item>
            <el-form-item label="预算上限（元/天·人）" prop="budgetMax">
              <el-input-number v-model="form.budgetMax" :min="0" :max="5000" :step="50" style="width:100%" />
            </el-form-item>
          </div>

          <div class="row2">
            <el-form-item label="交通方式">
              <el-select v-model="form.transportMode" style="width:100%" :disabled="!!currentTrip">
                <el-option
                    v-for="t in transportOptions"
                    :key="t"
                    :label="transportLabels[t]"
                    :value="t"
                />
              </el-select>
            </el-form-item>
            <el-form-item label="出发地">
              <el-input v-model="form.origin" placeholder="例如：广州南站（选填）" :disabled="!!currentTrip"/>
              <div class="field-hint">
                填写后将由高德按名称检索定位并计算通勤；不填出发地时通勤与时刻记为未知（MISSING_ORIGIN）。
              </div>
            </el-form-item>
          </div>

          <el-form-item label="偏好标签（最多 5 个，单个不超过 32 字）">
            <el-select
                v-model="form.tags"
                multiple
                filterable
                allow-create
                collapse-tags
                collapse-tags-tooltip
                :max-collapse-tags="2"
                :multiple-limit="5"
                placeholder="选择或输入标签"
                style="width:100%"
            >
              <el-option v-for="tag in presetTags" :key="tag" :label="tag" :value="tag" />
            </el-select>
          </el-form-item>

          <el-form-item label="补充偏好（选填）">
            <el-input
                v-model="form.extraPref"
                type="textarea"
                :rows="3"
                placeholder="例如：轻松点、别太赶，喜欢园林和博物馆，人均 200 左右"
            />
            <div class="pref-row">
              <el-button size="small" :loading="parsingPref" @click="onParsePreferences">
                解析偏好
              </el-button>
              <span v-if="prefHint" class="pref-ok">{{ prefHint }}</span>
              <span v-else class="field-hint">回填节奏/预算/标签；点「AI 生成行程」会自动解析并用于生成</span>
            </div>
          </el-form-item>

          <div class="submit-row">
            <el-button
                type="primary"
                size="large"
                class="generate-btn"
                :loading="generating"
                @click="onGenerateCandidates"
            >
              AI 生成行程
            </el-button>
            <el-button
                size="large"
                class="submit-btn"
                :loading="submitting"
                @click="onSubmit"
            >
              保存草稿
            </el-button>
          </div>
        </el-form>
      </el-tab-pane>

      <el-tab-pane label="粘贴导入" name="paste">
        <el-alert
            type="info"
            :closable="false"
            show-icon
            title="格式：Day N：A → B → C"
            description="每行一天，用 → 分隔。项后可加：时间 (09:30) 或 [10:00-12:00]（取开始时刻，也可写 [说明: 10:00-11:00]）、（预约）、[通勤 25 分]、[步行/打车/地铁]；也可另起一行写「说明：09:30 陈家祠（预约）通勤 25 分」。"
            style="margin-bottom:12px"
        />
        <div class="paste-basic">
          <el-form-item label="目的地">
            <el-input v-model="form.destinationCity" maxlength="64" :disabled="!!currentTrip" />
          </el-form-item>
          <el-form-item label="开始日期">
            <el-date-picker
                v-model="form.startDate"
                type="date"
                :disabled-date="disabledDate"
                :disabled="!!currentTrip"
                format="YYYY-MM-DD"
                value-format="YYYY-MM-DD"
                placeholder="选择日期"
                style="width:100%"
            />
          </el-form-item>
          <el-form-item label="天数">
            <el-select v-model="form.days" :disabled="!!currentTrip" style="width:100%">
              <el-option v-for="d in 7" :key="d" :label="d" :value="d" />
            </el-select>
          </el-form-item>
          <el-form-item label="出发地（选填，建议填写）" class="paste-origin-item">
            <el-input v-model="form.origin" placeholder="例如：广州南站" :disabled="!!currentTrip" />
            <div class="field-hint">填写后将由高德按名称检索定位并计算通勤；不填则时间轴与通勤规则记为未知（MISSING_ORIGIN）。</div>
          </el-form-item>
        </div>
        <el-input
            v-model="pasteText"
            type="textarea"
            :rows="6"
            :maxlength="PASTE_MAX_LEN"
            show-word-limit
            placeholder="Day 1：陈家祠 [说明: 10:00-11:00] → 上下九步行街 → 沙面"
        />
        <div class="paste-bar">
          <el-button size="small" @click="fillSample">填入示例</el-button>
          <el-button size="small" type="primary" :loading="parsingPaste" @click="onParsePaste">解析</el-button>
          <span class="field-hint">上限 {{ PASTE_MAX_LEN }} 字，超限不发请求</span>
        </div>

        <el-alert
            v-if="pasteError"
            type="error"
            :closable="false"
            show-icon
            :title="pasteError"
            description="原文已保留，请按提示行号修改后重新解析"
            style="margin-bottom:12px"
        />

        <div v-if="importRows.length" class="imp-list">
          <div v-for="g in importGrouped" :key="g.dayNo" class="imp-day">
            <div class="imp-day-head">
              <b>Day {{ g.dayNo }}</b>
              <span class="sub">{{ g.list.length }}/10</span>
            </div>
            <div v-for="(r, i) in g.list" :key="r.key" class="imp-row">
              <span class="imp-idx">{{ i + 1 }}</span>
              <el-input v-model="r.name" size="small" class="imp-name" />
              <el-button link type="danger" size="small" @click="removeImportRow(r)">删除</el-button>
              <div class="imp-opts">
                <el-input
                    v-model="r.requestedStartTime"
                    size="small"
                    placeholder="请求时刻 HH:mm"
                    maxlength="5"
                    clearable
                    style="width: 126px"
                />
                <el-checkbox v-model="r.fixedBooking" size="small">预约</el-checkbox>
                <el-checkbox v-model="r.mustVisit" size="small">必去</el-checkbox>
                <el-input-number
                    v-model="r.declaredCommuteMin"
                    size="small"
                    :min="0"
                    :max="600"
                    :controls="false"
                    placeholder="通勤分"
                    style="width: 86px"
                />
                <el-select
                    v-model="r.transportMode"
                    size="small"
                    placeholder="交通方式"
                    clearable
                    style="width: 110px"
                >
                  <el-option
                      v-for="t in transportOptions"
                      :key="t"
                      :label="transportLabels[t]"
                      :value="t"
                  />
                </el-select>
              </div>
            </div>
          </div>
          <el-button type="primary" :loading="savingImport" @click="onConfirmImport">
            确认并写入行程
          </el-button>
        </div>
      </el-tab-pane>
    </el-tabs>

    <CandidateDrawer
        v-model:open="candidateOpen"
        :trip-id="currentTrip?.id ?? 0"
        :days="currentTrip?.days ?? 2"
        :preferences="genPreferences"
        @saved="onCandidatesSaved"
    />
  </div>
</template>

<style scoped>
.step1-wrap { max-width: 800px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 20px; }
.input-form .row2 { display: grid; grid-template-columns: 1fr 1fr; gap: 0 14px; }
.submit-row { display: flex; gap: 12px; }
.generate-btn, .submit-btn { flex: 1; height: 44px; font-size: 15px; }
.draft-card { margin-top: 16px; }
.card-h { padding: 13px 18px; border-bottom: 1px solid var(--el-border-color-lighter, #f0f2f5); display: flex; gap: 8px; font-weight: 600; }
.card-h .sub { font-weight: 400; color: var(--color-info, #909399); font-size: 12px; }
.card-b { padding: 18px; }
.card-f { padding: 12px 18px; border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); display: flex; gap: 8px; justify-content: flex-end; }
.day-brief { margin-top: 8px; padding: 8px 12px; background: var(--color-bg, #F5F7FA); border-radius: 6px; }
.day-brief .hint { font-size: 12px; color: var(--color-info, #909399); margin-top: 2px; }
.demo-bar { display: flex; align-items: center; gap: 12px; margin-bottom: 10px; }
.demo-hint { font-size: 12px; color: var(--color-info, #909399); }
.recent-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-bottom: 14px; }
.recent-title { font-size: 12px; color: var(--color-info, #909399); }
.recent-item { cursor: pointer; }
.field-hint { font-size : 12px ; color : #e6a23c ; line-height : 1.6 ; margin-top : 4px ; }
.pref-row { display: flex; align-items: center; gap: 10px; margin-top: 8px;  }
.pref-ok { font-size: 12px; color: #67C23A; }
.input-tabs { margin-top: 4px; }
.paste-basic { display: grid; grid-template-columns: repeat(3, 1fr); gap: 0 12px; margin-bottom: 4px; }
.paste-origin-item { grid-column: 1 / -1; }
.paste-origin-item :deep(.el-form-item__content),
.paste-origin :deep(.el-form-item__content) { flex-direction: column; align-items: stretch; }
.paste-bar { display: flex; align-items: center; gap: 10px; margin: 10px 0; }
.imp-day { margin-bottom: 12px; }
.imp-day-head { display: flex; gap: 8px; align-items: center; padding: 4px 0; }
.imp-day-head .sub { font-size: 12px; color: var(--color-info, #909399); }
.imp-row { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; padding: 4px 0; }
.imp-idx { width: 20px; text-align: right; font-size: 12px; color: var(--color-info, #909399); }
.imp-name { flex: 1; min-width: 160px; }
.imp-opts { flex-basis: 100%; display: flex; align-items: center; flex-wrap: wrap; gap: 6px 8px; padding-left: 28px; }
</style>