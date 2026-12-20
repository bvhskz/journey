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
const { loadDemoTrip, setTrip, listRecentTrips, reset: resetTrip } = useTripStore()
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
const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']
const paceShort: Record<Pace, string> = {
  EASY: '轻松 · 7h',
  STANDARD: '标准 · 9h',
  COMPACT: '紧凑 · 11h',
}

// 右侧速览：录入阶段实时跟随表单，提交后改用已保存的草稿，避免误导
const summary = computed(() => {
  const t = committed.value && currentTrip.value ? currentTrip.value : null
  const destination = (t?.destinationCity || form.destinationCity || '').trim() || '目的地待定'
  const date = t?.startDate || form.startDate
  const days = t?.days ?? form.days
  const pace = (t?.pace as Pace | undefined) ?? form.pace
  const transport = (t?.transportMode as TransportMode | undefined) ?? form.transportMode
  const tags = (t?.tags?.length ? t.tags : form.tags) ?? []
  return {
    destination,
    date,
    days,
    paceText: paceShort[pace] ?? pace,
    transportText: transportLabels[transport] ?? transport,
    budgetMin: t?.budgetMin ?? form.budgetMin,
    budgetMax: t?.budgetMax ?? form.budgetMax,
    tags,
  }
})

const summaryDate = computed(() => {
  const raw = summary.value.date
  if (!raw) return '出发日期待定'
  const d = new Date(`${raw}T00:00:00`)
  if (Number.isNaN(d.getTime())) return raw
  return `${raw} · ${WEEKDAYS[d.getDay()]}`
})

function toggleSuggestion(tag: string) {
  const i = form.tags.indexOf(tag)
  if (i >= 0) {
    form.tags.splice(i, 1)
    return
  }
  if (form.tags.length >= 5) {
    ElMessage.warning('最多选择 5 个偏好标签')
    return
  }
  form.tags.push(tag)
}

