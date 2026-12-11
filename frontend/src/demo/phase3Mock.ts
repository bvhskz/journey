/**
 * 阶段三 3.3 专用 mock：解析偏好 / 生成候选 / 粘贴导入。
 * 3.8 全链真接线时整文件删除，替换为 src/api/generation.ts 的真实请求。
 * 签名尽量贴合 docs/openapi.yaml v3，减少 3.8 的改动面。
 */
import type { components } from '@/api/types.gen'
type Report = components['schemas']['Report']
type Pace = components['schemas']['Pace']
type Preferences = components['schemas']['Preferences']
type PreferencesOverride = components['schemas']['PreferencesOverride']
type PreferencesParseResult = components['schemas']['PreferencesParseResult']
type CandidateItem = components['schemas']['CandidateItem']
type GenerateReq = components['schemas']['GenerateReq']
type GenerateResp = components['schemas']['GenerateResp']
type TripDayInput = components['schemas']['TripDayInput']
type TripItemInput = components['schemas']['TripItemInput']
type TripItemsUpdateReq = components['schemas']['TripItemsUpdateReq']

// 显式 mock 开关：3.8 真接线后本模块下线，开关随之删除
export const PHASE3_MOCK_ENABLED = true

function delay(ms: number) {
    return new Promise<void>(resolve => setTimeout(resolve, ms))
}

// ---------------------------------------------------------------- 解析偏好

const PACE_WORDS: Array<[RegExp, Pace]> = [
    [/紧凑|赶时间|多逛|尽量多/, 'COMPACT'],
    [/轻松|悠闲|别太赶|不要太赶|慢慢/, 'EASY'],
    [/标准|正常|适中/, 'STANDARD'],
]

const TAG_WORDS: Array<[RegExp, string]> = [
    [/博物馆|展览|美术馆/, '博物馆'],
    [/园林|公园|自然|山水|植物园/, '自然风光'],
    [/历史|老街|古镇|古迹|骑楼/, '历史街区'],
    [/亲子|孩子|小朋友/, '亲子'],
    [/美食|小吃|吃/, '美食'],
]

/**
 * 模拟 POST /api/trips/{id}/preferences/parse。
 * 3.8 注意：真实端点需要 tripId，若当前还没有行程，需先创建 DRAFT（与 D 对齐）。
 * 识别不出任何偏好时返回 degraded=true，前端保留原文并让用户手动选择。
 */
export async function parsePreferences(text: string): Promise<PreferencesParseResult> {
    await delay(300)
    const raw = (text ?? '').trim()
    if (!raw) {
        return { pace: null, budgetMin: null, budgetMax: null, tags: [], degraded: true }
    }

    let pace: Pace | null = null
    for (const [re, p] of PACE_WORDS) {
        if (re.test(raw)) {
            pace = p
            break
        }
    }

    let budgetMin: number | null = null
    let budgetMax: number | null = null
    const budgetMatch = raw.match(/(\d{2,5})\s*(?:元|块)?\s*(?:左右|上下|以内|以下)?/)
    if (budgetMatch) {
        const n = Number(budgetMatch[1])
        if (n > 0) {
            budgetMin = Math.round((n * 0.8) / 10) * 10
            budgetMax = Math.round((n * 1.2) / 10) * 10
        }
    }

    const tags: string[] = []
    for (const [re, tag] of TAG_WORDS) {
        if (re.test(raw) && !tags.includes(tag)) tags.push(tag)
    }

    const degraded = pace === null && budgetMin === null && tags.length === 0
    return { pace, budgetMin, budgetMax, tags: tags.slice(0, 5), degraded }
}

// ---------------------------------------------------------------- 生成候选

const TEMPLATE_CANDIDATES: Array<{ dayNo: number; name: string; cityHint: string }> = [
    { dayNo: 1, name: '陈家祠', cityHint: '广州' },
    { dayNo: 1, name: '上下九步行街', cityHint: '广州' },
    { dayNo: 1, name: '沙面', cityHint: '广州' },
    { dayNo: 2, name: '广州塔', cityHint: '广州' },
    { dayNo: 2, name: '广东省博物馆', cityHint: '广州' },
    { dayNo: 2, name: '珠江夜游码头', cityHint: '广州' },
]

