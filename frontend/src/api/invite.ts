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

// 校验邀请码：用 /api/admin/config（GET，需 X-Invite-Code）探测——200 有效 / 40101/40301 无效
// 校验通过后才写入会话；网络/5xx 抛错且不写入，避免未验证会话被误标“已验证”
export async function verifyInviteCode(code: string): Promise<boolean> {
  const res = await fetch(apiUrl('/api/admin/config'), {
    headers: { 'X-Invite-Code': code },
  })
  if (res.ok) {
    setInviteCode(code)
    return true
  }
  if (res.status === 401 || res.status === 403) {
    clearInviteCode()
    return false
  }
  throw new Error(`INVITE_VERIFY_HTTP_${res.status}`)
}

export function onInviteCodeChange(fn: Listener): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
