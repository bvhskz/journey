import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import ReportView from '@/views/ReportView.vue'
import { useTripStore } from '@/store/trip'

vi.mock('@/api/validation', () => ({
    getReport: vi.fn(),
    updateTripItems: vi.fn(),
    submitValidation: vi.fn(),
    getValidationJob: vi.fn(),
}))

import { getReport } from '@/api/validation'
const getReportMock = vi.mocked(getReport)

const REPORT: Record<string, unknown> = {
    runId: 201,
    tripId: 1,
    rulesetVersion: '1.0.0',
    configHash: 'h1',
    score: 93,
    status: 'CONVERGED',
    iterations: 1,
    repairTrace: [
        { iteration: 1, actionCode: 'MOVE_TO_OPEN', targetItem: { dayNo: 1, orderNo: 2 }, failCountBefore: 1, failCountAfter: 0, weightedPenaltyBefore: 4, weightedPenaltyAfter: 0, scoreBefore: 96, scoreAfter: 100, accepted: true, reason: '移至开放时间覆盖时段' },
    ],
    findings: [
        { itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: false },
        { itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 4, capped: true },
        { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'UNKNOWN', evidence: { unknownReason: 'AMAP_TIMEOUT' }, suggestion: '', penalty: 0, capped: false },
        { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, suggestion: '', penalty: 3, capped: false },
    ],
    inputSnapshot: { tripId: 1, destination: '广州', startDate: '2026-12-12', pace: 'STANDARD', days: [{ dayNo: 1 }, { dayNo: 2 }] },
}

async function mountReport(query?: Record<string, string>) {
    const router = createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
    await router.push(query ? { path: '/report', query } : '/report')
    await router.isReady()
    const wrapper = mount(ReportView, { global: { plugins: [ElementPlus, router] } })
    await flushPromises()
    return wrapper
}

beforeAll(() => {
    Element.prototype.scrollIntoView = vi.fn()
    globalThis.ResizeObserver = class {
        observe() {}
        unobserve() {}
        disconnect() {}
    } as unknown as typeof ResizeObserver
})

beforeEach(() => {
    vi.clearAllMocks()
    useTripStore().reset()
    getReportMock.mockResolvedValue(JSON.parse(JSON.stringify(REPORT)))
})

describe('ReportView', () => {
    it('无报告时展示空态与返回入口', async () => {
        const wrapper = await mountReport()
        expect(wrapper.text()).toContain('还没有可查看的校验报告')
        expect(wrapper.text()).not.toContain('规则集版本')
        wrapper.unmount()
    })

    it('示例报告展示版本块六项、按天 findings 与 unknown 原因', async () => {
        const wrapper = await mountReport()
        const vm = wrapper.vm as unknown as { loadMock: () => void }
        vm.loadMock()
        await flushPromises()

        const text = wrapper.text()
        for (const label of ['规则集版本', '配置哈希', '数据源版本', '输入快照', '报告快照', '修正迭代']) {
            expect(text).toContain(label)
        }
        expect(text).toContain('Run #9001')
        expect(text).toContain('Day 1')
        expect(text).toContain('未知原因：高德接口超时')
        expect(text).toContain('当天整体')
        expect(text).toContain('行程级判定')
        expect(text).toContain('R4.1')
        // inputSnapshot 按真实扁平结构读取：destination / startDate / days.length / pace
        const metaValues = wrapper.findAll('.meta-value').map(n => n.text())
        expect(metaValues.slice(0, 4)).toEqual(['广州', '2026-12-12', '2', 'STANDARD'])
        wrapper.unmount()
    })

    it('4.7 真实报告：评分/收敛状态/迭代轨迹渲染，run-meta 无阶段四占位文案', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        const text = wrapper.text()
        expect(text).toContain('93')
        expect(text).toContain('已收敛 CONVERGED')
        expect(text).toContain('自动修正轨迹')
        expect(text).toContain('移至开放时段')
        expect(text).toContain('接受')
        // P2：历史 null 才显示 —，不再出现阶段四占位
        expect(text).not.toContain('阶段四接入')
        wrapper.unmount()
    })

    it('4.7 findings 实际扣分：封顶/unknown 行扣 0，未封顶行为原始 penalty', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        const penalties = wrapper.findAll('.penalty').map(n => n.text())
        // 渲染顺序按 unknown 优先：R2.4 unknown 0 / R2.1 未封顶 4 / R2.1 封顶 0已封顶 / R4.1 3
        expect(penalties[0]).toContain('扣分 0')
        expect(penalties[1]).toContain('扣分 4')
        expect(penalties[2]).toContain('扣分 0')
        expect(penalties[3]).toContain('扣分 3')
        expect(wrapper.text()).toContain('已封顶')
        wrapper.unmount()
    })

    it('4.7 ?runId= 旧 run 查看后点「回到最新」恢复最新 run（不落空态）', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const old = { ...JSON.parse(JSON.stringify(REPORT)), runId: 199, score: 72, status: 'NOT_CONVERGED' }
        getReportMock.mockResolvedValueOnce(JSON.parse(JSON.stringify(old))) // onMounted ?runId=
        getReportMock.mockResolvedValueOnce(JSON.parse(JSON.stringify(REPORT))) // ensureReport 兜底
        const wrapper = await mountReport({ runId: '199' })
        expect(wrapper.text()).toContain('Run #199')
        expect(wrapper.text()).toContain('正在查看旧 Run #199')
        // 点「回到最新」
        const btn = wrapper.findAll('button').find(b => b.text() === '回到最新')
        expect(btn).toBeTruthy()
        await btn!.trigger('click')
        await flushPromises()
        expect(wrapper.text()).toContain('Run #201')
        expect(wrapper.text()).not.toContain('还没有可查看的校验报告')
        wrapper.unmount()
    })

    it('4.7 无 store 报告时挂载拉取最新 run（ensureReport 通路）', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.jobId = 1
        const wrapper = await mountReport()
        expect(wrapper.text()).toContain('Run #201')
        expect(getReportMock).toHaveBeenCalled()
        wrapper.unmount()
    })
})