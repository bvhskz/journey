/**
 * 3.8 全链真接线后保留的纯常量（无 mock 逻辑）：
 * - MOCK_REPORT：报告页空态「载入示例报告」兜底
 * - PASTE_SAMPLE / PASTE_MAX_LEN：粘贴导入的示例文本与字数上限
 * 真实数据通路（getReport / importTrip）已在 api/ 层，这里只做空态演示。
 */
import type { components } from '@/api/types.gen'
type Report = components['schemas']['Report']

export const PASTE_SAMPLE = 'Day 1：陈家祠 → 上下九步行街 → 沙面\nDay 2：广州塔 → 广东省博物馆'

export const PASTE_MAX_LEN = 5000

// 空态「载入示例报告」按钮开关；数据为静态示例，非真实链路
export const SHOW_SAMPLE_REPORT = true
// 阶段三 3.3 报告页骨架用的示例数据；3.8 真接线后仅空态手动载入时使用
export const MOCK_REPORT: Report = {
    runId: 9001,
    tripId: 1,
    rulesetVersion: '1.0.0',
    configHash: '8f3ac27d',
    score: null,
    status: null,
    iterations: 0,
    findings : [
        // R2.1 声明通勤与实测偏差；warn 扣 4
        { itemRef : { dayNo : 1 , orderNo : 2 },
            ruleCode : 'R2.1' ,
            ruleVersion : '1.0.0' ,
            level : 'WARN' ,
            evidence : { poiName : '永庆坊' , declaredCommuteMin : 25 , actualCommuteMin : 40 },
            suggestion : '把第 2 项后移 15 分钟，或改为步行' ,
            penalty : 4 ,
            capped : false ,
        },
        // R2.4 外部接口超时 → unknown
        { itemRef : { dayNo : 1 , orderNo : 0 },
            ruleCode : 'R2.4' ,
            ruleVersion : '1.0.0' ,
            level : 'UNKNOWN' ,
            evidence : { unknownReason : 'AMAP_TIMEOUT' },
            suggestion : '稍后重试，或手动补充当天通勤时长' ,
            penalty : 0 ,
            capped : false ,
        },
        // R3.1 绕行指数超阈值：只出 warn，证据是 actual/best/index/threshold
        { itemRef : { dayNo : 2 , orderNo : 0 },
            ruleCode : 'R3.1' ,
            ruleVersion : '1.0.0' ,
            level : 'WARN' ,
            evidence : { itemCount : 4 , actual : 18.6 , best : 12.4 , index : 1.5 , threshold : 1.4 },
            suggestion : '把第 3、4 项互换，减少折返' ,
            penalty : 5 ,
            capped : false ,
        },
        // R2.4 缺 origin → unknown（不是 NA）
        { itemRef : { dayNo : 2 , orderNo : 0 },
            ruleCode : 'R2.4' ,
            ruleVersion : '1.0.0' ,
            level : 'UNKNOWN' ,
            evidence : { reason : 'MISSING_ORIGIN' },
            suggestion : '补填出发地坐标后重跑' ,
            penalty : 0 ,
            capped : false ,
        },
        // R4.1 偏好覆盖（trip 级）；warn 扣 3
        { itemRef : null ,
            ruleCode : 'R4.1' ,
            ruleVersion : '1.0.0' ,
            level : 'WARN' ,
            evidence : { preferenceCount : 2 , hitTags : [ '博物馆' ], missedTags : [ '美食' ], coverage : 0.5 , threshold : 0.6 },
            suggestion : '第二天加一处本地小吃，提升偏好覆盖' ,
            penalty : 3 ,
            capped : false ,
        },
        // R4.2 人均预算（按天）；warn 扣 4
        { itemRef : { dayNo : 1 , orderNo : 0 },
            ruleCode : 'R4.2' ,
            ruleVersion : '1.0.0' ,
            level : 'WARN' ,
            evidence : { perCapita : 340 , budgetMin : 100 , budgetMax : 300 },
            suggestion : '把其中一项改为免费景点，控制人均花费' ,
            penalty : 4 ,
            capped : false ,
        },
    ],
    repairTrace : [],
    inputSnapshot : { tripId : 1 , destination : '广州' , startDate : '2026-12-12' , days : [
            { dayNo : 1 , date : '2026-12-12' , dayStartTime : '09:00' , items : [] },
            { dayNo : 2 , date : '2026-12-13' , dayStartTime : '09:00' , items : [] },
        ],
        pace : 'STANDARD' ,
        budgetMin : 100 ,
        budgetMax : 300 ,
        transportMode : 'TRANSIT' ,
        status : 'READY' ,
        rulesetVersion : '1.0.0' ,
        origin : { name : '广州南站' },
        tags : [ '博物馆' , '美食' ],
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