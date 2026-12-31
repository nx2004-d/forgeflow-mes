<script setup>
import { useListDate, useMobile } from '../use-mobile'
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { useImagePreview } from '../image-preview'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import ScanSearchField from '../components/ScanSearchField.vue'
import ImageGallery from '../components/ImageGallery.vue'
import {scopedGallerySource,focusGalleryRow} from '../order-gallery'
import PhotoCropDialog from '../components/PhotoCropDialog.vue'
import MouldSets from '../components/MouldSets.vue'
import PressFocus from './PressFocus.vue'
import { Document, List } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import ArrivalSelection from '../components/ArrivalSelection.vue'
import StageHandoffButtons from '../components/StageHandoffButtons.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import { inspectionRetryKey, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'
import { removeStaged, stageFile, stagedFiles } from '../artwork-store'
import { normalizeOrderNo, readOrderQr } from '../mould-intake'
import { operationJournal } from '../operations'
import { reviewBatch } from '../smart-review'
import { progressImageJournal } from '../progress-image-journal'
import { isSupportedProgressImage } from '../progress-image-upload'
import { useSession } from '../session'
import { legacyMouldPhotoCategories, mouldPhotoCategories, mouldPhotoLabel } from '../stage-photo-model'

const mobile=useMobile()
const listDate=useListDate(mobile)

const endpoint = '/mes/mould-intake'
const route = useRoute()
const router = useRouter()
const session = useSession()
const identifier = ref('')
const queueDates = ref({ dateFrom:'', dateTo:'' })
const queueDateActive = computed(() => Boolean(queueDates.value.dateFrom || queueDates.value.dateTo))
const queueStatus = ref('pending')
const queueRows = shallowRef([])
const focusSerial = ref()
const singleMode = ref(false)
const queueTotal = ref(0)
const queuePage = ref(1)
const queuePageSize = 36
const queueBusy = ref(false)
const queueError = ref('')
const queuePages = computed(() => Math.max(1, Math.ceil(queueTotal.value / queuePageSize)))
const thumbnails = shallowRef({})
const matched = shallowRef(null)
const lookupBusy = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const detailThumbnail = ref('')
const artworkChanged = ref(false)
const photoImages = shallowRef({})
const pendingFiles = shallowRef([])
const pendingRemoval = shallowRef(null)
const finishPending = ref(false)
const restoring = ref(false)
const restoreError = ref(false)
const pushedOrderRoute = ref(false)
const removeTarget = shallowRef(null)
const skipOpen = ref(false)
const scanBusy = ref(false)
const artworkGallery=ref(null), galleryGroup=ref(null)
const viewerOpen = ref(false)
const viewerTitle = ref('')
const { url:viewerUrl, loading:viewerBusy, error:viewerError, downloading:viewerDownloading, open:openImage, close:closeImage, download:downloadImage } = useImagePreview()
const viewerPhotoId = ref('')
const photoCamera = ref(null)
const photoAlbum = ref(null)
const addOpen = ref(false)
const addCategory = ref('')
const batchRemark = ref('')
const photoDrafts = shallowRef([]), invalidDrafts = ref(0), cropIndex = ref(-1)
const cropFile = computed(() => photoDrafts.value[cropIndex.value] || null)
const photoGrid = ref(null)
const gallerySlots = new Set(mouldPhotoCategories.map(category => category.id))
const galleryPhotos = computed(() => (matched.value?.slots || []).filter(photo => gallerySlots.has(photo.slot)))
const oldPhotos = computed(() => (matched.value?.slots || []).filter(photo => !gallerySlots.has(photo.slot)))
const viewerIndex = computed(() => galleryPhotos.value.findIndex(photo => photo.photoId === viewerPhotoId.value))
const viewerPhoto = computed(() => galleryPhotos.value[viewerIndex.value])
const outgoingReview = computed(() => matched.value?.mode === 'OUTGOING_REVIEW' || matched.value?.outgoingExceptionPending === true)
const bySets = computed(() => matched.value?.mouldCount != null)
const artworkWarning = computed(() => {
  const order=matched.value
  if (!order || bySets.value) return ''
  if (!order.hasArtwork || order.reviewArtworkCount===0) return '未找到有效黑白稿，请联系开单员核实。'
  if (order.reviewArtworkCount>1) return '有多张图稿，未指定有效黑白稿，请逐张核对。'
  return '本单未绑定确认版黑白稿，请对照生产单核实图稿和套数。'
})
const instructions = computed(() => [matched.value?.processRequirements,matched.value?.productionInstructions]
  .filter(Boolean).join(' · ') || '未记录制作要求，请核对生产单')
const mouldReadOnly = computed(() => bySets.value && (matched.value.stageStatus==='DONE' || ['REPLACE_PHOTO','ADD_PHOTO'].includes(matched.value.mode)))
const photoLocked = computed(() => mouldReadOnly.value || matched.value?.reuseStatus==='REQUESTED')
const reportedPhoto = computed(() => matched.value?.reportedSets?.some(row => String(row.photoId)===String(viewerPhotoId.value)))
const mutationReason = computed(() => {
  if (busy.value) return '正在处理刻模记录，请稍候。'
  if (outgoingReview.value) return '本单只开放补报审批，请先核对补报。'
  if (restoring.value) return '正在核对上次操作，请稍候。'
  if (restoreError.value) return '无法检查待确认的照片，请刷新后重试。'
  return ''
})
const mutationsDisabled = computed(() => !!mutationReason.value)
const addPhotoReason = computed(() => mutationReason.value || (pendingFiles.value.length
  ? pendingFiles.value.length + ' 张照片待确认，请先重试原照片。' : ''))
const finishReason = computed(() => {
  if (mutationsDisabled.value || finishPending.value) return mutationReason.value
  if (addPhotoReason.value) return addPhotoReason.value
  if (pendingRemoval.value) return '照片删除结果待确认，请先重试原删除。'
  return matched.value?.slots.length ? '' : '请先添加并上传至少一张刻模照片。'
})
const completed = computed(() => ['ADD_PHOTO','REPLACE_PHOTO'].includes(matched.value?.mode))
const showReturnButton = computed(() => outgoingReview.value || (completed.value && !finishPending.value))
const footerReason = computed(() => showReturnButton.value && !busy.value ? '' : finishReason.value)
const allowedPhotoIds = /^[1-9]\d{0,18}$/
let queueEpoch = 0
let detailEpoch = 0
let photoEpoch = 0
let searchTimer
let ready = false
let tileObserver = null

function binding(data) {
  if (!data?.orderNo || !allowedPhotoIds.test(String(data.serialNo)) || !allowedPhotoIds.test(String(data.stageId))
      || !Number.isSafeInteger(data.attemptNo) || data.attemptNo < 1
      || !Number.isSafeInteger(data.flowVersion) || data.flowVersion < 0
      || !['REPORT','WAIT_STAGE','ADD_PHOTO','REPLACE_PHOTO','OUTGOING_REVIEW'].includes(data.mode)) {
    throw new Error('系统未返回有效的订单与刻模工序，请重新查找。')
  }
  const photos = list => Array.isArray(list) ? list.filter(photo => allowedPhotoIds.test(String(photo?.photoId)))
    .map(photo => ({ ...photo, photoId:String(photo.photoId), remark:typeof photo.remark === 'string' ? photo.remark : '' })) : []
  return {
    ...data, serialNo:String(data.serialNo), stageId:String(data.stageId),
    mouldReturnReason:typeof data.mouldReturnReason === 'string' ? data.mouldReturnReason : '',
    slots:photos(data.slots).filter(photo => mouldPhotoLabel(photo.slot)),
    legacyPhotos:photos(data.legacyPhotos),
    skippedStageNames:Array.isArray(data.skippedStageNames) ? data.skippedStageNames.filter(name => typeof name === 'string' && name.trim()) : []
  }
}

