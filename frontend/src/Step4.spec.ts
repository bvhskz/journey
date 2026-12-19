import { describe, it, expect, beforeAll, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step4 from '@/views/steps/Step4.vue'
import { useTripStore } from '@/store/trip'
import type { Finding } from '@/constants'

function makeRouter() {
    return createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
}

async function mountStep4() {
    const router = makeRouter()
    await router.push('/workspace/step4')
    await router.isReady()
    const wrapper = mount(Step4, { global: { plugins: [ElementPlus, router] } })
    await flushPromises()
    return wrapper
}

const FINDINGS: Finding[] = [
    {
        itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'PASS',
        evidence: { inputName: '陈家祠', similarity: 1 }, penalty: 0, capped: false,
    },
    {
        itemRef: { dayNo: 1, orderNo: 1 }, ruleCode: 'R2.3', ruleVersion: '1.0.0', level: 'UNKNOWN',
        evidence: { unknownReason: 'AMAP_TIMEOUT', poiName: '陈家祠' }, penalty: 0, capped: false,
    },
    {
        itemRef: null, ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'WARN',
        evidence: { coverage: 0, missedTags: ['博物馆'] }, penalty: 3, capped: false,
    },
] as unknown as Finding[]

beforeAll(() => {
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
    store.state.jobId = 1
    store.state.report = { runId: 1 } as never
    store.state.findings = JSON.parse(JSON.stringify(FINDINGS))
    store.state.days = []
})

describe('Step4 问题列表体验', () => {
    it('默认隐藏 PASS，规则列展示中文名', async () => {
        const wrapper = await mountStep4()
        const text = wrapper.text()
        expect(text).toContain('R4.1')
        expect(text).toContain('偏好覆盖')
        expect(text).toContain('R2.3')
        expect(text).toContain('开放时间')
        expect(text).not.toContain('R1.1')
        wrapper.unmount()
    })

    it('取消隐藏 PASS 后可看到 PASS 行', async () => {
        const wrapper = await mountStep4()
        const vm = wrapper.vm as unknown as { hidePass: boolean }
        vm.hidePass = false
        await flushPromises()
        expect(wrapper.text()).toContain('R1.1')
        expect(wrapper.text()).toContain('POI 真实性')
        wrapper.unmount()
    })

    it('证据字段与原因码中文化', async () => {
        const wrapper = await mountStep4()
        const vm = wrapper.vm as unknown as {
            factLabel: (k: string) => string
            factValue: (k: string, v: unknown) => string
        }
        expect(vm.factLabel('unknownReason')).toBe('未知原因')
        expect(vm.factLabel('missedTags')).toBe('未命中标签')
        expect(vm.factValue('unknownReason', 'AMAP_TIMEOUT')).toBe('高德接口超时')
        wrapper.unmount()
    })
})
