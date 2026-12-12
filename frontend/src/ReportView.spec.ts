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

async function mountReport() {
    const router = createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
    await router.push('/report')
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
    useTripStore().reset()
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
})