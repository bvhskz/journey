import { reactive } from 'vue'
import type { components } from '@/api/types.gen'
import { createTrip, getTrip } from '@/api/trips'
import { getReport, getValidationJob, submitValidation, updateTripItems } from '@/api/validation'
import { TERMINAL_STATUSES } from '@/constants'
import type { Environment, Finding, JobStatusDto, ReportDayVm, ReportItemVm } from '@/constants'
import { DEMO_ITEMS, DEMO_TRIP } from '@/demo/demoTrip'

type TripDto = components['schemas']['TripDto']
type Report = components['schemas']['Report']

const TRIP_KEY = 'journey.tripId'
const JOB_KEY = 'journey.jobId'
const RECENT_KEY = 'journey.recentTrips'
const REPAIR_JOB_KEY = 'journey.repairJobId'
const BASE_RUN_KEY = 'journey.baseRunId'
const RECENT_LIMIT = 8

function clearTripScopedKeys() {
    try {
        sessionStorage.removeItem(REPAIR_JOB_KEY)
        sessionStorage.removeItem(BASE_RUN_KEY)
    } catch { /* ignore */ }
}

export interface RecentTrip {
    id: number
    destinationCity: string
    startDate: string
    days: number
    status: string
    savedAt: number
}

function readRecentTrips(): RecentTrip[] {
    try {
        const raw = localStorage.getItem(RECENT_KEY)
        if (!raw) return []
        const parsed = JSON.parse(raw)
        if (!Array.isArray(parsed)) return []
        return parsed.filter((r): r is RecentTrip =>
            r && typeof r.id === 'number' && r.id > 0)
    } catch {
        return []
    }
}

function saveRecentTrips(list: RecentTrip[]) {
    try {
        localStorage.setItem(RECENT_KEY, JSON.stringify(list.slice(0, RECENT_LIMIT)))
    } catch {
        // localStorage 不可用（隐私模式等）时忽略
    }
}

function recordRecentTrip(trip: TripDto | null | undefined) {
    if (!trip || typeof trip.id !== 'number' || trip.id <= 0) return
    const rest = readRecentTrips().filter(r => r.id !== trip.id)
    rest.unshift({
        id: trip.id,
        destinationCity: trip.destinationCity || '—',
        startDate: trip.startDate || '',
        days: typeof trip.days === 'number' ? trip.days : 0,
        status: trip.status || '',
        savedAt: Date.now(),
    })
    saveRecentTrips(rest)
}

function listRecentTrips(): RecentTrip[] {
    return readRecentTrips()
}

function removeRecentTrip(id: number) {
    saveRecentTrips(readRecentTrips().filter(r => r.id !== id))
}

function readId(key: string): number | null {
    const raw = sessionStorage.getItem(key)
    const n = raw == null ? NaN : Number(raw)
    return Number.isFinite(n) && n > 0 ? n : null
}

interface State {
    tripId: number | null
    trip: TripDto | null
    jobId: number | null
    job: JobStatusDto | null
    report: Report | null
    days: ReportDayVm[]
    findings: Finding[]
    highlight: { dayNo: number; orderNo: number } | null
}

const state = reactive<State>({
    tripId: readId(TRIP_KEY),
    trip: null,
    jobId: readId(JOB_KEY),
    job: null,
    report: null,
    days: [],
    findings: [],
    highlight: null,
})

// ---------------------------------------------------------------- 快照解析

function num(v: unknown): number | null {
    return typeof v === 'number' && Number.isFinite(v) ? v : null
}

function str(v: unknown): string | null {
    return typeof v === 'string' && v !== '' ? v : null
}

function toItem(raw: unknown): ReportItemVm {
    const r = (raw ?? {}) as Record<string, unknown>
    return {
        itemId: num(r.itemId) ?? 0,
        orderNo: num(r.orderNo) ?? 0,
        poiName: str(r.poiName) ?? '',
        amapPoiId: str(r.amapPoiId),
        lng: num(r.lng),
        lat: num(r.lat),
        categoryRuleKey: str(r.categoryRuleKey),
        durationMin: num(r.durationMin) ?? 0,
        durationSource: str(r.durationSource),
        environment: str(r.environment) as Environment | null,
        requestedStartTime: str(r.requestedStartTime),
        earliestStartTime: str(r.earliestStartTime),
        computedStartTime: str(r.computedStartTime),
        computedEndTime: str(r.computedEndTime),
        commuteMin: num(r.commuteMin),
        bufferMin: num(r.bufferMin) ?? 0,
        fixedBooking: r.fixedBooking === true,
        mustVisit: r.mustVisit === true,
        declaredCommuteMin: num(r.declaredCommuteMin),
    }
}

