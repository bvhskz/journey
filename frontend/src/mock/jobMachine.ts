import type { JobStatusDto, JobStage } from './types'

export type Scenario = 'SUCCESS' | 'FAILED' | 'PARTIAL' | 'CANCELLED'

export const SCENARIO_LABEL: Record<Scenario, string> = {
    SUCCESS: '正常完成',
    FAILED: '失败',
    PARTIAL: '部分成功',
    CANCELLED: '已取消',
}

function job(partial: Partial<JobStatusDto>): JobStatusDto {
    return { jobId: 12, type: 'VALIDATE', stage: 'DATA', status: 'QUEUED', progress: 0, ...partial }
}

// 每个场景一条脚本，tick 一次前进一格
const SCRIPTS: Record<Scenario, JobStatusDto[]> = {
    SUCCESS: [
        job({ status: 'QUEUED', stage: 'DATA', progress: 0 }),
        job({ status: 'RUNNING', stage: 'DATA', progress: 20 }),
        job({ status: 'RUNNING', stage: 'LOCAL', progress: 45 }),
        job({ status: 'RUNNING', stage: 'NETWORK', progress: 70 }),
        job({ status: 'RUNNING', stage: 'DONE', progress: 90 }),
        job({
            status: 'DONE', stage: 'DONE', progress: 100,
            runId: 34, resultSummary: '共 6 条发现，2 条 fail',
        }),
    ],
    FAILED: [
        job({ status: 'QUEUED', stage: 'DATA', progress: 0 }),
        job({ status: 'RUNNING', stage: 'DATA', progress: 20 }),
        job({ status: 'RUNNING', stage: 'LOCAL', progress: 45 }),
        job({
            status: 'FAILED', stage: 'LOCAL', progress: 45,
            errorCode: '50201', resultSummary: '时间轴调度失败：固定预约时间不可达',
        }),
    ],
    PARTIAL: [
        job({ status: 'QUEUED', stage: 'DATA', progress: 0 }),
        job({ status: 'RUNNING', stage: 'DATA', progress: 20 }),
        job({ status: 'RUNNING', stage: 'LOCAL', progress: 45 }),
        job({ status: 'RUNNING', stage: 'NETWORK', progress: 70 }),
        job({
            status: 'PARTIAL', stage: 'DONE', progress: 100,
            runId: 34, resultSummary: '1 个 POI 解析失败，已按兜底规则生成，共 6 条发现',
        }),
    ],
    CANCELLED: [
        job({ status: 'QUEUED', stage: 'DATA', progress: 0 }),
        job({ status: 'RUNNING', stage: 'DATA', progress: 20 }),
        job({ status: 'CANCELLED', stage: 'DATA', progress: 20, resultSummary: '用户取消任务' }),
    ],
}

export function createJob(scenario: Scenario): JobStatusDto {
    return SCRIPTS[scenario][0]
}

// 前进一格；到末尾返回 null 表示结束
export function nextJob(scenario: Scenario, current: JobStatusDto): JobStatusDto | null {
    const script = SCRIPTS[scenario]
    const idx = script.findIndex(j => j.status === current.status && j.progress === current.progress)
    return script[idx + 1] ?? null
}

// 由 status/stage 推导 UI 五节点下标
export function deriveStageIndex(j: JobStatusDto): number {
    if (j.status === 'QUEUED') return 0
    if (j.status === 'DONE') return 5     // 全部完成，5 个节点都不再是「进行中」
    if (j.status === 'PARTIAL') return 4  // 部分成功，停在最后一步
    const map: Record<JobStage, number> = { DATA: 1, LOCAL: 2, NETWORK: 3, DONE: 4 }
    return map[j.stage]
}