// jsQR only reports one symbol. Decode the centre first, then check the whole frame
// and the rest of the image with that symbol covered, including duplicate labels.
export const scanConflict = '检测到多个二维码或识别结果不一致。请只保留一张标签，重新对准中心扫码。'

function region(rgba, width, x, y, w, h) {
  const pixels = new Uint8ClampedArray(w * h * 4)
  for (let row = 0; row < h; row++) {
    const start = ((y + row) * width + x) * 4
    pixels.set(rgba.subarray(start, start + w * 4), row * w * 4)
  }
  return pixels
}

// Several aligned symbols can defeat a single jsQR pass even after masking the
// centre. Check both halves of the remaining image with a fixed limit.
function anotherSymbol(pixels, width, height, decode, cuts) {
  if (width < 24 || height < 24) return false
  if (decode(pixels, width, height)?.data) return true
  if (!cuts) return false
  const w = width >= height ? Math.ceil(width / 2) : width
  const h = width >= height ? height : Math.ceil(height / 2)
  return anotherSymbol(region(pixels, width, 0, 0, w, h), w, h, decode, cuts - 1) ||
    anotherSymbol(region(pixels, width, width - w, height - h, w, h), w, h, decode, cuts - 1)
}

export function framePayload(rgba, width, height, decode) {
  if (width < 24 || height < 24 || rgba.length !== width * height * 4) return ''
  let first
  function read(pixels, w, h, x = 0, y = 0) {
    const code = decode(pixels, w, h)
    if (!code?.data) return
    const corners = ['topLeftCorner','topRightCorner','bottomRightCorner','bottomLeftCorner'].map(key => code.location[key])
    const xs = corners.map(p => x + p.x), ys = corners.map(p => y + p.y)
    const left = Math.max(0, Math.floor(Math.min(...xs))), right = Math.min(width, Math.ceil(Math.max(...xs)))
    const top = Math.max(0, Math.floor(Math.min(...ys))), bottom = Math.min(height, Math.ceil(Math.max(...ys)))
    if (first && (code.data !== first.data || left >= first.right || right <= first.left ||
      top >= first.bottom || bottom <= first.top)) throw new Error(scanConflict)
    first ??= { data:code.data, left, right, top, bottom }
  }
  const side = Math.floor(Math.min(width, height) * 0.72)
  const x = Math.floor((width - side) / 2), y = Math.floor((height - side) / 2)
  read(region(rgba, width, x, y, side, side), side, side, x, y)
  read(rgba, width, height)
  // Nearby finder patterns can confuse one full-frame pass.
  if (!first) {
    const w = width >= height ? Math.ceil(width * 0.55) : width
    const h = width >= height ? height : Math.ceil(height * 0.55)
    read(region(rgba, width, 0, 0, w, h), w, h)
    read(region(rgba, width, width - w, height - h, w, h), w, h, width - w, height - h)
  }
  if (!first) return ''
  const masked = new Uint8ClampedArray(rgba)
  for (let row = first.top; row < first.bottom; row++) {
    masked.fill(255, (row * width + first.left) * 4, (row * width + first.right) * 4)
  }
  const size = Math.max(first.right - first.left, first.bottom - first.top, 24)
  const cuts = Math.max(1, Math.min(3, Math.ceil(Math.log2(Math.max(width, height) / size))))
  if (anotherSymbol(masked, width, height, decode, cuts)) throw new Error(scanConflict)
  return first.data
}

export function stableScan() {
  let previous = ''
  return value => {
    if (!value) return ''
    if (previous && previous !== value) throw new Error(scanConflict)
    if (previous) return value
    previous = value
    return ''
  }
}
