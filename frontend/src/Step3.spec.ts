import { describe, it, expect, beforeAll, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step3 from '@/views/steps/Step3.vue'
import { useTripStore } from '@/store/trip'
import type { Finding, ReportDayVm, ReportItemVm } from '@/constants'

function item(p: Partial<ReportItemVm> & Pick<ReportItemVm, 'itemId' | 'orderNo' | 'poiName'>): ReportItemVm {
    return {
        amapPoiId: null,
        lng: 113.2,
        lat: 23.1,
        categoryRuleKey: null,
        durationMin: 60,
        durationSource: null,
        environment: 'INDOOR',
        requestedStartTime: null,
        earliestStartTime: null,
        computedStartTime: null,
        computedEndTime: null,
        commuteMin: null,
        bufferMin: 0,
        fixedBooking: false,
        mustVisit: false,
        declaredCommuteMin: null,
        ...p,
    }
}

const DAYS: ReportDayVm[] = [
    {
        dayNo: 1,
        date: '2026-12-12',
        dayStartTime: '09:00:00',
        daySpanMin: 510,
        bbox: null,
        items: [
            item({ itemId: 1001, orderNo: 1, poiName: '陈家祠', computedStartTime: '10:30:00', computedEndTime: '12:00:00', commuteMin: 20 }),
            // 路径失败：时刻与通勤均为 null
            item({ itemId: 1002, orderNo: 2, poiName: '永庆坊' }),
            item({ itemId: 1003, orderNo: 3, poiName: '广东省博物馆', computedStartTime: '14:00:00', computedEndTime: '16:00:00', commuteMin: 35, lng: null, lat: null }),
        ],
    },
]

const FINDINGS: Finding[] = [
    { itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN', evidence: {}, penalty: 0, capped: false },
    { itemRef: { dayNo: 1, orderNo: 0 }, ruleCode: 'R2.3', ruleVersion: '1.0.0', level: 'UNKNOWN', evidence: {}, penalty: 0, capped: false },
    { itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'PASS', evidence: {}, penalty: 0, capped: false, durationSource: 'poi_category_rule@v1' },
]

function makeRouter() {
    return createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
}

async function mountStep3() {
    const router = makeRouter()
    await router.push('/workspace/step3')
    await router.isReady()
    const wrapper = mount(Step3, { global: { plugins: [ElementPlus, router] } })
    await flushPromises()
    return wrapper
}

beforeAll(() => {
    // jsdom 没有这两个 API：locate() 调 scrollIntoView，Element Plus 表格布局依赖 ResizeObserver
    Element.prototype.scrollIntoView = vi.fn()
    globalThis.ResizeObserver = class {
        observe() {}
        unobserve() {}
        disconnect() {}
    } as unknown as typeof ResizeObserver
})

beforeEach(() => {
    const store = useTripStore()
    store.reset()
    store.state.tripId = 1
    store.state.jobId = 12
    // ensureReport 用 report 非空短路，避免测试里真的发请求
    store.state.report = { runId: 34 } as never
    store.state.days = DAYS
    store.state.findings = FINDINGS
})

describe('trip store', () => {
    it('setHighlight 重复设置同值时对象身份不变', () => {
        const { state, setHighlight } = useTripStore()
        setHighlight(1, 3)
        const first = state.highlight
        setHighlight(1, 3)
        expect(state.highlight).toBe(first)
    })
})

describe('Step3 渲染 reportSnapshot', () => {
    it('路径失败的项时刻显示 —，不影响渲染', async () => {
        const wrapper = await mountStep3()
        expect(wrapper.text()).toContain('永庆坊')
        expect(wrapper.text()).toContain('— ~ —')
        expect(wrapper.text()).toContain('总跨度 8h30')
        wrapper.unmount()
    })

    it('trip 级 / 日级 / 项级 finding 展示在对应位置', async () => {
        const wrapper = await mountStep3()
        expect(wrapper.find('.trip-rules').text()).toContain('R4.1')
        expect(wrapper.find('.day-rules').text()).toContain('R2.3')
        expect(wrapper.text()).toContain('R1.1')
        wrapper.unmount()
    })

    it('reportSnapshot 带声明通勤时显示声明值，不再固定 —', async () => {
        const store = useTripStore()
        store.state.days = [
            {
                ...DAYS[0],
                items: [
                    item({ itemId: 2001, orderNo: 1, poiName: '陈家祠', declaredCommuteMin: 25 }),
                ],
            },
        ]

        const wrapper = await mountStep3()
        expect(wrapper.text()).toContain('25')
        expect(wrapper.text()).not.toContain('/ — 分')
        wrapper.unmount()
    })

    it('定位项级规则后对应行出现 is-highlight 且无递归告警', async () => {
        const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {})
        const wrapper = await mountStep3()

        const vm = wrapper.vm as unknown as { locate: (dayNo: number, orderNo: number) => void }
        vm.locate(1, 3)
        await flushPromises()

        expect(useTripStore().state.highlight).toEqual({ dayNo: 1, orderNo: 3 })
        await vi.waitFor(() => {
            expect(wrapper.findAll('.is-highlight').length).toBe(1)
        })
        expect(wrapper.find('.is-highlight').text()).toContain('广东省博物馆')

        const recursive = warnSpy.mock.calls.some(a => String(a[0]).includes('Maximum recursive updates'))
        expect(recursive, '出现递归更新告警').toBe(false)

        warnSpy.mockRestore()
        wrapper.unmount()
    })
})