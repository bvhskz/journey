import type { components } from '@/api/types.gen'

type TripCreateReq = components['schemas']['TripCreateReq']
type TripItemsUpdateReq = components['schemas']['TripItemsUpdateReq']

function formatDate(d: Date): string {
    const y = d.getFullYear()
    const m = String(d.getMonth() + 1).padStart(2, '0')
    const day = String(d.getDate()).padStart(2, '0')
    return `${y}-${m}-${day}`
}

// 快照基线是 2026-12-12（周六）+ 12-13（周日）。日期写死会过期（契约要求不早于今天），
// 所以取「最近的一个周六」，保持周末语义，避开博物馆周一闭馆。
function nextSaturday(): string {
    const d = new Date()
    d.setHours(0, 0, 0, 0)
    d.setDate(d.getDate() + (6 - d.getDay() + 7) % 7)
    return formatDate(d)
}

export const DEMO_TRIP: TripCreateReq = {
    destinationCity: '广州',
    startDate: nextSaturday(),
    days: 2,
    pace: 'STANDARD',
    budgetMin: 0,
    budgetMax: 800,
    tags: ['博物馆', '历史街区', '城市地标'],
    // origin 必须带坐标：只给名称时通勤 provider 返回不了路径，R2.3/R2.4 会全 unknown
    origin: { name: '广州南站', lng: 113.269, lat: 22.988 },
    transportMode: 'TRANSIT',
}

// 等价于 data/demo_trip_input_snapshot.json 的 trip_input
export const DEMO_ITEMS: TripItemsUpdateReq = {
    days: [
        { dayNo: 1, dayStartTime: '09:00' },
        { dayNo: 2, dayStartTime: '09:00' },
    ],
    items: [
        { dayNo: 1, orderNo: 1, amapPoiId: 'B00140B59N', poiName: '陈家祠', lng: 113.245448, lat: 23.12715, requestedStartTime: '10:30', transportMode: 'TRANSIT', fixedBooking: false, mustVisit: true },
        { dayNo: 1, orderNo: 2, amapPoiId: 'B0IUPDSJHU', poiName: '永庆坊', lng: 113.237495, lat: 23.114821, transportMode: 'TRANSIT', fixedBooking: false, mustVisit: false },
        { dayNo: 1, orderNo: 3, amapPoiId: 'B0FFHOSSGH', poiName: '沙面', lng: 113.244611, lat: 23.108002, transportMode: 'WALKING', fixedBooking: false, mustVisit: false },
        { dayNo: 1, orderNo: 4, amapPoiId: 'B00140WBI1', poiName: '广州塔', lng: 113.324521, lat: 23.106428, requestedStartTime: '16:00', transportMode: 'TRANSIT', fixedBooking: true, mustVisit: true },
        { dayNo: 2, orderNo: 1, amapPoiId: 'B00140U6L3', poiName: '广东省博物馆', lng: 113.326369, lat: 23.114763, requestedStartTime: '09:30', transportMode: 'TRANSIT', fixedBooking: false, mustVisit: true },
        { dayNo: 2, orderNo: 2, amapPoiId: 'B00140USZS', poiName: '南越王博物院', lng: 113.269853, lat: 23.126878, transportMode: 'TRANSIT', fixedBooking: false, mustVisit: false },
        { dayNo: 2, orderNo: 3, amapPoiId: 'B0014014AD', poiName: '白云山', lng: 113.297041, lat: 23.180245, transportMode: 'TRANSIT', fixedBooking: false, mustVisit: false },
    ],
    lock: true,
}