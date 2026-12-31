<script setup>
import { computed, nextTick, onBeforeUnmount, ref, shallowRef } from 'vue'

const props = defineProps({
  title: { type: String, default: '订单图稿' },
  loadList: { type: Function, required: true },
  loadImage: { type: Function, required: true },
  downloadImage: Function,
  photo: Boolean,
  orderSources: Function
})
const emit = defineEmits(['open', 'close', 'order-change', 'image-change'])
const dialog = ref(null), viewport = ref(null)
const items = ref([]), index = ref(0), url = ref(''), thumbnails = ref({})
const loading = ref(false), error = ref(''), downloading = ref(false), downloadError = ref('')
const zoom = ref(1), offsetX = ref(0), offsetY = ref(0)
const frameWidth = ref(0), frameHeight = ref(0), frameReady = ref(false)
const frameStyle = computed(() => frameReady.value ? { width: `${frameWidth.value}px`, height: `${frameHeight.value}px` } : undefined)
const swipeOffset = ref(0), dragging = ref(false), direction = ref(0), transitioning = ref(false)
const thumbnailCache = new Map(), listCache = new Map()
let preparation, animationFrame, animationFrame2
const current = computed(() => items.value[index.value])
const mobile = typeof window !== 'undefined' && (window.matchMedia('(pointer: coarse)').matches || navigator.maxTouchPoints > 0 && window.matchMedia('(max-width: 900px)').matches)
const source = shallowRef(null), lastViewed = shallowRef(null), sources = shallowRef([]), sourceIndex = ref(0)
const originalReady = ref(false)
const galleryTitle = computed(() => source.value?.title || props.title)
const awaitingOrder = computed(() => !!source.value && source.value !== lastViewed.value)
const currentLoader = () => source.value?.loadImage || props.loadImage
const currentDownload = computed(() => source.value ? source.value.downloadImage : props.downloadImage)
const hasTools = computed(() => !mobile || props.photo || (sources.value.length ? sources.value.some(item => item.downloadImage) : !!props.downloadImage))
const hasPrevious = computed(() => index.value > 0 || sourceIndex.value > 0)
const hasNext = computed(() => index.value < items.value.length - 1 || sourceIndex.value < sources.value.length - 1)
const historyKey = 'forgeflowImageGallery'
let historyToken = null, closingHistory = false
function onBack() {
  if (dialog.value?.open && historyToken && history.state?.[historyKey] !== historyToken) {
    historyToken = null
    closingHistory = false
    dialog.value.close()
  }
}
function closeGallery() {
  if (!dialog.value?.open || closingHistory) return
  if (historyToken && history.state?.[historyKey] === historyToken) {
    // Keep the modal (and its inert background) open until the browser history
    // is back at the underlying page. onBack then closes and commits selection.
    closingHistory = true
    history.back()
  } else dialog.value.close()
}

const imageStyle = computed(() => ({ transform: `translate(${offsetX.value + swipeOffset.value}px, ${offsetY.value}px) scale(${zoom.value})` }))
let request, thumbRequest, generation = 0, initialIndex = 0
const pointers = new Map()
let gesture = null
let blankTap = null

