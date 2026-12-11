import { describe, it, expect } from 'vitest'
import { generateCandidates, importPaste, parsePreferences } from '@/demo/phase3Mock'

describe('phase3Mock 解析偏好', () => {
    it('返回可回填的节奏/预算/标签', async () => {
        const r = await parsePreferences('轻松点，喜欢博物馆和美食，人均 200 左右')
        expect(r.degraded).toBe(false)
        expect(r.pace).toBe('EASY')
        expect(r.budgetMin).toBe(160)
        expect(r.budgetMax).toBe(240)
        expect(r.tags).toEqual(['博物馆', '美食'])
    })

    it('识别不出时 degraded=true 且所有字段为空（原文由页面保留）', async () => {
        const r = await parsePreferences('随便看看')
        expect(r.degraded).toBe(true)
        expect(r.pace).toBeNull()
        expect(r.budgetMin).toBeNull()
        expect(r.budgetMax).toBeNull()
        expect(r.tags).toEqual([])
    })
})

describe('phase3Mock 生成候选', () => {
    it('按天排序且每天不超过 10 项', async () => {
        const resp = await generateCandidates({})
        const dayNos = resp.candidates.map(c => c.dayNo)
        expect(dayNos).toEqual([...dayNos].sort((a, b) => a - b))
        expect(resp.candidates.every(c => c.orderNo >= 1)).toBe(true)
        for (const dayNo of [1, 2]) {
            expect(resp.candidates.filter(c => c.dayNo === dayNo).length).toBeLessThanOrEqual(10)
        }
    })
})

describe('phase3Mock 粘贴导入', () => {
    it('识别失败给出真实行号与字段名', async () => {
        const r = await importPaste('Day 1：陈家祠\nDay1 上下九')
        expect(r.ok).toBe(false)
        if (!r.ok) {
            expect(r.lineNo).toBe(2)
            expect(r.field).toContain('Day N')
        }
    })

    it ( '说明行给同名项回填 requestedStartTime 与 fixedBooking' , async () => { const r = await importPaste ( '说明：2026-12-12 10:00 陈家祠（预约）\nDay 1：陈家祠 → 沙面\nDay 2：广州塔' )
        expect (r. ok ). toBe ( true )
        if (r. ok ) { expect (r. req . items ). toEqual ([
        { dayNo : 1 , orderNo : 1 , poiName : '陈家祠' , requestedStartTime : '10:00' , fixedBooking : true },
        { dayNo : 1 , orderNo : 2 , poiName : '沙面' },
        { dayNo : 2 , orderNo : 1 , poiName : '广州塔' },
    ])
    }
    })

    it('说明行名称不匹配时作用于当天最后一项', async () => {
        const r = await importPaste('Day 1：陈家祠 → 沙面\n说明：10:00 不存在（预约）')
        expect(r.ok).toBe(true)
        if (r.ok) {
            expect(r.req.items[1]).toEqual({
                dayNo: 1,
                orderNo: 2,
                poiName: '沙面',
                requestedStartTime: '10:00',
                fixedBooking: true,
            })
        }
    })

    it('单天超过 10 项按行号报错', async () => {
        const names = Array.from({ length: 11 }, (_, i) => `P${i + 1}`).join(' → ')
        const r = await importPaste(`Day 1：${names}`)
        expect(r.ok).toBe(false)
        if (!r.ok) {
            expect(r.lineNo).toBe(1)
            expect(r.field).toContain('超过 10 项')
        }
    })
})