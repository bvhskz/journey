import { ElMessage } from 'element-plus'
import { clearInviteCode, getInviteCode } from './invite'
import { apiUrl } from './runtimeConfig'

interface ApiEnvelope<T> {
    status: number
    message: string
    success: boolean
    data: T
    traceId: string
}

export class BizError extends Error {
    code: string
    traceId: string
    data: unknown
    // 429 时后端可能带 Retry-After，单位秒
    retryAfterSec?: number

    constructor(code: string, message: string, traceId = '', data: unknown = null, retryAfterSec?: number) {
        super(message)
        this.name = 'BizError'
        this.code = code
        this.traceId = traceId
        this.data = data
        this.retryAfterSec = retryAfterSec
    }
}

export function isBizError(e: unknown): e is BizError {
    return e instanceof BizError
}

// 错误提示统一带 traceId
function toast(msg: string, traceId?: string) {
    ElMessage.error(traceId ? `${msg}（traceId: ${traceId}）` : msg)
}

const TIMEOUT_MS = 15000

// 邀请码错误事件：邀请码 UI 组件监听并弹输入引导（不把错误细节打日志/URL）
export const INVITE_EVENTS = {
    required: 'journey:invite-required',
    invalid: 'journey:invite-invalid',
} as const

function emitInviteEvent(type: string) {
    window.dispatchEvent(new CustomEvent(type))
}

// 写请求（POST/PUT/PATCH/DELETE /api/**）与 /api/admin/** 需 X-Invite-Code；读接口不带
function needsInviteHeader(url: string, method: string): boolean {
    if (!url.includes('/api/')) return false
    if (url.includes('/api/admin/')) return true
    return ['POST', 'PUT', 'PATCH', 'DELETE'].includes(method.toUpperCase())
}

export async function request<T>(
    url: string,
    init: RequestInit = {}
): Promise<T> {
    const method = (init.method ?? 'GET').toUpperCase()
    const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        ...(init.headers as Record<string, string> | undefined),
    }
    if (needsInviteHeader(url, method)) {
        const code = getInviteCode()
        if (code) headers['X-Invite-Code'] = code
    }

    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), TIMEOUT_MS)

    let res: Response
    try {
        res = await fetch(apiUrl(url), { ...init, headers, signal: controller.signal })
    } catch (e) {
        if ((e as Error).name === 'AbortError') {
            const msg = `请求超时（${TIMEOUT_MS / 1000}s），请检查后端状态`
            toast(msg)
            throw new BizError('TIMEOUT', msg)
        }
        const msg = '网络异常，请检查后端是否启动'
        toast(msg)
        console.error('[API] 网络错误:', e)
        throw new BizError('NETWORK_ERROR', msg)
    } finally {
        clearTimeout(timer)
    }

    const responseTraceId = res.headers.get('X-Trace-Id') || ''

    if (!res.ok) {
        let msg = `HTTP ${res.status}`
        let body: unknown = null
        try {
            body = await res.json()
            if (body && typeof body === 'object' && 'message' in body) {
                msg = (body as { message: string }).message
            }
        } catch { /* ignore */ }
        // 后端拦截器（邀请码等）返回 HTTP 401/403 + body.status=40101/40301，
        // 必须在 !res.ok 分支按 body.status 处理，否则真实后端走不到下方业务体分支
        const bodyStatus = (body && typeof body === 'object' && 'status' in body)
            ? (body as { status: number }).status
            : null
        if (bodyStatus === 40101) {
            clearInviteCode()
            emitInviteEvent(INVITE_EVENTS.required)
            toast('会话已失效，请输入邀请码', responseTraceId)
            throw new BizError('BIZ_40101', msg, responseTraceId, body)
        }
        if (bodyStatus === 40301) {
            clearInviteCode()
            emitInviteEvent(INVITE_EVENTS.invalid)
            toast('邀请码错误，请重新输入', responseTraceId)
            throw new BizError('BIZ_40301', msg, responseTraceId, body)
        }
        toast(msg, responseTraceId)
        console.error(`[API] HTTP ${res.status} traceId=${responseTraceId}`)
        const retryAfterRaw = res.headers.get('Retry-After')
        let retryAfterSec: number | undefined
        if (retryAfterRaw) {
            // 只支持整数秒；HTTP-date 形式按缺省处理
            const n = Number(retryAfterRaw)
            if (Number.isFinite(n) && n >= 0) retryAfterSec = n
        }
        throw new BizError(`HTTP_${res.status}`, msg, responseTraceId, body, retryAfterSec)
    }

    let body: ApiEnvelope<T>
    try {
        body = await res.json()
    } catch (e) {
        const msg = '响应解析失败'
        toast(msg, responseTraceId)
        throw new BizError('PARSE_ERROR', msg, responseTraceId)
    }

    if (body.status === 0) {
        return body.data
    }

    const bizMsg = body.message || '请求失败'
    const bizTraceId = body.traceId || responseTraceId
    if (body.status === 40101) {
        // 会话失效：清会话并触发邀请码输入引导（不只弹通用 toast）
        clearInviteCode()
        emitInviteEvent(INVITE_EVENTS.required)
        toast('会话已失效，请输入邀请码', bizTraceId)
    } else if (body.status === 40301) {
        clearInviteCode()
        emitInviteEvent(INVITE_EVENTS.invalid)
        toast('邀请码错误，请重新输入', bizTraceId)
    } else {
        toast(bizMsg, bizTraceId)
    }
    console.error(`[API] traceId=${bizTraceId}`, body)
    throw new BizError(`BIZ_${body.status}`, bizMsg, bizTraceId, body.data)
}