import type { components } from './types.gen'
import { request } from './http'

type TripDto = components['schemas']['TripDto']
type TripItemsUpdateReq = components['schemas']['TripItemsUpdateReq']
type ValidationSubmitReq = components['schemas']['ValidationSubmitReq']
type JobAccepted = components['schemas']['JobAccepted']
type JobStatusDto = components['schemas']['JobStatusDto']
type Report = components['schemas']['Report']

export function updateTripItems(tripId: number, req: TripItemsUpdateReq): Promise<TripDto> {
    return request<TripDto>(`/api/trips/${tripId}/items`, {
        method: 'PUT',
        body: JSON.stringify(req),
    })
}

// 202 也走 request：res.ok 覆盖 2xx，http.ts 只解包 envelope
export function submitValidation(
    tripId: number,
    req: ValidationSubmitReq = {},
): Promise<JobAccepted> {
    return request<JobAccepted>(`/api/trips/${tripId}/validate`, {
        method: 'POST',
        body: JSON.stringify(req),
    })
}

// 修正任务：202，body { runId }（base run）；服务端预检 42201 已收敛 / 40901 已有任务
export function submitRepair(tripId: number, runId: number): Promise<JobAccepted> {
    return request<JobAccepted>(`/api/trips/${tripId}/repair`, {
        method: 'POST',
        body: JSON.stringify({ runId }),
    })
}

export function getValidationJob(jobId: number): Promise<JobStatusDto> {
    return request<JobStatusDto>(`/api/validation-jobs/${jobId}`)
}

export function getReport(tripId: number, runId?: number): Promise<Report> {
    const query = runId == null ? '' : `?runId=${runId}`
    return request<Report>(`/api/trips/${tripId}/report${query}`)
}