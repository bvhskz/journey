import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import ReportView from '@/views/ReportView.vue'
import { useTripStore } from '@/store/trip'

vi.mock('@/api/validation', () => ({
    getReport: vi.fn(),
    loadStaticMap: vi.fn(),
    updateTripItems: vi.fn(),
    submitValidation: vi.fn(),
    getValidationJob: vi.fn(),
}))

import { getReport, loadStaticMap } from '@/api/validation'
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

    it('真实报告展示版本块六项、按天 findings 与 unknown 原因', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.jobId = 1
        const wrapper = await mountReport()
        await flushPromises()

        const text = wrapper.text()
        for (const label of ['规则集版本', '配置哈希', '数据源版本', '输入快照', '报告快照', '修正迭代']) {
            expect(text).toContain(label)
        }
        expect(text).toContain('Run #201')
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

    // ------------------------------------------------------------ 5.4 新增

    it('5.4 信息卡八项摘要：预算/交通/出发地/标签缺失时显示 —', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        const labels = wrapper.findAll('.meta-label').map(n => n.text())
        for (const label of ['目的地', '开始日期', '天数', '节奏', '预算（人均）', '交通方式', '出发地', '偏好标签']) {
            expect(labels).toContain(label)
        }
        const values = wrapper.findAll('.meta-value').map(n => n.text())
        // REPORT.inputSnapshot 无 budget/transport/origin/tags → 对应项为 —
        expect(values).toContain('—')
        wrapper.unmount()
    })

    it('5.4 信息卡八项：inputSnapshot 带 budget/transport/origin/tags 时正确展示', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        const rep = JSON.parse(JSON.stringify(REPORT))
        rep.inputSnapshot = {
            ...rep.inputSnapshot,
            budgetMin: 100, budgetMax: 300,
            transportMode: 'TRANSIT',
            origin: { name: '广州南站' },
            tags: ['博物馆', '美食'],
        }
        state.report = rep
        const wrapper = await mountReport()
        const pairs = wrapper.findAll('.meta-item').map(n => n.text())
        expect(pairs.some(t => t.includes('预算') && t.includes('100 ~ 300'))).toBe(true)
        expect(pairs.some(t => t.includes('交通方式') && t.includes('公共交通'))).toBe(true)
        expect(pairs.some(t => t.includes('出发地') && t.includes('广州南站'))).toBe(true)
        expect(pairs.some(t => t.includes('偏好标签') && t.includes('博物馆、美食'))).toBe(true)
        wrapper.unmount()
    })

    it('5.4 扣分明细表：原始/实际扣分与封顶标记、合计', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        expect(wrapper.text()).toContain('扣分明细')
        expect(wrapper.text()).toContain('原始扣分合计 11')
        expect(wrapper.text()).toContain('实际扣分合计 7')
        expect(wrapper.text()).toContain('部分规则封顶')
        wrapper.unmount()
    })

    it('5.4 筛选：按规则筛选后仅显示匹配判定，筛选为空显示空态', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()

        // 设置筛选器值并触发更新
        const vm = wrapper.vm as unknown as { filterRule: string; filterLevel: string }
        vm.filterRule = 'R2.1'
        await flushPromises()
        let text = wrapper.text()
        expect(text).toContain('R2.1')
        expect(text).not.toContain('行程级判定') // R4.1 被过滤

        vm.filterRule = 'R4.1'
        vm.filterLevel = 'FAIL'
        await flushPromises()
        text = wrapper.text()
        expect(text).toContain('当前筛选条件下无判定')
        wrapper.unmount()
    })

    it('5.4 证据默认折叠、展开后显示 evidence JSON', async () => {
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        expect(wrapper.text()).not.toContain('unknownReason')
        const btn = wrapper.findAll('button').find(b => b.text() === '展开证据')
        expect(btn).toBeTruthy()
        await btn!.trigger('click')
        await flushPromises()
        expect(wrapper.text()).toContain('证据：')
        expect(wrapper.text()).toContain('AMAP_TIMEOUT')
        wrapper.unmount()
    })

    it('5.4 打印按钮调用 window.print()', async () => {
        const printSpy = vi.spyOn(window, 'print').mockImplementation(() => {})
        const { state } = useTripStore()
        state.tripId = 1
        state.report = JSON.parse(JSON.stringify(REPORT))
        const wrapper = await mountReport()
        const btn = wrapper.find('.print-btn')
        expect(btn.exists()).toBe(true)
        await btn.trigger('click')
        expect(printSpy).toHaveBeenCalledTimes(1)
        printSpy.mockRestore()
        wrapper.unmount()
    })

    it('5.4 静态地图开关打开后按当前 run 请求地图，失败降级兜底 SVG', async () => {
        const loadStaticMapMock = vi.mocked(loadStaticMap)
        loadStaticMapMock.mockRejectedValue(new Error('40401'))
        const { state } = useTripStore()
        state.tripId = 1
        const rep = JSON.parse(JSON.stringify(REPORT))
        // 兜底收紧后：两日游需含演示 POI 才提供兜底 SVG
        rep.reportSnapshot = {
            days: [
                { dayNo: 1, items: [{ poiName: '沙面' }, { poiName: '陈家祠' }] },
                { dayNo: 2, items: [{ poiName: '白云山' }] },
            ],
        }
        state.report = rep
        const wrapper = await mountReport()

        const vm = wrapper.vm as unknown as { showMaps: boolean; mapDays: Record<number, { status: string; src: string | null }> }
        vm.showMaps = true
        await flushPromises()
        expect(loadStaticMapMock).toHaveBeenCalledWith(1, 1, 201)
        expect(vm.mapDays[1].status).toBe('fallback')
        expect(vm.mapDays[1].src).toBe('/demo/static-map-day1.svg')
        expect(wrapper.text()).toContain('示意地图')
        wrapper.unmount()
    })

    it('5.4 run 切换时地图状态重置并按新 run 重新请求', async () => {
        const loadStaticMapMock = vi.mocked(loadStaticMap)
        loadStaticMapMock.mockResolvedValue('blob:map')
        const { state } = useTripStore()
        state.tripId = 1
        const rep = JSON.parse(JSON.stringify(REPORT))
        rep.reportSnapshot = { days: [{ dayNo: 1 }] }
        state.report = rep
        const wrapper = await mountReport()

        const vm = wrapper.vm as unknown as { showMaps: boolean; mapDays: Record<number, { status: string; src: string | null }> }
        vm.showMaps = true
        await flushPromises()
        expect(loadStaticMapMock).toHaveBeenCalledWith(1, 1, 201)

        // 切到旧 run（queryReport 变化触发 watcher）
        const old = { ...JSON.parse(JSON.stringify(rep)), runId: 199 }
        getReportMock.mockResolvedValueOnce(JSON.parse(JSON.stringify(old)))
        loadStaticMapMock.mockClear()
        const qvm = wrapper.vm as unknown as { queryReport: unknown }
        qvm.queryReport = old
        await flushPromises()
        expect(loadStaticMapMock).toHaveBeenCalledWith(1, 1, 199)
        wrapper.unmount()
    })
})