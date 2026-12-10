import type { components } from '@/api/types.gen'

export type TripDayDto = components['schemas']['TripDayDto']
export type TripItemDto = components['schemas']['TripItemDto']
export type JobStatusDto = components['schemas']['JobStatusDto']
export type JobStatus = components['schemas']['JobStatus']
export type JobStage = components['schemas']['JobStage']
export type Finding = components['schemas']['Finding']
export type FindingLevel = components['schemas']['FindingLevel']
export type RuleCode = components['schemas']['RuleCode']
export type Report = components['schemas']['Report']

// UI 展示口径的五个进度节点，由 status/stage/progress 推导
export const UI_STAGES = ['受理任务', 'POI 解析', '时间轴调度', '规则判定', '生成报告'] as const

export const LEVEL_LABEL: Record<FindingLevel, string> = {
    PASS: '通过',
    WARN: '警告',
    FAIL: '失败',
    UNKNOWN: '未知',
    NA: '不适用',
}