// 退出当前草稿预览，回到表单继续编辑（服务端草稿仍保留在「最近行程」）
function startOver() {
  resetTrip()
  currentTrip.value = null
  committed.value = false
  candidateOpen.value = false
  prefHint.value = ''
  parsedPrefText.value = ''
  refreshRecentTrips()
}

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
  <div class="step1-wrap page-enter">
    <div class="panel-head">
      <div class="head-copy">
        <span class="eyebrow">01 · 行程输入</span>
        <h1>把想去的地方，变成一份从容的行程</h1>
        <p>告诉我们目的地、时间和游玩偏好。手动填写或粘贴已有计划都可以，接下来我们会逐项检查真实性与可行性。</p>
      </div>
      <ol class="head-guide" aria-label="使用步骤">
        <li><b>1</b><span>填写需求</span></li>
        <li><b>2</b><span>确认行程</span></li>
        <li><b>3</b><span>开始校验</span></li>
      </ol>
    </div>

    <section class="demo-banner" aria-label="演示行程入口">
      <span class="demo-icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 21s6.5-5.5 6.5-11A6.5 6.5 0 0 0 5.5 10c0 5.5 6.5 11 6.5 11Z" />
          <circle cx="12" cy="10" r="2.2" />
          <path d="M17 4.5c1.2 0 2.2 1 2.2 2.2" />
        </svg>
      </span>
      <div class="demo-copy">
        <strong>第一次来？先用示例走一遍</strong>
        <p>载入广州两日游基线行程（含坐标），直接体验校验、时间轴与自动修正。</p>
      </div>
      <el-button type="success" :loading="loadingDemo" class="demo-btn" @click="onLoadDemo">
        载入演示行程（广州两日游）
      </el-button>
    </section>

    <section v-if="recentTrips.length" class="recent-section" aria-label="最近行程">
      <div class="recent-head">
        <span class="recent-title">继续最近行程</span>
        <span class="recent-note">仅保存在本设备，最多 8 个</span>
      </div>
      <div class="recent-list">
        <button
          v-for="r in recentTrips"
          :key="r.id"
          type="button"
          class="recent-item"
          @click="onOpenRecent(r.id)"
        >
          <span class="recent-monogram" aria-hidden="true">{{ (r.destinationCity || '行').slice(0, 1) }}</span>
          <span class="recent-info">
            <strong>{{ r.destinationCity || '未命名行程' }}</strong>
            <span>{{ r.startDate || '日期待定' }} · {{ r.days }} 天</span>
          </span>
          <span class="recent-state" :class="{ ready: r.status === 'READY' }">{{ r.status === 'READY' ? '已就绪' : '草稿' }}</span>
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="m9 5 7 7-7 7" />
          </svg>
        </button>
      </div>
    </section>

    <div class="studio-grid">
      <div class="studio-main">
        <!-- 已提交的草稿：聚焦下一步操作，不再展示空白表单 -->
        <section v-if="currentTrip && committed" class="draft-card surface-card" aria-label="草稿预览">
          <div class="card-h">
            <div class="card-h-main">
              <span class="draft-kicker">草稿已生成</span>
              <h2>{{ currentTrip.destinationCity }} · {{ currentTrip.days }} 天</h2>
            </div>
            <span class="sub">ID {{ currentTrip.id }} · {{ currentTrip.status }}</span>
          </div>
          <div class="card-b">
            <div class="draft-facts">
              <div><span>出发日期</span><b>{{ currentTrip.startDate || '—' }}</b></div>
              <div><span>节奏</span><b>{{ paceLabels[currentTrip.pace as Pace] || currentTrip.pace || '—' }}</b></div>
              <div><span>预算</span><b>¥{{ currentTrip.budgetMin ?? '—' }}–{{ currentTrip.budgetMax ?? '—' }}</b></div>
              <div><span>交通</span><b>{{ transportLabels[currentTrip.transportMode as TransportMode] || currentTrip.transportMode || '—' }}</b></div>
            </div>
            <div class="draft-tags">
              <span class="draft-label">偏好标签</span>
              <template v-if="currentTrip.tags?.length">
                <el-tag v-for="tag in currentTrip.tags" :key="tag" effect="plain" type="primary">{{ tag }}</el-tag>
              </template>
              <span v-else class="draft-muted">暂未添加</span>
            </div>

            <el-alert
              v-if="!currentTrip.dayPlans?.some(d => d.items?.length)"
              type="warning"
              :closable="false"
              show-icon
              title="当前行程还没有具体行程项"
              description="可以先点「AI 生成候选」挑选景点，或回到最近行程载入演示数据后再进入下一步。"
            />

            <div class="draft-plan-head">
              <h3>天计划</h3>
              <span>{{ currentTrip.dayPlans?.length ?? 0 }} 天已保存</span>
            </div>
            <div class="draft-days">
              <div v-for="dp in currentTrip.dayPlans" :key="dp.orderNo" class="day-brief">
                <span class="day-badge">D{{ dp.orderNo }}</span>
                <div class="day-brief-copy">
                  <b>Day {{ dp.orderNo }} · {{ dp.date }}</b>
                  <span>开始 {{ dp.dayStartTime || '—' }}</span>
                </div>
                <span class="day-count">{{ dp.items?.length ?? 0 }} 项</span>
              </div>
              <div v-if="!currentTrip.dayPlans?.length" class="draft-empty">还没有天计划记录，点「刷新」或让 AI 帮你先列一份候选。</div>
            </div>
          </div>
          <div class="card-f">
            <el-button @click="startOver">重新填写</el-button>
            <span class="card-f-spacer" />
            <el-button @click="refreshCurrent">刷新</el-button>
            <el-button @click="nextStep">进入步骤 2 →</el-button>
            <el-button type="primary" :loading="generating" @click="onOpenCandidates">
              <svg class="btn-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="m12 3 1.7 5.3L19 10l-5.3 1.7L12 17l-1.7-5.3L5 10l5.3-1.7L12 3ZM19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16Z" />
              </svg>
              AI 生成候选
            </el-button>
          </div>
        </section>

        <section v-else class="input-card surface-card" aria-label="行程录入">
          <div class="input-card-head">
            <div>
              <span class="eyebrow">新建行程</span>
              <h2>选择一种录入方式</h2>
            </div>
            <span class="required-note"><i aria-hidden="true">*</i> 为必填项</span>
          </div>

          <el-tabs v-model="inputTab" class="input-tabs">
            <el-tab-pane label="手动填写" name="manual">
              <el-alert
                v-if="currentTrip"
                type="info"
                :closable="false"
                show-icon
                :title="`草稿已生成（ID ${currentTrip.id}）`"
                description="目的地、日期、天数、出发地与交通已固定；节奏、预算和标签的修改仍会写回草稿，用于校验与报告。"
                class="inline-alert"
              />
              <el-form
                ref="formRef"
                :model="form"
                :rules="rules"
                label-position="top"
                class="input-form"
              >
                <div class="form-section">
                  <div class="form-section-head">
                    <span class="section-index">01</span>
                    <div><h3>目的地与时间</h3><p>先定下出发的框架</p></div>
                  </div>
                  <div class="row2">
                    <el-form-item label="目的地" prop="destinationCity">
                      <el-input v-model="form.destinationCity" size="large" maxlength="64" placeholder="例如：广州" :disabled="!!currentTrip" />
                    </el-form-item>
                    <el-form-item label="开始日期" prop="startDate">
                      <el-date-picker
                        v-model="form.startDate"
                        type="date"
                        size="large"
                        :disabled-date="disabledDate"
                        :disabled="!!currentTrip"
                        format="YYYY-MM-DD"
                        value-format="YYYY-MM-DD"
                        placeholder="选择出发日期"
                        style="width: 100%"
                      />
                    </el-form-item>
                  </div>
                  <div class="row2">
                    <el-form-item label="天数" prop="days">
                      <el-input-number
                        v-model="form.days"
                        size="large"
                        :min="1"
                        :max="7"
                        :disabled="!!currentTrip"
                        controls-position="right"
                        style="width: 100%"
                      />
                      <span class="field-hint neutral">可选 1–7 天</span>
                    </el-form-item>
                    <el-form-item label="出发地">
                      <el-input v-model="form.origin" size="large" placeholder="例如：广州南站（选填）" :disabled="!!currentTrip" />
                      <span class="field-hint neutral">填写的名称会被检索定位，用于计算通勤；不填写时通勤与时刻可能记为未知。</span>
                    </el-form-item>
                  </div>
                  <el-form-item label="交通方式">
                    <el-select v-model="form.transportMode" size="large" style="width: 100%" :disabled="!!currentTrip">
                      <el-option
                        v-for="t in transportOptions"
                        :key="t"
                        :label="transportLabels[t]"
                        :value="t"
                      />
                    </el-select>
                  </el-form-item>
                </div>

                <div class="form-section">
                  <div class="form-section-head">
                    <span class="section-index">02</span>
                    <div><h3>游玩偏好</h3><p>帮我们理解你想要的旅行节奏</p></div>
                  </div>

                  <el-form-item label="节奏">
                    <el-radio-group v-model="form.pace" class="pace-group">
                      <el-radio-button v-for="p in paceOptions" :key="p" :value="p">
                        {{ paceLabels[p] }}
                      </el-radio-button>
                    </el-radio-group>
                  </el-form-item>

                  <div class="row2">
                    <el-form-item label="预算下限（元/人·天）" prop="budgetMin">
                      <el-input-number v-model="form.budgetMin" :min="0" :max="5000" :step="50" controls-position="right" style="width: 100%" />
                    </el-form-item>
                    <el-form-item label="预算上限（元/人·天）" prop="budgetMax">
                      <el-input-number v-model="form.budgetMax" :min="0" :max="5000" :step="50" controls-position="right" style="width: 100%" />
                    </el-form-item>
                  </div>
                  <p v-if="form.budgetMin > form.budgetMax" class="inline-warning">预算下限高于上限，请调整后再提交。</p>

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
                      style="width: 100%"
                    >
                      <el-option v-for="tag in presetTags" :key="tag" :label="tag" :value="tag" />
                    </el-select>
                    <div class="tag-suggestions" aria-label="快速添加偏好标签">
                      <span class="suggest-label">灵感</span>
                      <button
                        v-for="tag in presetTags"
                        :key="`suggest-${tag}`"
                        type="button"
                        class="tag-suggestion"
                        :class="{ active: form.tags.includes(tag) }"
                        :aria-pressed="form.tags.includes(tag)"
                        @click="toggleSuggestion(tag)"
                      >
                        {{ tag }}
                      </button>
                    </div>
                  </el-form-item>

                  <el-form-item label="补充偏好（选填）">
                    <el-input
                      v-model="form.extraPref"
                      type="textarea"
                      :rows="3"
                      resize="vertical"
                      placeholder="例如：轻松点、别太赶，喜欢园林和博物馆，人均 200 左右"
                    />
                    <div class="pref-row">
                      <el-button size="small" :loading="parsingPref" @click="onParsePreferences">解析偏好</el-button>
                      <span v-if="prefHint" class="pref-ok">{{ prefHint }}</span>
                      <span v-else class="field-hint neutral">自动回填节奏、预算与标签；点「AI 生成行程」时也会先解析这段文字。</span>
                    </div>
                  </el-form-item>
                </div>

                <div class="submit-area">
                  <div class="submit-row">
                    <el-button
                      type="primary"
                      size="large"
                      class="generate-btn"
                      :loading="generating"
                      @click="onGenerateCandidates"
                    >
                      <svg class="btn-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                        <path d="m12 3 1.7 5.3L19 10l-5.3 1.7L12 17l-1.7-5.3L5 10l5.3-1.7L12 3ZM19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8L19 16Z" />
                      </svg>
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
                  <p class="submit-helper">AI 生成后会先列出可调整的候选，再由你确认写入；保存草稿不会自动开始校验。</p>
                </div>
              </el-form>
            </el-tab-pane>

            <el-tab-pane label="粘贴导入" name="paste">
              <el-alert
                type="info"
                :closable="false"
                show-icon
                title="每行写一天，例如：Day 1：陈家祠 → 沙面"
                description="项后可以补充时间 (09:30) 或 [10:00-12:00]、（预约）、[通勤 25 分]、[步行/打车/地铁]；也支持另起一行写「说明」。解析后可逐项修改再写入。"
                class="inline-alert"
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
                    style="width: 100%"
                  />
                </el-form-item>
                <el-form-item label="天数">
                  <el-select v-model="form.days" :disabled="!!currentTrip" style="width: 100%">
                    <el-option v-for="d in 7" :key="d" :label="d" :value="d" />
                  </el-select>
                </el-form-item>
                <el-form-item label="出发地（选填，建议填写）" class="paste-origin-item">
                  <el-input v-model="form.origin" placeholder="例如：广州南站" :disabled="!!currentTrip" />
                  <span class="field-hint neutral">填写后将由高德按名称检索定位并计算通勤；不填则时间轴与通勤规则记为未知（MISSING_ORIGIN）。</span>
                </el-form-item>
              </div>
              <el-input
                v-model="pasteText"
                type="textarea"
                :rows="6"
                resize="vertical"
                :maxlength="PASTE_MAX_LEN"
                show-word-limit
                placeholder="Day 1：陈家祠 [说明: 10:00-11:00] → 上下九步行街 → 沙面"
                class="paste-area"
              />
              <div class="paste-bar">
                <el-button size="small" @click="fillSample">填入示例</el-button>
                <el-button size="small" type="primary" :loading="parsingPaste" @click="onParsePaste">解析行程</el-button>
                <span class="field-hint neutral">上限 {{ PASTE_MAX_LEN }} 字，超限不会提交</span>
              </div>

              <el-alert
                v-if="pasteError"
                type="error"
                :closable="false"
                show-icon
                :title="pasteError"
                description="原文已保留，请按提示行号修改后重新解析。"
                class="inline-alert"
              />

              <div v-if="importRows.length" class="imp-list">
                <div class="imp-list-head">
                  <div><b>解析结果</b><span>共 {{ importRows.length }} 项，可直接修改名称和选项</span></div>
                  <span class="imp-edit-hint">已解析，请确认</span>
                </div>
                <div v-for="g in importGrouped" :key="g.dayNo" class="imp-day">
                  <div class="imp-day-head">
                    <b>Day {{ g.dayNo }}</b>
                    <span class="sub">{{ g.list.length }}/10</span>
                  </div>
                  <div v-for="(r, i) in g.list" :key="r.key" class="imp-row">
                    <span class="imp-idx">{{ i + 1 }}</span>
                    <el-input v-model="r.name" size="small" class="imp-name" placeholder="行程项名称" />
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
                <div class="imp-confirm-row">
                  <el-button type="primary" :loading="savingImport" @click="onConfirmImport">确认并写入行程</el-button>
                  <span class="field-hint neutral">写入后会进入步骤 2 开始校验</span>
                </div>
              </div>
            </el-tab-pane>
          </el-tabs>
        </section>
      </div>

      <aside class="studio-side">
        <section class="summary-card surface-card" aria-label="当前行程速览">
          <div class="summary-top">
            <span class="eyebrow">行程速览</span>
            <span class="summary-live"><i aria-hidden="true" />实时预览</span>
          </div>
          <h2>{{ summary.destination }}</h2>
          <p class="summary-date">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <rect x="3.5" y="5" width="17" height="16" rx="2.5" />
              <path d="M8 3v4M16 3v4M3.5 10h17" />
            </svg>
            {{ summaryDate }}
          </p>
          <div class="summary-facts">
            <div><span>天数</span><b>{{ summary.days }} 天</b></div>
            <div><span>节奏</span><b>{{ summary.paceText }}</b></div>
            <div><span>交通</span><b>{{ summary.transportText }}</b></div>
          </div>
          <div class="summary-budget">
            <div><span>预算范围</span><small>元 / 人 · 天</small></div>
            <b>¥{{ summary.budgetMin }}<i>–</i>¥{{ summary.budgetMax }}</b>
          </div>
          <div class="summary-tags">
            <span class="summary-label">偏好标签</span>
            <div v-if="summary.tags.length" class="summary-tag-list">
              <span v-for="tag in summary.tags" :key="tag">{{ tag }}</span>
            </div>
            <span v-else class="summary-empty">还没有添加，可直接点选左侧的灵感词</span>
          </div>
          <p class="summary-tip">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="m5 12.5 4.2 4.2L19 6.8" />
            </svg>
            这些信息只用于生成与校验，提交前都可以修改。
          </p>
        </section>

        <section class="next-steps-card surface-card" aria-label="接下来会发生什么">
          <h3>接下来会发生什么</h3>
          <ol class="next-list">
            <li>
              <span>1</span>
              <div><b>确认行程项</b><p>AI 候选或粘贴解析的结果，都可以逐项增删、调整。</p></div>
            </li>
            <li>
              <span>2</span>
              <div><b>检查真实与可行</b><p>逐项核对地点、开放时间、通勤、预算与偏好。</p></div>
            </li>
            <li>
              <span>3</span>
              <div><b>看评分并优化</b><p>查看扣分原因，必要时一键修正并比较前后变化。</p></div>
            </li>
          </ol>
        </section>
      </aside>
    </div>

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
.step1-wrap {
  width: 100%;
}

