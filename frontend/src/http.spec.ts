import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { request, BizError, INVITE_EVENTS } from '@/api/http'
import { setInviteCode, clearInviteCode, hasInviteCode, getInviteCode, onInviteCodeChange } from '@/api/invite'

function envelope(data: unknown, status = 0) {
    return { status, message: status ? 'err' : '', success: status === 0, data, traceId: 'trace-1' }
}

function json(body: unknown, status = 200, headers: Record<string, string> = {}) {
    return new Response(JSON.stringify(body), {
        status,
        headers: { 'Content-Type': 'application/json', 'X-Trace-Id': 'trace-1', ...headers },
    })
}

beforeEach(() => {
    sessionStorage.clear()
})

afterEach(() => {
    vi.unstubAllGlobals()
})

describe('invite session storage', () => {
    it('setInviteCode 存 sessionStorage（trim），getInviteCode 恢复', () => {
        setInviteCode(' abc123 ')
        expect(sessionStorage.getItem('journey.inviteCode')).toBe('abc123')
        expect(getInviteCode()).toBe('abc123')
        expect(hasInviteCode()).toBe(true)
    })

    it('clearInviteCode 清除会话', () => {
        setInviteCode('abc')
        clearInviteCode()
        expect(hasInviteCode()).toBe(false)
        expect(sessionStorage.getItem('journey.inviteCode')).toBeNull()
    })

    it('setInviteCode 触发监听回调', () => {
        const fn = vi.fn()
        const off = onInviteCodeChange(fn)
        setInviteCode('x')
        expect(fn).toHaveBeenCalled()
        off()
        setInviteCode('y')
        expect(fn).toHaveBeenCalledTimes(1)
    })
})

describe('http invite header injection', () => {
    it('写请求带会话邀请码头', async () => {
        setInviteCode('code-1')
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/api/trips/1/validate', { method: 'POST' })
        const headers = fetchMock.mock.calls[0][1].headers as Record<string, string>
        expect(headers['X-Invite-Code']).toBe('code-1')
    })

    it('读请求不带邀请码头', async () => {
        setInviteCode('code-1')
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/api/trips/1/report')
        const headers = fetchMock.mock.calls[0][1].headers as Record<string, string>
        expect(headers['X-Invite-Code']).toBeUndefined()
    })

    it('无会话时写请求也不带头', async () => {
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/api/trips/1/validate', { method: 'POST' })
        const headers = fetchMock.mock.calls[0][1].headers as Record<string, string>
        expect(headers['X-Invite-Code']).toBeUndefined()
    })

    it('admin GET 请求也带头', async () => {
        setInviteCode('code-2')
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/api/admin/audit')
        const headers = fetchMock.mock.calls[0][1].headers as Record<string, string>
        expect(headers['X-Invite-Code']).toBe('code-2')
    })

    it('非 /api/ 请求不带头', async () => {
        setInviteCode('code-1')
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/demo/static-map-day1.svg', { method: 'POST' })
        const headers = fetchMock.mock.calls[0][1].headers as Record<string, string>
        expect(headers['X-Invite-Code']).toBeUndefined()
    })
})

describe('http 40101 / 40301 handling', () => {
    it('40101 清除会话并派发 invite-required 事件', async () => {
        setInviteCode('stale')
        const events: string[] = []
        window.addEventListener(INVITE_EVENTS.required, () => events.push('required'))
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 40101))))
        await expect(request('/api/trips', { method: 'POST' })).rejects.toBeInstanceOf(BizError)
        expect(events).toEqual(['required'])
        expect(hasInviteCode()).toBe(false)
    })

    it('40301 派发 invite-invalid 事件并保留会话', async () => {
        setInviteCode('wrong')
        const events: string[] = []
        window.addEventListener(INVITE_EVENTS.invalid, () => events.push('invalid'))
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 40301))))
        await expect(request('/api/trips', { method: 'POST' })).rejects.toMatchObject({
            code: 'BIZ_40301',
        })
        expect(events).toEqual(['invalid'])
        expect(getInviteCode()).toBe('wrong')
    })

    it('普通业务错误仍走原 toast 抛错路径', async () => {
        setInviteCode('good')
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 42201))))
        await expect(request('/api/trips', { method: 'POST' })).rejects.toMatchObject({
            code: 'BIZ_42201',
        })
    })

    it('邀请码不出现在 URL 中', async () => {
        setInviteCode('secret-code')
        const fetchMock = vi.fn().mockResolvedValue(json(envelope({})))
        vi.stubGlobal('fetch', fetchMock)
        await request('/api/trips/1/validate', { method: 'POST' })
        const url = fetchMock.mock.calls[0][0] as string
        expect(url).not.toContain('secret-code')
    })

    // 真实后端 InviteCodeFilter 返回 HTTP 401/403 + body.status=40101/40301
    it('HTTP 401 + body 40101：清会话并派发 invite-required', async () => {
        setInviteCode('stale')
        const events: string[] = []
        window.addEventListener(INVITE_EVENTS.required, () => events.push('required'))
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 40101), 401)))
        await expect(request('/api/trips', { method: 'POST' })).rejects.toMatchObject({
            code: 'BIZ_40101',
        })
        expect(events).toEqual(['required'])
        expect(hasInviteCode()).toBe(false)
    })

    it('HTTP 403 + body 40301：派发 invite-invalid 并保留会话', async () => {
        setInviteCode('wrong')
        const events: string[] = []
        window.addEventListener(INVITE_EVENTS.invalid, () => events.push('invalid'))
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json(envelope(null, 40301), 403)))
        await expect(request('/api/trips', { method: 'POST' })).rejects.toMatchObject({
            code: 'BIZ_40301',
        })
        expect(events).toEqual(['invalid'])
        expect(getInviteCode()).toBe('wrong')
    })

    it('HTTP 401 普通（无 40101 body）仍走 HTTP_401 路径', async () => {
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(json({ message: 'unauthorized' }, 401)))
        await expect(request('/api/trips')).rejects.toMatchObject({
            code: 'HTTP_401',
        })
    })
})
