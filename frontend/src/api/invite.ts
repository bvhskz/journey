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

export function onInviteCodeChange(fn: Listener): () => void {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
