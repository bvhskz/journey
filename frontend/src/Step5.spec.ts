import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step5 from '@/views/steps/Step5.vue'
import Step4 from '@/views/steps/Step4.vue'
import { useTripStore } from '@/store/trip'
import { buildLedger, buildTop3, scoreOf, actionResult, AUTO_ACTION_CODES } from '@/utils/repair'
import type { components } from '@/api/types.gen'

type Report = components['schemas']['Report']
type Finding = components['schemas']['Finding']
type RepairTraceEntry = components['schemas']['RepairTraceEntry']

// ---------------------------------------------------------------- 测试数据（契约 v4 形状）

const BASE_REPORT: Report = {
    runId: 101,
    tripId: 1,
    rulesetVersion: '1.0.0',
    configHash: 'h1',
    score: 72,
    status: 'NOT_CONVERGED',
    iterations: 0,
    repairTrace: [],
    findings: [
        { itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'FAIL', evidence: {}, suggestion: '', penalty: 8, capped: false },
        { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R3.1', ruleVersion: '1.0.0', level: 'FAIL', evidence: {}, suggestion: '', penalty: 5, capped: false },
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: true },
        { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'UNKNOWN', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 3, capped: false },
    ],
} as unknown as Report

const FIXED_REPORT: Report = {
    ...JSON.parse(JSON.stringify(BASE_REPORT)),
    runId: 102,
    score: 89,
    status: 'CONVERGED',
    iterations: 3,
    findings: [
        { itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R3.1', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: { dayNo: 2, orderNo: 0 }, ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, suggestion: '', penalty: 0, capped: false },
        { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 3, capped: false },
    ],
} as unknown as Report

const TRACE: RepairTraceEntry[] = [
    { iteration: 1, actionCode: 'REPLACE_POI', targetItem: { dayNo: 1, orderNo: 1 }, failCountBefore: 2, failCountAfter: 1, weightedPenaltyBefore: 34, weightedPenaltyAfter: 26, scoreBefore: 66, scoreAfter: 74, accepted: true, reason: 'R1.1 替换为合规 POI' },
    { iteration: 1, actionCode: 'REOPTIMIZE_ROUTE', targetItem: { dayNo: 2, orderNo: 0 }, failCountBefore: 1, failCountAfter: 1, weightedPenaltyBefore: 26, weightedPenaltyAfter: 26, scoreBefore: 74, scoreAfter: 74, accepted: false, reason: '字典序无改善，已回滚' },
    { iteration: 2, actionCode: 'DELETE_ITEM', targetItem: { dayNo: 1, orderNo: 3 }, failCountBefore: 1, failCountAfter: 1, weightedPenaltyBefore: 26, weightedPenaltyAfter: 22, scoreBefore: 74, scoreAfter: 83, accepted: true, reason: 'R4.2 −4（第 3 条 R2.1 同日封顶不扣分）' },
    { iteration: 2, actionCode: 'MOVE_TO_OPEN', targetItem: { dayNo: 1, orderNo: 2 }, failCountBefore: 1, failCountAfter: 2, weightedPenaltyBefore: 22, weightedPenaltyAfter: 28, scoreBefore: 83, scoreAfter: 77, accepted: false, reason: '移动后引入 R2.3，字典序劣化，已回滚' },
    { iteration: 3, actionCode: 'REOPTIMIZE_ROUTE', targetItem: { dayNo: 1, orderNo: 0 }, failCountBefore: 1, failCountAfter: 0, weightedPenaltyBefore: 22, weightedPenaltyAfter: 7, scoreBefore: 83, scoreAfter: 93, accepted: true, reason: 'R2.4 FAIL→PASS，R2.1 消除' },
    { iteration: 3, actionCode: 'ADD_PREFERENCE', targetItem: null, failCountBefore: 0, failCountAfter: 0, weightedPenaltyBefore: 7, weightedPenaltyAfter: 7, scoreBefore: 93, scoreAfter: 93, accepted: false, reason: 'R4.1 建议补充偏好标签' },
    { iteration: 3, actionCode: 'SWAP_FOR_WEATHER', targetItem: { dayNo: 2, orderNo: 1 }, failCountBefore: 0, failCountAfter: 0, weightedPenaltyBefore: 7, weightedPenaltyAfter: 7, scoreBefore: 93, scoreAfter: 93, accepted: false, reason: 'W1 建议换天气备选' },
]

// ---------------------------------------------------------------- mock API

const submitRepairMock = vi.fn()
const getValidationJobMock = vi.fn()
const getReportMock = vi.fn()

vi.mock('@/api/validation', () => ({
    submitRepair: (...a: unknown[]) => submitRepairMock(...a),
    getValidationJob: (...a: unknown[]) => getValidationJobMock(...a),
    getReport: (...a: unknown[]) => getReportMock(...a),
    updateTripItems: vi.fn(),
    submitValidation: vi.fn(),
}))
vi.mock('@/api/trips', () => ({
    createTrip: vi.fn(),
    getTrip: vi.fn(),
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

const activeWrappers: { unmount: () => void }[] = []

async function mountStep5() {
    const router = makeRouter()
    await router.push('/workspace/step5')
    await router.isReady()
    const wrapper = mount(Step5, {
        global: { plugins: [ElementPlus, router], stubs: { teleport: true } },
    })
    activeWrappers.push(wrapper)
    await flushPromises()
    return { wrapper, router }
}

// ---------------------------------------------------------------- 纯函数（4.7 迁移后语义）

describe('utils/repair 纯函数', () => {
    it('账本：unknown 不扣分；capped 权威标记扣 0；不按展示顺序重算封顶', () => {
        const findings = JSON.parse(JSON.stringify(BASE_REPORT.findings))
        const ledger = buildLedger(findings)
        expect(ledger[0].actualPenalty).toBe(8)        // R1.1 FAIL
        expect(ledger[2].actualPenalty).toBe(4)        // R2.1 未封顶
        expect(ledger[5].capped).toBe(true)            // 第 3 条 R2.1 后端已封顶
        expect(ledger[5].actualPenalty).toBe(0)
        expect(ledger[6].actualPenalty).toBe(0)        // R2.4 unknown 不扣
        // 无副作用
        expect(findings[0].capped).toBe(false)
    })

    it('评分公式：score = 100 − Σ(实际扣分) = 72（封顶行不扣）', () => {
        const ledger = buildLedger(BASE_REPORT.findings)
        expect(scoreOf(ledger)).toBe(72)
        expect(buildLedger(FIXED_REPORT.findings).reduce((a, l) => a + l.actualPenalty, 0)).toBe(7)
    })

    it('Top3 聚合：R1.1 -8 第一，unknown 不入榜', () => {
        const top3 = buildTop3(buildLedger(BASE_REPORT.findings))
        expect(top3[0]).toMatchObject({ ruleCode: 'R1.1', penalty: 8 })
        expect(top3.length).toBe(3)
    })

    it('封顶以后端 capped 为准：同日 3 条 uncapped 不被前端重算', () => {
        const findings: Finding[] = [
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
            { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R4.2', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        ]
        // 三条 capped 均为 false → 前端不擅自封顶（后端 applyCaps 是唯一权威）
        expect(buildLedger(findings).reduce((a, l) => a + l.actualPenalty, 0)).toBe(12)
    })

    it('动作结果：自动动作 accepted=true 接受 / false 回滚；建议类恒为建议', () => {
        expect(AUTO_ACTION_CODES).not.toContain('ADD_PREFERENCE')
        expect(actionResult(TRACE[0])).toBe('接受')
        expect(actionResult(TRACE[1])).toBe('回滚')
        expect(actionResult(TRACE[5])).toBe('建议')
        expect(actionResult(TRACE[6])).toBe('建议')
    })
})

// ---------------------------------------------------------------- 页面（真实接线）

describe('Step5 页面（4.7 真实接线）', () => {
    beforeEach(() => {
        activeWrappers.length = 0
        // resetAllMocks：清除 implementation 与 mockResolvedValueOnce 队列，避免跨用例残留
        vi.resetAllMocks()
        sessionStorage.clear()
        const { state } = useTripStore()
        state.report = null
        state.tripId = 1
        state.jobId = 1
        state.job = null
        getReportMock.mockResolvedValue(JSON.parse(JSON.stringify(BASE_REPORT)))
    })

    afterEach(() => {
        // 卸载遗留组件，停止其轮询定时器，避免跨用例污染
        for (const w of activeWrappers) { try { w.unmount() } catch { /* 已卸载 */ } }
        activeWrappers.length = 0
        vi.useRealTimers()
    })

    it('评分卡空态：无报告显示引导文案，不报错', async () => {
        getReportMock.mockRejectedValue(new Error('404'))
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('暂无报告')
        expect(wrapper.text()).not.toContain('/100')
    })

    it('score=null 历史报告显示待评分空态', async () => {
        const { state } = useTripStore()
        state.report = { ...JSON.parse(JSON.stringify(BASE_REPORT)), score: null, status: null }
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('待评分')
        expect(wrapper.text()).toContain('—')
    })

    it('评分卡与账本：真实报告渲染 72/NOT_CONVERGED，封顶行标记「已封顶」', async () => {
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('72')
        expect(wrapper.text()).toContain('/100')
        expect(wrapper.text()).toContain('NOT_CONVERGED')
        expect(wrapper.text()).toContain('已封顶')
    })

    it('Top3 点击横条携带 rule query 跳步骤 4', async () => {
        const { wrapper, router } = await mountStep5()
        const row = wrapper.find('.top3-row')
        expect(row.text()).toContain('R1.1')
        await row.trigger('click')
        await flushPromises()
        expect(router.currentRoute.value.path).toBe('/workspace/step4')
        expect(router.currentRoute.value.query.rule).toBe('R1.1')
    })

    it('账本行点击跳步骤 4（rule+day query）', async () => {
        const { wrapper, router } = await mountStep5()
        const vm = wrapper.vm as unknown as { goStep4ByRow: (f: Finding) => void }
        vm.goStep4ByRow(JSON.parse(JSON.stringify(BASE_REPORT.findings[2])))
        await flushPromises()
        expect(router.currentRoute.value.path).toBe('/workspace/step4')
        expect(router.currentRoute.value.query.rule).toBe('R2.1')
        expect(router.currentRoute.value.query.day).toBe('1')
    })

    it('一键修正真实流程：POST repair → 轮询 DONE → 拉新 run 报告 → fixed 视图', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockResolvedValue({ jobId: 555 })
        let pollCount = 0
        getValidationJobMock.mockImplementation(async () => {
            pollCount++
            return pollCount === 1
                ? { jobId: 555, jobType: 'REPAIR', status: 'QUEUED' }
                : { jobId: 555, jobType: 'REPAIR', status: 'DONE', runId: 102 }
        })
        getReportMock.mockImplementation(async (_tripId: number, runId?: number) =>
            runId === 102 ? JSON.parse(JSON.stringify(FIXED_REPORT)) : JSON.parse(JSON.stringify(BASE_REPORT)))

        const { wrapper } = await mountStep5()
        const btn = () => wrapper.find('.repair-row button')
        await vi.waitFor(() => expect(btn().exists()).toBe(true))
        expect(btn().attributes('disabled')).toBeUndefined()

        await btn().trigger('click')
        await flushPromises()
        expect(submitRepairMock).toHaveBeenCalledWith(1, 101)

        await vi.advanceTimersByTimeAsync(5000)
        await flushPromises()

        await vi.waitFor(() => {
            expect(wrapper.text()).toContain('修正前后对比')
                expect(wrapper.text()).toContain('89')
                expect(wrapper.text()).toContain('+17')
        })
        // 轮询结束 job key 清理
        expect(sessionStorage.getItem('journey.repairJobId')).toBeNull()
    })

    it('42201 已收敛：服务端预检拒绝时按钮禁用并刷新报告', async () => {
        vi.useFakeTimers()
        const converged = { ...JSON.parse(JSON.stringify(BASE_REPORT)), status: 'CONVERGED', score: 100, findings: [] }
        getReportMock.mockResolvedValue(converged)
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        expect(wrapper.text()).toContain('已收敛 · 无剩余 fail')
        expect(wrapper.find('.repair-row button').attributes('disabled')).toBeDefined()
    })

    it('409 已有任务：提示且不进入轮询', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockRejectedValue(Object.assign(new Error('已有任务'), { code: 'HTTP_409', isBizError: undefined }))
        // 用真实 BizError 形状
        const { BizError } = await import('@/api/http')
        submitRepairMock.mockRejectedValue(new BizError('HTTP_409', '已有任务'))
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        expect(getValidationJobMock).not.toHaveBeenCalled()
    })

    it('刷新恢复：sessionStorage 有运行中 repairJobId 时恢复轮询', async () => {
        vi.useFakeTimers()
        sessionStorage.setItem('journey.repairJobId', '777')
        getValidationJobMock.mockResolvedValue({ jobId: 777, jobType: 'REPAIR', status: 'RUNNING' })
        const { wrapper } = await mountStep5()
        await vi.advanceTimersByTimeAsync(2000)
        expect(getValidationJobMock).toHaveBeenCalledWith(777)
        expect(wrapper.text()).toContain('修正中…')
    })

    it('DONE 后 phase 清理 job key；重试入口仅 FAILED 可见', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockResolvedValue({ jobId: 888 })
        getValidationJobMock.mockResolvedValue({ jobId: 888, jobType: 'REPAIR', status: 'FAILED' })
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(3000)
        await flushPromises()
        expect(wrapper.text()).toContain('任务失败')
        expect(wrapper.findAll('button').some(b => b.text() === '重试')).toBe(true)
    })

    it('P1-1 修正完成后 store 当前报告切到新 run（同会话报告页可见）', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockResolvedValue({ jobId: 555 })
        getValidationJobMock.mockResolvedValue({ jobId: 555, jobType: 'REPAIR', status: 'DONE', runId: 102 })
        getReportMock.mockImplementation(async (_t: number, runId?: number) =>
            runId === 102 ? JSON.parse(JSON.stringify(FIXED_REPORT)) : JSON.parse(JSON.stringify(BASE_REPORT)))
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5000)
        await flushPromises()
        const { state } = useTripStore()
        expect(state.report?.runId).toBe(102)
        expect(state.findings).toHaveLength(FIXED_REPORT.findings!.length)
    })

    it('P1-2 NOT_CONVERGED：DONE+新 run 未收敛 → 持久提示+「未收敛 · 重新修正」可点，重修正提交新 runId', async () => {
        vi.useFakeTimers()
        const notConverged = { ...JSON.parse(JSON.stringify(FIXED_REPORT)), runId: 103, status: 'NOT_CONVERGED', score: 85 }
        submitRepairMock.mockResolvedValueOnce({ jobId: 555 })
            .mockResolvedValueOnce({ jobId: 556 })
        getValidationJobMock.mockResolvedValueOnce({ jobId: 555, jobType: 'REPAIR', status: 'DONE', runId: 103 })
            .mockResolvedValueOnce({ jobId: 556, jobType: 'REPAIR', status: 'DONE', runId: 104 })
        getReportMock.mockImplementation(async (_t: number, runId?: number) => {
            if (runId === 104) return { ...JSON.parse(JSON.stringify(notConverged)), runId: 104, status: 'CONVERGED', score: 100 }
            if (runId === 103) return JSON.parse(JSON.stringify(notConverged))
            return JSON.parse(JSON.stringify(BASE_REPORT))
        })
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5000)
        await flushPromises()
        // 持久提示 + 可点按钮
        expect(wrapper.text()).toContain('已执行 3 轮迭代仍未收敛')
        const btn = wrapper.findAll('.repair-row button')[0]
        expect(btn.text()).toBe('未收敛 · 重新修正')
        expect(btn.attributes('disabled')).toBeUndefined()
        // 再次修正提交的是未收敛 run 的 runId（103），不是原 base 101
        await btn.trigger('click')
        await flushPromises()
        expect(submitRepairMock).toHaveBeenLastCalledWith(1, 103)
    })

    it('P2 轮询 404 终止并提示，不永久转圈', async () => {
        vi.useFakeTimers()
        const { BizError } = await import('@/api/http')
        submitRepairMock.mockResolvedValue({ jobId: 999 })
        getValidationJobMock.mockRejectedValue(new BizError('HTTP_404', '任务不存在'))
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(2000)
        await flushPromises()
        expect(wrapper.text()).toContain('JOB_NOT_FOUND')
        expect(wrapper.text()).not.toContain('修正中…')
    })

    it('P2 CANCELLED 终态：phase 转 FAILED，可重试', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockResolvedValue({ jobId: 777 })
        getValidationJobMock.mockResolvedValue({ jobId: 777, jobType: 'REPAIR', status: 'CANCELLED' })
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(3000)
        await flushPromises()
        expect(wrapper.text()).toContain('错误码 CANCELLED')
        expect(wrapper.findAll('button').some(b => b.text() === '重试')).toBe(true)
    })

    it('刷新恢复：savedBase≠最新 run 时恢复对比视图（base=旧 run，fixed=最新）', async () => {
        vi.useFakeTimers()
        sessionStorage.setItem('journey.baseRunId', '101')
        // store 当前报告是最新 run 102（修正后）
        const { state } = useTripStore()
        state.report = JSON.parse(JSON.stringify(FIXED_REPORT))
        getReportMock.mockImplementation(async (_t: number, runId?: number) =>
            runId === 101 ? JSON.parse(JSON.stringify(BASE_REPORT)) : JSON.parse(JSON.stringify(BASE_REPORT)))
        const { wrapper } = await mountStep5()
        expect(wrapper.text()).toContain('修正前后对比')
        expect(wrapper.text()).toContain('修正前（Run #101）')
        expect(wrapper.text()).toContain('修正后版本（Run #102）')
    })

    it('P1-2 刷新后最新 run 为 NOT_CONVERGED：提示+「未收敛 · 重新修正」，重修正提交最新 runId', async () => {
        vi.useFakeTimers()
        sessionStorage.setItem('journey.baseRunId', '101')
        const nc = { ...JSON.parse(JSON.stringify(BASE_REPORT)), runId: 103, score: 85, status: 'NOT_CONVERGED', iterations: 3 }
        const { state } = useTripStore()
        state.report = JSON.parse(JSON.stringify(nc))
        getReportMock.mockImplementation(async (_t: number, runId?: number) =>
            runId === 101 ? JSON.parse(JSON.stringify(BASE_REPORT)) : JSON.parse(JSON.stringify(nc)))
        submitRepairMock.mockResolvedValue({ jobId: 801 })
        const { wrapper } = await mountStep5()
        const btn = wrapper.find('.repair-row button')
        expect(btn.text()).toBe('未收敛 · 重新修正')
        expect(btn.attributes('disabled')).toBeUndefined()
        expect(wrapper.text()).toContain('已执行 3 轮迭代仍未收敛')
        await btn.trigger('click')
        await flushPromises()
        expect(submitRepairMock).toHaveBeenLastCalledWith(1, 103)
        expect(sessionStorage.getItem('journey.baseRunId')).toBe('103')
    })

    it('P2 轮询 429：按 Retry-After 等待且不计入连续失败', async () => {
        vi.useFakeTimers()
        const { BizError } = await import('@/api/http')
        submitRepairMock.mockResolvedValue({ jobId: 911 })
        getValidationJobMock.mockRejectedValueOnce(new BizError('HTTP_429', '限流', '', null, 3))
            .mockResolvedValue({ jobId: 911, jobType: 'REPAIR', status: 'DONE', runId: 102 })
        getReportMock.mockImplementation(async (_t: number, runId?: number) =>
            runId === 102 ? JSON.parse(JSON.stringify(FIXED_REPORT)) : JSON.parse(JSON.stringify(BASE_REPORT)))
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        // Retry-After=3s：首 tick 1500ms 抛 429，3s 等待后恢复第二次轮询拿到 DONE
        await vi.advanceTimersByTimeAsync(5000)
        await flushPromises()
        await vi.advanceTimersByTimeAsync(3000)
        await flushPromises()
        // 429 不终止轮询：等待后恢复轮询（≥2 次），且不计入连续失败
        expect(getValidationJobMock.mock.calls.length).toBeGreaterThanOrEqual(2)
        expect(wrapper.text()).not.toContain('POLL_FAILED')
    })

    it('P2 REPORT_LOAD_FAILED 重试：先刷新最新报告收编为 base 再重提', async () => {
        vi.useFakeTimers()
        submitRepairMock.mockResolvedValue({ jobId: 920 })
        getValidationJobMock.mockResolvedValue({ jobId: 920, jobType: 'REPAIR', status: 'DONE', runId: 102 })
        // loadReportById(102) 第一次失败（REPORT_LOAD_FAILED 路径）；
        // loadReport() 无参 = 后端默认最新 run：修正已产出 102，重试时成功
        // 最新 run（102）未收敛：REPORT_LOAD_FAILED 后重试应刷新并以最新 run 102 为 base 重提
        const nc102 = { ...JSON.parse(JSON.stringify(BASE_REPORT)), runId: 102, score: 85, status: 'NOT_CONVERGED', iterations: 3 }
        let fetch102Count = 0
        getReportMock.mockImplementation(async (_t: number, runId?: number) => {
            if (runId === 102) {
                fetch102Count++
                if (fetch102Count === 1) throw Object.assign(new Error('加载失败'), { code: 'HTTP_500' })
                return JSON.parse(JSON.stringify(nc102))
            }
            // 无参 = 后端默认最新 run：修正已提交后为 102，修正前为 101
            if (runId === undefined && submitRepairMock.mock.calls.length > 0) {
                return JSON.parse(JSON.stringify(nc102))
            }
            return JSON.parse(JSON.stringify(BASE_REPORT))
        })
        const { wrapper } = await mountStep5()
        await vi.waitFor(() => expect(wrapper.find('.repair-row button').exists()).toBe(true))
        await wrapper.find('.repair-row button').trigger('click')
        await flushPromises()
        await vi.advanceTimersByTimeAsync(5000)
        await flushPromises()
        // 拉报告失败 → FAILED 态 + 重试入口（REPORT_LOAD_FAILED）
        expect(wrapper.text()).toContain('任务失败')
        const retryBtn = wrapper.findAll('button').find(b => b.text() === '重试')
        expect(retryBtn).toBeDefined()
        await retryBtn!.trigger('click')
        await flushPromises()
        // 重试后：loadReport() 无参拉到 run 102 → 收编为 base → 重提修正 base=102
        expect(submitRepairMock).toHaveBeenLastCalledWith(1, 102)
        expect(sessionStorage.getItem('journey.baseRunId')).toBe('102')
    })
})
