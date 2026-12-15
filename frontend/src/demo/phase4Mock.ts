/**
 * 阶段四 4.2 步骤 5「评分与修正」全交互 mock（返修版，自洽数据）。
 * 4.7 真接线时整体替换/删除本文件：
 *   POST /api/trips/{id}/repair → 轮询 GET /api/validation-jobs/{jobId} → 刷新报告（GET /api/trips/{id}/report?runId=）
 * 类型全部取自契约 v4 的 components['schemas']，禁止自定义重复类型。
 *
 * 数据自洽性（评审 P1-1/P1-2/P1-4）：
 * - 演示报告 DEMO_BASE_REPORT 有 score/status/FAIL，评分卡可直接演示；
 * - R2.1 同日 3 条，第 3 条封顶（capped=true、实际扣分 0）；
 * - 轨迹逐轮 fail/惩罚/score 从 base 值出发，终值 = 修正后报告；
 * - iterations = 轨迹最大轮次（3）。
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

// ------------------------------------------------ 演示报告（基于 MOCK_REPORT 深拷贝构造，不改 shared samples.ts）

type LedgerRow = { entry: Finding; actualPenalty: number; capped: boolean }

// 封顶口径：同一规则同一天最多计 2 次，trip 级规则最多 1 次；第 3 条起 capped=true 仅展示不扣分；unknown/NA 不扣
// 纯函数：不修改入参（评审 P2-3）
export function buildLedger(findings: Finding[]): LedgerRow[] {
    const perDayCount = new Map<string, number>()
    return findings.map(f => {
        const dayNo = f.itemRef?.dayNo ?? 0
        const key = `${f.ruleCode}|${dayNo}`
        const limit = f.itemRef ? 2 : 1
        const n = perDayCount.get(key) ?? 0
        perDayCount.set(key, n + 1)
        const deducted = f.level === 'FAIL' || f.level === 'WARN'
        const capped = deducted && n >= limit
        const actualPenalty = deducted && !capped ? (f.penalty ?? 0) : 0
        return { entry: f, actualPenalty, capped }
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

/**
 * 演示用 base 报告：有 score/status/FAIL；R2.1 同日 3 条（第 3 条封顶）。
 * 扣分账本：R1.1 FAIL 8 + R2.4 FAIL 6 + R2.1 WARN 4 + R2.1 WARN 4（同日第 2 条）+ R2.1 封顶 0
 *   + R3.1 5 + R4.1 3 + R4.2 4 = 34 → score = 66；FAIL 2 条、failCount 起 6（R1.1/R2.4 fail + 4 条 warn 修正候选口径）
 * 此处 fail 计数与轨迹对齐：base failCount = 6（2 FAIL + 4 条可修正 WARN）
 */