/**
 * 模拟 POST /api/trips/{id}/generate。
 * 故意额外带上 durationMin / environment / startTime / requestedStartTime，
 * 用于验证前端确认时只取 dayNo / orderNo / poiName，越权字段一律丢弃。
 */
export async function generateCandidates(req: GenerateReq = {}): Promise<GenerateResp> {
    await delay(400)
    const o: PreferencesOverride = req.preferences ?? {}
    const preferences: Preferences = {
        pace: o.pace ?? 'STANDARD',
        budgetMin: o.budgetMin ?? 100,
        budgetMax: o.budgetMax ?? 300,
        tags: (o.tags ?? []).slice(0, 5),
    }

    const counter = new Map<number, number>()
    const raw = TEMPLATE_CANDIDATES.map(c => {
        const orderNo = (counter.get(c.dayNo) ?? 0) + 1
        counter.set(c.dayNo, orderNo)
        return {
            dayNo: c.dayNo,
            orderNo,
            name: c.name,
            cityHint: c.cityHint,
            durationMin: 90,
            environment: 'OUTDOOR',
            startTime: '09:00',
            requestedStartTime: '09:00',
        }
    })
    // 模型越权输出的额外字段在 mock 里保留，前端必须丢弃；故此处放宽类型
    const candidates = raw as unknown as CandidateItem[]
    return { preferences, candidates, degraded: false }
}

// ---------------------------------------------------------------- 粘贴导入

export type ImportOutcome =
    | { ok: true; req: TripItemsUpdateReq }
    | { ok: false; lineNo: number; field: string }

export const PASTE_SAMPLE = 'Day 1：陈家祠 → 上下九步行街 → 沙面\nDay 2：广州塔 → 广东省博物馆'

export const PASTE_MAX_LEN = 5000

const DAY_LINE = /^Day\s*(\d{1,2})\s*[：:]\s*(.+)$/i
// 可选说明行，如「说明：2026-12-12 10:00 陈家祠（预约）」——3.3 先忽略不报错
const NOTE_LINE = /^说明\s*[：:]/

/**
 * 模拟 POST /api/trips/{id}/import。
 * 真实端点成功时返回 TripDto 草稿（422 时 message 为「第 N 行：无法识别字段 X」）；
 * mock 直接返回 PUT /items 需要的 payload，3.8 由页面把 TripDto 映射成同结构即可。
 */
