import { describe, it, expect, vi, beforeEach, afterEach, beforeAll } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createWebHashHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import Step2 from '@/views/steps/Step2.vue'
import { useTripStore } from '@/store/trip'
import { BizError } from '@/api/http'

const api = vi.hoisted(() => ({
    submitValidation: vi.fn(),
    getValidationJob: vi.fn(),
    getReport: vi.fn(),
}))

vi.mock('@/api/validation', () => ({
    submitValidation: api.submitValidation,
    getValidationJob: api.getValidationJob,
    getReport: api.getReport,
    updateTripItems: vi.fn(),
}))

// Step2 挂载时会 ensureTrip，避免真的发请求
vi.mock('@/api/trips', () => ({
    getTrip: vi.fn().mockResolvedValue({ id: 1 }),
    createTrip: vi.fn(),
}))

const RUNNING = { jobId: 12, type: 'VALIDATE', stage: 'LOCAL', status: 'RUNNING', progress: 40 }

function makeRouter() {
    return createRouter({
        history: createWebHashHistory(),
        routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
    })
}

async function mountStep2() {
    const router = makeRouter()
    await router.push('/workspace/step2')
    await router.isReady()
    const wrapper = mount(Step2, { global: { plugins: [ElementPlus, router] } })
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
    const store = useTripStore()
    store.reset()
    store.state.tripId = 1
})

afterEach(() => {
    vi.useRealTimers()
})

describe('Step2 判定完整性', () => {
    it('报告含 UNKNOWN/MISSING_ORIGIN 时展示可判定比例、原因与补充入口', async () => {
        const store = useTripStore()
        const report = {
            runId: 9, tripId: 1,
            findings: [
                { ruleCode: 'R1.1', level: 'PASS', evidence: {}, penalty: 0, capped: false },
                { ruleCode: 'R2.3', level: 'UNKNOWN', evidence: { unknownReason: 'MISSING_ORIGIN' }, penalty: 0, capped: false },
                { ruleCode: 'MISSING_ORIGIN', level: 'WARN', evidence: {}, penalty: 0, capped: false },
            ],
            reportSnapshot: { days: [] },
        }
        store.state.report = report as never
        store.state.findings = report.findings as never
        store.state.jobId = 12
        api.getValidationJob.mockResolvedValue({ jobId: 12, type: 'VALIDATE', stage: 'DONE', status: 'DONE', progress: 100 })
        api.getReport.mockResolvedValue(report)

        const wrapper = await mountStep2()
        expect(wrapper.text()).toContain('可判定 2/3（67%）')
        expect(wrapper.text()).toContain('未填写出发地')
        expect(wrapper.text()).toContain('缺出发地 × 1')
        expect(wrapper.findAll('button').some(b => b.text().includes('回步骤 1 补充'))).toBe(true)
        wrapper.unmount()
    })

    it('N/A 不计入可判定比例分母', async () => {
        const store = useTripStore()
        const report = {
            runId: 10, tripId: 1,
            findings: [
                { ruleCode: 'R1.1', level: 'PASS', evidence: {}, penalty: 0, capped: false },
                { ruleCode: 'R2.1', level: 'NA', evidence: {}, penalty: 0, capped: false },
                { ruleCode: 'R4.1', level: 'NA', evidence: {}, penalty: 0, capped: false },
            ],
            reportSnapshot: { days: [] },
        }
        store.state.report = report as never
        store.state.findings = report.findings as never
        store.state.jobId = 12
        api.getValidationJob.mockResolvedValue({ jobId: 12, type: 'VALIDATE', stage: 'DONE', status: 'DONE', progress: 100 })
        api.getReport.mockResolvedValue(report)

        const wrapper = await mountStep2()
        expect(wrapper.text()).toContain('可判定 1/1（100%）')
        expect(wrapper.text()).not.toContain('未知项不计分')
        wrapper.unmount()
    })
})

describe('Step2 错误路径', () => {
    it('FAILED 展示错误码与重试按钮，重试带 force=true', async () => {
        api.submitValidation.mockResolvedValue({ jobId: 12 })
        api.getValidationJob.mockResolvedValue({
            jobId: 12, type: 'VALIDATE', stage: 'NETWORK', status: 'FAILED', progress: 60,
            errorCode: '50201', resultSummary: '外部接口返回异常',
        })

        const wrapper = await mountStep2()
        expect(wrapper.text()).toContain('错误码 50201')

        const btn = wrapper.findAll('button').find(b => b.text().includes('重试'))
        expect(btn).toBeTruthy()
        await btn!.trigger('click')
        await flushPromises()

        expect(api.submitValidation).toHaveBeenLastCalledWith(1, { force: true })
        wrapper.unmount()
    })

    it('409 且本地无 jobId 时提示稍后重试', async () => {
        api.submitValidation.mockRejectedValue(new BizError('HTTP_409', '该行程已有运行中的校验任务'))

        const wrapper = await mountStep2()
        expect(wrapper.text()).toContain('已有运行中的校验任务')
        wrapper.unmount()
    })

    it('409 且本地有 jobId 时不提示，续轮询', async () => {
        const store = useTripStore()
        store.state.jobId = 7
        api.getValidationJob.mockResolvedValue({ ...RUNNING, jobId: 7 })
        api.submitValidation.mockRejectedValue(new BizError('HTTP_409', '冲突'))

        const wrapper = await mountStep2()
        const before = api.getValidationJob.mock.calls.length

        const vm = wrapper.vm as unknown as { submit: (f?: boolean) => Promise<void> }
        await vm.submit(false)
        await flushPromises()

        expect(wrapper.text()).not.toContain('已有运行中的校验任务')
        expect(api.getValidationJob.mock.calls.length).toBeGreaterThan(before)
        wrapper.unmount()
    })

    it('429 按 Retry-After 自动重试且只重试一次', async () => {
        vi.useFakeTimers()
        api.submitValidation.mockRejectedValueOnce(new BizError('HTTP_429', '限流', '', null, 2))
        api.submitValidation.mockResolvedValue({ jobId: 12 })
        api.getValidationJob.mockResolvedValue(RUNNING)

        const wrapper = await mountStep2()
        await flushPromises()
        expect(wrapper.text()).toContain('2 秒后自动重试')

        await vi.advanceTimersByTimeAsync(2000)
        expect(api.submitValidation).toHaveBeenCalledTimes(2)

        await vi.advanceTimersByTimeAsync(5000)
        expect(api.submitValidation).toHaveBeenCalledTimes(2)

        wrapper.unmount()
    })
})