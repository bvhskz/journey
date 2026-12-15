import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step5 from '@/views/steps/Step5.vue'
import Step4 from '@/views/steps/Step4.vue'
import { useTripStore } from '@/store/trip'
import { DEMO_BASE_REPORT, MOCK_REPAIRED_REPORT, MOCK_NOT_CONVERGED_REPORT, MOCK_NOT_CONVERGED_TRACE, buildLedger, buildTop3, scoreOf, advancePhase, repairOutcomeByScenario, actionResult } from '@/demo/phase4Mock'
import type { Finding } from '@/constants'

vi.mock('@/api/trips', () => ({
    createTrip: vi.fn(),
    getTrip: vi.fn(),
}))
vi.mock('@/api/validation', () => ({
    updateTripItems: vi.fn(),
    submitValidation: vi.fn(),
    getValidationJob: vi.fn(),
    getReport: vi.fn(),
}))

function makeRouter() {
    return createRouter({
        history: createWebHashHistory(),
        routes: [
            { path: '/workspace/step5', component: Step5 },
            { path: '/workspace/step4', component: Step4 },
            { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
        ],
    })
}

async function mountStep5() {
    const router = makeRouter()
    await router.push('/workspace/step5')
    await router.isReady()
    const wrapper = mount(Step5, {
        global: { plugins: [ElementPlus, router], stubs: { teleport: true } },
    })
    await flushPromises()
    return { wrapper, router }
}

describe('phase4Mock 纯函数', () => {
    it('账本：unknown 不扣分；R2.1 同日第 3 条封顶仅展示不扣分；不修改入参', () => {
        const findings = JSON.parse(JSON.stringify(DEMO_BASE_REPORT.findings))
        const ledger = buildLedger(findings)
        const r21 = ledger.filter(l => l.entry.ruleCode === 'R2.1')
        expect(r21.length).toBe(3)
        expect(r21[0].actualPenalty).toBe(4)
        expect(r21[1].actualPenalty).toBe(4)
        expect(r21[2].capped).toBe(true)
        expect(r21[2].actualPenalty).toBe(0)
        // 无副作用：未被 buildLedger 改写为封顶态之外的引用（demo 数据第 3 条自带 capped，取第 1 条验证）
        expect(findings.find((f: { ruleCode: string }) => f.ruleCode === 'R1.1')!.capped).toBe(false)
    })

    it('评分公式：演示报告 score = 100 − 34 = 66', () => {
        const ledger = buildLedger(DEMO_BASE_REPORT.findings)
        expect(scoreOf(ledger)).toBe(66)
        expect(DEMO_BASE_REPORT.score).toBe(66)
    })

    it('Top3 聚合：R1.1 -8 第一', () => {
        const top3 = buildTop3(buildLedger(DEMO_BASE_REPORT.findings))
        expect(top3[0]).toMatchObject({ ruleCode: 'R1.1', penalty: 8 })
        expect(top3.length).toBe(3)
    })

    it('R4.2 按天计数（非 trip 级）：同日第 3 条封顶、不同天各计 2 次', () => {
        const findings: Finding[] = [
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
            { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        ]
        const ledger = buildLedger(findings)
        const day1 = ledger.filter(l => l.entry.itemRef?.dayNo === 1)
        expect(day1[0].actualPenalty).toBe(4)
        expect(day1[1].actualPenalty).toBe(4)
        expect(day1[2].capped).toBe(true)
        expect(day1[2].actualPenalty).toBe(0)
        // 第 2 天独立计数，不占第 1 天封顶名额
        expect(ledger[3].actualPenalty).toBe(4)
    })

    it('仅 R4.1 是 trip 级：itemRef=null 计数上限 1，第 2 条封顶', () => {
        const mk = (): Finding => ({ itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 3, capped: false })
        const ledger = buildLedger([mk(), mk()])
        expect(ledger[0].actualPenalty).toBe(3)
        expect(ledger[1].capped).toBe(true)
        expect(ledger[1].actualPenalty).toBe(0)
    })

    it('建议类动作（RESCHEDULE/ADD_PREFERENCE/SWAP_FOR_WEATHER）accepted 恒为 false，M5 自动类可 accepted=true', () => {
        const trace = MOCK_REPAIRED_REPORT.repairTrace ?? []
        const suggestOnly = ['RESCHEDULE_BY_COMMUTE', 'ADD_PREFERENCE', 'SWAP_FOR_WEATHER'] as const
        trace.filter(t => suggestOnly.includes(t.actionCode as typeof suggestOnly[number]))
            .forEach(t => expect(t.accepted).toBe(false))
        // R3.1 目标对齐第 2 天（与 findings 一致）；day1 的 REOPT 是修 R2.4 的另一动作
        const r31 = trace.filter(t => t.actionCode === 'REOPTIMIZE_ROUTE' && /R3\.1/.test(t.reason ?? ''))
        expect(r31.length).toBeGreaterThanOrEqual(1)
        r31.forEach(t => expect(t.targetItem?.dayNo).toBe(2))
        // 至少一条自动动作 accepted=true
        expect(trace.some(t => t.accepted === true)).toBe(true)
    })

    it('轨迹与报告自洽：iterations=轨迹最大轮次，终值 score 对得上', () => {
        expect(MOCK_REPAIRED_REPORT.iterations).toBe(3)
        expect(Math.max(...MOCK_REPAIRED_REPORT.repairTrace!.map(t => t.iteration))).toBe(3)
        // 轨迹含 accepted=false 回滚（MOVE_TO_OPEN 属自动动作）
        const rollback = MOCK_REPAIRED_REPORT.repairTrace!.find(t => !t.accepted && t.actionCode === 'MOVE_TO_OPEN')
        expect(actionResult(rollback!)).toBe('回滚')
        // 建议类动作不写「已回滚」语义
        const suggest = MOCK_REPAIRED_REPORT.repairTrace!.find(t => t.actionCode === 'ADD_PREFERENCE')
        expect(actionResult(suggest!)).toBe('建议')
        // score 链路（封顶口径）：66→74→79→83→(回滚 83→77)→93
        // 第 3 条 DELETE_ITEM 只消 R4.2 的 4 分（第 3 条 R2.1 同日封顶不扣分）
        const trace = MOCK_REPAIRED_REPORT.repairTrace!
        expect(trace.find(t => t.accepted && t.scoreBefore === 79)!.scoreAfter).toBe(83)
        expect(trace.find(t => t.accepted && t.scoreBefore === 83)!.scoreAfter).toBe(93)
        const rollback2 = trace.find(t => !t.accepted && t.actionCode === 'MOVE_TO_OPEN')!
        expect(rollback2.scoreBefore).toBe(83)
        expect(rollback2.scoreAfter).toBe(77)
        // 修正后报告剩余 warn 扣分 R2.1 4 + R4.1 3 = 7 → 93
        expect(buildLedger(MOCK_REPAIRED_REPORT.findings).reduce((a, l) => a + l.actualPenalty, 0)).toBe(7)
        expect(MOCK_REPAIRED_REPORT.score).toBe(93)
    })

    it('not_converged 报告 status 为 NOT_CONVERGED 且保留剩余 fail', () => {
        expect(MOCK_NOT_CONVERGED_REPORT.status).toBe('NOT_CONVERGED')
        expect(MOCK_NOT_CONVERGED_REPORT.findings.some(f => f.level === 'FAIL')).toBe(true)
    })

    it('轨迹指标口径（复审 P1-4）：failCount=FAIL 条数、wp=Σpenalty、终值=报告', () => {
        const trace = MOCK_REPAIRED_REPORT.repairTrace!
        const failOf = (findings: Array<{ level?: string }>) => findings.filter(f => f.level === 'FAIL').length
        const wpOf = (findings: Array<{ penalty?: number }>) => findings.reduce((a, f) => a + (f.penalty ?? 0), 0)
        // 起点与 base 报告一致
        expect(trace[0].failCountBefore).toBe(failOf(DEMO_BASE_REPORT.findings))
        expect(trace[0].weightedPenaltyBefore).toBe(wpOf(DEMO_BASE_REPORT.findings))
        expect(trace[0].scoreBefore).toBe(DEMO_BASE_REPORT.score)
        // 链路连续：每条 before = 上一条 accepted 后的 after（回滚条目回到接受态）
        let cur = { fail: trace[0].failCountBefore, wp: trace[0].weightedPenaltyBefore, score: trace[0].scoreBefore }
        trace.forEach(t => {
            if (!t.accepted) return
            expect(t.failCountBefore).toBe(cur.fail)
            expect(t.weightedPenaltyBefore).toBe(cur.wp)
            expect(t.scoreBefore).toBe(cur.score)
            cur = { fail: t.failCountAfter, wp: t.weightedPenaltyAfter, score: t.scoreAfter }
        })
        // 最后一条被接受的终值 = 修正后报告
        expect(cur.score).toBe(MOCK_REPAIRED_REPORT.score)
        expect(cur.fail).toBe(failOf(MOCK_REPAIRED_REPORT.findings))
        expect(cur.wp).toBe(wpOf(MOCK_REPAIRED_REPORT.findings))
        // 回滚条目：数值与原因同向（劣化时 fail 或 wp 至少一项上升）
        trace.filter(t => !t.accepted && actionResult(t) === '回滚')
            .forEach(t => {
                const worsened = t.failCountAfter > t.failCountBefore || t.weightedPenaltyAfter > t.weightedPenaltyBefore
                expect(worsened).toBe(true)
            })
    })

    it('not_converged 轨迹终值与报告一致（复审 P1-4）', () => {
        const trace = MOCK_NOT_CONVERGED_TRACE
        const accepted = trace.filter(t => t.accepted)
        expect(accepted.length).toBe(1)
        const last = trace[trace.length - 1]
        // 回滚后的当前态仍停在首轮接受后的状态
        const wp = MOCK_NOT_CONVERGED_REPORT.findings.reduce((a, f) => a + (f.penalty ?? 0), 0)
        expect(last.weightedPenaltyBefore).toBe(wp)
        expect(MOCK_NOT_CONVERGED_REPORT.score).toBe(74)
        expect(MOCK_NOT_CONVERGED_REPORT.findings.filter(f => f.level === 'FAIL').length).toBe(1)
        // 回滚条目：scoreBefore 统一 74，scoreAfter < scoreBefore（劣化，数值与 reason 同向）
        trace.filter(t => !t.accepted).forEach(t => {
            expect(t.scoreBefore).toBe(74)
            expect(t.scoreAfter).toBeLessThan(t.scoreBefore)
            expect(t.weightedPenaltyAfter >= t.weightedPenaltyBefore || t.failCountAfter > t.failCountBefore).toBe(true)
        })
        // 三条回滚的 scoreAfter 分别为 68 / 66 / 67
        expect(trace[1].scoreAfter).toBe(68)
        expect(trace[2].scoreAfter).toBe(66)
        expect(trace[3].scoreAfter).toBe(67)
    })

    it('R2.4 由 FAIL 转 PASS 有对应轨迹动作（复审 P1-4）', () => {
        // base 含 R2.4 FAIL；修正后为 PASS；轨迹中必须有接受动作说明其消除
        expect(DEMO_BASE_REPORT.findings.some(f => f.ruleCode === 'R2.4' && f.level === 'FAIL')).toBe(true)
        expect(MOCK_REPAIRED_REPORT.findings.some(f => f.ruleCode === 'R2.4' && f.level === 'PASS')).toBe(true)
        const trace = MOCK_REPAIRED_REPORT.repairTrace!
        expect(trace.some(t => t.accepted && /R2\.4/.test(t.reason ?? ''))).toBe(true)
    })

    it('任务流转 mock：确定性 IDLE→QUEUED→RUNNING→DONE', () => {
        expect(advancePhase('IDLE')).toBe('QUEUED')
        expect(advancePhase('QUEUED')).toBe('RUNNING')
        expect(advancePhase('RUNNING')).toBe('DONE')
        expect(advancePhase('DONE')).toBe('DONE')
        expect(repairOutcomeByScenario('FAILED').report).toBeNull()
    })
})

describe('Step5 页面', () => {
    beforeEach(() => {
        const { state } = useTripStore()
        state.report = null
        state.tripId = null
        state.jobId = null
    })

    it('评分卡：演示模式直接显示分数与未收敛状态', async () => {
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('66')
        expect(wrapper.text()).toContain('/100')
        expect(wrapper.text()).toContain('NOT_CONVERGED')
        expect(wrapper.text()).toContain('演示模式')
    })

    it('score=null 历史报告显示待评分空态', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.jobId = 1
        state.report = { ...JSON.parse(JSON.stringify(DEMO_BASE_REPORT)), score: null, status: null }
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('待评分')
    })

    it('Top3 渲染且点击横条携带 rule query 跳步骤 4', async () => {
        const { wrapper, router } = await mountStep5()
        const row = wrapper.find('.top3-row')
        expect(row.text()).toContain('R1.1')
        await row.trigger('click')
        await flushPromises()
        expect(router.currentRoute.value.path).toBe('/workspace/step4')
        expect(router.currentRoute.value.query.rule).toBe('R1.1')
    })

    it('账本封顶标记与行点击跳步骤 4（评审 P2-1）：jsdom 下 el-table 不渲染 tbody，直接验证 goStep4ByRow', async () => {
        const { wrapper, router } = await mountStep5()
        const vm = wrapper.vm as unknown as { goStep4ByRow: (f: Finding) => void }
        const f = DEMO_BASE_REPORT.findings.find(x => x.ruleCode === 'R2.1')!
        vm.goStep4ByRow(JSON.parse(JSON.stringify(f)))
        await flushPromises()
        expect(router.currentRoute.value.path).toBe('/workspace/step4')
        expect(router.currentRoute.value.query.rule).toBe('R2.1')
        expect(router.currentRoute.value.query.day).toBe('1')
        // 账本区块存在（含封顶说明文案；el-table 主体在 jsdom 不渲染）
        expect(wrapper.text()).toContain('扣分账本')
    })

    it('一键修正确定性收敛：完成后评分卡/Top3/账本/轨迹统一为修正后版本', async () => {
        vi.useFakeTimers()
        try {
            const { wrapper } = await mountStep5()
            await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
            const btn = wrapper.find('.repair-row button')
            expect(btn.attributes('disabled')).toBeUndefined()
            await btn.trigger('click')
            await vi.advanceTimersByTimeAsync(2100)
            await flushPromises()
            await vi.waitFor(() => {
                // 修正后自动切到 fixed：评分卡显示 93/已收敛/迭代 3
                expect(wrapper.text()).toContain('93')
                expect(wrapper.text()).toContain('已收敛 CONVERGED')
                expect(wrapper.text()).toContain('迭代次数：3')
                // Top3 不再有 R1.1（PASS 不扣分）
                expect(wrapper.find('.top3-row').text()).not.toContain('R1.1')
                // 轨迹可见（含建议类 accepted=false）
                expect(wrapper.text()).toContain('建议')
                // 按钮文案随状态变化
                expect(wrapper.text()).toContain('已收敛 · 无剩余 fail')
            })
        } finally {
            vi.useRealTimers()
        }
    })

    it('not_converged 场景：phase 落 NOT_CONVERGED，持久提示可达且可重新修正（复审 P2）', async () => {
        vi.useFakeTimers()
        try {
            const { wrapper } = await mountStep5()
            const vm = wrapper.vm as unknown as { setScenario: (v: 'CONVERGED' | 'NOT_CONVERGED' | 'FAILED') => void }
            vm.setScenario('NOT_CONVERGED')
            await wrapper.find('.repair-row button').trigger('click')
            await vi.advanceTimersByTimeAsync(2100)
            await flushPromises()
            await vi.waitFor(() => {
                expect(wrapper.text()).toContain('74')
                expect(wrapper.text()).toContain('未收敛 NOT_CONVERGED')
                // 持久提示（phase === 'NOT_CONVERGED' 分支可达）
                expect(wrapper.text()).toContain('3 轮迭代未收敛')
                // 按钮文案与可重新修正
                expect(wrapper.text()).toContain('未收敛 · 重新修正')
                const btn = wrapper.find('.repair-row button')
                expect(btn.attributes('disabled')).toBeUndefined()
            })
        } finally {
            vi.useRealTimers()
        }
    })

    it('恢复演示：重置后按钮恢复可点、对比消失（真实 timer，避开 ElSelect 与 fake timer 冲突）', async () => {
        const { wrapper } = await mountStep5()
        const btn = () => wrapper.findAll('button').find(b => b.text() === '一键修正')!
        await btn().trigger('click')
        await vi.waitFor(() => {
            expect(wrapper.text()).toContain('修正前后对比')
        }, { timeout: 5000 })
        const resetBtn = wrapper.findAll('button').find(b => b.text().includes('恢复演示'))!
        await resetBtn.trigger('click')
        await flushPromises()
        expect(wrapper.find('.repair-row button').attributes('disabled')).toBeUndefined()
        expect(wrapper.text()).not.toContain('修正前后对比')
    })
})