.head-guide {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  margin: 0;
  list-style: none;
  background: rgba(255, 254, 251, 0.72);
  border: 1px solid var(--line);
  border-radius: 999px;
}

.head-guide li {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-500);
  font-size: 12px;
  white-space: nowrap;
}

.head-guide li + li::before {
  width: 18px;
  height: 1px;
  margin-right: 4px;
  content: '';
  background: var(--line-strong);
}

.head-guide b {
  display: grid;
  width: 20px;
  height: 20px;
  color: var(--brand-700);
  font-size: 11px;
  background: var(--brand-50);
  border-radius: 50%;
  place-items: center;
}

.surface-card {
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-sm);
}

.demo-banner {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px 16px;
  margin-bottom: 18px;
  background: linear-gradient(105deg, #f9f4e7 0%, #fffdf8 58%, #f1f8f5 100%);
  border: 1px solid #e8ddc7;
  border-radius: var(--radius-lg);
}

.demo-icon {
  display: grid;
  width: 42px;
  height: 42px;
  flex: 0 0 42px;
  color: var(--accent-600);
  background: rgba(255, 255, 255, 0.74);
  border: 1px solid var(--accent-200);
  border-radius: 13px;
  place-items: center;
}

.demo-icon svg {
  width: 23px;
  height: 23px;
}

.demo-copy {
  flex: 1;
  min-width: 0;
}

.demo-copy strong {
  display: block;
  color: var(--ink-800);
  font-size: 14px;
}

.demo-copy p {
  margin: 2px 0 0;
  color: var(--ink-500);
  font-size: 12.5px;
  line-height: 1.55;
}

.demo-btn {
  flex: none;
  border-radius: 999px;
}

.recent-section {
  margin-bottom: 20px;
}

.recent-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 9px;
}