function release() {
  if (url.value) URL.revokeObjectURL(url.value)
  url.value = ''
  Object.values(thumbnails.value).forEach(value => URL.revokeObjectURL(value))
  thumbnails.value = {}
}
function resetZoom() { zoom.value = 1; offsetX.value = offsetY.value = 0; swipeOffset.value = 0; dragging.value = false }
function setZoom(value) {
  zoom.value = Math.max(1, Math.min(5, value))
  constrainPan()
}
function constrainPan() {
  const box = viewport.value
  const image = box?.querySelector('img')
  if (!box || !image?.naturalWidth) return
  const scale = Math.min(box.clientWidth / image.naturalWidth, box.clientHeight / image.naturalHeight)
  const maxX = Math.max(0, (image.naturalWidth * scale * zoom.value - box.clientWidth) / 2)
  const maxY = Math.max(0, (image.naturalHeight * scale * zoom.value - box.clientHeight) / 2)
  offsetX.value = Math.max(-maxX, Math.min(maxX, offsetX.value))
  offsetY.value = Math.max(-maxY, Math.min(maxY, offsetY.value))
}
function loadListFor(target) {
  const key = target || props.loadList
  if (!listCache.has(key)) {
    const pending = Promise.resolve().then(() => (target?.loadList || props.loadList)())
    listCache.set(key, pending)
    pending.catch(() => { if (listCache.get(key) === pending) listCache.delete(key) })
  }
  return listCache.get(key)
}
function imageKey(target, item) { return `${target ? sources.value.indexOf(target) : 'local'}:${item.artworkId ?? item.id}` }
function rememberThumbnail(key, blob) {
  thumbnailCache.delete(key); thumbnailCache.set(key, blob)
  if (thumbnailCache.size > 40) thumbnailCache.delete(thumbnailCache.keys().next().value)
}
async function prepareAdjacent() {
  preparation?.abort()
  const controller = new AbortController()
  preparation = controller
  const neighbors = [sources.value[sourceIndex.value - 1], sources.value[sourceIndex.value + 1]].filter(Boolean)
  await Promise.all(neighbors.map(async target => {
    try {
      const list = await loadListFor(target)
      if (controller.signal.aborted || !list?.length) return
      for (const item of [list[0], list.at(-1)]) {
        const key = imageKey(target, item)
        if (thumbnailCache.has(key)) continue
        const blob = await target.loadImage(item, true, controller.signal)
        if (!controller.signal.aborted) rememberThumbnail(key, blob)
      }
    } catch { /* The selected order will retry its own image request. */ }
  }))
}
function fitFrame(width, height) {
  if (!(width > 0 && height > 0)) return
  const screenWidth = window.innerWidth, screenHeight = window.innerHeight
  const narrow = screenWidth <= 520
  const horizontalPadding = mobile ? 24 : 32
  const maxWidth = Math.min(mobile ? screenWidth * .89 : screenWidth * .84, 860)
  const maxHeight = Math.min(screenHeight * .82, 780)
  // Keep a constant header and navigation allowance for single and multiple images.
  const chrome = (mobile ? 134 : 188) + (mobile && hasTools.value ? 40 : 0)
  const availableWidth = Math.max(120, maxWidth - horizontalPadding)
  const availableHeight = Math.max(100, maxHeight - chrome)
  const scale = Math.min(availableWidth / width, availableHeight / height, 1)
  const targetWidth = Math.min(maxWidth, Math.max(narrow ? screenWidth * .76 : Math.min(340, maxWidth), width * scale + horizontalPadding))
  const targetHeight = Math.min(maxHeight, Math.max(narrow ? 255 : 300, height * scale + chrome))
  // Small differences stay in the same frame. Larger aspect-ratio changes resize gently.
  if (!frameReady.value || Math.abs(targetWidth - frameWidth.value) > 42) frameWidth.value = Math.round(targetWidth)
  if (!frameReady.value || Math.abs(targetHeight - frameHeight.value) > 58) frameHeight.value = Math.round(targetHeight)
  frameReady.value = true
}
function fitItem(item) {
  fitFrame(Number(item?.widthPx), Number(item?.heightPx))
}
function onImageLoad(event) {
  if (frameReady.value && current.value?.widthPx && current.value?.heightPx) return
  fitFrame(event.target.naturalWidth, event.target.naturalHeight)
}
function setDisplay(blob) {
  const previous = url.value
  url.value = URL.createObjectURL(blob)
  if (previous) nextTick(() => URL.revokeObjectURL(previous))
}
function enterImage() {
  if (!direction.value) return
  cancelAnimationFrame(animationFrame); cancelAnimationFrame(animationFrame2)
  transitioning.value = false
  swipeOffset.value = direction.value * (viewport.value?.clientWidth || 320) * .65
  direction.value = 0
  animationFrame = requestAnimationFrame(() => {
    animationFrame2 = requestAnimationFrame(() => { transitioning.value = true; swipeOffset.value = 0 })
  })
}
async function show(position) {
  if (position < 0 || position >= items.value.length) return
  request?.abort()
  const controller = new AbortController()
  request = controller
  const item = items.value[position], key = imageKey(source.value, item)
  if (position !== index.value && !direction.value) direction.value = position > index.value ? 1 : -1
  index.value = position; originalReady.value=false; resetZoom(); fitItem(item); error.value = ''; downloadError.value = ''
  nextTick(() => dialog.value?.querySelector('.gallery-thumbnails .active')?.scrollIntoView({ block: 'nearest', inline: 'nearest' }))
  loading.value = true
  const cached = thumbnailCache.get(key)
  // Show the next image's own thumbnail while its original downloads.
  if (cached && !awaitingOrder.value) { setDisplay(cached); enterImage() }
  else if (url.value) { URL.revokeObjectURL(url.value); url.value = '' }
  try {
    const blob = await currentLoader()(item, false, controller.signal)
    if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('图片无法预览')
    if (controller.signal.aborted || request !== controller) return
    // Decode before swapping so the original does not flash on slower phones.
    const decodedUrl = URL.createObjectURL(blob)
    try { const image = new Image(); image.src = decodedUrl; await image.decode() }
    catch { throw new Error('图片无法显示，请重试。') }
    finally { URL.revokeObjectURL(decodedUrl) }
    if (controller.signal.aborted || request !== controller) return
    setDisplay(blob)
    originalReady.value=true
    if (source.value && lastViewed.value !== source.value) { lastViewed.value = source.value; emit('order-change',source.value) }
    emit('image-change',item)
    enterImage()
  } catch (cause) {
    if (!controller.signal.aborted) error.value = cause?.message || '图片加载失败，请重试。'
  } finally { if (request === controller) loading.value = false }
}
async function loadThumbnails(epoch) {
  if (items.value.length < 2) return
  const controller = new AbortController()
  thumbRequest = controller
  const list = [...items.value]
  const load = currentLoader()
  let cursor = 0
  async function worker() {
    while (cursor < list.length && !controller.signal.aborted) {
      const position = cursor++
      try {
        const key = imageKey(source.value, list[position])
        const blob = thumbnailCache.get(key) || await load(list[position], true, controller.signal)
        if (generation === epoch && !controller.signal.aborted) {
          rememberThumbnail(key, blob)
          thumbnails.value[position] = URL.createObjectURL(blob)
        }
      } catch { /* A failed thumbnail still has a numbered navigation button. */ }
    }
  }
  await Promise.all([worker(), worker(), worker()])
}
async function open(position = 0) {
  if (dialog.value?.open) return
  initialIndex = position
  frameReady.value = false
  const group = props.orderSources?.()
  sources.value = group?.sources || []
  sourceIndex.value = group?.index || 0
  source.value = sources.value[sourceIndex.value] || null
  lastViewed.value = source.value
  dialog.value.showModal()
  emit('open')
  // A same-URL history entry makes Android/browser Back dismiss only this layer.
  if (mobile) {
    historyToken = `${Date.now()}-${Math.random()}`
    // The task detail may write a job query directly into history. Keep the
    // router's history position and current URL consistent when adding a layer.
    const currentUrl = location.pathname + location.search + location.hash
    const state = history.state || {}
    history.replaceState({ ...state, current:currentUrl, forward:currentUrl }, '', currentUrl)
    history.pushState({ ...state, back:currentUrl, current:currentUrl, forward:null, position:(state.position ?? 0)+1, [historyKey]:historyToken }, '', currentUrl)
    window.addEventListener('popstate', onBack)
  }
  await readList()
}
async function readList() {
  const epoch = ++generation
  preparation?.abort(); request?.abort(); thumbRequest?.abort(); release()
  loading.value = true; originalReady.value=false; downloading.value=false; error.value = ''; items.value = []; index.value = 0; resetZoom()
  try {
    const list = await loadListFor(source.value)
    if (generation !== epoch || !dialog.value?.open) return
    if (!Array.isArray(list) || !list.length) throw new Error('没有可预览的图片')
    items.value = list
    show(initialIndex < 0 ? list.length - 1 : Math.min(initialIndex, list.length - 1))
    loadThumbnails(epoch)
    prepareAdjacent()
  } catch (cause) {
    if (generation === epoch) { error.value = cause.message || '图片列表加载失败'; loading.value = false }
  }
}
function slideDirection(value) { direction.value = value; transitioning.value = false }
async function move(direction) {
  if (loading.value && !items.value.length) return
  const position = index.value + direction
  if (position >= 0 && position < items.value.length) { slideDirection(direction); show(position); return }
  const previousSource = sourceIndex.value, previousIndex = index.value
  const nextSource = sourceIndex.value + direction
  if (nextSource < 0 || nextSource >= sources.value.length) { swipeOffset.value = 0; return }
  slideDirection(direction)
  dialog.value?.focus({ preventScroll: true })
  sourceIndex.value = nextSource
  source.value = sources.value[nextSource]
  initialIndex = direction > 0 ? 0 : -1
  await readList()
  // Orders without readable artwork are skipped, while failures remain retryable.
  while (dialog.value?.open && !items.value.length && error.value === '没有可预览的图片') {
    const next = sourceIndex.value + direction
    if (next < 0 || next >= sources.value.length) {
      sourceIndex.value=previousSource; source.value=sources.value[previousSource]; initialIndex=previousIndex
      await readList(); break
    }
    sourceIndex.value = next; source.value = sources.value[next]
    await readList()
  }
}
function clear() {
  generation++; request?.abort(); thumbRequest?.abort(); preparation?.abort(); request = thumbRequest = preparation = undefined
  cancelAnimationFrame(animationFrame); cancelAnimationFrame(animationFrame2)
  thumbnailCache.clear(); listCache.clear(); direction.value = 0; transitioning.value = false; frameReady.value = false
  release(); items.value = []; originalReady.value=false; loading.value = false; error.value = ''; downloadError.value = ''; downloading.value = false
  pointers.clear(); gesture = null; blankTap = null; resetZoom()
}
function releaseHistory() {
  window.removeEventListener('popstate', onBack)
  if (historyToken && history.state?.[historyKey] === historyToken) history.back()
  historyToken = null
  closingHistory = false
}
function closed() {
  const last = lastViewed.value
  releaseHistory(); clear()
  emit('close', last)
}
async function download() {
  if (!current.value || !currentDownload.value || downloading.value) return
  const epoch = generation
  downloading.value = true; downloadError.value = ''
  try { await currentDownload.value(current.value) }
  catch (cause) { if (epoch === generation) downloadError.value = cause.message || '下载失败' }
  finally { if (epoch === generation) downloading.value = false }
}
function keydown(event) {
  if (['ArrowLeft', 'ArrowRight'].includes(event.key)) {
    event.preventDefault(); move(event.key === 'ArrowLeft' ? -1 : 1)
  }
}
// The image element fills the viewport, but object-fit can leave blank margins.
function isBlank(event) {
  if (event.target.closest?.('.gallery-pages-empty')) return true
  if (event.target.closest?.('button, .gallery-thumbnails, .gallery-pages, .gallery-tools, .gallery-empty, h3, [role="alert"]')) return false
  const image = viewport.value?.querySelector('img')
  if (!image || !image.naturalWidth || !image.naturalHeight) return !event.target.closest?.('.gallery-viewport')
  const rect = image.getBoundingClientRect()
  const scale = Math.min(rect.width / image.naturalWidth, rect.height / image.naturalHeight)
  const width = image.naturalWidth * scale, height = image.naturalHeight * scale
  const left = rect.left + (rect.width - width) / 2, top = rect.top + (rect.height - height) / 2
  return event.clientX < left || event.clientX > left + width || event.clientY < top || event.clientY > top + height
}
function startBlankTap(event) {
  if (!event.isPrimary || event.button !== 0 || !isBlank(event)) { blankTap = null; return }
  blankTap = { id: event.pointerId, x: event.clientX, y: event.clientY, time: performance.now(), ready: false }
}
function trackBlankTap(event) {
  if (blankTap && (blankTap.id !== event.pointerId || Math.hypot(event.clientX - blankTap.x, event.clientY - blankTap.y) > 10)) blankTap = null
}
function endBlankTap(event) {
  trackBlankTap(event)
  if (!blankTap || performance.now() - blankTap.time > 350 || !isBlank(event)) { blankTap = null; return }
  blankTap.ready = true
}
function clickBlank(event) {
  const tap = blankTap
  blankTap = null
  if (tap?.ready && isBlank(event)) closeGallery()
}