function revokeImages(images) {
  Object.values(images).forEach(url => URL.revokeObjectURL(url))
}

async function image(url, query = {}) {
  const blob = await api(url, { query, responseType:'blob' })
  if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('图片无法预览。')
  return blob
}

function artwork(serialNo, full = false) {
  return image(endpoint + '/pending/' + serialNo + '/artwork', full ? { full:true } : {})
}

function mouldPhotoQuery(order) {
  return { serialNo:order.serialNo, stageId:order.stageId, attemptNo:order.attemptNo }
}

function mouldPhotoPath(photo) {
  return endpoint + '/slot-photo/' + photo.photoId
}

function clearThumbnails() {
  revokeImages(thumbnails.value)
  thumbnails.value = {}
}

async function loadThumbnails(rows, epoch) {
  const queue = rows.filter(row => row.hasArtwork)
  let cursor = 0
  async function worker() {
    while (epoch === queueEpoch && cursor < queue.length) {
      const { serialNo } = queue[cursor++]
      try {
        const blob = await artwork(serialNo)
        if (epoch === queueEpoch) thumbnails.value = { ...thumbnails.value, [serialNo]:URL.createObjectURL(blob) }
      } catch { /* The order's artwork button still offers a direct preview. */ }
    }
  }
  await Promise.all(Array.from({ length:Math.min(3, queue.length) }, worker))
}

async function loadQueue(pageNum = 1, searchOtherStatus = false) {
  const epoch = ++queueEpoch
  const search = identifier.value.trim()
  const dates = queueDates.value
  const load = (status, page) => api(endpoint + '/pending', {
    query:{ pageNum:page, pageSize:queuePageSize, search, status, ...dates }
  })
  queueBusy.value = true
  queueError.value = ''
  try {
    let { data } = await load(queueStatus.value, pageNum)
    if (epoch !== queueEpoch) return
    if (searchOtherStatus && search && data?.total === 0) {
      const other = queueStatus.value === 'pending' ? 'completed' : 'pending'
      const alternate = (await load(other, 1)).data
      if (epoch !== queueEpoch) return
      if (alternate?.total > 0) {
        queueStatus.value = other
        data = alternate
      }
    }
    if (!Array.isArray(data?.rows) || !Number.isSafeInteger(data.total) || data.total < 0) throw new Error('订单列表无法读取，请重试。')
    const last = Math.max(1, Math.ceil(data.total / queuePageSize))
    if (pageNum > last) {
      await loadQueue(last)
      return
    }
    clearThumbnails()
    queueRows.value = data.rows.filter(row => allowedPhotoIds.test(String(row.serialNo)))
    queueTotal.value = data.total
    queuePage.value = pageNum
    void loadThumbnails(queueRows.value, epoch)
  } catch (problem) {
    if (epoch === queueEpoch) queueError.value = problem.message
  } finally {
    if (epoch === queueEpoch) queueBusy.value = false
  }
}

function scheduleSearch() {
  clearTimeout(searchTimer)
  queueEpoch++
  queueRows.value = []
  queueTotal.value = 0
  queueBusy.value = true
  queueError.value = ''
  error.value = ''
  searchTimer = setTimeout(() => loadQueue(1, !queueDateActive.value), 320)
}

function searchQueue(searchOtherStatus = !queueDateActive.value) {
  clearTimeout(searchTimer)
  error.value = ''
  void loadQueue(1, searchOtherStatus)
}

function applyQueueDates(dates) {
  queueDates.value = dates
  searchQueue(false)
}

function switchQueue(status) {
  clearTimeout(searchTimer)
  queueStatus.value = status
  queueRows.value = []
  queueTotal.value = 0
  void loadQueue()
}

const legacyUploadJournal = (order, slot) => progressImageJournal(session.user.userId,
  'mould-slot:' + order.serialNo + ':' + order.stageId + ':' + order.attemptNo + ':' + slot)
const galleryScope = order => 'mould-gallery:' + order.serialNo + ':' + order.stageId + ':' + order.attemptNo
const finishJournal = order => operationJournal(sessionStorage, session.user.userId,
  'mould-finish:' + order.serialNo + ':' + order.stageId + ':' + order.attemptNo)
const removalJournal = order => operationJournal(sessionStorage, session.user.userId,
  'mould-remove:' + order.serialNo + ':' + order.stageId + ':' + order.attemptNo)

function clearPhotoImages() {
  ++photoEpoch
  revokeImages(photoImages.value)
  photoImages.value = {}
}

async function loadPhotoImages(photos) {
  const epoch = ++photoEpoch
  const order = matched.value
  const current = new Set(photos.map(photo => photo.photoId))
  const kept = Object.fromEntries(Object.entries(photoImages.value).filter(([id, url]) => {
    if (current.has(id)) return true
    URL.revokeObjectURL(url)
    return false
  }))
  photoImages.value = kept
  const missing = photos.filter(photo => !kept[photo.photoId])
  let index = 0
  async function worker() {
    while (epoch === photoEpoch && index < missing.length) {
      const photo = missing[index++]
      try {
        const blob = await image(mouldPhotoPath(photo), { ...mouldPhotoQuery(order), thumbnail:true })
        if (epoch === photoEpoch) photoImages.value = { ...photoImages.value, [photo.photoId]:URL.createObjectURL(blob) }
      } catch { /* The tile can still open the original for retry. */ }
    }
  }
  await Promise.all(Array.from({ length:Math.min(3, missing.length) }, worker))
}

function loadVisiblePhotos() {
  tileObserver?.disconnect()
  if (!matched.value) return
  if (!photoGrid.value || typeof IntersectionObserver === 'undefined') {
    void loadPhotoImages(galleryPhotos.value)
    return
  }
  const visible = new Set()
  const observer = new IntersectionObserver(entries => {
    if (observer !== tileObserver) return
    for (const entry of entries) {
      const id = entry.target.dataset.photoId
      if (entry.isIntersecting) visible.add(id)
      else visible.delete(id)
    }
    void loadPhotoImages(galleryPhotos.value.filter(photo => visible.has(photo.photoId)))
  }, { rootMargin:'220px' })
  tileObserver = observer
  photoGrid.value.querySelectorAll('[data-photo-id]').forEach(tile => observer.observe(tile))
}

async function restoreMutations(order, epoch) {
  restoring.value = true
  restoreError.value = false
  finishPending.value = !!finishJournal(order).read()
  pendingRemoval.value = removalJournal(order).read()
  try {
    const [gallery, ...legacy] = await Promise.all([
      stagedFiles(session.user.userId, galleryScope(order)),
      ...legacyMouldPhotoCategories.map(category => legacyUploadJournal(order, category.id).read())
    ])
    if (epoch === detailEpoch) pendingFiles.value = [...gallery, ...legacy.filter(Boolean)]
  } catch {
    if (epoch === detailEpoch) {
      restoreError.value = true
      error.value = '无法检查待确认的照片，请刷新后重试。'
    }
  } finally {
    if (epoch === detailEpoch) restoring.value = false
  }
}

