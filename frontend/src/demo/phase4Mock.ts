/**
 * 阶段四 4.2 步骤 5「评分与修正」全交互 mock。
 * 4.7 真接线时整体替换/删除本文件：
 *   POST /api/trips/{id}/repair → 轮询 GET /api/validation-jobs/{jobId} → 刷新报告（GET /api/trips/{id}/report?runId=）
 * 类型全部取自契约 v4 的 components['schemas']，禁止自定义重复类型。
 */
import type { components } from '@/api/types.gen'

type Report = components['schemas']['Report']
type Finding = components['schemas']['Finding']
type RepairTraceEntry = components['schemas']['RepairTraceEntry']
type ActionCode = components['schemas']['ActionCode']

// ------------------------------------------------ 动作码 → 中文标签（M5 自动执行 4 种，其余仅建议）

export const ACTION_LABEL: Record<ActionCode, string> = {
    REPLACE_POI: '替换 POI（R1.1）',
    MOVE_TO_OPEN: '移至开放时段（R2.3）',
    RESCHEDULE_BY_COMMUTE: '按通勤重排（R2.1）',
    REOPTIMIZE_ROUTE: '重排路线（R3.1）',
    DELETE_ITEM: '删除项（R2.4）',
    ADD_PREFERENCE: '补偏好标签（R4.1）',
    SWAP_FOR_WEATHER: '换天气备选（R4.3）',
}

// M5 只自动执行的动作码，其余仅建议展示（accepted 恒为 false）
export const AUTO_ACTION_CODES: readonly ActionCode[] = [
    'REPLACE_POI', 'MOVE_TO_OPEN', 'REOPTIMIZE_ROUTE', 'DELETE_ITEM',
]

export function actionResult(entry: RepairTraceEntry): '接受' | '回滚' | '建议' {
    if (entry.accepted) return '接受'
    if (AUTO_ACTION_CODES.includes(entry.actionCode)) return '回滚'
    return '建议'
}

// ------------------------------------------------ 修正前报告：基于 samples.MOCK_REPORT 的 findings 造账本

// 封顶口径：同一规则同一天最多计 2 次，trip 级规则最多 1 次；第 3 条起 capped=true 仅展示不扣分；unknown/NA 不扣
export function buildLedger(findings: Finding[]): Array<{
    entry: Finding
    actualPenalty: number
}> {
    const perDayCount = new Map<string, number>() // ruleCode|dayNo 计数（trip 级 dayNo 固定 0）
    return findings.map(f => {
        const dayNo = f.itemRef?.dayNo ?? 0
        const key = `${f.ruleCode}|${dayNo}`
        const limit = f.itemRef ? 2 : 1
        const n = perDayCount.get(key) ?? 0
        perDayCount.set(key, n + 1)
        const deducted = f.level === 'FAIL' || f.level === 'WARN'
        const cappedByRule = deducted && n >= limit
        const actualPenalty = deducted && !cappedByRule ? (f.penalty ?? 0) : 0
        if (cappedByRule) f.capped = true
        return { entry: f, actualPenalty }
    })
}

export function scoreOf(ledger: Array<{ actualPenalty: number }>): number {
    const sum = ledger.reduce((acc, l) => acc + l.actualPenalty, 0)
    return Math.round(Math.min(100, Math.max(0, 100 - sum)))
}

export interface Top3Row {
    ruleCode: string
    penalty: number
    count: number
}

export function buildTop3(ledger: Array<{ entry: Finding; actualPenalty: number }>): Top3Row[] {
    const map = new Map<string, Top3Row>()
    ledger.forEach(l => {
        if (l.actualPenalty <= 0) return
        const row = map.get(l.entry.ruleCode) ?? { ruleCode: l.entry.ruleCode, penalty: 0, count: 0 }
        row.penalty += l.actualPenalty
        row.count += 1
        map.set(l.entry.ruleCode, row)
    })
    return [...map.values()].sort((a, b) => b.penalty - a.penalty).slice(0, 3)
}

// ------------------------------------------------ 修正后报告（mock：修 3 项后剩余 fail 减少、分数上升）

