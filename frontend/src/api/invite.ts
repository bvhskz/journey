import { apiUrl } from './runtimeConfig'

/**
 * 邀请码会话（M10）：仅运行时经 UI 输入持有，存 sessionStorage 独立 key。
 * 红线：不写源码常量、不进 bundle、不打印日志、不写 URL。
 */
const STORAGE_KEY = 'journey.inviteCode'

type Listener = () => void
const listeners = new Set<Listener>()

function notify() {
  for (const fn of listeners) fn()
}

export function getInviteCode(): string {
  try {
    return sessionStorage.getItem(STORAGE_KEY) ?? ''
  } catch {
    return ''
  }
}

export function hasInviteCode(): boolean {
  return getInviteCode() !== ''
}

export function setInviteCode(code: string): void {
  const trimmed = code.trim()
  try {
    if (trimmed) {
      sessionStorage.setItem(STORAGE_KEY, trimmed)
    } else {
      sessionStorage.removeItem(STORAGE_KEY)
    }
  } catch { /* 存储不可用（隐私模式等）：会话内仍可继续，仅无法持久 */ }
  notify()
}

export function clearInviteCode(): void {
  try {
    sessionStorage.removeItem(STORAGE_KEY)
  } catch { /* ignore */ }
  notify()
}

/** 邀请码校验结果：ok + 后端 traceId（失败提示用，便于定位问题）。 */
export interface InviteVerifyResult {
  ok: boolean
  traceId: string
}

// 校验邀请码：用 /api/admin/config（GET，需 X-Invite-Code）探测——200 有效 / 40101/40301 无效
// 校验通过后才写入会话；网络/5xx 抛错且不写入，避免未验证会话被误标“已验证”
export async function verifyInviteCode(code: string): Promise<InviteVerifyResult> {
  const res = await fetch(apiUrl('/api/admin/config'), {
    headers: { 'X-Invite-Code': code },
  })
  let traceId = res.headers.get('X-Trace-Id') || ''
  if (!traceId && !res.ok) {
    try {
      const body = await res.json() as { traceId?: string }
      traceId = body.traceId || ''
    } catch { /* 非 JSON 响应忽略 */ }
  }
  if (res.ok) {
    setInviteCode(code)
    return { ok: true, traceId }
  }
  if (res.status === 401 || res.status === 403) {
    clearInviteCode()
    return { ok: false, traceId }
  }
  throw new Error(`INVITE_VERIFY_HTTP_${res.status}`)
}

export function onInviteCodeChange(fn: Listener): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
