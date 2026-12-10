import { reactive } from 'vue'
import { mockDays, mockFindings, mockReport } from '@/mock/data'
import type { JobStatusDto, Finding, TripDayDto, Report } from '@/mock/types'
import { createJob, nextJob, type Scenario } from '@/mock/jobMachine'

interface State {
    days: TripDayDto[]
    findings: Finding[]
    report: Report
    job: JobStatusDto | null
    scenario: Scenario
    highlight: { dayNo: number; orderNo: number } | null
}

const state = reactive<State>({
    days: mockDays,
    findings: mockFindings,
    report: mockReport,
    job: null,
    scenario: 'SUCCESS',
    highlight: null,
})

export function useTripStore() {
    function startJob(scenario: Scenario = state.scenario) {
        state.scenario = scenario
        state.job = createJob(scenario)
    }

    // 组件用 setInterval 每 1.5s 调一次；返回 false 表示结束，可清定时器
    function advanceJob(): boolean {
        if (!state.job) return false
        const next = nextJob(state.scenario, state.job)
        if (!next) return false
        state.job = next
        return true
    }

    function setHighlight(dayNo: number, orderNo: number) {
        // 值未变化时不重新赋值：highlight 对象身份一变，Step3 的 watcher 会再次触发 locate，
        // locate 又调 setHighlight，形成自触发的无限递归
        if (state.highlight?.dayNo === dayNo && state.highlight?.orderNo === orderNo) return
        state.highlight = { dayNo, orderNo }
    }

    function clearHighlight() {
        state.highlight = null
    }

    return { state, startJob, advanceJob, setHighlight, clearHighlight }
}