import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { verifyInviteCode, getInviteCode, hasInviteCode, setInviteCode } from '@/api/invite'

function res(status: number, body: unknown = null, extraHeaders: Record<string, string> = {}) {
    return new Response(JSON.stringify(body), {
        status,
        headers: { 'Content-Type': 'application/json', ...extraHeaders },
    })
}

beforeEach(() => {
    sessionStorage.clear()
})

afterEach(() => {
    vi.unstubAllGlobals()
})

describe('verifyInviteCode', () => {
    it('200 有效：写入会话并返回 true，请求带 X-Invite-Code', async () => {
        const fetchMock = vi.fn().mockResolvedValue(res(200, { status: 0, data: {} }))
        vi.stubGlobal('fetch', fetchMock)

        await expect(verifyInviteCode('good-code')).resolves.toEqual({ ok: true, traceId: '' })
        expect(fetchMock).toHaveBeenCalledWith(
            '/api/admin/config',
            expect.objectContaining({ headers: { 'X-Invite-Code': 'good-code' } }),
        )
        expect(getInviteCode()).toBe('good-code')
    })

    it('401 无效：清会话并返回 ok=false', async () => {
        setInviteCode('old')
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(res(401, { status: 40101 })))

        await expect(verifyInviteCode('bad')).resolves.toEqual({ ok: false, traceId: '' })
        expect(hasInviteCode()).toBe(false)
    })

    it('403 无效：清会话并返回 ok=false 与 traceId（供错误提示拼接）', async () => {
        setInviteCode('old')
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(
            res(403, { status: 40301, traceId: 'trace-403' }, { 'X-Trace-Id': 'trace-403' })))

        await expect(verifyInviteCode('bad')).resolves.toEqual({ ok: false, traceId: 'trace-403' })
        expect(hasInviteCode()).toBe(false)
    })

    it('5xx：抛错且不写入新码（保留旧会话）', async () => {
        setInviteCode('old')
        vi.stubGlobal('fetch', vi.fn().mockResolvedValue(res(500, { status: 50001 })))

        await expect(verifyInviteCode('new-code')).rejects.toThrow('INVITE_VERIFY_HTTP_500')
        expect(getInviteCode()).toBe('old')
    })

    it('网络异常：抛错且不写入邀请码', async () => {
        vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('network')))

        await expect(verifyInviteCode('new-code')).rejects.toThrow()
        expect(hasInviteCode()).toBe(false)
    })
})
