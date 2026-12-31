import { onBeforeUnmount, ref } from 'vue'
import { api } from './api'

function waitForRetry(signal, delay) {
  return new Promise(resolve => {
    if (signal?.aborted) { resolve(); return }
    const timer = setTimeout(done, delay + Math.random() * 500)
    signal?.addEventListener('abort', done, { once:true })
    function done() {
      clearTimeout(timer)
      signal?.removeEventListener('abort', done)
      resolve()
    }
  })
}

export async function loadAdaptivePreview(path, { query, signal, onImage, originalOnly = false }) {
  if (originalOnly) {
    const blob = await api(path, { query, responseType:'blob', signal, timeoutMs:60000 })
    if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('图片无法预览')
    if (!signal?.aborted) onImage(blob, 'original')
    return
  }
  const request = previewMode => api(path, {
    query:{ ...query, previewMode }, responseType:'preview', signal, timeoutMs:60000,
  })
  const initial = await request('auto')
  if (signal?.aborted) return
  if (!initial.blob) throw new Error('图片无法预览')
  onImage(initial.blob, initial.variant)
  if (initial.variant !== 'thumbnail') return

  let delay = 1000
  while (!signal?.aborted) {
    await waitForRetry(signal, delay)
    if (signal?.aborted) return
    try {
      const next = await request('deferred')
      if (next.blob) {
        if (!signal?.aborted) onImage(next.blob, next.variant)
        return
      }
      delay = Math.min(delay + 500, 3000)
    } catch {
      // The earlier thumbnail stays visible and the download button is available.
      return
    }
  }
}

export async function downloadOriginalImage(path, { query, filename = '原图', client = api } = {}) {
  const blob = await client(path, { query, responseType:'blob', timeoutMs:60000 })
  if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('原图下载失败')
  saveImage(blob, filename)
}

function saveImage(blob, filename) {
  const extension = { 'image/jpeg':'jpg', 'image/png':'png', 'image/webp':'webp', 'image/gif':'gif' }[blob.type]
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = extension && !/\.[a-z0-9]+$/i.test(filename) ? `${filename}.${extension}` : filename
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export function useImagePreview() {
  const url = ref(''), error = ref(''), loading = ref(false), downloading = ref(false)
  let request, original

  function close() {
    request?.controller.abort()
    request = original = undefined
    if (url.value) URL.revokeObjectURL(url.value)
    url.value = error.value = ''
    loading.value = downloading.value = false
  }

  async function open(path, { query, filename = '原图', originalOnly = false } = {}) {
    close()
    const current = { path, query, filename, controller:new AbortController() }
    request = current
    loading.value = true
    function show(blob, variant) {
      if (request !== current) return
      if (url.value) URL.revokeObjectURL(url.value)
      url.value = URL.createObjectURL(blob)
      if (variant === 'original') original = blob
      loading.value = false
    }
    try {
      await loadAdaptivePreview(path, { query, signal:current.controller.signal, onImage:show, originalOnly })
    } catch (failure) {
      if (request === current && !current.controller.signal.aborted) error.value = failure.message
    } finally {
      if (request === current) loading.value = false
    }
  }

  async function download() {
    const current = request
    if (!current || downloading.value) return
    downloading.value = true
    error.value = ''
    try {
      if (original) saveImage(original, current.filename)
      else {
        current.controller.abort()
        await downloadOriginalImage(current.path, { query:current.query, filename:current.filename })
      }
    } catch (failure) {
      if (request === current) error.value = failure.message
    } finally {
      if (request === current) downloading.value = false
    }
  }

  onBeforeUnmount(close)
  return { url, error, loading, downloading, open, close, download }
}
