import { ElMessage } from 'element-plus'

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

    constructor(code: string, message: string, traceId = '', data: unknown = null) {
        super(message)
        this.name = 'BizError'
        this.code = code
        this.traceId = traceId
        this.data = data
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

export async function request<T>(
    url: string,
    init: RequestInit = {}
): Promise<T> {
    const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        ...(init.headers as Record<string, string> | undefined),
    }

    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), TIMEOUT_MS)

    let res: Response
    try {
        res = await fetch(url, { ...init, headers, signal: controller.signal })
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
        toast(msg, responseTraceId)
        console.error(`[API] HTTP ${res.status} traceId=${responseTraceId}`)
        throw new BizError(`HTTP_${res.status}`, msg, responseTraceId, body)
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
    toast(bizMsg, bizTraceId)
    console.error(`[API] traceId=${bizTraceId}`, body)
    throw new BizError(`BIZ_${body.status}`, bizMsg, bizTraceId, body.data)
}