function buildDemoBaseReport(): Report {
    const r21 = (orderNo: number, penalty: number, poi: string): Finding => ({
        itemRef: { dayNo: 1, orderNo },
        ruleCode: 'R2.1',
        ruleVersion: '1.0.0',
        level: 'WARN',
        evidence: { poiName: poi, declaredCommuteMin: 25, actualCommuteMin: 40 },
        suggestion: '把该项后移 15 分钟，或改为步行',
        penalty,
        capped: false,
    })
    return {
        runId: 9001,
        tripId: 1,
        rulesetVersion: '1.0.0',
        configHash: '8f3ac27d',
        score: 66,
        status: 'NOT_CONVERGED',
        iterations: 0,
        repairTrace: [],
        findings: [
            { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'FAIL', evidence: { poiName: '永庆坊', issue: 'POI 检索失败' }, suggestion: '替换为相似 POI', penalty: 8, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'FAIL', evidence: { reason: 'AMAP_TIMEOUT' }, suggestion: '重跑或手动补充通勤时长', penalty: 6, capped: false },
            r21(1, 4, '陈家祠'),
            r21(2, 4, '永庆坊'),
            { ...r21(3, 4, '上下九步行街'), capped: true },
            { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R3.1', ruleVersion: '1.0.0', level: 'WARN', evidence: { itemCount: 4, actual: 18.6, best: 12.4, index: 1.5, threshold: 1.4 }, suggestion: '把第 3、4 项互换，减少折返', penalty: 5, capped: false },
            { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: { preferenceCount: 2, hitTags: ['博物馆'], missedTags: ['美食'], coverage: 0.5, threshold: 0.6 }, suggestion: '第二天加一处本地小吃，提升偏好覆盖', penalty: 3, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: { perCapita: 340, budgetMin: 100, budgetMax: 300 }, suggestion: '把其中一项改为免费景点，控制人均花费', penalty: 4, capped: false },
        ],
        inputSnapshot: {
            tripId: 1, destination: '广州', startDate: '2026-12-12', pace: 'STANDARD',
            budgetMin: 100, budgetMax: 300, transportMode: 'TRANSIT', status: 'READY',
            rulesetVersion: '1.0.0', origin: { name: '广州南站' }, tags: ['博物馆', '美食'],
            days: [
                { dayNo: 1, date: '2026-12-12', dayStartTime: '09:00', items: [] },
                { dayNo: 2, date: '2026-12-13', dayStartTime: '09:00', items: [] },
            ],
        },
        reportSnapshot: {
            days: [
                {
                    dayNo: 1, date: '2026-12-12', dayStartTime: '09:00', daySpanMin: 480, bbox: null,
                    items: [
                        { orderNo: 1, poiName: '陈家祠', durationMin: 90, durationSource: 'poi_category_rule@v1', environment: 'INDOOR', bufferMin: 10, computedStartTime: '09:00', computedEndTime: '10:30', commuteMin: null },
                        { orderNo: 2, poiName: '永庆坊', durationMin: 100, durationSource: 'fallback_rule', environment: 'OUTDOOR', bufferMin: 10, computedStartTime: '11:10', computedEndTime: '12:50', commuteMin: 40, declaredCommuteMin: 25 },
                    ],
                },
                {
                    dayNo: 2, date: '2026-12-13', dayStartTime: '09:00', daySpanMin: 420, bbox: null,
                    items: [
                        { orderNo: 1, poiName: '广东省博物馆', durationMin: 120, durationSource: 'poi_category_rule@v1', environment: 'INDOOR', bufferMin: 10, computedStartTime: '17:40', computedEndTime: '19:40', commuteMin: 30 },
                    ],
                },
            ],
        },
        datasourceVersions: {
            commute: 'amap@v3', tags: 'local@v1', knowledge: 'kb@v2', categoryRules: '1.0.0',
            ruleset: '1.0.0', configHash: '8f3ac27d', amap: 'rest@v5', llm: 'mock',
        },
    }
}

// 修正后报告：R1.1 替换消 FAIL、R3.1 重排消 WARN、R4.2 删项消 WARN → 剩 R2.1 4 + R4.1 3 = 7 → score 93
export const MOCK_REPAIRED_REPORT: Report = {
    ...buildDemoBaseReport(),
    runId: 9002,
    score: 93,
    status: 'CONVERGED',
    iterations: 3,
    findings: [
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'PASS', evidence: { replacedWith: '农讲所纪念馆' }, suggestion: '', penalty: 0, capped: false },
        { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: { poiName: '陈家祠', declaredCommuteMin: 25, actualCommuteMin: 40 }, suggestion: '把该项后移 15 分钟，或改为步行', penalty: 4, capped: false },
        { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: { preferenceCount: 2, hitTags: ['博物馆'], missedTags: ['美食'], coverage: 0.5, threshold: 0.6 }, suggestion: '第二天加一处本地小吃，提升偏好覆盖', penalty: 3, capped: false },
    ],
}

export const DEMO_BASE_REPORT: Report = buildDemoBaseReport()

// not_converged 演示报告：仅第 1 轮 REPLACE_POI 接受（消 R1.1 FAIL），其余轮回滚
// → FAIL 1 条（R2.4）；wp = 6+4+4+4+5+3+4 = 30；封顶后实际扣分 = 6+4+4+0+5+3+4 = 26 → score 74
export const MOCK_NOT_CONVERGED_REPORT: Report = {
    ...buildDemoBaseReport(),
    runId: 9002,
    score: 74,
    status: 'NOT_CONVERGED',
    iterations: 3,
    findings: DEMO_BASE_REPORT.findings.filter(f => f.ruleCode !== 'R1.1' || f.itemRef?.orderNo !== 2),
}

