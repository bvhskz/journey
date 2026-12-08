import { describe, it, expect, beforeEach, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import router from '@/router'
import StepNav from '@/components/StepNav.vue'

beforeEach(async () => {
    await router.push('/workspace/step1')
    await router.isReady()
})

function mountNav() {
    return mount(StepNav, { global: { plugins: [router, ElementPlus] } })
}

describe('StepNav', () => {
    it('渲染 5 个步骤', () => {
        expect(mountNav().findAll('.el-step').length).toBe(5)
    })

    it('切到第 3 步后高亮与路由同步', async () => {
        const wrapper = mountNav()
        const vm = wrapper.vm as unknown as { goto: (i: number) => void }
        vm.goto(2)
        await vi.waitFor(() => {
            expect(router.currentRoute.value.path).toBe('/workspace/step3')
        })
        await flushPromises()
        expect(wrapper.findComponent({ name: 'ElSteps' }).props('active')).toBe(2)
    })

    it('高亮跟随路由变化', async () => {
        const wrapper = mountNav()
        await router.push('/workspace/step4')
        await flushPromises()
        expect(wrapper.findComponent({ name: 'ElSteps' }).props('active')).toBe(3)
    })
})