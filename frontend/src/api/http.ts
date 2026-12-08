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

export async function request<T>(
    url: string,
    init: RequestInit = {}
): Promise<T> {
    const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        ...(init.headers as Record<string, string> | undefined),
    }

    const inviteCode = import.meta.env.VITE_INVITE_CODE as string | undefined
    if (inviteCode) headers['X-Invite-Code'] = inviteCode

    let res: Response
    try {
        res = await fetch(url, { ...init, headers })
    } catch (e) {
        const msg = '网络异常，请检查后端是否启动'
        ElMessage.error(msg)
        console.error('[API] 网络错误:', e)
        throw new BizError('NETWORK_ERROR', msg)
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
        ElMessage.error(msg)
        console.error(`[API] HTTP ${res.status} traceId=${responseTraceId}`)
        throw new BizError(`HTTP_${res.status}`, msg, responseTraceId, body)
    }

    let body: ApiEnvelope<T>
    try {
        body = await res.json()
    } catch (e) {
        const msg = '响应解析失败'
        ElMessage.error(msg)
        throw new BizError('PARSE_ERROR', msg, responseTraceId)
    }

    if (body.status === 0) {
        return body.data
    }

    ElMessage.error(body.message || '请求失败')
    console.error(`[API] traceId=${body.traceId || responseTraceId}`, body)
    throw new BizError(
        `BIZ_${body.status}`,
        body.message || '请求失败',
        body.traceId || responseTraceId,
        body.data
    )
}