import type { components } from '@/api/types.gen'

export type JobStatus = components['schemas']['JobStatus']
export type JobStage = components['schemas']['JobStage']
export type JobStatusDto = components['schemas']['JobStatusDto']
export type Finding = components['schemas']['Finding']
export type FindingLevel = components['schemas']['FindingLevel']
export type Environment = components['schemas']['Environment']
export type Pace = components['schemas']['Pace']
export type TransportMode = components['schemas']['TransportMode']

export const paceLabels: Record<Pace, string> = {
    EASY: '轻松（7h）',
    STANDARD: '标准（9h）',
    COMPACT: '紧凑（11h）',
}

export const transportLabels: Record<TransportMode, string> = {
    TRANSIT: '公共交通',
    DRIVING: '驾车',
    WALKING: '步行',
}

// 五节点导航（展示口径，由 status/stage 推导，不代表后端真实阶段粒度）
export const UI_STAGES = ['受理任务', 'POI 解析', '时间轴调度', '规则判定', '生成报告'] as const

export const LEVEL_LABEL: Record<FindingLevel, string> = {
    PASS: '通过', WARN: '警告', FAIL: '失败', UNKNOWN: '未知', NA: '不适用',
}

export type TagType = 'success' | 'warning' | 'danger' | 'info'

export const LEVEL_TAG: Record<FindingLevel, TagType> = {
    PASS: 'success', WARN: 'warning', FAIL: 'danger', UNKNOWN: 'info', NA: 'info',
}

export const LEVEL_COLOR: Record<FindingLevel, string> = {
    PASS: '#67C23A', WARN: '#E6A23C', FAIL: '#F56C6C', UNKNOWN: '#909399', NA: '#C0C4CC',
}

export const JOB_STATUS_LABEL: Record<JobStatus, string> = {
    QUEUED: '排队中', RUNNING: '运行中', PARTIAL: '部分成功',
    DONE: '已完成', FAILED: '失败', CANCELLED: '已取消',
}

export const JOB_STATUS_TAG: Record<JobStatus, TagType> = {
    QUEUED: 'info', RUNNING: 'info', PARTIAL: 'warning',
    DONE: 'success', FAILED: 'danger', CANCELLED: 'info',
}

export const JOB_STAGE_LABEL: Record<JobStage, string> = {
    DATA: '数据准备', LOCAL: '本地规则', NETWORK: '路径计算', DONE: '已完成',
}

export const TERMINAL_STATUSES: readonly JobStatus[] = ['DONE', 'PARTIAL', 'FAILED', 'CANCELLED']

export const POLL_INTERVAL_MS = 1000
// DONE 后停留时长：让五节点全绿动画走完再跳步骤 3（展示策略，不伪造中间阶段）
export const DONE_HOLD_MS = 1200

export function deriveStageIndex(j: Pick<JobStatusDto, 'status' | 'stage'> | null | undefined): number {
    if (!j) return 0
    if (j.status === 'QUEUED') return 0
    if (j.status === 'DONE') return 5
    if (j.status === 'PARTIAL') return 4
    const map: Record<JobStage, number> = { DATA: 1, LOCAL: 2, NETWORK: 3, DONE: 4 }
    return map[j.stage]
}

// ---- reportSnapshot 视图模型（结构由 2.7 冻结，见 RuleSetOrchestrator#buildReportSnapshot） ----

export interface ReportItemVm {
    itemId: number
    orderNo: number
    poiName: string
    amapPoiId: string | null
    lng: number | null
    lat: number | null
    categoryRuleKey: string | null
    durationMin: number
    durationSource: string | null
    environment: Environment | null
    requestedStartTime: string | null
    earliestStartTime: string | null
    computedStartTime: string | null
    computedEndTime: string | null
    commuteMin: number | null
    bufferMin: number
    fixedBooking: boolean
    mustVisit: boolean
    // reportSnapshot 不含该字段（R2.1 声明通勤属阶段三），列上显示 —
    declaredCommuteMin: number | null
}

export interface ReportBbox {
    minLng: number
    minLat: number
    maxLng: number
    maxLat: number
}

export interface ReportDayVm {
    dayNo: number
    date: string | null
    dayStartTime: string | null
    daySpanMin: number | null
    bbox: ReportBbox | null
    items: ReportItemVm[]
}

export function fmtClock(v: string | null | undefined): string {
    if (!v) return '—'
    return v.length > 5 ? v.slice(0, 5) : v
}

export function fmtSpan(min: number | null | undefined): string {
    if (min == null) return '—'
    const h = Math.floor(min / 60)
    const m = min % 60
    return m ? `${h}h${String(m).padStart(2, '0')}` : `${h}h`
}
