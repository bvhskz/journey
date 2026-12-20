import { createRouter, createWebHashHistory } from 'vue-router'

const router = createRouter({
    history: createWebHashHistory(),
    scrollBehavior(_to, _from, savedPosition) {
        // jsdom 未实现 window.scrollTo；测试环境跳过滚动，避免无意义的未实现告警
        if (typeof navigator !== 'undefined' && navigator.userAgent.includes('jsdom')) return false
        return savedPosition ?? { top: 0 }
    },
    routes: [
        {
            path: '/',
            redirect: '/workspace',
        },
        {
            path: '/workspace',
            component: () => import('@/views/WorkspaceView.vue'),
            redirect: '/workspace/step1',
            children: [
                { path: 'step1', name: 'Step1', meta: { title: '行程输入' }, component: () => import('@/views/steps/Step1.vue') },
                { path: 'step2', name: 'Step2', meta: { title: '校验任务' }, component: () => import('@/views/steps/Step2.vue') },
                { path: 'step3', name: 'Step3', meta: { title: '时间轴' }, component: () => import('@/views/steps/Step3.vue') },
                { path: 'step4', name: 'Step4', meta: { title: '问题列表' }, component: () => import('@/views/steps/Step4.vue') },
                { path: 'step5', name: 'Step5', meta: { title: '评分与修正' }, component: () => import('@/views/steps/Step5.vue') },
            ],
        },
        {
            path: '/report',
            component: () => import('@/components/ReportShell.vue'),
            children: [
                { path: '', name: 'Report', meta: { title: '校验报告' }, component: () => import('@/views/ReportView.vue') },
            ],
        },
        {
            path: '/:pathMatch(.*)*',
            redirect: '/workspace',
        },
    ],
})

router.afterEach((to) => {
    const title = to.meta?.title as string | undefined
    document.title = title ? `${title} · 行程助手` : '行程助手 · 智能旅行规划'
})

export default router