export function buildRepairedReport(base: Report): Report {
    const repairedFindings: Finding[] = base.findings
        // REPLACE_POI 消掉 R3.1 绕行；DELETE_ITEM 消掉 R4.2 天级超预算；R2.4 两项 unknown 修复后变 PASS
        .filter(f => !['R3.1', 'R4.2'].includes(f.ruleCode))
        .map(f => (f.ruleCode === 'R2.4'
            ? { ...f, level: 'PASS' as const, penalty: 0, evidence: {} }
            : f))
    const repairedLedger = buildLedger(repairedFindings)
    return {
        ...base,
        runId: (base.runId ?? 0) + 1,
        score: scoreOf(repairedLedger),
        status: 'CONVERGED',
        iterations: 2,
        findings: repairedFindings,
        repairTrace: MOCK_REPAIR_TRACE,
    }
}

// 修正轨迹 mock：含 accepted=false 的回滚（R2.1 重排未通过字典序）与建议类动作（R4.1）
export const MOCK_REPAIR_TRACE: RepairTraceEntry[] = [
    {
        iteration: 1,
        actionCode: 'REPLACE_POI',
        targetItem: { dayNo: 2, orderNo: 1 },
        failCountBefore: 6,
        failCountAfter: 5,
        weightedPenaltyBefore: 16,
        weightedPenaltyAfter: 11,
        scoreBefore: 84,
        scoreAfter: 89,
        accepted: true,
        reason: '广东省博物馆 → 农讲所纪念馆（相似度 0.91）',
    },
    {
        iteration: 1,
        actionCode: 'REOPTIMIZE_ROUTE',
        targetItem: { dayNo: 2, orderNo: 0 },
        failCountBefore: 5,
        failCountAfter: 4,
        weightedPenaltyBefore: 11,
        weightedPenaltyAfter: 6,
        scoreBefore: 89,
        scoreAfter: 94,
        accepted: true,
        reason: '按 TSP 重排第 2 天路线，绕行指数 1.5 → 1.2',
    },
    {
        iteration: 2,
        actionCode: 'DELETE_ITEM',
        targetItem: { dayNo: 1, orderNo: 2 },
        failCountBefore: 4,
        failCountAfter: 3,
        weightedPenaltyBefore: 6,
        weightedPenaltyAfter: 2,
        scoreBefore: 94,
        scoreAfter: 98,
        accepted: true,
        reason: '删除第 2 项后人均花费 340 → 260，回到预算区间',
    },
    {
        iteration: 2,
        actionCode: 'RESCHEDULE_BY_COMMUTE',
        targetItem: { dayNo: 1, orderNo: 2 },
        failCountBefore: 3,
        failCountAfter: 4,
        weightedPenaltyBefore: 2,
        weightedPenaltyAfter: 5,
        scoreBefore: 98,
        scoreAfter: 96,
        accepted: false,
        reason: '移时后 fail 数上升（3 → 4），字典序劣化，已回滚',
    },
    {
        iteration: 3,
        actionCode: 'ADD_PREFERENCE',
        targetItem: null,
        failCountBefore: 3,
        failCountAfter: 3,
        weightedPenaltyBefore: 2,
        weightedPenaltyAfter: 2,
        scoreBefore: 98,
        scoreAfter: 98,
        accepted: false,
        reason: '偏好覆盖仅能建议：第二天可加一处本地小吃（R4.1），请人工调整',
    },
]

// ------------------------------------------------ 一键修正任务流转 mock

export type RepairPhase = 'IDLE' | 'QUEUED' | 'RUNNING' | 'DONE' | 'NOT_CONVERGED' | 'FAILED'

export interface RepairMockState {
    phase: RepairPhase
    iterations: number
}

// 模拟 QUEUED(1s) → RUNNING(1s) → DONE / NOT_CONVERGED / FAILED；定时器句柄由组件管理
export function advancePhase(phase: RepairPhase, outcome: 'DONE' | 'NOT_CONVERGED' | 'FAILED'): RepairPhase {
    switch (phase) {
        case 'IDLE': return 'QUEUED'
        case 'QUEUED': return 'RUNNING'
        case 'RUNNING': return outcome
        default: return phase
    }
}
