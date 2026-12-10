import { describe, it, expect, beforeAll, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import Step3 from '@/views/steps/Step3.vue'
import { useTripStore } from '@/store/trip'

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
    useTripStore().clearHighlight()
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

describe('Step3 规则定位', () => {
    it('定位项级规则后对应行出现 is-highlight 且无递归告警', async () => {
        const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {})
        const wrapper = mount(Step3, { global: { plugins: [ElementPlus] } })
        await flushPromises()

        // el-tag 把 click 声明为组件事件，jsdom 里 trigger('click') 打不到它的 @click，
        // 这里直接调用点击处理器所用的同一个 locate()，覆盖同一条代码路径
        const vm = wrapper.vm as unknown as { locate: (dayNo: number, orderNo: number) => void }
        expect(typeof vm.locate, 'locate 未暴露到组件实例').toBe('function')
        vm.locate(1, 3)
        await flushPromises()

        const { state } = useTripStore()
        expect(state.highlight).toEqual({ dayNo: 1, orderNo: 3 })

        await vi.waitFor(() => {
            expect(wrapper.findAll('.is-highlight').length).toBe(1)
        })
        expect(wrapper.find('.is-highlight').text()).toContain('广东省博物馆')

        // P0 回归点：不得出现 Maximum recursive updates
        const recursive = warnSpy.mock.calls.some(a =>
            String(a[0]).includes('Maximum recursive updates')
        )
        expect(recursive, '出现递归更新告警').toBe(false)

        warnSpy.mockRestore()
        wrapper.unmount()
    })
})