// reportSnapshot 在契约里是自由对象，这里做防御性投影；缺失字段一律落 null
function parseDays(report: Report | null): ReportDayVm[] {
    const snapshot = (report?.reportSnapshot ?? null) as { days?: unknown } | null
    const rawDays = snapshot && Array.isArray(snapshot.days) ? snapshot.days : []
    return rawDays
        .map((raw): ReportDayVm => {
            const d = (raw ?? {}) as Record<string, unknown>
            const rawItems = Array.isArray(d.items) ? d.items : []
            const rawBbox = d.bbox as Record<string, unknown> | null
            return {
                dayNo: num(d.dayNo) ?? 0,
                date: str(d.date),
                dayStartTime: str(d.dayStartTime),
                daySpanMin: num(d.daySpanMin),
                bbox: rawBbox && num(rawBbox.minLng) != null
                    ? {
                        minLng: num(rawBbox.minLng) as number,
                        minLat: num(rawBbox.minLat) as number,
                        maxLng: num(rawBbox.maxLng) as number,
                        maxLat: num(rawBbox.maxLat) as number,
                    }
                    : null,
                items: rawItems.map(toItem).sort((a, b) => a.orderNo - b.orderNo),
            }
        })
        .sort((a, b) => a.dayNo - b.dayNo)
}

// ---------------------------------------------------------------- 动作

function saveIds() {
    if (state.tripId) sessionStorage.setItem(TRIP_KEY, String(state.tripId))
    else sessionStorage.removeItem(TRIP_KEY)
    if (state.jobId) sessionStorage.setItem(JOB_KEY, String(state.jobId))
    else sessionStorage.removeItem(JOB_KEY)
}

function setTrip(trip: TripDto) {
    if (state.tripId !== trip.id) clearTripScopedKeys()
    state.trip = trip
    state.tripId = trip.id
    state.jobId = null
    state.job = null
    state.report = null
    state.days = []
    state.findings = []
    saveIds()
    recordRecentTrip(trip)
}

async function loadDemoTrip(): Promise<TripDto> {
    const created = await createTrip(DEMO_TRIP)
    const locked = await updateTripItems(created.id, DEMO_ITEMS)
    setTrip(locked)
    return locked
}

async function ensureTrip(): Promise<TripDto | null> {
    if (!state.tripId) return null
    if (state.trip) return state.trip
    state.trip = await getTrip(state.tripId)
    recordRecentTrip(state.trip)
    return state.trip
}

async function startValidation(force = false): Promise<number> {
    if (!state.tripId) throw new Error('NO_TRIP')
    const accepted = await submitValidation(state.tripId, { force })
    state.jobId = accepted.jobId
    state.job = null
    state.report = null
    state.days = []
    state.findings = []
    saveIds()
    return accepted.jobId
}

async function loadReport(runId?: number) {
    if (!state.tripId) return
    const report = await getReport(state.tripId, runId)
    setCurrentReport(report)
}

// 直接把报告设为当前报告（修正终态切换最新 run 用，避免重复网络请求）
function setCurrentReport(report: Report) {
    state.report = report
    state.findings = report.findings ?? []
    state.days = parseDays(report)
}

async function ensureReport(): Promise<boolean> {
    if (state.report) return true
    if (!state.tripId || !state.jobId) return false
    try {
        await loadReport()
        return true
    } catch {
        // http.ts 已 toast；404 表示暂无报告，页面按空态渲染
        return false
    }
}

async function pollJob(): Promise<JobStatusDto> {
    if (!state.jobId) throw new Error('NO_JOB')
    const job = await getValidationJob(state.jobId)
    state.job = job
    // DONE / PARTIAL 的结果都可用，立即把报告拉回来
    if (job.status === 'DONE' || job.status === 'PARTIAL') {
        await loadReport(job.runId ?? undefined)
    }
    return job
}

function isTerminal(job: JobStatusDto | null): boolean {
    return !!job && TERMINAL_STATUSES.includes(job.status)
}

function reset() {
    state.tripId = null
    state.trip = null
    state.jobId = null
    state.job = null
    state.report = null
    state.days = []
    state.findings = []
    state.highlight = null
    sessionStorage.removeItem(TRIP_KEY)
    sessionStorage.removeItem(JOB_KEY)
    clearTripScopedKeys()
}

export function useTripStore() {
    function setHighlight(dayNo: number, orderNo: number) {
        // 值未变化时不重新赋值：highlight 对象身份一变，Step3 的 watcher 会再次触发 locate，
        // locate 又调 setHighlight，形成自触发的无限递归
        if (state.highlight?.dayNo === dayNo && state.highlight?.orderNo === orderNo) return
        state.highlight = { dayNo, orderNo }
    }

    function clearHighlight() {
        state.highlight = null
    }

    return {
        state,
        setTrip,
        loadDemoTrip,
        ensureTrip,
        startValidation,
        loadReport,
        setCurrentReport,
        ensureReport,
        pollJob,
        isTerminal,
        reset,
        setHighlight,
        clearHighlight,
        listRecentTrips,
        removeRecentTrip,
    }
}