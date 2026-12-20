import { describe, it, expect, afterEach, vi } from 'vitest'
import {
    apiUrl,
    assetUrl,
    clearJourneyLocalState,
    getApiBaseOverride,
    getApiBaseUrl,
    getConfiguredApiBaseUrl,
    hasApiBaseOverride,
    normalizeApiBaseUrl,
    saveApiBaseOverride,
    validateApiBaseUrl,
} from '@/api/runtimeConfig'

afterEach(() => {
    delete window.__JOURNEY_CONFIG__
    localStorage.clear()
    sessionStorage.clear()
    vi.unstubAllEnvs()
})

describe('runtimeConfig', () => {
    it('未配置 apiBaseUrl 时保持同源相对路径', () => {
        expect(getConfiguredApiBaseUrl()).toBe('')
        expect(getApiBaseUrl()).toBe('')
        expect(apiUrl('/api/trips/1/report')).toBe('/api/trips/1/report')
        expect(apiUrl('api/health')).toBe('/api/health')
    })

    it('配置 apiBaseUrl 后拼接 API 地址并去掉尾部斜杠', () => {
        window.__JOURNEY_CONFIG__ = { apiBaseUrl: 'https://demo.trycloudflare.com///' }
        expect(getConfiguredApiBaseUrl()).toBe('https://demo.trycloudflare.com')
        expect(apiUrl('/api/trips')).toBe('https://demo.trycloudflare.com/api/trips')
    })

    it('浏览器覆盖优先于 config.js 默认值', () => {
        window.__JOURNEY_CONFIG__ = { apiBaseUrl: 'https://default.trycloudflare.com' }
        saveApiBaseOverride('https://mine.trycloudflare.com/')
        expect(hasApiBaseOverride()).toBe(true)
        expect(getApiBaseOverride()).toBe('https://mine.trycloudflare.com')
        expect(getApiBaseUrl()).toBe('https://mine.trycloudflare.com')
        expect(apiUrl('/api/health')).toBe('https://mine.trycloudflare.com/api/health')

        saveApiBaseOverride('')
        expect(hasApiBaseOverride()).toBe(false)
        expect(getApiBaseUrl()).toBe('https://default.trycloudflare.com')
    })

    it('normalizeApiBaseUrl 为裸域名补 https 并去除尾部斜杠', () => {
        expect(normalizeApiBaseUrl('demo.trycloudflare.com/')).toBe('https://demo.trycloudflare.com')
        expect(normalizeApiBaseUrl('https://demo.trycloudflare.com///')).toBe('https://demo.trycloudflare.com')
        expect(normalizeApiBaseUrl('')).toBe('')
    })

    it('validateApiBaseUrl 校验协议、路径与 HTTPS 页面约束', () => {
        expect(validateApiBaseUrl('', 'https:')).toBeNull()
        expect(validateApiBaseUrl('https://demo.trycloudflare.com', 'https:')).toBeNull()
        expect(validateApiBaseUrl('demo.trycloudflare.com/', 'https:')).toBeNull()
        expect(validateApiBaseUrl('http://demo.trycloudflare.com', 'https:')).toContain('必须是 https://')
        expect(validateApiBaseUrl('http://localhost:8080', 'http:')).toBeNull()
        expect(validateApiBaseUrl('https://demo.trycloudflare.com/api', 'https:')).toContain('不要包含路径')
        expect(validateApiBaseUrl('https://demo.trycloudflare.com?x=1', 'https:')).toContain('不要包含路径')
        expect(validateApiBaseUrl('ftp://demo.example.com', 'https:')).toContain('仅支持')
    })

    it('clearJourneyLocalState 清空行程/邀请码状态但保留后端覆盖', () => {
        saveApiBaseOverride('https://mine.trycloudflare.com')
        sessionStorage.setItem('journey.tripId', '1')
        sessionStorage.setItem('journey.inviteCode', 'code')
        localStorage.setItem('journey.recentTrips', '[]')
        localStorage.setItem('unrelated', 'keep')

        clearJourneyLocalState()

        expect(sessionStorage.getItem('journey.tripId')).toBeNull()
        expect(sessionStorage.getItem('journey.inviteCode')).toBeNull()
        expect(localStorage.getItem('journey.recentTrips')).toBeNull()
        expect(localStorage.getItem('unrelated')).toBe('keep')
        expect(getApiBaseOverride()).toBe('https://mine.trycloudflare.com')
    })

    it('assetUrl 按 Vite BASE_URL 拼接静态资源路径', () => {
        expect(assetUrl('/demo/static-map-day1.svg')).toBe('/demo/static-map-day1.svg')
        vi.stubEnv('BASE_URL', '/journey/')
        expect(assetUrl('/demo/static-map-day1.svg')).toBe('/journey/demo/static-map-day1.svg')
    })
})