function point(event) { return { x: event.clientX, y: event.clientY } }
function distance(a, b) { return Math.hypot(a.x - b.x, a.y - b.y) }
function pointerDown(event) {
  if (event.button !== 0 || event.target.closest?.('button')) return
  if (event.pointerType === 'mouse') viewport.value.setPointerCapture(event.pointerId)
  pointers.set(event.pointerId, point(event))
  if (pointers.size === 1) { cancelAnimationFrame(animationFrame); cancelAnimationFrame(animationFrame2); swipeOffset.value = 0; transitioning.value = false; dragging.value = true; gesture = { start: point(event), previous: point(event), zoom: zoom.value, multi: false } }
  else if (pointers.size === 2) {
    swipeOffset.value = 0
    gesture = { multi: true, zoom: zoom.value, distance: Math.max(1, distance(...pointers.values())) }
  }
}
function pointerMove(event) {
  if (!pointers.has(event.pointerId) || !gesture) return
  const next = point(event)
  pointers.set(event.pointerId, next)
  if (pointers.size === 2 && gesture.multi) setZoom(gesture.zoom * distance(...pointers.values()) / gesture.distance)
  else if (pointers.size === 1 && !gesture.multi && zoom.value > 1) {
    offsetX.value += next.x - gesture.previous.x; offsetY.value += next.y - gesture.previous.y
    constrainPan(); gesture.previous = next
  } else if (pointers.size === 1 && !gesture.multi) {
    const dx = next.x - gesture.start.x, dy = next.y - gesture.start.y
    if (Math.abs(dx) > Math.abs(dy) * 1.2) swipeOffset.value = dx * ((dx < 0 ? hasNext.value : hasPrevious.value) ? 1 : .25)
  }
}
function pointerEnd(event, cancelled = false) {
  if (!pointers.has(event.pointerId)) return
  const start = gesture
  pointers.delete(event.pointerId)
  if (pointers.size === 2) gesture = { multi: true, zoom: zoom.value, distance: Math.max(1, distance(...pointers.values())) }
  if (!pointers.size) {
    gesture = null; dragging.value = false; transitioning.value = true
    if (!cancelled && start && !start.multi && start.zoom === 1) {
      const dx = event.clientX - start.start.x, dy = event.clientY - start.start.y
      if (Math.abs(dx) >= 48 && Math.abs(dx) > Math.abs(dy) * 1.5) { move(dx < 0 ? 1 : -1); return }
    }
    swipeOffset.value = 0
  }
}
function wheel(event) { setZoom(zoom.value * (event.deltaY < 0 ? 1.2 : 1 / 1.2)) }
defineExpose({ open, close: closeGallery })
onBeforeUnmount(() => { releaseHistory(); clear() })
</script>

