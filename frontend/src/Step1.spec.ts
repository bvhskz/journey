import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step1 from '@/views/steps/Step1.vue'
import { useTripStore } from '@/store/trip'

const api = vi. hoisted ( () => ({ createTrip : vi. fn (), getTrip : vi. fn (), updateTripItems : vi. fn (),
}))
vi.mock('@/api/trips', () => ({
    createTrip: api.createTrip,
    getTrip: api.getTrip
}))
vi.mock('@/api/validation', () => ({
    updateTripItems: api.updateTripItems,
    submitValidation:vi.fn(),
    getValidationJob:vi.fn(),
    getReport:vi.fn(),
}))

const gen = vi.hoisted(() => ({
    parsePreferencesText: vi.fn(),
    importTrip: vi.fn(),
    updateTripPreferences: vi.fn(),
    generateCandidates: vi.fn(),
}))
vi.mock('@/api/generation', () => ({
    parsePreferencesText: gen.parsePreferencesText,
    importTrip: gen.importTrip,
    updateTripPreferences: gen.updateTripPreferences,
    generateCandidates: gen.generateCandidates,
    extractPasteLineError: (message: string) => {
        const m = /^第\s*(\d+)\s*行[：:]\s*(.+)$/.exec(message ?? '')
        if (!m) return null
        const rest = m[2].trim()
        const f = /^无法识别字段\s*「?([^」（]+)」?$/.exec(rest)
        return { lineNo: Number(m[1]), field: f ? f[1].trim() : rest }
    },
}))

interface Step1Vm {
    form: {
        extraPref: string
        pace: string
        budgetMin: number
        budgetMax: number
        tags: string[]
    }
    onParsePreferences: () => Promise<void>
}

async function mountStep1() {
    const router = createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
    await router.push('/workspace/step1')
    await router.isReady()
    const wrapper = mount(Step1, { global: { plugins: [ElementPlus, router] } })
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
    localStorage.clear()
})

