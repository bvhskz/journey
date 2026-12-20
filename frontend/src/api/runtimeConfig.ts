interface JourneyRuntimeConfig {
    apiBaseUrl?: string
}

declare global {
    interface Window {
        __JOURNEY_CONFIG__?: JourneyRuntimeConfig
    }
}

const API_OVERRIDE_KEY = 'journey.apiBaseUrl'

function normalizeUrl(raw: string | null | undefined): string {
    if (typeof raw !== 'string') return ''
    let value = raw.trim()
    if (!value) return ''
    // 允许直接填写域名（如 xxx.trycloudflare.com），默认按 https 处理
    if (!/^[a-z][a-z0-9+.-]*:\/\//i.test(value)) {
        value = `https://${value}`
    }
    return value.replace(/\/+$/, '')
}

/** 页面默认 API 基址（来自 public/config.js，由部署工作流写入） */
export function getConfiguredApiBaseUrl(): string {
    if (typeof window === 'undefined') return ''
    return normalizeUrl(window.__JOURNEY_CONFIG__?.apiBaseUrl)
}

/** 当前浏览器手动覆盖的后端地址（localStorage，仅本浏览器生效） */
export function getApiBaseOverride(): string {
    try {
        return normalizeUrl(localStorage.getItem(API_OVERRIDE_KEY))
    } catch {
        return ''
    }
}

export function hasApiBaseOverride(): boolean {
    return getApiBaseOverride() !== ''
}

/** 生效的 API 基址：浏览器覆盖 > config.js 默认 > 同源相对路径 */
export function getApiBaseUrl(): string {
    return getApiBaseOverride() || getConfiguredApiBaseUrl()
}

/** 给 /api/... 路径拼上生效的 API 基址；未配置时保持相对同源路径 */
export function apiUrl(path: string): string {
    const normalized = path.startsWith('/') ? path : `/${path}`
    const base = getApiBaseUrl()
    return base ? `${base}${normalized}` : normalized
}

/** 静态资源地址：按 Vite base 拼接（GitHub Pages 项目站点为 /journey/） */
export function assetUrl(path: string): string {
    const rawBase = import.meta.env.BASE_URL || '/'
    const base = rawBase.endsWith('/') ? rawBase : `${rawBase}/`
    const clean = path.startsWith('/') ? path.slice(1) : path
    return `${base}${clean}`
}

export function normalizeApiBaseUrl(raw: string): string {
    return normalizeUrl(raw)
}

/**
 * 校验用户输入的后端地址。
 *
 * @param raw 用户输入（可以只写域名）
 * @param pageProtocol 当前页面协议，缺省取 window.location.protocol
 * @returns 错误提示；合法或留空返回 null
 */
export function validateApiBaseUrl(raw: string, pageProtocol?: string): string | null {
    const value = normalizeUrl(raw)
    if (!value) return null
    let parsed: URL
    try {
        parsed = new URL(value)
    } catch {
        return '请输入合法的后端地址，例如 https://xxxx.trycloudflare.com'
    }
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
        return '仅支持 http:// 或 https:// 地址'
    }
    const protocol = pageProtocol ?? (typeof window !== 'undefined' ? window.location.protocol : '')
    if (protocol === 'https:' && parsed.protocol === 'http:') {
        return '当前页面使用 HTTPS，后端地址也必须是 https://（请使用 trycloudflare / ngrok 的 HTTPS 隧道地址）'
    }
    if ((parsed.pathname && parsed.pathname !== '/') || parsed.search || parsed.hash) {
        return '只需填写协议、域名与端口，不要包含路径、查询参数或锚点'
    }
    return null
}

/** 保存浏览器级后端地址覆盖；空字符串表示清除覆盖、恢复 config.js 默认 */
export function saveApiBaseOverride(raw: string): void {
    const value = normalizeUrl(raw)
    try {
        if (value) localStorage.setItem(API_OVERRIDE_KEY, value)
        else localStorage.removeItem(API_OVERRIDE_KEY)
    } catch {
        // localStorage 不可用时忽略
    }
}

/** 切换后端时清理前端本地状态（保留覆盖地址本身），避免旧行程/邀请码串到新后端 */
export function clearJourneyLocalState(): void {
    try {
        for (const key of Object.keys(sessionStorage)) {
            if (key.startsWith('journey.')) sessionStorage.removeItem(key)
        }
    } catch {
        // ignore
    }
    try {
        for (const key of Object.keys(localStorage)) {
            if (key.startsWith('journey.') && key !== API_OVERRIDE_KEY) {
                localStorage.removeItem(key)
            }
        }
    } catch {
        // ignore
    }
}