.recent-title {
  color: var(--ink-700);
  font-size: 13px;
  font-weight: 750;
}

.recent-note {
  color: var(--ink-400);
  font-size: 11.5px;
}

.recent-list {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 8px;
}

.recent-item {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  padding: 10px 11px;
  color: var(--ink-700);
  text-align: left;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  cursor: pointer;
  transition: border-color 0.18s ease, box-shadow 0.18s ease, transform 0.18s ease;
}

.recent-item:hover {
  border-color: var(--brand-300);
  box-shadow: var(--shadow-sm);
  transform: translateY(-1px);
}

.recent-monogram {
  display: grid;
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  color: var(--brand-700);
  font-size: 13px;
  font-weight: 800;
  background: var(--brand-50);
  border-radius: 10px;
  place-items: center;
}

.recent-info {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.recent-info strong {
  overflow: hidden;
  color: var(--ink-800);
  font-size: 13px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.recent-info span {
  margin-top: 1px;
  overflow: hidden;
  color: var(--ink-400);
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.recent-state {
  flex: none;
  padding: 2px 7px;
  color: var(--ink-500);
  font-size: 10.5px;
  background: var(--surface-muted);
  border-radius: 999px;
}

.recent-state.ready {
  color: var(--brand-700);
  background: var(--brand-50);
}

.recent-item > svg {
  width: 15px;
  height: 15px;
  flex: none;
  color: var(--ink-300);
}

.studio-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  align-items: start;
  gap: 24px;
}

.studio-main {
  min-width: 0;
}

.studio-side {
  position: sticky;
  top: 92px;
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.input-card {
  padding: 24px 26px 26px;
}

.input-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 8px;
}

.input-card-head h2 {
  margin: 4px 0 0;
  font-size: 20px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.required-note {
  flex: none;
  padding-top: 5px;
  color: var(--ink-400);
  font-size: 11.5px;
}

.required-note i {
  color: var(--color-fail);
  font-style: normal;
}

.input-tabs {
  margin-top: 0;
}

.input-tabs :deep(.el-tabs__header) {
  margin-bottom: 22px;
}

.input-tabs :deep(.el-tabs__item) {
  height: 40px;
  padding: 0 15px;
  font-size: 13.5px;
}

.form-section {
  padding-bottom: 6px;
  margin-bottom: 20px;
  border-bottom: 1px dashed var(--line);
}

.form-section:last-of-type {
  padding-bottom: 0;
  border-bottom: 0;
}

.form-section-head {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 16px;
}

.section-index {
  display: grid;
  width: 28px;
  height: 28px;
  flex: 0 0 28px;
  margin-top: 1px;
  color: var(--brand-700);
  font-size: 11px;
  font-weight: 800;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 9px;
  place-items: center;
}

.form-section-head h3 {
  margin: 0;
  color: var(--ink-800);
  font-size: 15px;
  font-weight: 750;
}

.form-section-head p {
  margin: 1px 0 0;
  color: var(--ink-400);
  font-size: 12px;
}

.input-form .row2 {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 0 16px;
}

.field-hint {
  display: block;
  margin-top: 5px;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.55;
}

.field-hint.neutral {
  color: var(--ink-400);
}

.inline-warning {
  margin: -10px 0 14px;
  color: var(--color-warn);
  font-size: 12px;
}

.pace-group {
  display: flex;
  width: 100%;
}

.pace-group :deep(.el-radio-button) {
  flex: 1;
}

.pace-group :deep(.el-radio-button__inner) {
  width: 100%;
  padding: 10px 10px;
  font-size: 13px;
}

.tag-suggestions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.suggest-label {
  margin-right: 2px;
  color: var(--ink-400);
  font-size: 11.5px;
}

.tag-suggestion {
  padding: 4px 10px;
  color: var(--ink-500);
  font-size: 12px;
  line-height: 1.45;
  background: var(--surface-subtle);
  border: 1px solid var(--line);
  border-radius: 999px;
  cursor: pointer;
  transition: color 0.18s ease, background 0.18s ease, border-color 0.18s ease;
}

.tag-suggestion:hover {
  color: var(--brand-700);
  border-color: var(--brand-300);
}

.tag-suggestion.active {
  color: var(--brand-700);
  font-weight: 650;
  background: var(--brand-50);
  border-color: var(--brand-200);
}

.pref-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
  margin-top: 9px;
}

.pref-row .field-hint {
  flex: 1;
  min-width: 180px;
  margin-top: 0;
}

.pref-ok {
  color: var(--brand-600);
  font-size: 12px;
  font-weight: 650;
}

.inline-alert {
  margin-bottom: 16px;
}

.submit-area {
  padding-top: 6px;
}

.submit-row {
  display: flex;
  gap: 10px;
}

.generate-btn,
.submit-btn {
  flex: 1;
  height: 46px;
  margin: 0;
  border-radius: var(--radius-md);
  font-size: 14px;
}

.btn-icon {
  width: 17px;
  height: 17px;
  margin-right: 6px;
  flex: none;
}

.submit-helper {
  margin: 10px 0 0;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.6;
  text-align: center;
}

.draft-card {
  overflow: hidden;
}

.card-h {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  padding: 22px 26px 18px;
  background: linear-gradient(120deg, var(--brand-50), transparent 70%);
  border-bottom: 1px solid var(--line-soft);
}

.card-h-main {
  min-width: 0;
}

.draft-kicker {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--brand-700);
  font-size: 11px;
  font-weight: 800;
  letter-spacing: 0.1em;
}

.draft-kicker::before {
  width: 6px;
  height: 6px;
  content: '';
  background: var(--brand-500);
  border-radius: 50%;
}

.card-h h2 {
  margin: 4px 0 0;
  font-size: 22px;
  font-weight: 800;
  letter-spacing: -0.025em;
}

.card-h .sub {
  flex: none;
  padding-top: 4px;
  color: var(--ink-400);
  font-size: 11.5px;
  white-space: nowrap;
}

.card-b {
  padding: 22px 26px;
}

.draft-facts {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}

.draft-facts > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 11px 12px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}