describe('Step1 解析偏好', () => {
    it('只粘贴 Day 1 时 days 仍覆盖行程全部天', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        api.updateTripItems.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.importTrip.mockResolvedValue({
            id: 1, days: 2, status: 'DRAFT', dayPlans: [
                { orderNo: 1, items: [{ poiName: '陈家祠' }, { poiName: '沙面' }] },
            ],
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        const form = vm.form as { destinationCity: string; startDate: string; days: number }
        form.destinationCity = '广州'
        form.startDate = '2026-12-12'
        form.days = 2

        vm.pasteText = 'Day 1：陈家祠 → 沙面'
        await (vm.onParsePaste as () => Promise<void>)()
        await flushPromises()
        await (vm.onConfirmImport as () => Promise<void>)()
        await flushPromises()

        expect(api.updateTripItems).toHaveBeenCalledTimes(1)
        const [, payload] = api.updateTripItems.mock.calls[0]
        expect(payload.days).toEqual([{ dayNo: 1 }, { dayNo: 2 }])
        expect(payload.items).toEqual([
            { dayNo: 1, orderNo: 1, poiName: '陈家祠' },
            { dayNo: 1, orderNo: 2, poiName: '沙面' },
        ])
        wrapper.unmount()
    })

    it('解析成功后回填节奏/预算/标签，且不创建行程', async () => {
        gen.parsePreferencesText.mockResolvedValue({
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆', '美食'], degraded: false,
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Step1Vm
        vm.form.extraPref = '轻松点，喜欢博物馆和美食，人均 200 左右'
        await vm.onParsePreferences()
        await flushPromises()

        expect(vm.form.pace).toBe('EASY')
        expect(vm.form.budgetMin).toBe(160)
        expect(vm.form.budgetMax).toBe(240)
        expect(vm.form.tags).toEqual(['博物馆', '美食'])
        // 新流程：解析阶段不建 DRAFT、不设置行程
        expect(api.createTrip).not.toHaveBeenCalled()
        wrapper.unmount()
    })

    it('degraded 时保留原文且不改任何字段', async () => {
        gen.parsePreferencesText.mockResolvedValue({
            pace: null, budgetMin: null, budgetMax: null, tags: [], degraded: true,
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Step1Vm
        vm.form.extraPref = '随便看看'
        const before = {
            pace: vm.form.pace,
            budgetMin: vm.form.budgetMin,
            budgetMax: vm.form.budgetMax,
            tags: [...vm.form.tags],
        }

        await vm.onParsePreferences()
        await flushPromises()

        expect(vm.form.extraPref).toBe('随便看看')
        expect(vm.form.pace).toBe(before.pace)
        expect(vm.form.budgetMin).toBe(before.budgetMin)
        expect(vm.form.budgetMax).toBe(before.budgetMax)
        expect(vm.form.tags).toEqual(before.tags)
        wrapper.unmount()
    })

    it('degraded 时按关键词兜底回填节奏/预算/标签', async () => {
        gen.parsePreferencesText.mockResolvedValue({
            pace: null, budgetMin: null, budgetMax: null, tags: [], degraded: true,
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Step1Vm
        vm.form.extraPref = '轻松点，喜欢博物馆和园林，人均 200 左右'
        await vm.onParsePreferences()
        await flushPromises()

        expect(vm.form.pace).toBe('EASY')
        expect(vm.form.budgetMin).toBe(150)
        expect(vm.form.budgetMax).toBe(250)
        expect(vm.form.tags).toEqual(['博物馆', '园林'])
        wrapper.unmount()
    })

    it('最近行程记录到 localStorage，onOpenRecent 可重新载入', async () => {
        api.createTrip.mockResolvedValue({
            id: 7, destinationCity: '广州', startDate: '2026-12-19', days: 2, status: 'DRAFT', dayPlans: [],
        })
        api.getTrip.mockResolvedValue({
            id: 7, destinationCity: '广州', startDate: '2026-12-19', days: 2, status: 'DRAFT',
            dayPlans: [{ orderNo: 1, items: [{ poiName: '陈家祠' }] }],
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        await (vm.onSubmit as () => Promise<void>)()
        await flushPromises()
        expect(localStorage.getItem('journey.recentTrips')).toContain('"id":7')

        await (vm.onOpenRecent as (id: number) => Promise<void>)(7)
        await flushPromises()
        expect(api.getTrip).toHaveBeenCalledWith(7)
        expect(useTripStore().state.tripId).toBe(7)
        expect((vm.currentTrip as { id: number }).id).toBe(7)
        wrapper.unmount()
    })

    it('解析后开始校验：恰好创建一次 trip，payload 使用解析后的偏好', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.parsePreferencesText.mockResolvedValue({
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆'], degraded: false,
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        ;(vm.form as { extraPref: string }).extraPref = '轻松点，喜欢博物馆'
        await (vm.onParsePreferences as () => Promise<void>)()
        await flushPromises()
        // 解析阶段不建行程
        expect(api.createTrip).not.toHaveBeenCalled()

        await (vm.onSubmit as () => Promise<void>)()
        await flushPromises()
        // 提交阶段恰好创建一次，且用解析回填后的表单值
        expect(api.createTrip).toHaveBeenCalledTimes(1)
        const [payload] = api.createTrip.mock.calls[0]
        expect(payload.pace).toBe('EASY')
        expect(payload.budgetMin).toBe(160)
        expect(payload.budgetMax).toBe(240)
        expect(payload.tags).toEqual(['博物馆'])
        wrapper.unmount()
    })

    it('import DTO 的 10:00:00 规范成 HH:mm，declaredCommuteMin 透传到 PUT payload', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        api.updateTripItems.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.importTrip.mockResolvedValue({
            id: 1, days: 2, status: 'DRAFT', dayPlans: [
                { orderNo: 1, items: [
                        { poiName: '陈家祠', requestedStartTime: '10:00:00', fixedBooking: true, declaredCommuteMin: 25 },
                    ] },
            ],
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        const form = vm.form as { destinationCity: string; startDate: string; days: number }
        form.destinationCity = '广州'
        form.startDate = '2026-12-12'
        form.days = 2

        vm.pasteText = 'Day 1：陈家祠'
        await (vm.onParsePaste as () => Promise<void>)()
        await flushPromises()
        await (vm.onConfirmImport as () => Promise<void>)()
        await flushPromises()

        expect(api.updateTripItems).toHaveBeenCalledTimes(1)
        const [, payload] = api.updateTripItems.mock.calls[0]
        const item = payload.items.find((i: { poiName: string }) => i.poiName === '陈家祠')
        expect(item.requestedStartTime).toBe('10:00')
        expect(item.fixedBooking).toBe(true)
        expect(item.declaredCommuteMin).toBe(25)
        wrapper.unmount()
    })

    it('AI 生成行程：自动解析补充偏好后再建行程并打开候选抽屉', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.parsePreferencesText.mockResolvedValue({
            pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆', '历史街区'], degraded: false,
        })
        gen.generateCandidates.mockResolvedValue({
            preferences: { pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆', '历史街区'] },
            candidates: [], degraded: false,
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        ;(vm.form as { extraPref: string }).extraPref = '喜欢博物馆和历史街区，轻松点，人均200'
        await (vm.onGenerateCandidates as () => Promise<void>)()
        await flushPromises()

        expect(gen.parsePreferencesText).toHaveBeenCalledWith('喜欢博物馆和历史街区，轻松点，人均200')
        expect(api.createTrip).toHaveBeenCalledTimes(1)
        const [payload] = api.createTrip.mock.calls[0]
        expect(payload.pace).toBe('EASY')
        expect(payload.budgetMin).toBe(150)
        expect(payload.budgetMax).toBe(250)
        expect(payload.tags).toEqual(['博物馆', '历史街区'])
        expect(vm.candidateOpen).toBe(true)
        wrapper.unmount()
    })

    it('importRows 的必去/时刻/通勤/交通/预约字段透传到 PUT payload', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        api.updateTripItems.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.importTrip.mockResolvedValue({
            id: 1, days: 2, status: 'DRAFT', dayPlans: [
                { orderNo: 1, items: [{
                    poiName: '陈家祠', requestedStartTime: '10:00:00', fixedBooking: true,
                    mustVisit: true, declaredCommuteMin: 25, transportMode: 'WALKING',
                }] },
            ],
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        const form = vm.form as { destinationCity: string; startDate: string; days: number }
        form.destinationCity = '广州'
        form.startDate = '2026-12-12'
        form.days = 2

        vm.pasteText = 'Day 1：陈家祠'
        await (vm.onParsePaste as () => Promise<void>)()
        await flushPromises()
        await (vm.onConfirmImport as () => Promise<void>)()
        await flushPromises()

        const [, payload] = api.updateTripItems.mock.calls[0]
        expect(payload.items[0]).toEqual({
            dayNo: 1, orderNo: 1, poiName: '陈家祠',
            requestedStartTime: '10:00', fixedBooking: true, mustVisit: true,
            declaredCommuteMin: 25, transportMode: 'WALKING',
        })
        wrapper.unmount()
    })

    it('已有 import 草稿时，解析偏好会写回 DRAFT', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.importTrip.mockResolvedValue({ id: 1, days: 2, status: 'DRAFT', dayPlans: [] })
        gen.parsePreferencesText.mockResolvedValue({
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆', '美食'], degraded: false,
        })
        gen.updateTripPreferences.mockResolvedValue({
            id: 1, days: 2, status: 'DRAFT', dayPlans: [],
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆', '美食'],
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        vm.pasteText = 'Day 1：陈家祠'
        await (vm.onParsePaste as () => Promise<void>)()
        await flushPromises()
        ;(vm.form as { extraPref: string }).extraPref = '轻松点，喜欢博物馆和美食'
        await (vm.onParsePreferences as () => Promise<void>)()
        await flushPromises()

        expect(gen.updateTripPreferences).toHaveBeenCalledTimes(1)
        expect(gen.updateTripPreferences).toHaveBeenCalledWith(1, {
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆', '美食'],
        })
        wrapper.unmount()
    })

    it('已有草稿时开始校验会把表单偏好写回 DRAFT，且不重复建行程', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.importTrip.mockResolvedValue({ id: 1, days: 2, status: 'DRAFT', dayPlans: [] })
        gen.updateTripPreferences.mockResolvedValue({
            id: 1, days: 2, status: 'DRAFT', dayPlans: [],
            pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆'],
        })

        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        vm.pasteText = 'Day 1：陈家祠'
        await (vm.onParsePaste as () => Promise<void>)()
        await flushPromises()

        const form = vm.form as { pace: string; budgetMin: number; budgetMax: number; tags: string[] }
        form.pace = 'EASY'
        form.budgetMin = 150
        form.budgetMax = 250
        form.tags = ['博物馆']
        await (vm.onSubmit as () => Promise<void>)()
        await flushPromises()

        expect(api.createTrip).toHaveBeenCalledTimes(1)
        expect(gen.updateTripPreferences).toHaveBeenCalledTimes(1)
        expect(gen.updateTripPreferences).toHaveBeenCalledWith(1, {
            pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆'],
        })
        wrapper.unmount()
    })
})