// 修正轨迹：指标口径与报告严格同源（复审 P1-4）：
//   failCount = findings 中 level=FAIL 的条数；weightedPenalty = Σ 所有 findings.penalty（含被封顶行，不含 unknown/NA）；
//   score = 100 − Σ 封顶后实际扣分。每条 findings 变化均可对应到某个动作，最后一条被接受的终值 = 修正后报告。
//
// base 报告：FAIL 2 条（R1.1/R2.4）；wp = 8+6+4+4+4+5+3+4 = 38；score = 66
// 修正后报告：FAIL 0 条；wp = 4+3 = 7；score = 93
export const MOCK_REPAIR_TRACE: RepairTraceEntry[] = [
    {
        iteration: 1,
        actionCode: 'REPLACE_POI',
        targetItem: { dayNo: 1, orderNo: 2 },
        failCountBefore: 2,
        failCountAfter: 1,
        weightedPenaltyBefore: 38,
        weightedPenaltyAfter: 30,
        scoreBefore: 66,
        scoreAfter: 74,
        accepted: true,
        reason: '永庆坊（检索失败）→ 农讲所纪念馆（相似度 0.91），R1.1 由 FAIL 转 PASS；新 POI 通勤仍偏差 40 分钟，对应 R2.1 保留待后续重排',
    },
    {
        iteration: 2,
        actionCode: 'REOPTIMIZE_ROUTE',
        targetItem: { dayNo: 2, orderNo: 0 },
        failCountBefore: 1,
        failCountAfter: 1,
        weightedPenaltyBefore: 30,
        weightedPenaltyAfter: 25,
        scoreBefore: 74,
        scoreAfter: 79,
        accepted: true,
        reason: '按 TSP 重排第 2 天路线，绕行指数 1.5 → 1.2（R3.1 WARN 转 PASS，−5）',
    },
    {
        iteration: 2,
        actionCode: 'DELETE_ITEM',
        targetItem: { dayNo: 1, orderNo: 3 },
        failCountBefore: 1,
        failCountAfter: 1,
        weightedPenaltyBefore: 25,
        weightedPenaltyAfter: 17,
        scoreBefore: 79,
        scoreAfter: 83,
        accepted: true,
        reason: '删除第 1 天第 3 项上下九步行街：人均花费 340 → 260 回到预算区间（R4.2 消除，−4）；同日第 3 条 R2.1 属同日封顶行实际扣分为 0，未封顶惩罚和 −8 但 score 仅 −4',
    },
    {
        iteration: 3,
        actionCode: 'MOVE_TO_OPEN',
        targetItem: { dayNo: 1, orderNo: 1 },
        failCountBefore: 1,
        failCountAfter: 2,
        weightedPenaltyBefore: 17,
        weightedPenaltyAfter: 23,
        scoreBefore: 83,
        scoreAfter: 77,
        accepted: false,
        reason: '把陈家祠移至开放时段与博物馆预约时段冲突，新增 1 条 R2.3 FAIL（fail 数 1 → 2），字典序劣化，已回滚',
    },
    {
        iteration: 3,
        actionCode: 'REOPTIMIZE_ROUTE',
        targetItem: { dayNo: 1, orderNo: 0 },
        failCountBefore: 1,
        failCountAfter: 0,
        weightedPenaltyBefore: 17,
        weightedPenaltyAfter: 7,
        scoreBefore: 83,
        scoreAfter: 93,
        accepted: true,
        reason: '全天通勤重算成功：R2.4（AMAP_TIMEOUT）由 FAIL 转 PASS（−6），第 1 天第 2 项（农讲所）R2.1 偏差同步修正（−4）；剩余 R2.1 一条与 R4.1 待人工确认',
    },
    {
        iteration: 3,
        actionCode: 'RESCHEDULE_BY_COMMUTE',
        targetItem: { dayNo: 1, orderNo: 1 },
        failCountBefore: 0,
        failCountAfter: 0,
        weightedPenaltyBefore: 7,
        weightedPenaltyAfter: 7,
        scoreBefore: 93,
        scoreAfter: 93,
        accepted: false,
        reason: 'R2.1 剩余偏差 15 分钟属可容忍范围，仅建议：后移至 11:25 出发（需人工确认，不自动执行）',
    },
    {
        iteration: 3,
        actionCode: 'ADD_PREFERENCE',
        targetItem: null,
        failCountBefore: 0,
        failCountAfter: 0,
        weightedPenaltyBefore: 7,
        weightedPenaltyAfter: 7,
        scoreBefore: 93,
        scoreAfter: 93,
        accepted: false,
        reason: '偏好覆盖仅能建议：第二天加一处本地小吃（R4.1），请人工调整',
    },
]