<template>
  <Teleport to="body">
    <dialog ref="dialog" tabindex="-1" class="artwork-dialog gallery-dialog" :style="frameStyle" :class="{ 'photo-viewer': photo, 'gallery-mobile': mobile, 'gallery-sized': frameReady }" :aria-label="photo ? '作业照片' : '订单图稿'" @close="closed" @cancel.prevent="closeGallery" @keydown="keydown"
      @pointerdown.capture="startBlankTap" @pointermove.capture="trackBlankTap" @pointerup.capture="endBlankTap" @pointercancel.capture="blankTap = null" @click="clickBlank">
      <header class="gallery-header"><h3>{{ galleryTitle }}</h3><button type="button" class="gallery-close" aria-label="关闭" autofocus @click="closeGallery">×</button></header>
      <p v-if="awaitingOrder" class="gallery-selection-status" role="status">{{ error ? '此订单图片读取失败，关闭后将返回上次成功查看的订单。' : '正在确认新订单图稿，关闭后将返回上次成功查看的订单。' }}</p>
      <div ref="viewport" class="gallery-viewport" role="region" aria-label="图稿预览区域" :class="{ zoomed: zoom > 1, dragging, transitioning }" @pointerdown="pointerDown" @pointermove="pointerMove" @pointerup="pointerEnd($event)" @pointercancel="pointerEnd($event, true)" @wheel.prevent="wheel" @dblclick="zoom > 1 ? resetZoom() : setZoom(2)">
        <img v-if="url" :src="url" :style="imageStyle" @load="onImageLoad" :alt="'第 ' + (index + 1) + ' 张' + (photo ? '照片' : '图稿')" draggable="false">
        <div v-else class="gallery-empty" role="status"><span>{{ error || (loading ? '正在加载图片…' : '暂无图片') }}</span><button v-if="error" type="button" @click="items.length ? show(index) : readList()">重新加载</button></div>
        <button v-if="!mobile && (items.length > 1 || sources.length > 1)" type="button" class="gallery-arrow prev" aria-label="上一张" :disabled="!hasPrevious" @pointerdown.stop @dblclick.stop @click.stop="move(-1)">‹</button>
        <button v-if="!mobile && (items.length > 1 || sources.length > 1)" type="button" class="gallery-arrow next" aria-label="下一张" :disabled="!hasNext" @pointerdown.stop @dblclick.stop @click.stop="move(1)">›</button>
        <span v-if="!mobile && (items.length > 1 || sources.length > 1) && (!hasPrevious || !hasNext)" class="action-reason gallery-sr-only" role="status">{{ !hasPrevious ? '已到第一张图片' : '已到最后一张图片' }}</span>
      </div>
      <div class="gallery-pages" :class="{ 'gallery-pages-empty': items.length <= 1 }" :aria-hidden="items.length <= 1 ? 'true' : undefined" aria-label="图片导航"><template v-if="items.length > 1"><output>{{ index + 1 }} / {{ items.length }}</output><div class="gallery-thumbnails"><button v-for="(item, i) in items" :key="item.artworkId ?? item.id ?? i" type="button" :class="{ active: i === index }" :aria-label="'查看第 ' + (i + 1) + ' 张'" :aria-current="i === index ? 'true' : undefined" @click="show(i)"><img v-if="thumbnails[i]" :src="thumbnails[i]" alt=""><span v-else>{{ i + 1 }}</span></button></div></template></div>
      <footer v-if="hasTools" class="gallery-tools"><span v-if="photo" class="gallery-filename">{{ current?.originalName || '' }}{{ current?.remark ? ' · '+current.remark : '' }}</span><div v-if="!mobile" class="gallery-zoom" aria-label="图片缩放"><button type="button" aria-label="缩小" :disabled="zoom <= 1 || !url" @click="setZoom(zoom / 1.5)">−</button><button type="button" aria-label="恢复原始大小" @click="resetZoom">{{ Math.round(zoom * 100) }}%</button><button type="button" aria-label="放大" :disabled="zoom >= 5 || !url" @click="setZoom(zoom * 1.5)">＋</button><span v-if="!url || zoom <= 1 || zoom >= 5" class="action-reason gallery-sr-only" role="status">{{ error || (!url ? '正在加载图片' : zoom <= 1 ? '已恢复原始大小' : '已达到最大缩放比例') }}</span></div><button v-if="currentDownload" type="button" class="gallery-download" :disabled="downloading || !current" :aria-label="downloading ? '正在下载原图' : '下载原图'" @click="download">{{ downloading ? '下载中…' : '下载原图' }}</button><span v-if="downloading || !current" class="action-reason gallery-sr-only" role="status">{{ downloading ? '正在下载原图，请稍候。' : '正在加载图稿，请稍候。' }}</span></footer>
      <p v-if="error && url" class="gallery-error" role="alert">{{ error }} <button type="button" @click="show(index)">重新加载</button></p>
      <slot name="actions" :item="current" :source="source" :ready="originalReady" :close="closeGallery" />
      <p v-if="downloadError" role="alert" class="gallery-error">{{ downloadError }}</p>
    </dialog>
  </Teleport>
