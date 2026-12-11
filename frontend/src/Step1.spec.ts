import { describe, it, expect, vi, beforeAll, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step1 from '@/views/steps/Step1.vue'
import { useTripStore } from '@/store/trip'

vi.mock('@/api/trips', () => ({ createTrip: vi.fn(), getTrip: vi.fn() }))
vi.mock('@/api/validation', () => ({ updateTripItems: vi.fn() }))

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
    useTripStore().reset()
})

describe('Step1 解析偏好', () => {
    it('解析成功后回填节奏/预算/标签', async () => {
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
})