.draft-facts span {
  color: var(--ink-400);
  font-size: 11.5px;
}

.draft-facts b {
  overflow: hidden;
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.draft-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
  margin-bottom: 16px;
}

.draft-label {
  margin-right: 2px;
  color: var(--ink-500);
  font-size: 12px;
  font-weight: 650;
}

.draft-muted {
  color: var(--ink-400);
  font-size: 12px;
}

.draft-plan-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 20px 0 10px;
}

.draft-plan-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 750;
}

.draft-plan-head span {
  color: var(--ink-400);
  font-size: 11.5px;
}

.draft-days {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.day-brief {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 11px 12px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}

.day-badge {
  display: grid;
  width: 36px;
  height: 36px;
  flex: 0 0 36px;
  color: var(--brand-700);
  font-size: 11px;
  font-weight: 800;
  background: var(--brand-50);
  border-radius: 10px;
  place-items: center;
}

.day-brief-copy {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.day-brief-copy b {
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 650;
}

.day-brief-copy span {
  color: var(--ink-400);
  font-size: 11.5px;
}

.day-count {
  flex: none;
  color: var(--ink-500);
  font-size: 12px;
}

.draft-empty {
  padding: 14px;
  color: var(--ink-400);
  font-size: 12.5px;
  text-align: center;
  background: var(--surface-subtle);
  border-radius: var(--radius-md);
}

.card-f {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 14px 26px 18px;
  border-top: 1px solid var(--line-soft);
}

.card-f-spacer {
  flex: 1;
}

.card-f :deep(.el-button) {
  margin: 0;
}

.paste-basic {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0 14px;
}

.paste-origin-item {
  grid-column: 1 / -1;
}

.paste-area {
  margin-top: 2px;
}

.paste-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 10px;
  margin: 11px 0 14px;
}

.paste-bar .field-hint {
  flex: 1;
  min-width: 160px;
  margin-top: 0;
}

.imp-list {
  padding-top: 6px;
}

.imp-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 10px;
  margin-bottom: 10px;
  border-bottom: 1px solid var(--line-soft);
}

