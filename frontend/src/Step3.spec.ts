import { describe, it, expect, beforeAll, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step3 from '@/views/steps/Step3.vue'
import { useTripStore } from '@/store/trip'
import { loadStaticMap } from '@/api/validation'
import type { Finding, ReportDayVm, ReportItemVm } from '@/constants'

vi.mock('@/api/validation', async (importOriginal) => {
    const actual = await importOriginal<typeof import('@/api/validation')>()
    return { ...actual, loadStaticMap: vi.fn() }
})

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
    vi.mocked(loadStaticMap).mockReset()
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

    it('切换行程时清理上一个行程的 baseRunId / repairJobId', () => {
        sessionStorage.setItem('journey.baseRunId', '123')
        sessionStorage.setItem('journey.repairJobId', '88')
        const store = useTripStore()
        store.state.tripId = 90
        store.setTrip({ id: 91, destinationCity: '广州', startDate: '2026-12-20', days: 2 } as never)
        expect(sessionStorage.getItem('journey.baseRunId')).toBeNull()
        expect(sessionStorage.getItem('journey.repairJobId')).toBeNull()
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

    it('项级 UNKNOWN 展示 unknownReason 原因', async () => {
        const store = useTripStore()
        store.state.findings = [
            {
                itemRef: { dayNo: 1, orderNo: 2 }, ruleCode: 'R2.3', ruleVersion: '1.0.0',
                level: 'UNKNOWN', evidence: { unknownReason: 'AMAP_TIMEOUT' },
                penalty: 0, capped: false,
            },
        ]
        const wrapper = await mountStep3()
        expect(wrapper.text()).toContain('高德接口超时')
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

describe('Step3 静态地图', () => {
    const mapVm = (wrapper: { vm: unknown }) =>
        wrapper.vm as unknown as {
            mapDays: Record<number, { status: string; src: string | null }>
            switchMode: (m: 'list' | 'map') => void
            onMapImgError: (dayNo: number) => void
        }

    it('切到地图模式按当前报告 runId 请求 /static-map 并渲染 PNG', async () => {
        vi.mocked(loadStaticMap).mockResolvedValue('blob:map-1')
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        expect(loadStaticMap).toHaveBeenCalledWith(1, 1, 34)
        expect(wrapper.find('.map-frame img').attributes('src')).toBe('blob:map-1')
        wrapper.unmount()
    })

    it('接口失败降级到 /demo 兜底 SVG（两日游）', async () => {
        const store = useTripStore()
        store.state.days = [DAYS[0], { ...DAYS[0], dayNo: 2 }]
        vi.mocked(loadStaticMap).mockRejectedValue(new Error('40401'))
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        const md = mapVm(wrapper).mapDays
        expect(md[1].status).toBe('fallback')
        expect(md[1].src).toBe('/demo/static-map-day1.svg')
        expect(md[2].src).toBe('/demo/static-map-day2.svg')
        expect(wrapper.text()).toContain('示意地图')
        wrapper.unmount()
    })

    it('无兜底素材的行程失败时显示「地图暂不可用」空态', async () => {
        vi.mocked(loadStaticMap).mockRejectedValue(new Error('40401'))
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        const md = mapVm(wrapper).mapDays
        expect(md[1].status).toBe('unavailable')
        expect(wrapper.text()).toContain('地图暂不可用')
        wrapper.unmount()
    })

    it('C03 单日行程失败时降级到 c03 兜底图', async () => {
        const store = useTripStore()
        store.state.days = [
            { ...DAYS[0], dayNo: 1, items: [item({ itemId: 3001, orderNo: 1, poiName: '石室圣心大教堂' })] },
        ]
        vi.mocked(loadStaticMap).mockRejectedValue(new Error('40401'))
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        const md = mapVm(wrapper).mapDays
        expect(md[1].src).toBe('/demo/static-map-c03-day1.svg')
        wrapper.unmount()
    })

    it('img @error 时同样降级', async () => {
        const store = useTripStore()
        store.state.days = [DAYS[0], { ...DAYS[0], dayNo: 2 }]
        vi.mocked(loadStaticMap).mockResolvedValue('blob:broken')
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        const img = wrapper.find('.map-frame img')
        expect(img.exists()).toBe(true)
        await img.trigger('error')
        await flushPromises()
        const md = mapVm(wrapper).mapDays
        expect(md[1].status).toBe('fallback')
        expect(md[1].src).toBe('/demo/static-map-day1.svg')
        wrapper.unmount()
    })

    it('地图加载失败后可点击重试并成功加载', async () => {
        vi.mocked(loadStaticMap)
            .mockRejectedValueOnce(new Error('40401'))
            .mockResolvedValueOnce('blob:map-retry')
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        expect(wrapper.text()).toContain('地图暂不可用')

        const retry = wrapper.findAll('button').find(b => b.text().includes('重试加载地图'))
        expect(retry).toBeTruthy()
        await retry!.trigger('click')
        await flushPromises()

        expect(loadStaticMap).toHaveBeenCalledTimes(2)
        expect(mapVm(wrapper).mapDays[1].status).toBe('ready')
        expect(wrapper.find('.map-frame img').attributes('src')).toBe('blob:map-retry')
        wrapper.unmount()
    })

    it('无定时器假加载与「模拟加载失败」按钮', async () => {
        const wrapper = await mountStep3()
        mapVm(wrapper).switchMode('map')
        await flushPromises()
        expect(wrapper.text()).not.toContain('模拟加载失败')
        wrapper.unmount()
    })
})