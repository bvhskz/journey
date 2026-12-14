import { describe, it, expect } from 'vitest'
import { extractPasteLineError } from '@/api/generation'

describe('extractPasteLineError', () => {
    it('匹配「第 N 行：无法识别字段 X」并还原行号与字段', () => {
        expect(extractPasteLineError('第 2 行：无法识别字段 Day N')).toEqual({ lineNo: 2, field: 'Day N' })
        expect(extractPasteLineError('第1行：无法识别字段 超过 10 项')).toEqual({ lineNo: 1, field: '超过 10 项' })
    })

    it('天序号越界等非「无法识别字段」错误也提取行号，完整原因作为 field', () => {
        expect(extractPasteLineError('第 2 行：天序号 9 超出范围 1–7')).toEqual({ lineNo: 2, field: '天序号 9 超出范围 1–7' })
    })

    it('不匹配时返回 null', () => {
        expect(extractPasteLineError('行程创建失败')).toBeNull()
        expect(extractPasteLineError('')).toBeNull()
        expect(extractPasteLineError('第 行：无法识别字段 X')).toBeNull()
    })
})
