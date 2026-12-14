import type { components } from './types.gen'
import { request } from './http'

type TripDto = components['schemas']['TripDto']
type PreferencesParseResult = components['schemas']['PreferencesParseResult']
type PreferencesOverride = components['schemas']['PreferencesOverride']
type GenerateResp = components['schemas']['GenerateResp']
type GenerateReq = components['schemas']['GenerateReq']

/**
 * 解析自然语言偏好。
 * LLM 不可用 / 超时 / 输出不合法时后端返回 degraded=true（HTTP 200），不抛错；
 * 调用方据此保留原文、让用户手动选择。
 */
export function parsePreferences(
    tripId: number,
    text: string,
): Promise<PreferencesParseResult> {
    return request<PreferencesParseResult>(
        `/api/trips/${tripId}/preferences/parse`,
        { method: 'POST', body: JSON.stringify({ text }) },
    )
}

/**
 * 解析自然语言偏好（独立端点，无需 tripId）。
 * LLM 不可用 / 超时 / 输出不合法时后端返回 degraded=true（HTTP 200），不抛错；
 * 调用方据此保留原文、让用户手动选择。
 */
export function parsePreferencesText(text: string): Promise<PreferencesParseResult> {
    return request<PreferencesParseResult>(
        '/api/preferences/parse',
        { method: 'POST', body: JSON.stringify({ text }) },
    )
}

/**
 * 更新 DRAFT 行程的偏好（pace/budget/tags）。
 * 用于已有 import 草稿时，把解析/表单偏好写回后再校验。
 */
export function updateTripPreferences(
    tripId: number,
    preferences: PreferencesOverride,
): Promise<TripDto> {
    return request<TripDto>(`/api/trips/${tripId}/preferences`, {
        method: 'PUT',
        body: JSON.stringify(preferences),
    })
}

/**
 * 生成候选行程。
 * preferences 可省略（传 null/undefined），缺省沿用行程默认偏好；
 * 候选仅含 dayNo/orderNo/name/cityHint，越权字段后端已丢弃。
 */
export function generateCandidates(
    tripId: number,
    preferences?: PreferencesOverride | null,
): Promise<GenerateResp> {
    const body: GenerateReq = preferences == null ? {} : { preferences }
    return request<GenerateResp>(`/api/trips/${tripId}/generate`, {
        method: 'POST',
        body: JSON.stringify(body),
    })
}

/**
 * 粘贴/导入行程。
 * 成功返回 TripDto 草稿（status 保持 DRAFT，items 已写入未锁定编辑集）；
 * 失败时 http.ts 抛 BizError，message 形如「第 N 行：无法识别字段 X」。
 */
export function importTrip(tripId: number, text: string): Promise<TripDto> {
    return request<TripDto>(`/api/trips/${tripId}/import`, {
        method: 'POST',
        body: JSON.stringify({ text }),
    })
}

/**
 * 从后端 422 message 提取行号与原因，用于粘贴区行号高亮。
 * 「无法识别字段 X」提取 X 作为 field；天序号越界/重复等把完整原因作为 field；匹配不上返回 null。
 */
export function extractPasteLineError(
    message: string,
): { lineNo: number; field: string } | null {
    const m = /^第\s*(\d+)\s*行[：:]\s*(.+)$/.exec(message ?? '')
    if (!m) return null
    const rest = m[2].trim()
    const f = /^无法识别字段\s*「?([^」（]+)」?$/.exec(rest)
    return { lineNo: Number(m[1]), field: f ? f[1].trim() : rest }
}