.imp-list-head > div {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px 10px;
}

.imp-list-head b {
  color: var(--ink-800);
  font-size: 14px;
}

.imp-list-head span {
  color: var(--ink-400);
  font-size: 11.5px;
}

.imp-edit-hint {
  flex: none;
  padding: 3px 9px;
  color: var(--brand-700) !important;
  font-weight: 650;
  background: var(--brand-50);
  border-radius: 999px;
}

.imp-day {
  margin-bottom: 12px;
}

.imp-day-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0 6px;
}

.imp-day-head .sub {
  color: var(--ink-400);
  font-size: 11.5px;
}

.imp-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  padding: 10px;
  margin-bottom: 6px;
  background: var(--surface-subtle);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
}

.imp-idx {
  display: grid;
  width: 24px;
  height: 24px;
  flex: none;
  color: var(--ink-500);
  font-size: 11.5px;
  font-weight: 650;
  background: var(--surface);
  border: 1px solid var(--line-soft);
  border-radius: 8px;
  place-items: center;
}

.imp-name {
  flex: 1;
  min-width: 160px;
}

.imp-opts {
  display: flex;
  flex: 0 0 100%;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
  padding-left: 32px;
}

.imp-confirm-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  padding-top: 6px;
}

.imp-confirm-row .field-hint {
  margin-top: 0;
}