// Upload and removal receipts can replace the approved artwork without opening another order.
watch(matched, (order,previous,onCleanup) => {
  artworkChanged.value = Boolean(order && previous && previous.serialNo===order.serialNo &&
    (previous.reviewVersion!==order.reviewVersion || previous.artworkId!==order.artworkId))
  if (!order?.hasArtwork || order.reviewArtworkCount===0 || order.reviewArtworkCount>1) return
  let current=true
  onCleanup(()=>{
    current=false
    if (detailThumbnail.value) URL.revokeObjectURL(detailThumbnail.value)
    detailThumbnail.value=''
  })
  void artwork(order.serialNo).then(blob=>{
    if (current) detailThumbnail.value=URL.createObjectURL(blob)
  }).catch(()=>{})
},{flush:'sync'})

async function openOrder(query, navigate = true, focus = true, addPhoto = false) {
  const epoch = ++detailEpoch
  lookupBusy.value = true
  error.value = ''
  notice.value = ''
  try {
    const order = binding((await api(endpoint + '/lookup', { query })).data)
    if (epoch !== detailEpoch) return
    if (query.serialNo && String(query.serialNo)!==order.serialNo) throw new Error('返回的流水号不符，请重新核对。')
    focusSerial.value = order.serialNo
    clearPhotoImages()
    pendingFiles.value = []
    matched.value = order
    let restored
    if (outgoingReview.value) {
      addOpen.value = skipOpen.value = false
      removeTarget.value = pendingRemoval.value = null
      finishPending.value = restoring.value = restoreError.value = false
    } else {
      restored = restoreMutations(order, epoch)
    }
    if (navigate && String(route.query.serial || '') !== order.serialNo && !route.query.qr) {
      pushedOrderRoute.value = true
      await router.push({ path:route.path, query:{ ...route.query, serial:order.serialNo } })
    }
    if (focus) await focusHeading()
    if (addPhoto && !photoLocked.value && order.mode === 'REPORT' && !order.mouldReturnReason && order.serialNo === query.serialNo) {
      await restored
      if (epoch === detailEpoch && mobile.value && !finishPending.value && !pendingRemoval.value) openAdd()
    }
  } catch (problem) {
    if (epoch === detailEpoch) error.value = problem.message
  } finally {
    if (epoch === detailEpoch) lookupBusy.value = false
  }
}

async function focusHeading() {
  await nextTick()
  window.scrollTo(0, 0)
  document.getElementById('mould-heading')?.focus({ preventScroll:true })
}

function clearOrder() {
  detailEpoch++
  clearPhotoImages()
  pendingFiles.value = []
  pendingRemoval.value = null
  restoreError.value = false
  finishPending.value = false
  restoring.value = false
  matched.value = null
  lookupBusy.value = false
  notice.value = ''
  error.value = ''
  addOpen.value = false
  addCategory.value = ''
  batchRemark.value = ''
}

function backToQueue() {
  if (busy.value) return
  if (pushedOrderRoute.value && route.query.serial) router.back()
  else if (route.query.serial || route.query.qr) void router.replace({ path:route.path,
    query:route.query.arrivals ? {...route.query,serial:undefined,qr:undefined} : {} })
  else {
    clearOrder()
    void loadQueue(queuePage.value)
    void focusHeading()
  }
  pushedOrderRoute.value = false
}

function openAdd() {
  if (photoLocked.value || mutationsDisabled.value || pendingFiles.value.length) return
  const requestedCategory = route.query.category
  addCategory.value = gallerySlots.has(requestedCategory) ? requestedCategory : ''
  batchRemark.value = ''
  error.value = ''
  addOpen.value = true
}

watch(addOpen, open => {
  if (!open) {
    photoDrafts.value = []
    invalidDrafts.value = 0
    cropIndex.value = -1
  }
})

function applyRoute() {
  const serialNo = String(route.query.serial || '')
  if (allowedPhotoIds.test(serialNo)) {
    if (matched.value?.serialNo !== serialNo) void openOrder({ serialNo }, false)
    return
  }
  const qr = normalizeOrderNo(route.query.qr)
  if (qr) {
    if (matched.value?.orderNo !== qr) void openOrder({ orderNo:qr }, false)
    return
  }
  if (matched.value || lookupBusy.value) {
    clearOrder()
    void loadQueue(queuePage.value)
    void focusHeading()
  }
}

function manualLookup(event) {
  if (event?.isComposing || busy.value || lookupBusy.value) return
  const number = normalizeOrderNo(identifier.value)
  if (!number) {
    error.value = '请输入有效的订单号或流水号。'
    return
  }
  void openOrder({ identifier:number })
}

function submitQueueSearch(event) {
  if (queueDateActive.value) searchQueue(false)
  else manualLookup(event)
}

async function scanQr(file) {
  if (!file || scanBusy.value || lookupBusy.value) return
  const epoch = detailEpoch
  scanBusy.value = true
  error.value = ''
  try {
    const number = await readOrderQr(file)
    if (epoch !== detailEpoch) return
    if (!number) throw new Error('未读到订单二维码，请重新拍摄或手动输入编号。')
    await openOrder({ orderNo:number })
  } catch (problem) {
    if (epoch === detailEpoch) error.value = problem.message || '无法读取二维码图片。'
  } finally {
    scanBusy.value = false
  }
}

function closeViewer() {
  closeImage()
  viewerPhotoId.value = ''
}

function showImage(title, path, options, photoId = '') {
  viewerTitle.value = title
  viewerPhotoId.value = photoId
  viewerOpen.value = true
  return openImage(path, options)
}

function showArtwork(row) {
  const list=matched.value ? [row] : queueRows.value.filter(item=>item.hasArtwork)
  const sources=list.map(item=>scopedGallerySource(item.serialNo,item.serialNo,endpoint+'/pending/'+item.serialNo+'/artwork'))
  galleryGroup.value={sources,index:Math.max(0,list.findIndex(item=>String(item.serialNo)===String(row.serialNo)))}
  artworkGallery.value?.open()
}

function finishArtwork(source){if(source&&!singleMode.value)focusGalleryRow(document.querySelector('.queue-row'),source.key)}

function showPhoto(photo) {
  const order = matched.value
  const index = galleryPhotos.value.findIndex(item => item.photoId === photo.photoId)
  const name = mouldPhotoLabel(photo.slot) || '未分类照片'
  const title = index < 0 ? name : name + ' · ' + (index + 1) + ' / ' + galleryPhotos.value.length
  return showImage(title, mouldPhotoPath(photo), { query:mouldPhotoQuery(order), filename:photo.originalFilename || name, originalOnly:true }, photo.photoId)
}

function adjacentPhoto(offset) {
  const photo = galleryPhotos.value[viewerIndex.value + offset]
  if (photo) void showPhoto(photo)
}

function previewRemovedPhoto() {
  if (photoLocked.value || reportedPhoto.value || !viewerPhoto.value || mutationsDisabled.value || pendingRemoval.value) return
  removeTarget.value = viewerPhoto.value
  viewerOpen.value = false
}