</template>

<style scoped>
.gallery-dialog{box-sizing:border-box;width:min(860px,84vw);max-width:84vw;height:min(780px,82dvh);max-height:82dvh;margin:auto;padding:16px;border:1px solid #dce6e0;border-radius:12px;background:#fff;color:#182f29;overflow:hidden}
.gallery-dialog[open]{display:flex;flex-direction:column}.gallery-dialog:focus{outline:none}
.gallery-dialog.gallery-sized{transition:width .22s ease,height .22s ease}
.gallery-dialog::backdrop{background:#172a26a8}
.gallery-header{display:flex;align-items:center;justify-content:space-between;gap:12px;flex:0 0 42px;margin-bottom:6px}
.gallery-header h3{margin:0;font-size:18px;min-width:0;overflow-wrap:anywhere;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.gallery-dialog button{min-height:36px;padding:5px 10px;border:1px solid #d4e0d6;border-radius:8px;background:#fff;color:#145745;font:inherit;font-size:14px;cursor:pointer}
.gallery-dialog .gallery-close{flex:none;display:grid;place-items:center;width:34px;height:34px;min-height:34px;padding:0;border:0;background:transparent;color:#52675e;font-size:26px;line-height:1;font-weight:400}
.gallery-close:hover{background:#f0f4f1}
.gallery-dialog .gallery-download{margin-left:auto;flex:none;min-height:34px;padding:5px 11px;font-size:13px;background:#f7faf8}
.gallery-dialog button:disabled{opacity:.4;cursor:not-allowed}
.gallery-dialog button:focus-visible{outline:2px solid #006b59;outline-offset:2px}
.gallery-viewport{position:relative;flex:1 1 0;min-height:0;min-width:0;display:grid;place-items:center;overflow:hidden;touch-action:none;user-select:none;background:#fff;cursor:zoom-in}
.gallery-viewport.zoomed{cursor:grab}
.gallery-viewport>img{width:100%;height:100%;min-width:0;min-height:0;object-fit:contain;transform-origin:center;-webkit-touch-callout:default}
.gallery-empty{display:grid;justify-items:center;gap:12px;text-align:center;color:#52675e}
.gallery-dialog .gallery-arrow{position:absolute;top:50%;transform:translateY(-50%);width:36px;min-height:44px;padding:0;font-size:28px;background:#fffffff2;box-shadow:0 1px 6px #173b3520;z-index:1}
.gallery-arrow.prev{left:4px}.gallery-arrow.next{right:4px}
.gallery-pages{display:grid;justify-items:center;align-content:center;gap:4px;flex:0 0 76px;min-height:0;box-sizing:border-box;overflow:hidden;margin-top:4px;font-size:13px;min-width:0;opacity:1;transition:opacity .18s ease}
.gallery-pages.gallery-pages-empty{opacity:0;pointer-events:none}
.gallery-thumbnails{display:flex;gap:6px;max-width:100%;min-height:0;overflow-x:auto;padding:3px;touch-action:pan-x}
.gallery-dialog .gallery-thumbnails button{flex:none;width:48px;height:48px;padding:2px;border-radius:5px;background:#f7faf8}
.gallery-thumbnails button.active{border:2px solid #006b59}
.gallery-thumbnails img{width:100%;height:100%;object-fit:contain}
.gallery-tools{display:flex;align-items:center;justify-content:center;flex-wrap:wrap;gap:8px;flex:0 0 42px;margin-top:4px}
.gallery-zoom{display:flex;align-items:center;gap:5px}.gallery-zoom button:first-child,.gallery-zoom button:last-child{min-width:36px;font-size:19px}
.gallery-filename{font-size:12px;color:#52675e;max-width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.gallery-viewport.transitioning:not(.dragging)>img{transition:transform .22s cubic-bezier(.2,.7,.2,1)}
.gallery-mobile{width:min(860px,89vw);max-width:89vw;height:min(760px,76dvh);max-height:82dvh;border-radius:12px;padding:12px}
.gallery-mobile .gallery-pages{flex-basis:76px;gap:3px;margin-top:2px}
.gallery-mobile .gallery-header{flex-basis:38px;margin-bottom:4px;padding:2px}
.gallery-mobile .gallery-pages{padding-bottom:2px}
.gallery-mobile .gallery-tools{flex-basis:36px;margin-top:2px;flex-wrap:nowrap}
.gallery-mobile .gallery-filename{flex:1;min-width:0;text-align:left}
@media(prefers-reduced-motion:reduce){.gallery-viewport.transitioning>img,.gallery-dialog.gallery-sized{transition:none}}
.gallery-sr-only{position:absolute;width:1px;height:1px;padding:0;margin:-1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.gallery-selection-status{font-size:12px;color:#79571d;margin:0 0 4px;line-height:1.3}.gallery-error{font-size:13px;color:#a12e21;text-align:center}
@media(max-width:520px){.gallery-dialog{padding:10px}.gallery-header h3{font-size:16px}.gallery-dialog .gallery-thumbnails button{width:42px;height:42px}}
@media(max-height:440px){.gallery-dialog{height:92dvh;max-height:92dvh;padding:8px}.gallery-header{flex-basis:30px}.gallery-pages{flex-basis:54px}.gallery-dialog .gallery-thumbnails button{width:30px;height:30px}}
</style>