.summary-card {
  position: relative;
  padding: 22px 22px 18px;
  overflow: hidden;
}

.summary-card::before {
  position: absolute;
  top: 0;
  right: 0;
  left: 0;
  height: 4px;
  content: '';
  background: linear-gradient(90deg, var(--brand-600), var(--brand-400) 55%, var(--accent-200));
}

.summary-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 16px;
}

.summary-live {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--ink-400);
  font-size: 11px;
}

.summary-live i {
  width: 5px;
  height: 5px;
  background: var(--brand-400);
  border-radius: 50%;
}

.summary-card h2 {
  margin: 0 0 5px;
  overflow-wrap: anywhere;
  color: var(--ink-900);
  font-size: 27px;
  font-weight: 800;
  letter-spacing: -0.035em;
  line-height: 1.25;
}

.summary-date {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 18px;
  color: var(--ink-500);
  font-size: 12.5px;
}

.summary-date svg {
  width: 16px;
  height: 16px;
  flex: none;
  color: var(--brand-600);
}

.summary-facts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  padding: 12px 0 14px;
  margin-bottom: 14px;
  border-top: 1px solid var(--line-soft);
  border-bottom: 1px solid var(--line-soft);
}

.summary-facts > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.summary-facts span,
.summary-label,
.summary-budget span,
.summary-budget small {
  color: var(--ink-400);
  font-size: 11px;
}

