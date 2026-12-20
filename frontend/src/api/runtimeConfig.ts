interface JourneyRuntimeConfig {
    apiBaseUrl?: string
}

declare global {
    interface Window {
        __JOURNEY_CONFIG__?: JourneyRuntimeConfig
    }
}

/** 运行时 API 基址（来自 public/config.js，部署时由工作流写入；本地为空走同源代理） */
export function getApiBaseUrl(): string {
    if (typeof window === 'undefined') return ''
    const raw = window.__JOURNEY_CONFIG__?.apiBaseUrl
    if (typeof raw !== 'string') return ''
    return raw.trim().replace(/\/+$/, '')
}

/** 给 /api/... 路径拼上运行时 API 基址；未配置时保持相对同源路径 */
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
