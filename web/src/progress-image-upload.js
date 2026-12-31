import { sha256Hex } from './sha256'

export const MAX_PROGRESS_IMAGE_BYTES = 10 * 1024 * 1024

export function isSupportedProgressImage(file) {
  return Boolean(file) && ['image/png', 'image/jpeg'].includes(file.type) && file.size <= MAX_PROGRESS_IMAGE_BYTES
}

export function newProgressImageOperationId() {
  if (typeof crypto !== 'undefined' && crypto.randomUUID) return crypto.randomUUID()
  return '00000000-0000-4000-8000-' + Date.now().toString(16).padStart(12, '0').slice(-12)
}

export async function progressImageFingerprint(file) {
  const sha = await sha256Hex(await file.arrayBuffer())
  return JSON.stringify([file.name, file.type, file.size, sha])
}

export async function assertSameProgressImage(file, pending) {
  if (pending && await progressImageFingerprint(file) !== await progressImageFingerprint(pending.file)) {
    throw new Error('上一张照片的处理结果尚未确认，请先重试原照片；确认结果后再选择其他照片。')
  }
}