// 展开构造不继承 repairTrace（base 未修正为空），修正后报告显式挂上轨迹
MOCK_REPAIRED_REPORT.repairTrace = MOCK_REPAIR_TRACE

// not_converged 轨迹：仅第 1 轮 REPLACE_POI 被接受，其余全部回滚 → 当前态停在首轮接受后
// （FAIL 1 条 R2.4；wp = 6+4+4+4+5+3+4 = 30；实际扣分 26 → score 74；回滚条目数值与原因同向）
export const MOCK_NOT_CONVERGED_TRACE: RepairTraceEntry[] = [
    MOCK_REPAIR_TRACE[0],
    {
        ...MOCK_REPAIR_TRACE[1],
        failCountBefore: 1, failCountAfter: 2,
        weightedPenaltyBefore: 30, weightedPenaltyAfter: 36,
        scoreBefore: 74, scoreAfter: 68,
        accepted: false,
        reason: '重排后第 2 天出现更优解与新绕行项并存，未封顶惩罚和上升（30 → 36），字典序劣化，已回滚',
    },
    {
        ...MOCK_REPAIR_TRACE[2],
        failCountBefore: 1, failCountAfter: 2,
        weightedPenaltyBefore: 30, weightedPenaltyAfter: 38,
        scoreBefore: 74, scoreAfter: 66,
        accepted: false,
        reason: '删除上下九步行街会命中必访约束触发新增 R2.5 FAIL（fail 数 1 → 2），字典序劣化，已回滚',
    },
    {
        ...MOCK_REPAIR_TRACE[3],
        failCountBefore: 1, failCountAfter: 2,
        weightedPenaltyBefore: 30, weightedPenaltyAfter: 37,
        scoreBefore: 74, scoreAfter: 67,
        accepted: false,
        reason: '把陈家祠移至开放时段与博物馆预约时段冲突，新增 1 条 R2.3 FAIL（fail 数 1 → 2），字典序劣化，已回滚',
    },
]

// not_converged 报告：第 1 轮接受后挂未收敛轨迹
MOCK_NOT_CONVERGED_REPORT.repairTrace = MOCK_NOT_CONVERGED_TRACE

// ------------------------------------------------ 一键修正任务流转 mock（确定性主路径，评审 P1-3）

export type RepairPhase = 'IDLE' | 'QUEUED' | 'RUNNING' | 'DONE' | 'NOT_CONVERGED' | 'FAILED'

// 模拟 QUEUED(1s) → RUNNING(1s) → 终态；确定性，演示可复现
export function advancePhase(phase: RepairPhase): RepairPhase {
    switch (phase) {
        case 'IDLE': return 'QUEUED'
        case 'QUEUED': return 'RUNNING'
        case 'RUNNING': return 'DONE'
        default: return phase
    }
}

/** 未收敛/失败后允许重新修正：phase 回 IDLE（评审 P2 未收敛按钮文案） */
export function resetRepairPhase(phase: RepairPhase): RepairPhase {
    return phase === 'NOT_CONVERGED' || phase === 'FAILED' ? 'IDLE' : phase
}

/** not_converged / failed 演示入口（页面按场景切换，确定性） */
export function repairOutcomeByScenario(scenario: 'CONVERGED' | 'NOT_CONVERGED' | 'FAILED'): {
    report: Report | null
    trace: RepairTraceEntry[]
    error?: string
} {
    if (scenario === 'CONVERGED') return { report: MOCK_REPAIRED_REPORT, trace: MOCK_REPAIR_TRACE }
    if (scenario === 'NOT_CONVERGED') return { report: MOCK_NOT_CONVERGED_REPORT, trace: MOCK_NOT_CONVERGED_TRACE }
    return { report: null, trace: [], error: 'AMAP_TIMEOUT' }
}