function selectPhoto(event) {
  const files = [...(event.target.files || [])]
  event.target.value = ''
  const slot = addCategory.value
  if (!files.length || !matched.value || !addOpen.value || !gallerySlots.has(slot) || mutationsDisabled.value || pendingFiles.value.length) return
  const accepted = files.filter(file => file.size > 0 && isSupportedProgressImage(file))
  if (!accepted.length) {
    error.value = '请选择不超过 10 MB 的 JPG 或 PNG 图片。'
    return
  }
  photoDrafts.value = [...photoDrafts.value, ...accepted]
  invalidDrafts.value += files.length - accepted.length
  error.value = ''
}

function applyPhotoCrop(file) {
  const index = cropIndex.value
  if (!cropFile.value) return
  photoDrafts.value = photoDrafts.value.map((draft, position) => position === index ? file : draft)
  cropIndex.value = -1
}

async function confirmPhotoDrafts() {
  const slot = addCategory.value
  if (!addOpen.value || !gallerySlots.has(slot) || !photoDrafts.value.length || mutationsDisabled.value || pendingFiles.value.length) return
  const files = photoDrafts.value
  const invalid = invalidDrafts.value
  const remark = batchRemark.value.trim()
  addOpen.value = false
  batchRemark.value = ''
  await savePhotos([], files, slot, invalid, remark)
}

function refreshPhotoBinding(data, order) {
  const refreshed = binding(data)
  if (refreshed.serialNo !== order.serialNo || refreshed.stageId !== order.stageId || refreshed.attemptNo !== order.attemptNo) {
    throw new Error('回执与当前工序不一致，请重试原操作。')
  }
  return refreshed
}

function uploadForm(record) {
  const form = new FormData()
  for (const key of ['orderNo','serialNo','stageId','attemptNo','slot','expectedPhotoId','operationId']) {
    form.append(key, String(record[key]))
  }
  if (typeof record.remark === 'string') form.append('remark', record.remark)
  form.append('file', record.file, record.file.name)
  return form
}

async function savePhotos(saved, files = [], slot = '', invalid = 0, remark = '') {
  const order = matched.value
  if (!order || mutationsDisabled.value || (!saved.length && !files.length)) return
  const epoch = detailEpoch
  const records = [...saved]
  let written = 0
  let rejected = invalid
  let lastError = ''
  busy.value = true
  error.value = ''
  notice.value = '正在上传照片…'
  try {
    const batchPosition = Date.now() * 1000
    for (const [index, file] of files.entries()) {
      try {
        const record = await stageFile(session.user.userId, galleryScope(order), file, '', {
          orderNo:order.orderNo, serialNo:order.serialNo, stageId:order.stageId,
          attemptNo:order.attemptNo, slot, expectedPhotoId:'0', position:batchPosition + index, remark
        })
        records.push(record)
        if (epoch === detailEpoch) pendingFiles.value = [...pendingFiles.value, record]
      } catch {
        rejected++
        lastError = '部分照片无法暂存，请检查浏览器存储空间。'
      }
    }
    for (const record of records) {
      if (epoch !== detailEpoch) return
      try {
        const { data } = await api(endpoint + '/slot-photo', { method:'POST', body:uploadForm(record), timeoutMs:120000 })
        const refreshed = refreshPhotoBinding(data, order)
        if (data.photoSaved !== true || data.progressApplied !== false) throw new Error('尚未确认照片保存，请重试原照片。')
        await removeStaged(record)
        if (epoch !== detailEpoch) return
        matched.value = refreshed
        written++
      } catch (problem) {
        if (!problem.code || problem.code === 401 || problem.uncertain) throw problem
        await removeStaged(record)
        rejected++
        lastError = problem.message
        if (problem.code === 409) {
          if (epoch === detailEpoch) {
            await openOrder({ serialNo:order.serialNo }, false)
            error.value = problem.message + '，请核对最新照片。'
          }
          return
        }
      }
      if (epoch === detailEpoch) pendingFiles.value = pendingFiles.value.filter(item => item.key !== record.key)
    }
    if (epoch !== detailEpoch) return
    if (rejected) error.value = '有 ' + rejected + ' 张照片未添加。' + (lastError || '请选择不超过 10 MB 的 JPG 或 PNG 图片。')
  } catch (problem) {
    if (epoch === detailEpoch) error.value = problem.message || '照片结果尚未确认，请重试原照片。'
  } finally {
    if (epoch === detailEpoch) {
      notice.value = written ? '已保存 ' + written + ' 张照片到 MES。' : ''
      if (written && !completed.value && !photoLocked.value && !pendingFiles.value.length && !rejected) {
        notice.value += bySets.value ? '核对图稿和模具后，请点「提交本次模具」。' : '刻模完成后，请点「确认报工」更新工序。'
      }
    }
    busy.value = false
  }
}

async function removePhoto() {
  const order = matched.value
  if (!order || mutationsDisabled.value || (!removeTarget.value && !pendingRemoval.value)) return
  const epoch = detailEpoch
  const journal = removalJournal(order)
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    const pending = journal.prepare(endpoint + '/slot-photo/remove', {
      orderNo:order.orderNo, serialNo:order.serialNo, stageId:order.stageId,
      attemptNo:order.attemptNo, photoId:removeTarget.value?.photoId
    })
    pendingRemoval.value = pending
    removeTarget.value = null
    let refreshed
    await journal.send(api, ({ data }) => {
      refreshed = refreshPhotoBinding(data, order)
      if (data.photoRemoved !== true || data.progressApplied !== false
          || String(data.removedPhotoId) !== String(pending.body.photoId)) {
        throw new Error('尚未确认删除结果，请重试原操作。')
      }
    })
    if (epoch !== detailEpoch) return
    pendingRemoval.value = null
    matched.value = refreshed
    notice.value = '已删除 1 张照片。'
  } catch (problem) {
    if (epoch !== detailEpoch) return
    pendingRemoval.value = journal.read()
    if (problem.code === 409) await openOrder({ serialNo:order.serialNo }, false)
    error.value = problem.message
  } finally {
    busy.value = false
  }
}

async function refreshSets(message) {
  if (!matched.value) return
  await openOrder({serialNo:matched.value.serialNo},false,false)
  if (!error.value) notice.value=message
}

function askToFinish() {
  if(bySets.value) return
  if (!matched.value || mutationsDisabled.value) return
  if (!finishPending.value && (pendingFiles.value.length || pendingRemoval.value || !matched.value.slots.length)) return
  if (!finishPending.value && matched.value.mode === 'WAIT_STAGE') skipOpen.value = true
  else void report()
}

