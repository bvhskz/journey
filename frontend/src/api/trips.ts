import type { components } from './types.gen'
import { request } from './http'

type TripDto = components['schemas']['TripDto']
type TripCreateReq = components['schemas']['TripCreateReq']

export function createTrip(req: TripCreateReq): Promise<TripDto> {
    return request<TripDto>('/api/trips', {
        method: 'POST',
        body: JSON.stringify(req),
    })
}

export function getTrip(id: number, includeItems = true): Promise<TripDto> {
    return request<TripDto>(
        `/api/trips/${id}?includeItems=${includeItems}`
    )
}