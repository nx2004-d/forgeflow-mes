// Camera-based QR scanning for coloring intake on mobile / PDA browsers.
// Uses jsQR (already a project dependency) over a getUserMedia video stream.
// PC browsers without a usable camera fall back to manual order-number entry in the page.

import { framePayload, stableScan } from './scan-frame.js'

let stream = null
let raf = null
let generation = 0

export function scanSupported() {
  return typeof navigator !== 'undefined' && Boolean(navigator.mediaDevices?.getUserMedia)
}

/** Resolve the live <video> element from a ref, a getter, or the element itself. */
function resolveVideo(target) {
  if (!target) return null
  const el = typeof target === 'function' ? target() : (target.value ?? target)
  // 用鸭子类型判断，不依赖 HTMLVideoElement 全局对象（jsdom 等环境可能没有）。
  if (!el || typeof el !== 'object') return null
  if (typeof el.play !== 'function' || !('videoWidth' in el)) return null
  return el
}

/**
 * Start camera; returns { video, stop } where video is the live <video> element.
 *
 * `video` may be the element, a template ref, or a getter returning the element.
 * The element is resolved lazily after getUserMedia resolves, because callers
 * typically render the <video> with v-if and it is not in the DOM yet when the
 * scan is requested.
 */
export async function startCameraScan(video, onResult, { facingMode = 'environment', onError } = {}) {
  if (!scanSupported()) throw new Error('当前设备不支持摄像头扫码，请手动输入工单号')
  stopCameraScan()
  const scan = generation
  const { default: decode } = await import('jsqr')
  if (scan !== generation) return
  const camera = await navigator.mediaDevices.getUserMedia({
    video: { facingMode: { ideal: facingMode }, width: { ideal: 1280 }, height: { ideal: 720 } },
    audio: false
  })
  if (scan !== generation) {
    camera.getTracks().forEach(track => track.stop())
    return
  }
  stream = camera
  const el = resolveVideo(video)
  if (!el) {
    stopCameraScan()
    throw new Error('摄像头预览未就绪，请关闭扫码后重试，或手动输入工单号。')
  }
  el.srcObject = camera
  try {
    await el.play()
  } catch (error) {
    if (scan !== generation) return
    stopCameraScan()
    throw error
  }
  if (scan !== generation) return
  const canvas = document.createElement('canvas')
  const stable = stableScan()
  let nextFrame = 0
  const tick = now => {
    if (scan !== generation) return
    const w = el.videoWidth, h = el.videoHeight
    if (w && h && now >= nextFrame) {
      nextFrame = now + 250
      const ratio = Math.min(1, 1000 / Math.max(w, h))
      canvas.width = Math.round(w * ratio)
      canvas.height = Math.round(h * ratio)
      try {
        const ctx = canvas.getContext('2d', { willReadFrequently: true })
        ctx.drawImage(el, 0, 0, canvas.width, canvas.height)
        const { data } = ctx.getImageData(0, 0, canvas.width, canvas.height)
        const payload = stable(framePayload(data, canvas.width, canvas.height, decode))
        if (payload) {
          stopCameraScan()
          onResult(payload)
          return
        }
      } catch (error) {
        stopCameraScan()
        onError?.(error)
        return
      }
    }
    raf = requestAnimationFrame(tick)
  }
  raf = requestAnimationFrame(tick)
  return () => stopCameraScan()
}

export function stopCameraScan() {
  generation++
  if (raf) { cancelAnimationFrame(raf); raf = null }
  if (stream) { stream.getTracks().forEach(t => t.stop()); stream = null }
}