async function report(allowSkip = false) {
  if(bySets.value) return
  const order = matched.value
  if (!order || mutationsDisabled.value) return
  const journal = finishJournal(order)
  const actor = session.user.userId
  const epoch = detailEpoch
  skipOpen.value = false
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    if (!journal.read()) {
      const confirmed = await reviewBatch({
        stage:'刻模报工',
        rows:[{ serialNo:order.serialNo, imageUrl:detailThumbnail.value, batch:'第 '+order.attemptNo+' 轮',
          detail:'图号 '+(order.designNo || '待核对')+' · '+instructions.value+' · 已上传 '+order.slots.length+' 张刻模照片' }],
        warnings:[artworkWarning.value,'本单未记录模具套数，请核对实物是否已全部完成。', order.mouldReturnReason,
          allowSkip ? '将跳过 '+order.skippedStageNames.join('、') : ''].filter(Boolean),
        action:'确认本轮刻模已完成'
      })
      if (!confirmed || epoch!==detailEpoch || actor!==session.user?.userId || matched.value!==order) return
    }
    journal.prepare(endpoint + '/finish', {
      orderNo:order.orderNo, serialNo:order.serialNo, stageId:order.stageId,
      attemptNo:order.attemptNo, flowVersion:order.flowVersion, reviewVersion:order.reviewVersion, allowSkip
    })
    finishPending.value = true
    const { data } = await journal.send(api, result => {
      if (result.data?.progressApplied !== true) throw new Error('尚未确认报工结果，请重试原操作。')
    })
    if (epoch !== detailEpoch) return
    finishPending.value = false
    matched.value = { ...order, mode:'REPLACE_PHOTO' }
    await openOrder({ serialNo:order.serialNo }, false)
    notice.value = data.nextStageName ? '刻模已报工 · 下一工序 ' + data.nextStageName : '刻模已报工。'
  } catch (problem) {
    if (epoch !== detailEpoch) return
    finishPending.value = !!journal.read()
    if (problem.code === 409) await openOrder({ serialNo:order.serialNo }, false)
    error.value = problem.message
  } finally {
    busy.value = false
  }
}

function queueActionLabel(row) {
  if (row.outgoingExceptionPending === true) return '查看补报审批'
  if (queueStatus.value === 'completed') return '查看／补传'
  return row.photoCount ? '继续上传' : '上传图片'
}

watch(() => [route.query.serial, route.query.qr], () => { if (ready) applyRoute() })
watch(inject(inspectionRetryKey,ref(0)),()=>{ if (!lookupBusy.value && !busy.value && route.query.arrivals) applyRoute() })
useVisibleArrivals(route,()=>!lookupBusy.value && matched.value?.serialNo===route.query.serial ? [matched.value] : [])
watch([matched, photoGrid], loadVisiblePhotos, { flush:'post' })
useArrivalRefresh(['FORGEFLOW-N002'], () => {
  if (queueStatus.value === 'pending') void loadQueue()
})
onMounted(() => {
  ready = true
  applyRoute()
  if (!route.query.serial && !route.query.qr) void loadQueue()
})
onBeforeUnmount(() => {
  ready = false
  clearTimeout(searchTimer)
  ++queueEpoch
  ++detailEpoch
  clearThumbnails()
  clearPhotoImages()
  tileObserver?.disconnect()
  closeViewer()
})
</script>

