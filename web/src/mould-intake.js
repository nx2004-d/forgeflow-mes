import { framePayload } from './scan-frame.js'

const orderNumber = /^[\p{L}\p{Nd}][\p{L}\p{Nd}._/-]*$/u

export function normalizeOrderNo(value) {
  const number = typeof value === 'string' ? value.trim() : ''
  return number.length <= 128 && orderNumber.test(number) ? number : ''
}

export function orderNoFromQr(value) {
  if (typeof value !== 'string') return ''
  const direct = normalizeOrderNo(value)
  if (direct) return direct
  const text = value.trim()
  if (!/^(?:https?:\/\/|\/scan\/upload\?)/i.test(text)) return ''
  try {
    const url = new URL(text, 'https://forgeflow.invalid')
    if (url.pathname !== '/scan/upload' || url.username || url.password || url.hash) return ''
    if ([...url.searchParams.keys()].some(key => key !== 'orderNo' && /^(?:orderNo|serialNo|code|orderCode)$/i.test(key))) return ''
    const numbers = url.searchParams.getAll('orderNo')
    return numbers.length === 1 ? normalizeOrderNo(numbers[0]) : ''
  } catch {
    return ''
  }
}

export async function readOrderQr(file) {
  return orderNoFromQr(await readQrPayload(file))
}

export async function readQrPayload(file) {
  const [{ default: decode }, bitmap] = await Promise.all([
    import('jsqr'),
    loadQrImage(file)
  ])
  const canvas = document.createElement('canvas')
  const ratio = Math.min(1, 1600 / Math.max(bitmap.width, bitmap.height))
  canvas.width = Math.round(bitmap.width * ratio)
  canvas.height = Math.round(bitmap.height * ratio)
  const context = canvas.getContext('2d', { willReadFrequently: true })
  context.drawImage(bitmap, 0, 0, canvas.width, canvas.height)
  const { data } = context.getImageData(0, 0, canvas.width, canvas.height)
  return framePayload(data, canvas.width, canvas.height, decode)
}

async function loadQrImage(file) {
  const url = URL.createObjectURL(file)
  try {
    const image = new Image()
    await new Promise((resolve, reject) => {
      image.onload = resolve
      image.onerror = reject
      image.src = url
    })
    return image
  } finally {
    URL.revokeObjectURL(url)
  }
}
