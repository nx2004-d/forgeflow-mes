import { orderNoFromQr } from './mould-intake'

const workshopLanes = ['RETURN', 'INSPECTION', 'HANDOFF', 'EXCEPTION_RECEIPT', 'MAKEUP_REVIEW', 'COAT_PROOF']
export const isArrivalLane = lane => lane === 'EXCEPTION_RECEIPT' || lane === 'MAKEUP_REVIEW' || lane === 'COAT_PROOF'
export const scanLane = lane => lane === 'COATING' ? 'EXCEPTION_RECEIPT' : lane

export function platingScanFields(params) {
  const batch = typeof params.batch === 'string' ? params.batch.trim() : ''
  const color = typeof params.color === 'string' ? params.color.trim() : ''
  const lane = scanLane(params.lane)
  if (!batch || batch.length > 120 || color.length > 120 || /[\x00-\x1f\x7f]/.test(batch + color)) return null

  return {
    batch,
    color,
    ...(workshopLanes.includes(lane) ? { lane } : {}),
    ...(['BEFORE', 'AFTER'].includes(params.stageKey) ? { stageKey:params.stageKey } : {})
  }
}

export function platingScanFromQr(payload, activeLane) {
  const text = typeof payload === 'string' ? payload.trim() : ''
  if (isArrivalLane(activeLane) || activeLane === 'HANDOFF') {
    const order = orderNoFromQr(text)
    if (order) return platingScanFields({ batch:order, lane:activeLane })
  }
  if (!/^(?:https?:\/\/|\/plating\?)/i.test(text)) return platingScanFields({ batch:text })

  try {
    const url = new URL(text, 'https://forgeflow.invalid')
    if (url.pathname !== '/plating' || url.username || url.password || url.searchParams.getAll('batch').length !== 1) return null
    const fields = Object.fromEntries(url.searchParams)
    if (isArrivalLane(activeLane)) return platingScanFields({ batch:fields.batch, color:fields.color, lane:activeLane })
    return platingScanFields(fields)
  } catch {
    return null
  }
}
