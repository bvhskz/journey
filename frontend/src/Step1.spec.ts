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
    parsePreferences: vi.fn(),
    importTrip: vi.fn(),
}))
vi.mock('@/api/generation', () => ({
    parsePreferences: gen.parsePreferences,
    importTrip: gen.importTrip,
    extractPasteLineError: (message: string) => {
        const m = /^第\s*(\d+)\s*行：无法识别字段\s*(.+)$/.exec(message ?? '')
        return m ? { lineNo: Number(m[1]), field: m[2].trim() } : null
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

    it('解析成功后回填节奏/预算/标签', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.parsePreferences.mockResolvedValue({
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
        wrapper.unmount()
    })

    it('degraded 时保留原文且不改任何字段', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.parsePreferences.mockResolvedValue({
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

    it('已有草稿时开始校验不再重复创建行程', async () => {
        api.createTrip.mockResolvedValue({ id: 1, days: 2, dayPlans: [] })
        gen.parsePreferences.mockResolvedValue({
            pace: 'EASY', budgetMin: 160, budgetMax: 240, tags: ['博物馆'], degraded: false,
        })
        const wrapper = await mountStep1()
        const vm = wrapper.vm as unknown as Record<string, unknown>
        ;(vm.form as { extraPref: string }).extraPref = '轻松点，喜欢博物馆'
        await (vm.onParsePreferences as () => Promise<void>)()
        await flushPromises()
        await (vm.onSubmit as () => Promise<void>)()
        await flushPromises()
        expect(api.createTrip).toHaveBeenCalledTimes(1)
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
})