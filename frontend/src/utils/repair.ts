/**
 * 4.7 生产模块：步骤 5 / 报告页共用的展示与计算逻辑（自 4.2 的 phase4Mock 迁出）。
 * 封顶口径：以 findings[].capped 为权威标记（后端 ScoringPolicy.applyCaps 落库前回填），
 * 前端不按展示顺序重算封顶（展示排序可能与后端 applyCaps 顺序不同）。
 */
import type { components } from '@/api/types.gen'

type Finding = components['schemas']['Finding']
type RepairTraceEntry = components['schemas']['RepairTraceEntry']
type ActionCode = components['schemas']['ActionCode']

// ------------------------------------------------ 动作码 → 中文标签（M5 自动执行 4 种，其余仅建议）

export const ACTION_LABEL: Record<ActionCode, string> = {
    REPLACE_POI: '替换 POI（R1.1）',
    MOVE_TO_OPEN: '移至开放时段（R2.3）',
    RESCHEDULE_BY_COMMUTE: '按通勤重排（R2.1·建议）',
    REOPTIMIZE_ROUTE: '重排路线（R3.1）',
    DELETE_ITEM: '删除项（R2.4）',
    ADD_PREFERENCE: '补偏好标签（R4.1·建议）',
    SWAP_FOR_WEATHER: '换天气备选（W1·建议）',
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

export function targetLabel(entry: RepairTraceEntry): string {
    if (!entry.targetItem) return '行程级'
    const { dayNo, orderNo } = entry.targetItem
    if (orderNo === 0) return `第 ${dayNo} 天 · 日级`
    return `第 ${dayNo} 天 · 第 ${orderNo} 项`
}

// ------------------------------------------------ 扣分账本（capped 权威标记）

export interface LedgerRow {
    entry: Finding
    /** 原始 penalty（保留用于展示），被封顶时实际扣 0 */
    actualPenalty: number
    capped: boolean
}

// 仅 WARN/FAIL 计分；capped=true 标「已封顶」且实际扣 0；unknown/NA 不扣
export function buildLedger(findings: Finding[]): LedgerRow[] {
    return findings.map(f => {
        const deducted = f.level === 'FAIL' || f.level === 'WARN'
        const capped = deducted && f.capped === true
        return {
            entry: f,
            actualPenalty: deducted && !capped ? (f.penalty ?? 0) : 0,
            capped,
        }
    })
}

export function scoreOf(ledger: LedgerRow[]): number {
    const sum = ledger.reduce((acc, l) => acc + l.actualPenalty, 0)
    return Math.round(Math.min(100, Math.max(0, 100 - sum)))
}

export interface Top3Row {
    ruleCode: string
    penalty: number
    count: number
}

export function buildTop3(ledger: LedgerRow[]): Top3Row[] {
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
