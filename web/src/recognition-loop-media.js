import { sha256Hex } from './sha256'

// Local video sampling. Never sends video or advances an order.
const IMAGE_MAX = 10 * 1024 * 1024
const VIDEO_MAX = 150 * 1024 * 1024
export function mediaKind(file) {
  if (!file || file.size <= 0) return null
  if (['image/jpeg', 'image/png'].includes(file.type) && file.size <= IMAGE_MAX) return 'image'
  if (['video/mp4', 'video/webm'].includes(file.type) && file.size <= VIDEO_MAX) return 'video'
  return null
}
export async function optionalMediaSha256(file) {
  try {
    return await sha256Hex(await file.arrayBuffer())
  } catch { return null }
}
function waitFor(element, type, timeout = 15000) {
  return new Promise((resolve, reject) => {
    let timer
    const clear = () => { clearTimeout(timer); element.removeEventListener(type, success); element.removeEventListener('error', error) }
    const success = () => { clear(); resolve() }
    const error = () => { clear(); reject(new Error('视频无法解码，请检查文件格式。')) }
    timer = setTimeout(() => { clear(); reject(new Error('视频处理超时，请尝试其他文件。')) }, timeout)
    element.addEventListener(type, success, { once: true }); element.addEventListener('error', error, { once: true })
  })
}
function jpeg(canvas) {
  return new Promise((resolve, reject) => canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error('无法生成图片。')), 'image/jpeg', .88))
}
export async function sampleVideo(file) {
  if (mediaKind(file) !== 'video') throw new Error('请选择 150MB 以内的 MP4 或 WebM 视频。')
  const url = URL.createObjectURL(file), video = document.createElement('video')
  video.preload = 'metadata'; video.muted = true
  try {
    const metadata = waitFor(video, 'loadedmetadata'); video.src = url; await metadata
    const duration = video.duration
    if (!Number.isFinite(duration) || duration <= 0 || duration > 600 || !video.videoWidth || !video.videoHeight) throw new Error('视频时长或尺寸无法识别（最长 10 分钟）。')
    const canvas = document.createElement('canvas'), scale = Math.min(1, 1600 / Math.max(video.videoWidth, video.videoHeight))
    canvas.width = Math.max(1, Math.round(video.videoWidth * scale)); canvas.height = Math.max(1, Math.round(video.videoHeight * scale))
    const frames = []
    for (const fraction of [.2, .5, .8]) {
      const time = Math.min(Math.max(duration * fraction, 0.001), Math.max(duration - .001, 0.001))
      const seek = waitFor(video, 'seeked'); video.currentTime = time; await seek
      canvas.getContext('2d').drawImage(video, 0, 0, canvas.width, canvas.height)
      const blob = await jpeg(canvas), milliseconds = Math.round(video.currentTime * 1000)
      frames.push({ file: new File([blob], `frame-${milliseconds}ms.jpg`, { type: 'image/jpeg' }), timeMs: milliseconds })
    }
    return frames
  } finally { video.removeAttribute('src'); video.load(); URL.revokeObjectURL(url) }
}
export async function cropImage(file, box) {
  if (!file || !box || box.width < .03 || box.height < .03) throw new Error('请框选足够大的区域。')
  const url = URL.createObjectURL(file), image = new Image()
  try {
    await new Promise((resolve, reject) => { image.onload = resolve; image.onerror = () => reject(new Error('图片无法打开。')); image.src = url })
    const x = Math.floor(box.x * image.naturalWidth), y = Math.floor(box.y * image.naturalHeight)
    const width = Math.min(image.naturalWidth - x, Math.ceil(box.width * image.naturalWidth)), height = Math.min(image.naturalHeight - y, Math.ceil(box.height * image.naturalHeight))
    if (x < 0 || y < 0 || width < 32 || height < 32) throw new Error('选中区域过小，请重新框选。')
    const canvas = document.createElement('canvas'), scale = Math.min(1, 1600 / Math.max(width, height))
    canvas.width = Math.max(1, Math.round(width * scale)); canvas.height = Math.max(1, Math.round(height * scale))
    canvas.getContext('2d').drawImage(image, x, y, width, height, 0, 0, canvas.width, canvas.height)
    return new File([await jpeg(canvas)], 'selected-region.jpg', { type: 'image/jpeg' })
  } finally { URL.revokeObjectURL(url) }
}
