import { describe, it, expect } from 'vitest'
import { createJob, nextJob, deriveStageIndex, type Scenario } from '@/mock/jobMachine'

function runToEnd(scenario: Scenario) {
    let job = createJob(scenario)
    const seen = [job.status]
    for (let i = 0; i < 10; i++) {
        const next = nextJob(scenario, job)
        if (!next) break
        job = next
        seen.push(job.status)
    }
    return { job, seen }
}

describe('jobMachine', () => {
    it('初始状态为 QUEUED，进度 0', () => {
        const j = createJob('SUCCESS')
        expect(j.status).toBe('QUEUED')
        expect(j.progress).toBe(0)
    })

    it('SUCCESS 脚本最终 DONE 并带 runId', () => {
        const { job, seen } = runToEnd('SUCCESS')
        expect(job.status).toBe('DONE')
        expect(job.progress).toBe(100)
        expect(job.runId).toBe(34)
        expect(seen).toContain('RUNNING')
    })

    it('FAILED 脚本带业务错误码', () => {
        const { job } = runToEnd('FAILED')
        expect(job.status).toBe('FAILED')
        expect(job.errorCode).toBe('50201')
    })

    it('PARTIAL 与 CANCELLED 均可演示', () => {
        expect(runToEnd('PARTIAL').job.status).toBe('PARTIAL')
        expect(runToEnd('CANCELLED').job.status).toBe('CANCELLED')
    })

    it('五阶段由 status/stage 推导，不依赖后端新增枚举', () => {
        const base = createJob('SUCCESS')
        expect(deriveStageIndex(base)).toBe(0)
        expect(deriveStageIndex({ ...base, status: 'RUNNING', stage: 'DATA' })).toBe(1)
        expect(deriveStageIndex({ ...base, status: 'RUNNING', stage: 'LOCAL' })).toBe(2)
        expect(deriveStageIndex({ ...base, status: 'RUNNING', stage: 'NETWORK' })).toBe(3)
        expect(deriveStageIndex({ ...base, status: 'DONE', stage: 'DONE' })).toBe(5)
    })

    it('FAILED 停在出错的 stage', () => {
        const { job } = runToEnd('FAILED')
        expect(deriveStageIndex(job)).toBe(2)
    })
})