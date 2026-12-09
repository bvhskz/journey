import type { TripDayDto, Finding, Report } from './types'

// 两天行程，覆盖固定预约、室内/室外、通勤声明等字段
export const mockDays: TripDayDto[] = [
    {
        id: 101,
        orderNo: 1,
        date: '2026-12-10',
        dayStartTime: '09:00:00',
        items: [
            {
                id: 1001, orderNo: 1, poiName: '陈家祠',
                durationMin: 90, bufferMin: 10,
                computedStartTime: '09:00', computedEndTime: '10:30',
                commuteMin: 0, declaredCommuteMin: null,
                environment: 'INDOOR', transportMode: 'TRANSIT',
                fixedBooking: false, mustVisit: true,
                lng: 113.246, lat: 23.116,
            },
            {
                id: 1002, orderNo: 2, poiName: '沙面岛',
                durationMin: 120, bufferMin: 10,
                computedStartTime: '11:00', computedEndTime: '13:00',
                commuteMin: 20, declaredCommuteMin: 15,
                environment: 'OUTDOOR', transportMode: 'TRANSIT',
                fixedBooking: false, mustVisit: false,
                lng: 113.239, lat: 23.109,
            },
            {
                id: 1003, orderNo: 3, poiName: '广东省博物馆',
                durationMin: 150, bufferMin: 10,
                requestedStartTime: '14:30',
                computedStartTime: '14:30', computedEndTime: '17:00',
                commuteMin: 35, declaredCommuteMin: null,
                environment: 'INDOOR', transportMode: 'TRANSIT',
                fixedBooking: true, mustVisit: true,
                lng: 113.324, lat: 23.118,
            },
        ],
    },
    {
        id: 102,
        orderNo: 2,
        date: '2026-12-11',
        dayStartTime: '09:30:00',
        items: [
            {
                id: 1004, orderNo: 1, poiName: '越秀公园',
                durationMin: 100, bufferMin: 10,
                computedStartTime: '09:30', computedEndTime: '11:10',
                commuteMin: 0, environment: 'OUTDOOR',
                transportMode: 'WALKING',
                fixedBooking: false, mustVisit: false,
                lng: 113.261, lat: 23.135,
            },
            {
                id: 1005, orderNo: 2, poiName: '未知分类POI示例',
                durationMin: 60, bufferMin: 10,
                durationSource: 'fallback_rule',
                computedStartTime: '11:30', computedEndTime: '12:30',
                commuteMin: 15, environment: 'UNKNOWN',
                transportMode: 'TRANSIT',
                fixedBooking: false, mustVisit: false,
            },
        ],
    },
]

// 六条发现，五种级别全覆盖
export const mockFindings: Finding[] = [
    {
        itemRef: { dayNo: 1, orderNo: 1 },
        ruleCode: 'R1.1', ruleVersion: '1.0.0', level: 'PASS',
        evidence: { openPeriod: '08:30-17:30', visit: '09:00-10:30' },
        suggestion: null, penalty: 0, capped: false,
        durationSource: 'poi_category_rule@v1',
    },
    {
        itemRef: { dayNo: 1, orderNo: 2 },
        ruleCode: 'R2.2', ruleVersion: '1.0.0', level: 'WARN',
        evidence: { declaredCommuteMin: 15, actualCommuteMin: 20, diffMin: 5 },
        suggestion: '声明通勤比实际短 5 分钟，建议按实际通勤调整',
        penalty: 3, capped: false,
    },
    {
        itemRef: { dayNo: 1, orderNo: 3 },
        ruleCode: 'R3.1', ruleVersion: '1.0.0', level: 'FAIL',
        evidence: { requestedStartTime: '14:30', earliestStartTime: '15:10' },
        suggestion: '固定预约 14:30 早于最早可达 15:10，请压缩上午行程或改约',
        penalty: 20, capped: false,
    },
    {
        itemRef: { dayNo: 2, orderNo: 2 },
        ruleCode: 'UNKNOWN_CATEGORY', ruleVersion: '1.0.0', level: 'UNKNOWN',
        evidence: { reason: 'POI 未匹配到分类规则', durationSource: 'fallback_rule' },
        suggestion: '已按兜底时长 60 分钟估算，请人工确认游览时长',
        penalty: 0, capped: false, durationSource: 'fallback_rule',
    },
    {
        itemRef: null,
        ruleCode: 'R4.1', ruleVersion: '1.0.0', level: 'NA',
        evidence: { reason: '未提供出发地，跳过起终点通勤校验' },
        suggestion: null, penalty: 0, capped: false,
    },
    {
        itemRef: { dayNo: 2, orderNo: 0 },
        ruleCode: 'R2.4', ruleVersion: '1.0.0', level: 'FAIL',
        evidence: { daySpan: '09:30-12:30', mealWindow: '12:00-13:00', covered: false },
        suggestion: '当天行程跨越午餐时段但未安排用餐，建议插入午餐',
        penalty: 8, capped: true,
    },
]

export const mockReport: Report = {
    runId: 34,
    tripId: 7,
    rulesetVersion: '1.0.0',
    configHash: '8f3ac27d',
    score: null,
    status: null,
    iterations: 0,
    findings: mockFindings,
    inputSnapshot: {},
    reportSnapshot: null,
    datasourceVersions: { amap: '2026-12-01', ruleset: '1.0.0' },
}