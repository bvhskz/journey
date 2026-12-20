import { describe, it, expect, afterEach, vi } from 'vitest'
import { apiUrl, assetUrl, getApiBaseUrl } from '@/api/runtimeConfig'

afterEach(() => {
    delete window.__JOURNEY_CONFIG__
    vi.unstubAllEnvs()
})

describe('runtimeConfig', () => {
    it('未配置 apiBaseUrl 时保持同源相对路径', () => {
        expect(getApiBaseUrl()).toBe('')
        expect(apiUrl('/api/trips/1/report')).toBe('/api/trips/1/report')
        expect(apiUrl('api/health')).toBe('/api/health')
    })

    it('配置 apiBaseUrl 后拼接 API 地址并去掉尾部斜杠', () => {
        window.__JOURNEY_CONFIG__ = { apiBaseUrl: 'https://demo.trycloudflare.com///' }
        expect(getApiBaseUrl()).toBe('https://demo.trycloudflare.com')
        expect(apiUrl('/api/trips')).toBe('https://demo.trycloudflare.com/api/trips')
    })

    it('assetUrl 按 Vite BASE_URL 拼接静态资源路径', () => {
        expect(assetUrl('/demo/static-map-day1.svg')).toBe('/demo/static-map-day1.svg')
        vi.stubEnv('BASE_URL', '/journey/')
        expect(assetUrl('/demo/static-map-day1.svg')).toBe('/journey/demo/static-map-day1.svg')
    })
})
