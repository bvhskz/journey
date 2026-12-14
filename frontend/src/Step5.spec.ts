import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step5 from '@/views/steps/Step5.vue'
import Step4 from '@/views/steps/Step4.vue'
import { useTripStore } from '@/store/trip'
import { MOCK_REPORT } from '@/demo/samples'
import { buildLedger, buildTop3, scoreOf, buildRepairedReport, advancePhase } from '@/demo/phase4Mock'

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
    beforeEach(() => {
        const { state } = useTripStore()
        state.report = JSON.parse(JSON.stringify(MOCK_REPORT))
        state.tripId = 1
        state.jobId = 1
    })

    it('账本：unknown 不扣分，封顶第 3 条起仅展示不扣分', () => {
        const findings = JSON.parse(JSON.stringify(MOCK_REPORT.findings))
        // 造同日第 3 条同规则（R2.1 day1）验证封顶
        findings.push({ ...findings[0], penalty: 4 })
        findings.push({ ...findings[0], penalty: 4 })
        const ledger = buildLedger(findings)
        const r21 = ledger.filter(l => l.entry.ruleCode === 'R2.1')
        expect(r21[0].actualPenalty).toBe(4)
        expect(r21[1].actualPenalty).toBe(4)
        expect(r21[2].entry.capped).toBe(true)
        expect(r21[2].actualPenalty).toBe(0)
        // R2.4 unknown 两项均不扣
        expect(ledger.filter(l => l.entry.ruleCode === 'R2.4').every(l => l.actualPenalty === 0)).toBe(true)
        // R4.1 trip 级（itemRef=null）：只允许 1 次
        const r41 = ledger.filter(l => l.entry.ruleCode === 'R4.1')
        expect(r41[0].actualPenalty).toBe(3)
    })

    it('评分公式：score = round(clamp(100 − ΣcappedPenalty, 0, 100))', () => {
        const ledger = buildLedger(JSON.parse(JSON.stringify(MOCK_REPORT.findings)))
        // 4 + 5 + 3 + 4 = 16（unknown 不扣）
        expect(scoreOf(ledger)).toBe(84)
    })

    it('Top3 聚合：按实际扣分排序取前三', () => {
        const top3 = buildTop3(buildLedger(JSON.parse(JSON.stringify(MOCK_REPORT.findings))))
        expect(top3.map(r => r.ruleCode)).toEqual(['R3.1', 'R2.1', 'R4.2'])
        expect(top3[0]).toMatchObject({ ruleCode: 'R3.1', penalty: 5, count: 1 })
    })

    it('修正后报告：runId 递增、score 上升、含轨迹', () => {
        const base = JSON.parse(JSON.stringify(MOCK_REPORT))
        base.score = 84
        base.status = 'NOT_CONVERGED'
        const fixed = buildRepairedReport(base)
        expect(fixed.runId).toBe(base.runId + 1)
        expect(fixed.score).toBeGreaterThan(base.score)
        expect(fixed.repairTrace.length).toBeGreaterThan(0)
        expect(fixed.findings.some(f => f.ruleCode === 'R3.1')).toBe(false)
    })

    it('任务流转 mock：IDLE→QUEUED→RUNNING→终态', () => {
        expect(advancePhase('IDLE', 'DONE')).toBe('QUEUED')
        expect(advancePhase('QUEUED', 'DONE')).toBe('RUNNING')
        expect(advancePhase('RUNNING', 'NOT_CONVERGED')).toBe('NOT_CONVERGED')
        expect(advancePhase('DONE', 'DONE')).toBe('DONE')
    })
})

describe('Step5 页面', () => {
    beforeEach(() => {
        const { state } = useTripStore()
        state.report = JSON.parse(JSON.stringify(MOCK_REPORT))
        state.tripId = 1
        state.jobId = 1
    })

    it('评分卡：score=null 历史报告显示待评分空态；有分报告显示分数', async () => {
        const { wrapper } = await mountStep5()
        // MOCK_REPORT 的 score/status 为 null → 待评分空态
        expect(wrapper.text()).toContain('待评分')
        const { state } = useTripStore()
        state.report = { ...JSON.parse(JSON.stringify(MOCK_REPORT)), score: 84, status: 'NOT_CONVERGED' }
        const w2 = await mountStep5()
        expect(w2.wrapper.text()).toContain('84')
        expect(w2.wrapper.text()).toContain('/100')
        expect(w2.wrapper.text()).toContain('NOT_CONVERGED')
    })

    it('Top3 渲染且点击横条携带 rule query 跳步骤 4', async () => {
        const { wrapper, router } = await mountStep5()
        const row = wrapper.find('.top3-row')
        expect(row.exists()).toBe(true)
        await row.trigger('click')
        await flushPromises()
        expect(router.currentRoute.value.path).toBe('/workspace/step4')
        expect(router.currentRoute.value.query.rule).toBeTruthy()
    })

    it('账本渲染封顶标记与空账本态（满分）', async () => {
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('扣分账本')
        const { state } = useTripStore()
        state.report = { ...JSON.parse(JSON.stringify(MOCK_REPORT)), findings: [] }
        const w2 = await mountStep5()
        expect(w2.wrapper.text()).toContain('满分')
    })

    it('已收敛报告一键修正禁用且文案为已收敛', async () => {
        const { state } = useTripStore()
        state.report = { ...JSON.parse(JSON.stringify(MOCK_REPORT)), score: 100, status: 'CONVERGED' }
        const { wrapper } = await mountStep5()
        const btn = wrapper.find('.repair-row button')
        expect(btn.attributes('disabled')).toBeDefined()
        expect(wrapper.text()).toContain('已收敛 · 无剩余 fail')
    })

    it('一键修正流转完成：出现前后对比与轨迹（含 accepted=false）', async () => {
        vi.spyOn(Math, 'random').mockReturnValue(0) // 强制 outcome=DONE
        vi.useFakeTimers()
        try {
            const { wrapper } = await mountStep5()
            const btn = wrapper.find('.repair-row button')
            expect(btn.attributes('disabled')).toBeUndefined()
            await btn.trigger('click')
            await vi.advanceTimersByTimeAsync(1100)
            await flushPromises()
            await vi.advanceTimersByTimeAsync(1100)
            await flushPromises()
            expect(wrapper.text()).toContain('修正前后对比')
            expect(wrapper.text()).toContain('84 → 93')
            // 修正前版本展示未修正空态
            expect(wrapper.text()).toContain('本次校验未执行自动修正')
            const vm = wrapper.vm as unknown as { switchVersion: (v: 'base' | 'fixed') => void }
            vm.switchVersion('fixed')
            await flushPromises()
            expect(wrapper.text()).toContain('迭代轨迹')
            expect(wrapper.text()).toContain('建议')
            expect(wrapper.text()).toContain('修正后版本（v2）')
        } finally {
            vi.useRealTimers()
            vi.restoreAllMocks()
        }
    })

    it('恢复演示：重置后按钮恢复可点、对比消失', async () => {
        vi.useFakeTimers()
        try {
            const { wrapper } = await mountStep5()
            await wrapper.find('.repair-row button').trigger('click')
            await vi.advanceTimersByTimeAsync(2200)
            await flushPromises()
            const resetBtn = wrapper.findAll('button').find(b => b.text().includes('恢复演示'))!
            await resetBtn.trigger('click')
            await flushPromises()
            expect(wrapper.find('.repair-row button').attributes('disabled')).toBeUndefined()
            expect(wrapper.text()).not.toContain('修正前后对比')
        } finally {
            vi.useRealTimers()
            vi.restoreAllMocks()
        }
    })
})