export async function importPaste(text: string): Promise<ImportOutcome> {
    await delay(250)
    const lines = (text ?? '').split(/\r?\n/)
    const byDay = new Map<number, { names: string[]; firstLine: number }>()

    for (let i = 0; i < lines.length; i++) {
        const line = lines[i].trim()
        if (!line || NOTE_LINE.test(line)) continue

        const m = line.match(DAY_LINE)
        if (!m) return { ok: false, lineNo: i + 1, field: '「Day N：A → B → C」格式' }

        const dayNo = Number(m[1])
        if (!(dayNo >= 1 && dayNo <= 7)) return { ok: false, lineNo: i + 1, field: 'dayNo（1–7）' }

        const names = m[2]
            .split(/→|->|—>/)
            .map(s => s.trim())
            .filter(Boolean)
        if (!names.length) return { ok: false, lineNo: i + 1, field: 'poiName' }

        const bucket = byDay.get(dayNo) ?? { names: [], firstLine: i + 1 }
        bucket.names.push(...names)
        byDay.set(dayNo, bucket)
    }

    if (!byDay.size) return { ok: false, lineNo: 1, field: '行程项' }

    const days: TripDayInput[] = []
    const items: TripItemInput[] = []
    for (const dayNo of [...byDay.keys()].sort((a, b) => a - b)) {
        const bucket = byDay.get(dayNo)!
        if (bucket.names.length > 10) {
            return { ok: false, lineNo: bucket.firstLine, field: `Day ${dayNo} 超过 10 项` }
        }
        days.push({ dayNo })
        bucket.names.forEach((poiName, idx) => {
            items.push({ dayNo, orderNo: idx + 1, poiName })
        })
    }

    return { ok: true, req: { days, items, lock: false } }

}
// 阶段三 3.3 报告页骨架用的示例数据；3.8 换成 GET /api/trips/{id}/report
export const MOCK_REPORT: Report = {
    runId: 9001,
    tripId: 1,
    rulesetVersion: '1.0.0',
    configHash: '8f3ac27d',
    score: null,
    status: null,
    iterations: 0,
    findings: [
        {
            itemRef: { dayNo: 1, orderNo: 2 },
            ruleCode: 'R2.1',
            ruleVersion: '1.0.0',
            level: 'WARN',
            evidence: { declaredCommuteMin: 25, actualCommuteMin: 40 },
            suggestion: '把第 2 项后移 15 分钟，或改为步行',
            penalty: 6,
            capped: false,
        },
        {
            itemRef: { dayNo: 1, orderNo: 0 },
            ruleCode: 'R2.4',
            ruleVersion: '1.0.0',
            level: 'UNKNOWN',
            evidence: { unknownReason: 'AMAP_TIMEOUT' },
            suggestion: '稍后重试，或手动补充当天通勤时长',
            penalty: 0,
            capped: false,
        },
        {
            itemRef: { dayNo: 2, orderNo: 1 },
            ruleCode: 'R3.1',
            ruleVersion: '1.0.0',
            level: 'FAIL',
            evidence: { openPeriod: '09:00-17:00', arriveAt: '17:40' },
            suggestion: '改到上午参观，或换成同类型景点',
            penalty: 12,
            capped: false,
        },
        {
            itemRef: { dayNo: 2, orderNo: 0 },
            ruleCode: 'R2.4',
            ruleVersion: '1.0.0',
            level: 'NA',
            evidence: { reason: 'MISSING_ORIGIN' },
            penalty: 0,
            capped: false,
        },
        {
            itemRef: null,
            ruleCode: 'R4.1',
            ruleVersion: '1.0.0',
            level: 'WARN',
            evidence: { budgetMin: 100, budgetMax: 300, estimate: 340 },
            suggestion: '把其中一天改为免费景点，控制人均花费',
            penalty: 4,
            capped: false,
        },
    ],
    inputSnapshot: {
        trip: { destinationCity: '广州', days: 2, pace: 'STANDARD' },
        days: [],
        items: [],
    },
    reportSnapshot: {
        days: [
            {
                dayNo: 1,
                date: '2026-12-12',
                dayStartTime: '09:00',
                daySpanMin: 480,
                bbox: null,
                items: [
                    { orderNo: 1, poiName: '陈家祠', durationMin: 90, durationSource: 'poi_category_rule@v1', environment: 'INDOOR', bufferMin: 10, computedStartTime: '09:00', computedEndTime: '10:30', commuteMin: null },
                    { orderNo: 2, poiName: '永庆坊', durationMin: 100, durationSource: 'fallback_rule', environment: 'OUTDOOR', bufferMin: 10, computedStartTime: '11:10', computedEndTime: '12:50', commuteMin: 40, declaredCommuteMin: 25 },
                ],
            },
            {
                dayNo: 2,
                date: '2026-12-13',
                dayStartTime: '09:00',
                daySpanMin: 420,
                bbox: null,
                items: [
                    { orderNo: 1, poiName: '广东省博物馆', durationMin: 120, durationSource: 'poi_category_rule@v1', environment: 'INDOOR', bufferMin: 10, computedStartTime: '17:40', computedEndTime: '19:40', commuteMin: 30 },
                ],
            },
        ],
    },
    datasourceVersions: {
        commute: 'amap@v3',
        tags: 'local@v1',
        knowledge: 'kb@v2',
        categoryRules: '1.0.0',
        ruleset: '1.0.0',
        configHash: '8f3ac27d',
        amap: 'rest@v5',
        llm: 'mock',
    },
}
