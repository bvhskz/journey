import { describe, it, expect, vi, beforeEach, beforeAll } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import CandidateDrawer from '@/components/CandidateDrawer.vue'

const api = vi.hoisted(() => ({ updateTripItems: vi.fn() }))
const mock = vi.hoisted(() => ({ generateCandidates: vi.fn() }))

vi.mock('@/api/validation', () => ({ updateTripItems: api.updateTripItems }))
vi.mock('@/api/generation', () => ({
    generateCandidates: mock.generateCandidates,
}))

function candidate(dayNo: number, orderNo: number, name: string) {
    // 故意带上模型越权的额外字段
    return { dayNo, orderNo, name, cityHint: '广州', durationMin: 90, environment: 'INDOOR', startTime: '09:00' }
}

async function mountDrawer() {
    const wrapper = mount(CandidateDrawer, {
        props: { open: false, tripId: 1, days: 2 },
        global: { plugins: [ElementPlus] },
    })
    await wrapper.setProps({ open: true })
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
})

describe('CandidateDrawer', () => {
    it('按天分组渲染，且不显示模型越权字段', async () => {
        mock.generateCandidates.mockResolvedValue({
            preferences: { pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: [] },
            degraded: false,
            candidates: [candidate(1, 1, '陈家祠'), candidate(1, 2, '沙面'), candidate(2, 1, '广州塔')],
        })

        const wrapper = await mountDrawer()
        const text = wrapper.text()
        expect(text).toContain('Day 1')
        expect(text).toContain('Day 2')
        const names = wrapper.findAll('.cand-name input').map(i => (i.element as HTMLInputElement).value)
        expect(names).toEqual(['陈家祠', '沙面', '广州塔'])
        expect(text).not.toContain('09:00')
        expect(text).not.toContain('90')
        wrapper.unmount()
    })

    it('确认后 payload 只含 dayNo/orderNo/poiName，跨天顺延 orderNo', async () => {
        mock.generateCandidates.mockResolvedValue({
            preferences: { pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: [] },
            degraded: false,
            candidates: [candidate(1, 1, '陈家祠'), candidate(1, 2, '沙面'), candidate(2, 1, '广州塔')],
        })
        api.updateTripItems.mockResolvedValue({ id: 1, dayPlans: [] })

        const wrapper = await mountDrawer()
        const vm = wrapper.vm as unknown as { onConfirm: () => Promise<void> }
        await vm.onConfirm()
        await flushPromises()

        expect(api.updateTripItems).toHaveBeenCalledTimes(1)
        const [, payload] = api.updateTripItems.mock.calls[0]
        expect(payload.days).toEqual([{ dayNo: 1 }, { dayNo: 2 }])
        expect(payload.items).toEqual([
            { dayNo: 1, orderNo: 1, poiName: '陈家祠' },
            { dayNo: 1, orderNo: 2, poiName: '沙面' },
            { dayNo: 2, orderNo: 1, poiName: '广州塔' },
        ])
        expect(Object.keys(payload.items[0]).sort()).toEqual(['dayNo', 'orderNo', 'poiName'])
        expect(payload.lock).toBe(true)
        wrapper.unmount()
    })

    it('单天超过 10 项时拒绝写入', async () => {
        const many = Array.from({length: 11}, (_, i) => candidate(1, i + 1, `P${i + 1}`))
        mock.generateCandidates.mockResolvedValue({
            preferences: {pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: []},
            degraded: false,
            candidates: many,
        })

        const wrapper = await mountDrawer()
        const vm = wrapper.vm as unknown as { onConfirm: () => Promise<void> }
        await vm.onConfirm()
        await flushPromises()

        expect(api.updateTripItems).not.toHaveBeenCalled()
        wrapper.unmount()
    })

        it('取消整天后 days 仍覆盖全部天（避免真实后端 42201）', async () => {
            mock.generateCandidates.mockResolvedValue({
                preferences: { pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: [] },
                degraded: false,
                candidates: [candidate(1, 1, '陈家祠'), candidate(2, 1, '广州塔')],
            })
            api.updateTripItems.mockResolvedValue({ id: 1, dayPlans: [] })

            const wrapper = await mountDrawer()
            const vm = wrapper.vm as unknown as Record<string, unknown>
            const rows = vm.rows as Array<{ dayNo: number; checked: boolean }>
            rows.filter(r => r.dayNo === 2).forEach(r => { r.checked = false })
            await flushPromises()

            await (vm.onConfirm as () => Promise<void>)()
            await flushPromises()

            const [, payload] = api.updateTripItems.mock.calls[0]
            expect(payload.days).toEqual([{ dayNo: 1 }, { dayNo: 2 }])
            expect(payload.items).toEqual([{ dayNo: 1, orderNo: 1, poiName: '陈家祠' }])
            wrapper.unmount()
        })

        it('跨天移动后按新天重排 orderNo', async () => {
            mock.generateCandidates.mockResolvedValue({
                preferences: { pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: [] },
                degraded: false,
                candidates: [candidate(1, 1, '陈家祠'), candidate(1, 2, '沙面'), candidate(2, 1, '广州塔')],
            })
            api.updateTripItems.mockResolvedValue({ id: 1, dayPlans: [] })

            const wrapper = await mountDrawer()
            const vm = wrapper.vm as unknown as Record<string, unknown>
            const rows = vm.rows as Array<{ dayNo: number; name: string }>
            const target = rows.find(r => r.name === '陈家祠')!
            ;(vm.moveToDay as (r: unknown, d: number) => void)(target, 2)
            await flushPromises()

            await (vm.onConfirm as () => Promise<void>)()
            await flushPromises()

            const [, payload] = api.updateTripItems.mock.calls[0]
            expect(payload.items).toEqual([
                { dayNo: 1, orderNo: 1, poiName: '沙面' },
                { dayNo: 2, orderNo: 1, poiName: '陈家祠' },
                { dayNo: 2, orderNo: 2, poiName: '广州塔' },
            ])
            wrapper.unmount()
        })

        it('degraded=true 时显示模板候选提示', async () => {
            mock.generateCandidates.mockResolvedValue({
                preferences: { pace: 'STANDARD', budgetMin: 100, budgetMax: 300, tags: [] },
                degraded: true,
                candidates: [candidate(1, 1, '陈家祠')],
            })

            const wrapper = await mountDrawer()
            expect(wrapper.text()).toContain('模型不可用，已使用模板候选')
            wrapper.unmount()
        })

        it('展示本次生成使用的偏好摘要', async () => {
            mock.generateCandidates.mockResolvedValue({
                preferences: { pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆'] },
                degraded: false,
                candidates: [candidate(1, 1, '陈家祠')],
            })
            const wrapper = mount(CandidateDrawer, {
                props: {
                    open: false, tripId: 1, days: 2,
                    preferences: { pace: 'EASY', budgetMin: 150, budgetMax: 250, tags: ['博物馆'] },
                },
                global: { plugins: [ElementPlus] },
            })
            await wrapper.setProps({ open: true })
            await flushPromises()

            expect(wrapper.text()).toContain('本次生成偏好：轻松 · 人均 150–250 元/天 · 偏好：博物馆')
            wrapper.unmount()
        })
})