<template>
  <section class="mould-workspace" aria-label="刻模工作台">
    <div v-if="!matched" class="page queue-page artwork-board">
      <header class="page-heading">
        <h1 id="mould-heading" tabindex="-1">刻模报工</h1>
      </header>
      <ArrivalSelection @select="serialNo => openOrder({ serialNo })" />
      <form class="search-bar" aria-label="查找订单" @submit.prevent="submitQueueSearch">
        <ScanSearchField class="search-wrap" label="扫码查订单" camera-label="二维码相机" album-label="二维码图片"
          :disabled="lookupBusy || scanBusy" @open="error = ''" @select="scanQr">
          <svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/></svg>
          <input v-model="identifier" class="search-input" type="search" maxlength="128" autocomplete="off"
            autocapitalize="off" :spellcheck="false" enterkeyhint="search" aria-label="订单号或流水号"
            placeholder="流水号 / 工单号" @input="scheduleSearch">
        </ScanSearchField>
        <DateRangeFilter :model-value="queueDates" label="到岗日期" @update:model-value="applyQueueDates" />
        <button type="button" class="button primary queue-search-button" @click="searchQueue()">查询</button>
      </form>
      <DateRangeSummary :model-value="queueDates" label="到岗"
        @clear="applyQueueDates({ dateFrom:'', dateTo:'' })" />
      <small v-if="lookupBusy || scanBusy" class="action-reason" role="status">
        {{ lookupBusy ? '正在读取订单，请稍候再扫码。' : '正在读取二维码，请稍候再选图。' }}
      </small>
      <div v-if="error" class="notice error" role="alert">{{ error }}</div>
      <div class="queue-toolbar">
        <div class="tabs" role="group" aria-label="刻模状态">
          <button type="button" class="tab" :aria-pressed="queueStatus === 'pending'" @click="switchQueue('pending')">未刻模</button>
          <button type="button" class="tab" :aria-pressed="queueStatus === 'completed'" @click="switchQueue('completed')">已完工</button>
        </div>
        <span class="queue-count" aria-live="polite">共 {{ queueTotal }} 单</span>
        <button v-if="singleMode || queueRows.length" type="button" class="button ghost view-toggle" @click="singleMode = !singleMode">
          <el-icon aria-hidden="true"><List v-if="singleMode" /><Document v-else /></el-icon>
          {{ singleMode ? '返回列表' : '单笔查看' }}
        </button>
      </div>
      <div v-if="queueError" class="notice error" role="alert">
        {{ queueError }} <button type="button" class="button ghost" @click="loadQueue(queuePage)">重试</button>
      </div>
      <p v-else-if="queueBusy && !queueRows.length" class="empty" role="status">正在查找订单…</p>
      <p v-else-if="!queueRows.length && !lookupBusy" class="empty">{{ identifier.trim() || queueDateActive ? '未找到匹配订单' : '暂无订单' }}</p>
      <PressFocus v-if="singleMode" v-model="focusSerial" :orders="queueRows" id-field="serialNo">
        <template #thumbnail="{ order }">
          <img v-if="thumbnails[order.serialNo]" :src="thumbnails[order.serialNo]" alt="">
          <span v-else>{{ order.hasArtwork ? '图稿' : '无图稿' }}</span>
        </template>
        <template #default="{order:row}">
          <button v-if="row.hasArtwork" type="button" class="thumb" aria-label="放大图稿" @click="showArtwork(row)">
            <img v-if="thumbnails[row.serialNo]" :src="thumbnails[row.serialNo]" alt="">
            <span v-else>查看图稿</span>
          </button>
          <span v-else class="thumb">无图稿</span>
          <div class="card-identity">
            <button type="button" class="order-number" :disabled="lookupBusy" :aria-label="'查看本单 ' + row.serialNo"
              @click="openOrder({serialNo:String(row.serialNo)})">{{ row.serialNo }}</button>
            <div class="card-spec"><span>{{ row.orderNo }}</span>
              <span v-if="row.orderDate">下单 {{ listDate(row.orderDate) }}</span>
            </div>
            <span v-if="row.quantity != null" class="press-count">订单数量 <b>{{ row.quantity }} 件</b></span>
            <span v-if="row.outgoingExceptionPending">待补报审批</span>
            <span v-else-if="row.photoCount">已传 {{ row.photoCount }} 张刻模照片</span>
            <span v-else-if="row.stageStatus === 'BLOCKED'">未到刻模</span>
            <p v-if="row.mouldReturnReason" class="return-reason">退回原因 {{ row.mouldReturnReason }}</p>
          </div>
          <button type="button" class="button primary" :disabled="lookupBusy"
            @click="openOrder({serialNo:String(row.serialNo)}, true, true, mobile && queueStatus === 'pending' && !row.outgoingExceptionPending)">
            {{ row.outgoingExceptionPending ? '查看补报审批' : queueActionLabel(row) }}
          </button>
          <small v-if="lookupBusy" class="action-reason">正在读单，请稍候。</small>
        </template>
      </PressFocus>
      <div v-else-if="queueRows.length" class="mould-table">
        <div class="order-columns" aria-hidden="true">
          <span>图稿</span><span>流水号 / 订单号</span><span>下单日期</span><span>订单数量</span><span>刻模状态</span><span>操作</span>
        </div>
        <ul id="mould-orders" class="queue-list" aria-label="刻模订单" :aria-busy="queueBusy">
          <li v-for="row in queueRows" :key="row.serialNo" class="queue-row" :data-gallery-order="row.serialNo">
            <button v-if="row.hasArtwork" type="button" class="thumb" :aria-label="'查看订单 ' + row.orderNo + ' 的图稿'" @click="showArtwork(row)">
              <img v-if="thumbnails[row.serialNo]" :src="thumbnails[row.serialNo]" alt="" decoding="async">
              <span v-else>图稿</span>
            </button>
            <span v-else class="thumb thumb-empty">无图稿</span>
            <div class="order-meta">
              <div class="order-identity">
                <button class="serial" type="button" :aria-label="'查看刻模订单 '+row.serialNo"
                  :disabled="lookupBusy" @click="openOrder({serialNo:String(row.serialNo)})">#{{row.serialNo}}</button>
                <strong class="order-code">{{ row.orderNo }}</strong>
              </div>
              <span v-if="row.quantity!=null" class="pieces">{{row.quantity}} 件</span>
              <span v-else-if="!mobile" class="pieces">待核对</span>
              <span v-if="row.orderDate" class="order-date"><span v-if="mobile">下单 </span><time :datetime="row.orderDate">{{ listDate(row.orderDate) }}</time></span>
              <span v-else-if="!mobile" class="order-date">待核对</span>
              <p v-if="row.mouldReturnReason" class="return-reason" :title="row.mouldReturnReason">退回原因 {{ row.mouldReturnReason }}</p>
            </div>
            <div class="row-actions">
              <button type="button" class="button primary" :disabled="lookupBusy" :aria-label="queueActionLabel(row) + ' ' + row.orderNo"
                @click="openOrder({ serialNo:String(row.serialNo) }, true, true, mobile && queueStatus === 'pending' && !row.outgoingExceptionPending)">
                {{ mobile && row.outgoingExceptionPending ? '看审批' : queueActionLabel(row) }}
              </button>
              <small v-if="lookupBusy" class="action-reason" role="status">正在读单，请稍候。</small>
              <span v-if="row.outgoingExceptionPending" class="row-status">待补报审批</span>
              <span v-else-if="row.photoCount" class="row-status">已传 {{ row.photoCount }} 张</span>
              <span v-else-if="row.stageStatus === 'BLOCKED'" class="row-status">未到刻模</span>
              <span v-else-if="!mobile" class="row-status">{{ queueStatus === 'completed' ? '已完工' : '未刻模' }}</span>
            </div>
          </li>
        </ul>
      </div>
      <nav v-if="queuePages > 1" class="queue-pagination" aria-label="刻模订单分页">
        <button type="button" class="button ghost" :disabled="queueBusy || queuePage === 1" @click="loadQueue(queuePage - 1)">上一页</button>
        <span class="muted">{{ queuePage }} / {{ queuePages }}</span>
        <button type="button" class="button ghost" :disabled="queueBusy || queuePage === queuePages" @click="loadQueue(queuePage + 1)">下一页</button>
        <small v-if="queueBusy || queuePage === 1 || queuePage === queuePages" class="action-reason action-reason--row" role="status">
          {{ queueBusy ? '正在读取订单，请稍候再翻页。' : queuePage === 1 ? '已是第一页，可点下一页。' : '已是最后一页，可点上一页。' }}
        </small>
      </nav>
    </div>

    <div v-else class="page detail-page">
      <button type="button" class="button ghost detail-back" :disabled="busy" @click="backToQueue">‹ 返回订单</button>
      <small v-if="busy" class="action-reason" role="status">{{ mutationReason }}</small>
      <header class="detail-head">
        <button v-if="matched.hasArtwork && matched.reviewArtworkCount!==0" type="button" class="thumb detail-thumb"
          :aria-label="'查看订单 ' + matched.orderNo + ' 的图稿'" @click="showArtwork(matched)">
          <img v-if="detailThumbnail" :src="detailThumbnail" alt="" decoding="async">
          <span v-else>{{matched.reviewArtworkCount>1 ? '共 '+matched.reviewArtworkCount+' 张' : '图稿'}}</span>
        </button>
        <span v-else class="thumb thumb-empty">无图稿</span>
        <div class="detail-order">
          <h1 id="mould-heading" class="page-title" tabindex="-1">{{ matched.orderNo }}</h1>
          <span class="serial">#{{ matched.serialNo }}</span>
          <span v-if="matched.orderDate" class="order-date"><time :datetime="matched.orderDate">{{ listDate(matched.orderDate) }}</time></span>
        </div>
        <span class="row-status detail-status">{{ outgoingReview ? '待补报审批' : completed ? '已完工' : matched.mode === 'WAIT_STAGE' ? '未到刻模' : '待报工' }}</span>
      </header>
      <p>图号 {{ matched.designNo || '待核对' }} · 第 {{matched.attemptNo}} 轮 · {{ instructions }}</p>
      <small v-if="artworkWarning" class="action-reason">{{ artworkWarning }}</small>
      <small v-if="artworkChanged" class="action-reason">图稿或照片记录已变化，请重新核对本轮图稿和实物。</small>
      <StageHandoffWorkbench :order-id="matched.workorderId" :stage-ids="[matched.stageId]" :approval-only="outgoingReview"
        @changed="openOrder({serialNo:matched.serialNo}, false, false)" v-slot="{enabled,canShow,actionCount,visibleStages,open}">
        <div v-for="stage in enabled ? visibleStages : []" v-show="canShow(stage,'receive') || canShow(stage,'makeup')"
          :key="stage.stageId" class="mould-handoff-heading">
          <strong>{{ stage.workshopName }}</strong>
          <StageHandoffButtons :stage-name="stage.workshopName" :can-receive="canShow(stage,'receive')"
            :can-makeup="canShow(stage,'makeup')" :count="actionCount(stage)"
            :disabled="lookupBusy || (outgoingReview ? busy : mutationsDisabled)"
            :disabled-reason="lookupBusy ? '正在读取订单，请稍候。' : mutationReason"
            @receive="open('receive',stage.stageId)" @makeup="open('makeup',stage.stageId)" />
        </div>
      </StageHandoffWorkbench>
      <p v-if="outgoingReview" class="notice" role="status">本单只开放补报审批，可查看原图稿和刻模照片。</p>
      <p v-if="matched.mouldReturnReason" class="return-reason">退回原因 {{ matched.mouldReturnReason }}</p>
      <p v-if="error && !addOpen" class="notice error" role="alert">{{ error }}</p>
      <p v-if="notice" class="notice success" role="status">{{ notice }}</p>
      <div v-if="!outgoingReview && pendingRemoval" class="notice" role="status">
        删除结果等待确认。 <button type="button" class="button ghost" :disabled="mutationsDisabled" @click="removePhoto">重试原删除</button>
        <small v-if="mutationsDisabled" class="action-reason" role="status">{{ mutationReason }}</small>
      </div>
      <div v-if="!outgoingReview && pendingFiles.length" class="notice" role="status">
        {{ pendingFiles.length }} 张照片等待确认。
        <button type="button" class="button ghost" :disabled="mutationsDisabled" @click="savePhotos(pendingFiles)">重试原照片</button>
        <small v-if="mutationsDisabled" class="action-reason" role="status">{{ mutationReason }}</small>
      </div>
      <section class="mould-photo-section" aria-labelledby="mould-photo-heading">
        <header class="mould-photo-heading">
          <div>
            <h2 id="mould-photo-heading">刻模照片</h2>
            <p class="muted">已上传 {{ galleryPhotos.length }} 张</p>
          </div>
          <button v-if="!outgoingReview && !photoLocked" type="button" class="button primary mould-add-button" :disabled="!!addPhotoReason" @click="openAdd">
            <span aria-hidden="true">＋</span> 添加照片
          </button>
        </header>
        <small v-if="!outgoingReview && addPhotoReason" class="action-reason" role="status">{{ addPhotoReason }}</small>
        <ul v-if="galleryPhotos.length" ref="photoGrid" class="photo-grid">
          <li v-for="(photo, index) in galleryPhotos" :key="photo.photoId" class="photo-item" :data-photo-id="photo.photoId">
            <button type="button" class="photo-tile" :aria-label="'预览第 ' + (index + 1) + ' 张照片'" @click="showPhoto(photo)">
              <img v-if="photoImages[photo.photoId]" :src="photoImages[photo.photoId]" alt="" loading="lazy">
              <span v-else class="tile-placeholder">查看照片</span>
              <span class="photo-item-label" aria-hidden="true">{{ mouldPhotoLabel(photo.slot) }}{{bySets ? ' #'+photo.photoId : ''}}</span>
            </button>
            <p v-if="photo.remark" class="mould-photo-remark">{{ photo.remark }}</p>
          </li>
        </ul>
        <p v-else class="muted">暂无刻模照片</p>
      </section>
      <section v-if="oldPhotos.length" class="legacy-photos">
        <h2>旧版分类照片</h2>
        <button v-for="photo in oldPhotos" :key="photo.photoId" type="button" class="button ghost" @click="showPhoto(photo)">
          {{ mouldPhotoLabel(photo.slot) }} · {{ photo.remark ? photo.remark + ' · ' : '' }}{{ photo.originalName || photo.originalFilename || '查看照片' }}
        </button>
      </section>
      <section v-if="matched.legacyPhotos.length" class="legacy-photos">
        <h2>未分类照片</h2>
        <button v-for="photo in matched.legacyPhotos" :key="photo.photoId" type="button" class="button ghost" @click="showPhoto(photo)">
          {{ photo.remark ? photo.remark + ' · ' : '' }}{{ photo.originalName || photo.originalFilename || '查看照片' }}
        </button>
      </section>
      <MouldSets v-if="bySets && !outgoingReview" :key="[matched.serialNo,matched.stageId,matched.attemptNo,matched.flowVersion,matched.reviewVersion].join(':')"
        :order="matched" :readonly="mouldReadOnly" :thumbnail="detailThumbnail" :instructions="instructions"
        :wait="lookupBusy ? '正在读取订单，请稍候。' : addPhotoReason || (pendingRemoval ? '请先核实照片删除结果。' : '')"
        @busy="busy=$event" @saved="refreshSets" />
      <footer v-if="!bySets || showReturnButton" class="footer-bar">
        <div><strong>已上传 {{ matched.slots.length }} 张</strong>
          <small v-if="footerReason" class="action-reason" role="status">{{ footerReason }}</small>
          <span v-else-if="pendingFiles.length" class="muted">{{ pendingFiles.length }} 张等待确认</span>
        </div>
        <button v-if="showReturnButton" class="button primary" type="button" :disabled="busy" @click="singleMode = false; backToQueue()">返回列表</button>
        <button v-else class="button primary" type="button"
          :disabled="!!finishReason" @click="askToFinish">
          {{ busy ? '处理中…' : finishPending ? '重试原报工' : '确认报工' }}
        </button>
      </footer>
    </div>

    <input v-if="!outgoingReview" ref="photoCamera" type="file" accept="image/jpeg,image/png" capture="environment" aria-label="刻模图片相机" hidden @change="selectPhoto">
    <input v-if="!outgoingReview" ref="photoAlbum" type="file" accept="image/jpeg,image/png" aria-label="刻模图片相册" multiple hidden @change="selectPhoto">

    <el-dialog v-if="!outgoingReview" v-model="addOpen" title="添加照片" width="min(440px, calc(100% - 24px))">
      <p v-if="mobile && matched" class="photo-order"><strong>#{{matched.serialNo}}</strong> · {{matched.orderNo}}</p>
      <fieldset class="mould-category-choices">
        <legend>照片分类</legend>
        <label v-for="category in mouldPhotoCategories" :key="category.id">
          <input v-model="addCategory" name="mould-photo-category" type="radio" :value="category.id">
          {{ category.label }}
        </label>
      </fieldset>
      <div class="mould-remark-field">
        <label for="mould-batch-remark">备注（本批照片）</label>
        <textarea id="mould-batch-remark" v-model="batchRemark" maxlength="200" rows="2" placeholder="例如：M-001 首件确认、补拍原因"></textarea>
        <small>{{ batchRemark.length }}/200</small>
      </div>
      <p v-if="error && addOpen" role="alert" class="notice error">{{ error }}</p>
      <ul v-if="photoDrafts.length" class="mould-photo-drafts" aria-label="待上传照片">
        <li v-for="(file,index) in photoDrafts" :key="index">
          <span>{{ file.name }}</span>
          <button type="button" class="button ghost" @click="cropIndex=index">裁剪</button>
        </li>
      </ul>
      <template #footer>
        <button type="button" class="button ghost" :disabled="!addCategory || mutationsDisabled" @click="photoCamera.click()">拍照</button>
        <button type="button" class="button ghost" :disabled="!addCategory || mutationsDisabled" @click="photoAlbum.click()">从相册选多张</button>
        <button v-if="photoDrafts.length" type="button" class="button primary" :disabled="mutationsDisabled" @click="confirmPhotoDrafts">上传所选照片</button>
        <small v-if="!addCategory || mutationsDisabled" class="action-reason" role="status">{{ mutationReason || '请先选择照片分类，再拍照或从相册选图。' }}</small>
      </template>
    </el-dialog>
    <PhotoCropDialog v-if="!outgoingReview" :file="cropFile" preserve-detail @apply="applyPhotoCrop" @close="cropIndex=-1" />
    <el-dialog v-if="!outgoingReview" :model-value="!!removeTarget" title="删除这张照片？" width="min(440px, calc(100% - 24px))"
      :close-on-click-modal="false" @update:model-value="value => { if (!value) removeTarget = null }">
      <p>{{ mouldPhotoLabel(removeTarget?.slot) }} · {{ removeTarget?.originalName || removeTarget?.originalFilename || '照片' }}</p>
      <template #footer>
        <button type="button" class="button ghost" @click="removeTarget = null">取消</button>
        <button type="button" class="button danger" @click="removePhoto">删除照片</button>
      </template>
    </el-dialog>
    <el-dialog v-if="!outgoingReview" v-model="skipOpen" title="确认跳转并报工？" width="min(440px, calc(100% - 24px))" :close-on-click-modal="false">
      <p>报工将跳过{{ matched?.skippedStageNames?.length ? '「' + matched.skippedStageNames.join('、') + '」' : '尚未完成的前序工序' }}，并完成刻模工序。</p>
      <template #footer>
        <button type="button" class="button ghost" @click="skipOpen = false">取消</button>
        <button type="button" class="button primary" @click="report(true)">确认报工</button>
      </template>
    </el-dialog>
    <ImageGallery ref="artworkGallery" :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>galleryGroup" @order-change="source=>focusSerial=source.key" @close="finishArtwork" />
    <el-dialog v-model="viewerOpen" :title="viewerTitle" width="min(840px, calc(100% - 24px))" footer-class="mould-viewer-footer" @close="closeViewer">
      <p v-if="viewerBusy" class="muted" role="status">正在加载图片…</p>
      <p v-if="viewerError" class="notice error" role="alert">{{ viewerError }}</p>
      <img v-if="viewerUrl" :src="viewerUrl" :alt="viewerTitle" class="preview-image">
      <p v-if="viewerPhoto?.remark" class="mould-viewer-remark">{{ viewerPhoto.remark }}</p>
      <template #footer>
        <button type="button" class="button ghost" :disabled="viewerDownloading" @click="downloadImage">下载原图</button>
        <template v-if="viewerPhoto">
          <button type="button" class="button ghost" :disabled="viewerIndex < 1" @click="adjacentPhoto(-1)">上一张</button>
          <button type="button" class="button ghost" :disabled="viewerIndex >= galleryPhotos.length - 1" @click="adjacentPhoto(1)">下一张</button>
          <button v-if="!outgoingReview && !photoLocked && !reportedPhoto" type="button" class="button danger" :disabled="mutationsDisabled || !!pendingRemoval" @click="previewRemovedPhoto">删除</button>
        </template>
        <small v-if="viewerDownloading" class="action-reason" role="status">正在下载原图，请稍候。</small>
        <small v-if="viewerPhoto && (viewerIndex < 1 || viewerIndex >= galleryPhotos.length - 1)" class="action-reason" role="status">
          {{ galleryPhotos.length === 1 ? '预览列表只有这一张，关闭预览可返回订单。' : viewerIndex < 1 ? '已是第一张，可点下一张。' : '已是最后一张，可点上一张。' }}
        </small>
        <small v-if="viewerPhoto && !outgoingReview && (mutationsDisabled || pendingRemoval)" class="action-reason" role="status">
          {{ mutationReason || '删除结果待确认，请关闭预览后重试原删除。' }}
        </small>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped src="./mould-workspace.css"></style>
