import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { submitValidation, getReport } from '@/api/validation'
import { useTripStore } from '@/store/trip'

function envelope(data: unknown, status = 0) {
    return { status, message: status ? 'err' : '', success: status === 0, data, traceId: 'trace-1' }
}

function json(body: unknown, status = 200, headers: Record<string, string> = {}) {
    return new Response(JSON.stringify(body), {
        status,
        headers: { 'Content-Type': 'application/json', 'X-Trace-Id': 'trace-1', ...headers },
    })
}

beforeEach(() => {
    useTripStore().reset()
})

afterEach(() => {
    vi.unstubAllGlobals()
})

describe('validation api', () => {
    it('提交成功解包 202 的 jobId', async () => {
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({ jobId: 12 }), 202))
        vi.stubGlobal('fetch', fetchMock)

        await expect(submitValidation(1)).resolves.toEqual({ jobId: 12 })
        expect(fetchMock).toHaveBeenCalledWith(
            '/api/trips/1/validate',
            expect.objectContaining({ method: 'POST' }),
        )
    })

    it('409 抛 BizError(HTTP_409)', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 40901), 409)))
        await expect(submitValidation(1, { force: true })).rejects.toMatchObject({
            name: 'BizError',
            code: 'HTTP_409',
        })
    })

    it('422 抛 BizError(HTTP_422)', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 42201), 422)))
        await expect(submitValidation(1)).rejects.toMatchObject({ code: 'HTTP_422' })
    })

    it('429 带 Retry-After 时 BizError.retryAfterSec 命中', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(
            json(envelope(null, 42901), 429, { 'Retry-After': '2' }),
        ))
        await expect(submitValidation(1)).rejects.toMatchObject({
            code: 'HTTP_429',
            retryAfterSec: 2,
        })
    })

    it('getReport 带 runId 查询参数', async () => {
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({ runId: 34, findings: [] })))
        vi.stubGlobal('fetch', fetchMock)

        await getReport(1, 34)
        expect(fetchMock).toHaveBeenCalledWith('/api/trips/1/report?runId=34', expect.anything())
    })

    it('重复提交返回同一 jobId 时 store 复用该 jobId', async () => {
        vi.stubGlobal('fetch', vi.fn().mockImplementation(
            () => Promise.resolve(json(envelope({ jobId: 12 }), 202)),
        ))
        const store = useTripStore()
        store.state.tripId = 1

        await expect(store.startValidation()).resolves.toBe(12)
        await expect(store.startValidation()).resolves.toBe(12)
        expect(store.state.jobId).toBe(12)
    })
})

describe('store.pollJob', () => {
    it('DONE 时自动加载 report 并投影 days', async () => {
        vi.stubGlobal('fetch', vi.fn()
            .mockResolvedValueOnce(json(envelope({
                jobId: 12, type: 'VALIDATE', stage: 'DONE', status: 'DONE', progress: 100, runId: 34,
            })))
            .mockResolvedValueOnce(json(envelope({
                runId: 34,
                tripId: 1,
                rulesetVersion: '1.0.0',
                configHash: 'h',
                iterations: 0,
                findings: [],
                reportSnapshot: {
                    days: [{ dayNo: 1, date: '2026-12-12', dayStartTime: '09:00:00', daySpanMin: 510, bbox: null, items: [] }],
                },
            }))))

        const store = useTripStore()
        store.state.tripId = 1
        store.state.jobId = 12
        const job = await store.pollJob()

        expect(job.status).toBe('DONE')
        expect(store.state.days[0].dayNo).toBe(1)
        expect(store.state.days[0].daySpanMin).toBe(510)
    })

    it('轮询 FAILED 不加载 report', async () => {
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({
            jobId: 12,
            type: 'VALIDATE',
            stage: 'NETWORK',
            status: 'FAILED',
            progress: 60,
            errorCode: '50201',
            resultSummary: '外部接口返回异常',
        })))
        vi.stubGlobal('fetch', fetchMock)

        const store = useTripStore()
        store.state.tripId = 1
        store.state.jobId = 12
        const job = await store.pollJob()

        expect(job.status).toBe('FAILED')
        expect(job.errorCode).toBe('50201')
        expect(store.state.report).toBeNull()
        expect(fetchMock).toHaveBeenCalledTimes(1)
    })
})