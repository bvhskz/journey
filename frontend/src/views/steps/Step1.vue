<script setup lang="ts">
import { reactive, ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import type { components } from '@/api/types.gen'
import { createTrip, getTrip } from '@/api/trips'
import { useTripStore } from '@/store/trip'

type TripDto = components['schemas']['TripDto']
type TripCreateReq = components['schemas']['TripCreateReq']
type Pace = components['schemas']['Pace']
type TransportMode = components['schemas']['TransportMode']

const router = useRouter()
const { loadDemoTrip } = useTripStore()
const loadingDemo = ref(false)
const formRef = ref<FormInstance>()
const submitting = ref(false)
const currentTrip = ref<TripDto | null>(null)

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
    const payload: TripCreateReq = {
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
    const trip = await createTrip(payload)
    currentTrip.value = trip
    ElMessage.success('行程创建成功')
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

async function onLoadDemo() {
  loadingDemo.value = true
  try {
    const trip = await loadDemoTrip()
    currentTrip.value = trip
    ElMessage.success(`演示行程已就绪（ID ${trip.id}），共 ${trip.dayPlans.length} 天`)
    router.push('/workspace/step2')
  } catch {
    // http.ts 已 toast
  } finally {
    loadingDemo.value = false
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
    <div v-if="currentTrip" class="card draft-card">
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
        <el-button @click="refreshCurrent">刷新</el-button>
        <el-button type="primary" @click="nextStep">进入步骤 2 →</el-button>
      </div>
    </div>

    <div class="demo-bar">
      <el-button type="success" :loading="loadingDemo" @click="onLoadDemo">
        载入演示行程（广州两日游）
      </el-button>
      <span class="demo-hint">使用 2.6 基线数据（含坐标），保存成功后直接进入步骤 2</span>
    </div>
    <!-- 表单 -->
    <el-form
        v-show="!currentTrip"
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        class="input-form"
    >
      <div class="row2">
        <el-form-item label="目的地" prop="destinationCity">
          <el-input v-model="form.destinationCity" maxlength="64" placeholder="例如：广州" />
        </el-form-item>
        <el-form-item label="开始日期" prop="startDate">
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
          <el-select v-model="form.days" style="width:100%">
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
          <el-select v-model="form.transportMode" style="width:100%">
            <el-option
                v-for="t in transportOptions"
                :key="t"
                :label="transportLabels[t]"
                :value="t"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="出发地">
          <el-input v-model="form.origin" placeholder="例如：广州南站（选填）" />
          <div v-if="form.origin.trim()" class="field-hint">
            手工输入仅含名称、无坐标，通勤判定将为 unknown；演示请用「载入演示行程」（已内置坐标）。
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
            placeholder="例如：轻松点、别太赶，喜欢园林和博物馆"
        />
      </el-form-item>

      <el-button
          type="primary"
          size="large"
          class="submit-btn"
          :loading="submitting"
          @click="onSubmit"
      >
        开始校验
      </el-button>
    </el-form>
  </div>
</template>

<style scoped>
.step1-wrap { max-width: 800px; }
.panel-head h1 { font-size: 20px; margin: 0; }
.panel-head p { font-size: 13px; color: var(--color-info, #909399); margin: 4px 0 20px; }
.input-form .row2 { display: grid; grid-template-columns: 1fr 1fr; gap: 0 14px; }
.submit-btn { width: 100%; height: 44px; font-size: 15px; }
.draft-card { margin-top: 16px; }
.card-h { padding: 13px 18px; border-bottom: 1px solid var(--el-border-color-lighter, #f0f2f5); display: flex; gap: 8px; font-weight: 600; }
.card-h .sub { font-weight: 400; color: var(--color-info, #909399); font-size: 12px; }
.card-b { padding: 18px; }
.card-f { padding: 12px 18px; border-top: 1px solid var(--el-border-color-lighter, #f0f2f5); display: flex; gap: 8px; justify-content: flex-end; }
.day-brief { margin-top: 8px; padding: 8px 12px; background: var(--color-bg, #F5F7FA); border-radius: 6px; }
.day-brief .hint { font-size: 12px; color: var(--color-info, #909399); margin-top: 2px; }
.demo-bar { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }
.demo-hint { font-size: 12px; color: var(--color-info, #909399); }
.field-hint { font-size : 12px ; color : #e6a23c ; line-height : 1.6 ; margin-top : 4px ; }
</style>