<style scoped src="./artwork-board.css"></style>
<style scoped>
.queue-pagination { flex-wrap:wrap; text-align:center; }
.mould-handoff-heading { display:flex; flex-wrap:wrap; align-items:center; gap:8px; margin:5px 0 9px; }
.mould-photo-drafts { display:grid; gap:6px; padding:0; list-style:none; }
.mould-photo-drafts li { display:flex; align-items:center; gap:12px; justify-content:space-between; }
.mould-photo-drafts li span { min-width:0; overflow-wrap:anywhere; }
.mould-photo-drafts button { flex:none; min-height:44px; }
.return-reason { margin:0; color:#873b30; overflow-wrap:anywhere; }
.order-meta .return-reason { display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; overflow:hidden; font-size:11px; }
.detail-page .return-reason { margin:8px 0; padding:8px; border-radius:6px; background:#f9edeb; white-space:pre-wrap; }
</style>


<style scoped>
.queue-page .page-heading h1 { --floor-title:clamp(22px,2vw,26px); }
.queue-search-button { flex:none; min-height:max(44px,var(--control-height)); padding-inline:12px; }
.queue-page .search-wrap input { min-height:max(44px,var(--control-height)); }
.queue-toolbar { justify-content:flex-start; }
.view-toggle.button { display:inline-flex; align-items:center; gap:5px; margin-left:auto; padding:4px 8px; min-height:var(--control-height); font-size:13px; }
.order-columns { display:none; }
.queue-row .serial { background:transparent; padding:0; text-align:left; border:0; font-size:17px; line-height:1.25; color:var(--green-dark); font-weight:700; }
@media(min-width:901px) {
  .queue-page { max-width:1460px; margin-inline:auto; }
  .mould-table { border:1px solid var(--line); border-radius:9px; overflow:hidden; background:white; }
  #mould-orders { display:block; }
  .order-columns, #mould-orders .queue-row {
    display:grid;
    grid-template-columns:64px minmax(100px,1.65fr) minmax(84px,1fr) minmax(70px,1fr) minmax(85px,1.2fr) 96px;
    grid-template-rows:auto;
    align-items:center;
    gap:0 clamp(8px,1.4vw,24px);
    padding:8px clamp(10px,1.3vw,20px);
  }
  .order-columns { color:#50655f; background:#f1f6f3; font-size:13px; font-weight:600; }
  .order-columns span:first-child,.order-columns span:last-child { text-align:center; }
  #mould-orders .queue-row { border:0; border-top:1px solid var(--line); border-radius:0; }
  #mould-orders .queue-row:hover { background:#f6faf8; }
  #mould-orders .thumb { height:52px; aspect-ratio:auto; font-size:12px; }
  #mould-orders .thumb-empty { display:grid; place-items:center; border:0; background:transparent; }
  #mould-orders .order-meta, #mould-orders .row-actions { display:contents; }
  .order-identity { display:grid; gap:3px; justify-items:start; min-width:0; }
  .order-identity .order-code, #mould-orders .order-date { font-size:13px; color:var(--muted); font-weight:400; }
  #mould-orders .order-date { grid-area:1 / 3; }
  .pieces { grid-area:1 / 4; font-size:14px; overflow-wrap:anywhere; }
  #mould-orders .row-status { grid-area:1 / 5; text-align:left; font-size:14px; }
  #mould-orders .button { grid-area:1 / 6; min-height:38px; font-size:14px; }
  #mould-orders .return-reason, #mould-orders .action-reason { grid-column:2 / -1; font-size:13px; }
}
@media(max-width:900px) {
  .order-identity { display:contents; }
  .queue-list { grid-template-columns:minmax(0,1fr); gap:0; border:1px solid var(--line); border-radius:8px; background:white }
  .queue-list .queue-row { grid-template-columns:60px minmax(0,1fr) auto; grid-template-rows:auto; gap:9px; align-items:center; margin:0 9px; padding:9px 0; border:0; border-radius:0 }
  .queue-row + .queue-row { border-top:1px solid var(--line) }
  .queue-row .thumb { width:60px; height:60px; border-radius:7px; background:white; font-size:13px }
  .queue-row .order-meta { display:flex; flex-wrap:wrap; align-items:center; gap:2px 7px }
  .photo-order { margin:0 0 8px; overflow-wrap:anywhere }
  .queue-row .serial { order:-1; width:100%; font-size:18px; color:#173b35 }
  .queue-row .order-code,.queue-row .order-date { color:#4f6662; font-size:13px; font-weight:400 }
  .queue-row .order-date { width:100% }
  .pieces { font-size:13px; font-weight:600 }
  .mould-workspace .queue-row .row-actions .button { padding:0 8px; min-width:74px; font-size:14px; border-radius:6px }
  .row-status { font-size:12px }
  .order-meta .return-reason { color:#b42318; font-size:12px }
}
@media(max-width:360px) {
  .view-toggle .el-icon { display:none; }
  .tabs .tab { padding-inline:8px; }
}
</style>
