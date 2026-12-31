export const fullPhotoBounds = { left:0, top:0, right:1, bottom:1 }
export const photoUploadMaxBytes = 10 * 1024 * 1024

const clamp = (value, min, max) => Math.min(max, Math.max(min, value))

export function adjustPhotoCrop({ left, top, right, bottom }, handle, dx, dy, minWidth, minHeight) {
  if (handle === 'move') {
    const x = clamp(dx, -left, 1 - right)
    const y = clamp(dy, -top, 1 - bottom)
    return { left:left + x, top:top + y, right:right + x, bottom:bottom + y }
  }
  return {
    left:handle.includes('w') ? clamp(left + dx, 0, right - minWidth) : left,
    top:handle.includes('n') ? clamp(top + dy, 0, bottom - minHeight) : top,
    right:handle.includes('e') ? clamp(right + dx, left + minWidth, 1) : right,
    bottom:handle.includes('s') ? clamp(bottom + dy, top + minHeight, 1) : bottom
  }
}

export function photoCropMime(file) {
  if (file.type === 'image/jpeg' || file.type === 'image/png') return file.type
  if (file.type && file.type !== 'application/octet-stream') return ''
  if (/\.png$/i.test(file.name)) return 'image/png'
  if (/\.jpe?g$/i.test(file.name)) return 'image/jpeg'
  return ''
}

async function decodedBitmap(file) {
  if (typeof createImageBitmap !== 'function') return null
  try {
    return await createImageBitmap(file, { imageOrientation:'from-image' })
  } catch {
    return null
  }
}

export async function applyPhotoCrop(file, bounds, preview, preserveDetail = true) {
  if (bounds.left === 0 && bounds.top === 0 && bounds.right === 1 && bounds.bottom === 1) return file

  const sourceType = photoCropMime(file)
  if (!sourceType) throw new Error('请选择 JPEG 或 PNG 照片。')
  const type = preserveDetail ? 'image/png' : sourceType
  const bitmap = await decodedBitmap(file)
  const canvas = document.createElement('canvas')
  try {
    const width = bitmap?.width ?? preview.naturalWidth
    const height = bitmap?.height ?? preview.naturalHeight
    const left = clamp(Math.round(bounds.left * width), 0, width - 1)
    const top = clamp(Math.round(bounds.top * height), 0, height - 1)
    const right = clamp(Math.round(bounds.right * width), left + 1, width)
    const bottom = clamp(Math.round(bounds.bottom * height), top + 1, height)
    canvas.width = right - left
    canvas.height = bottom - top
    const context = canvas.getContext('2d')
    if (!context) throw new Error('当前浏览器无法裁剪照片。')
    context.drawImage(bitmap || preview, left, top, canvas.width, canvas.height, 0, 0, canvas.width, canvas.height)
    const blob = await new Promise(resolve => canvas.toBlob(resolve, type, .92))
    if (!blob || blob.type !== type) throw new Error('裁剪失败，请缩小范围后重试。')
    if (blob.size > photoUploadMaxBytes) throw new Error('裁剪后超过 10 MB，请缩小范围，或取消裁剪后使用原图。')
    const baseName = file.name.replace(/\.[^.]+$/, '').replace(/[\\/:*?"<>|\x00-\x1f]/g, '-').slice(0, 240) || '照片'
    const extension = type === 'image/png' ? 'png' : /\.jpeg$/i.test(file.name) ? 'jpeg' : 'jpg'
    return new File([blob], `${baseName}-裁剪.${extension}`, { type })
  } finally {
    bitmap?.close()
    canvas.width = 1
    canvas.height = 1
  }
}
