import { createRouter, createWebHashHistory } from 'vue-router'

const router = createRouter({
    history: createWebHashHistory(),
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
                { path: 'step1', name: 'Step1', component: () => import('@/views/steps/Step1.vue') },
                { path: 'step2', name: 'Step2', component: () => import('@/views/steps/Step2.vue') },
                { path: 'step3', name: 'Step3', component: () => import('@/views/steps/Step3.vue') },
                { path: 'step4', name: 'Step4', component: () => import('@/views/steps/Step4.vue') },
                { path: 'step5', name: 'Step5', component: () => import('@/views/steps/Step5.vue') },
            ],
        },
        {
            path: '/report',
            component: () => import('@/components/ReportShell.vue'),
            children: [
                { path: '', name: 'Report', component: () => import('@/views/ReportView.vue') },
            ],
        },
        {
            path:'/:pathMatch(.*)*',
            redirect:'/workspace',
        },
    ],
})

export default router