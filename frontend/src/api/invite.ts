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

// 校验邀请码：用 /api/admin/config（GET，需 X-Invite-Code）探测——200 有效 / 40101 无效
export async function verifyInviteCode(code: string): Promise<boolean> {
  setInviteCode(code)
  const res = await fetch('/api/admin/config', {
    headers: { 'X-Invite-Code': code },
  })
  if (res.ok) return true
  if (res.status === 401 || res.status === 403) {
    clearInviteCode()
    return false
  }
  // 其它错误（网络/5xx）不妄判，保留会话由后续写操作兜底
  return true
}

export function onInviteCodeChange(fn: Listener): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