.summary-facts b {
  overflow: hidden;
  color: var(--ink-800);
  font-size: 12.5px;
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.summary-budget {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 15px;
  margin-bottom: 14px;
  border-bottom: 1px solid var(--line-soft);
}

.summary-budget > div {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.summary-budget b {
  color: var(--ink-800);
  font-size: 17px;
  font-weight: 800;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.summary-budget b i {
  margin: 0 3px;
  color: var(--ink-300);
  font-style: normal;
  font-weight: 400;
}

.summary-tags {
  min-height: 58px;
}

.summary-tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.summary-tag-list span {
  padding: 4px 9px;
  color: var(--brand-700);
  font-size: 11.5px;
  background: var(--brand-50);
  border: 1px solid var(--brand-100);
  border-radius: 999px;
}

.summary-empty {
  display: block;
  margin-top: 6px;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.55;
}

.summary-tip {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding-top: 13px;
  margin: 15px 0 0;
  color: var(--ink-400);
  font-size: 11px;
  line-height: 1.55;
  border-top: 1px dashed var(--line);
}

.summary-tip svg {
  width: 15px;
  height: 15px;
  flex: 0 0 15px;
  margin-top: 1px;
  color: var(--brand-500);
}

.next-steps-card {
  padding: 18px 20px 14px;
}

.next-steps-card h3 {
  margin: 0 0 14px;
  color: var(--ink-800);
  font-size: 13px;
  font-weight: 750;
}

.next-list {
  padding: 0;
  margin: 0;
  list-style: none;
}

.next-list li {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding-bottom: 14px;
}

.next-list li:last-child {
  padding-bottom: 2px;
}

.next-list li:not(:last-child)::after {
  position: absolute;
  top: 25px;
  bottom: 1px;
  left: 10px;
  width: 1px;
  content: '';
  background: var(--line);
}

.next-list li > span {
  display: grid;
  width: 21px;
  height: 21px;
  flex: 0 0 21px;
  color: var(--brand-700);
  font-size: 10.5px;
  font-weight: 800;
  background: var(--brand-50);
  border-radius: 50%;
  place-items: center;
}

.next-list b {
  display: block;
  margin-top: 1px;
  color: var(--ink-700);
  font-size: 12.5px;
  font-weight: 700;
}

.next-list p {
  margin: 2px 0 0;
  color: var(--ink-400);
  font-size: 11.5px;
  line-height: 1.6;
}

@media (max-width: 1040px) {
  .studio-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .studio-side {
    position: static;
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    gap: 14px;
  }

  .next-steps-card {
    height: 100%;
  }
}

@media (max-width: 800px) {
  .head-guide {
    display: none;
  }

  .demo-banner {
    flex-wrap: wrap;
  }

  .demo-copy {
    flex-basis: calc(100% - 60px);
  }

  .demo-btn {
    width: 100%;
    margin-left: 0;
  }

  .draft-facts {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .input-card {
    padding: 18px 16px 20px;
  }

  .input-card-head {
    margin-bottom: 6px;
  }

  .input-form .row2,
  .paste-basic {
    grid-template-columns: minmax(0, 1fr);
    gap: 0;
  }

  .pace-group :deep(.el-radio-button__inner) {
    padding: 9px 5px;
    font-size: 12px;
  }

  .submit-row {
    flex-direction: column-reverse;
  }

  .generate-btn,
  .submit-btn {
    width: 100%;
  }

  .studio-side {
    grid-template-columns: minmax(0, 1fr);
  }

  .card-h,
  .card-b,
  .card-f {
    padding-right: 16px;
    padding-left: 16px;
  }

  .card-f-spacer {
    display: none;
  }

  .card-f :deep(.el-button) {
    flex: 1 1 auto;
  }

  .imp-opts {
    padding-left: 0;
  }

  .recent-list {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
