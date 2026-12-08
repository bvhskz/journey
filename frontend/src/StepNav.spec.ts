import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import StepNav from '@/components/StepNav.vue'

const router = createRouter({
    history: createWebHashHistory(),
    routes: [
        { path: '/workspace', children: [
                { path: 'step1', component: {} },
                { path: 'step2', component: {} },
                { path: 'step3', component: {} },
                { path: 'step4', component: {} },
                { path: 'step5', component: {} },
            ]},
    ],
})

router.push('/workspace/step1')
await router.isReady()

describe('StepNav', () => {
    it('渲染 5 个步骤', async () => {
        const wrapper = mount(StepNav, {
            global: {
                plugins: [router, ElementPlus],
            },
        })
        // StepNav 用的是 el-steps，Element Plus 渲染后每个 step 是 li.el-step
        const steps = wrapper.findAll('.el-step')
        expect(steps.length).toBe(5)
    })
})