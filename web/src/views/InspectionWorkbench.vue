<script setup>
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import MobileOrderArt from '../components/MobileOrderArt.vue'
import ImageGallery from '../components/ImageGallery.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { stageHandoffEnabled } from '../feature-flags'
import ArrivalSelection from '../components/ArrivalSelection.vue'
import InspectionBatchPhotoList from '../components/InspectionBatchPhotoList.vue'
import MouldReceiptPanel from '../components/MouldReceiptPanel.vue'
import StageHandoffButtons from '../components/StageHandoffButtons.vue'
import StageHandoffOrderSearch from '../components/StageHandoffOrderSearch.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import PackagingBoxes from '../components/PackagingBoxes.vue'
import { lotStates } from '../lot-actions'
import ShippingPhoto from '../components/ShippingPhoto.vue'
import { finalPhotoRequired } from '../shipping'
import StampingInspectionPhotos from '../components/StampingInspectionPhotos.vue'
import StampingMaterialRouting from '../components/StampingMaterialRouting.vue'
import { arrivalSerials, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'
import { useSession } from '../session'
import { stampingTitle } from '../router'
import { uuidV4 } from '../uuid'
import { packagingRejected, resumeInspection } from '../packaging-inspection'

const props = defineProps({ packaging:Boolean, testCopy:Boolean })
const standaloneTrial = props.packaging && import.meta.env.VITE_PACKAGING_COPY_TRIAL === 'true'
const copyTrial = props.testCopy || standaloneTrial
const endpoint = props.testCopy ? '/mes/packaging-qc/test/orders'
  : props.packaging ? '/mes/packaging-qc/orders' : '/mes/stamping/orders'
const orderLabel = props.packaging ? '包装品检订单' : '冲压订单'
const photoLabel = copyTrial ? '原订单图稿' : props.packaging ? '订单图稿' : '刻模实物图'
const qualityLabel = props.packaging ? '实物包装' : '照片'
const summaryLabel = props.packaging ? '包装要求' : '材料'
const route = useRoute()
const router = useRouter()
const session = useSession()
const routingArrival = computed(() => route.query.arrivalKind === 'STAMPING_ROUTING')
const arrivalFocus = computed(() => routingArrival.value ? [] : arrivalSerials(route.query.arrivals))
const title = computed(() => standaloneTrial ? '包装品检试用' : props.packaging ? '包装品检' : stampingTitle(session))
const search = ref(typeof route.query.search === 'string' ? route.query.search : '')
const orders = ref([])
const arrivalDates = ref({ dateFrom:'', dateTo:'' })
function setArrivalDates(range) {
  arrivalDates.value = range
  listOpen.value = true
  load()
}
const listOpen = ref(!search.value && !arrivalFocus.value.length && !route.query.resumeCheck)
const inList = computed(() => listOpen.value && orders.value.length > 1)
function openReview(item) {
  selectedId.value = String(item.workorderId)
  listOpen.value = false
  error.value = ''
}
function reviewState(item) {
  if (props.packaging && item.canAddFinalPhoto) return '待补成品照'
  if (props.packaging && item.canBox) return '待装箱'
  if (props.packaging && item.flowStatus === 'WAIT_CLOSE') return '待核对发货'
  if (!props.packaging && item.mouldReceived === false) return '待收模'
  if (item.stageStatus === 'BLOCKED') return '待交接'
  if (item.reviewBlockedReason || item.canReview === false) return '待核对'
  if (item.stageStatus === 'WAIT_RECEIVE') return '待收料'
  return item.batches?.length ? '已登记' : '待品检'
}
const selectedId = ref(null)
const position = computed(() => orders.value.findIndex(item => String(item.workorderId) === selectedId.value))
const order = computed(() => orders.value[position.value])
const mouldReceiptPending = computed(() => !props.packaging && order.value?.mouldReceived === false)
const summaryValue = computed(() => props.packaging ? order.value?.packagingRequirements : order.value?.material)
const awaitingClose = computed(() => props.packaging && order.value?.flowStatus === 'WAIT_CLOSE')
const supportsPartial = computed(() => props.packaging && (!copyTrial || order.value?.remainingInitial != null))
const releases = computed(() => props.packaging ? order.value?.batches?.filter(batch => batch.readyToRelease > 0) || [] : [])
const packagingHint = computed(() => {
  const current = order.value
  if (!props.packaging || !current || copyTrial) return ''
  if (current.receivedQuantity != null && current.receivedQuantity < current.quantity) {
    const available = current.receivedQuantity - (current.quantity - current.remainingExpected)
    return '已登记实收 ' + current.receivedQuantity + ' 件，还差 ' + (current.quantity - current.receivedQuantity)
      + ' 件。可再放行 ' + available + ' 件，收到余件后请点「异常收货」。'
  }
  if (current.stageStatus === 'WAIT_RECEIVE') return '请先核对到货和包装要求。保存首批品检时会同时签收。'
  return '核对实物包装，清点本批件数，再保存两项判定。'
})
const reviewStatus = computed(() => order.value?.reviewBlockedReason || (mouldReceiptPending.value
  ? '请先确认收到模具，再提交冲压品检。'
  : awaitingClose.value ? '包装品检已完成，请核对装箱和发货记录' : '本单已登记完毕，可查阅审核记录。'))
const drafts = reactive(new Map())
const draftKey = computed(() => order.value ? orderKey(order.value) : null)
const draft = computed(() => drafts.get(draftKey.value))
const packing = computed(() => props.packaging && !copyTrial && order.value?.version != null)
const needsFinalPhoto = computed(() => packing.value && !draft.value?.pending &&
  (finalPhotoRequired(order.value,draft.value) || releases.value.some(batch => finalPhotoRequired(order.value,batch))))
const packingPhotoId = computed({
  get:() => draft.value?.photoVersion === order.value?.version ? draft.value?.photoId : null,
  set:id => { draft.value.photoVersion = order.value.version; draft.value.photoId = id }
})
function photoIssue(row) {
  return packing.value && !draft.value?.pending && finalPhotoRequired(order.value,row) && !packingPhotoId.value
    ? '本次将完成终检，请包装品检人员先上传最终成品照片。' : ''
}
function addPackingEvidence(body,row) {
  if (!packing.value) return body
  return { ...body, version:order.value.version, ...(finalPhotoRequired(order.value,row) ? {photoId:packingPhotoId.value} : {}) }
}
function boxSaved(data, message) {
  orders.value = orders.value.map(item => String(item.workorderId) === String(data.workorderId) ? data : item)
  draft.value.notice = message
  draft.value.error = ''
}
const photoReviewReady = computed(() => props.packaging || draft.value?.photoReady === true)
const loading = ref(false)
const saving = ref(false)
const busyReason = computed(() => saving.value ? '正在保存品检记录，请稍候。' : loading.value ? '正在读取订单，请稍候。' : '')
const navigationReason = computed(() => {
  if (busyReason.value) return busyReason.value
  if (orders.value.length === 1) return '当前只有这一单，可搜索其他流水号。'
  if (position.value <= 0) return '已是第一单，可点下一单。'
  if (position.value >= orders.value.length - 1) return '已是最后一单，可点上一单。'
  return ''
})
const refreshPending = ref(false)
const error = ref('')
const receiptFeedback = ref('')
const photos = ref({})
const photoGallery=ref(null), photoGroup=ref(null), galleryOpen=ref(false)
const reasonInput = ref(null)
const handoff = ref(null)
const recordsOpen = ref(false)
const canReview = computed(() => !order.value?.lotBased && order.value?.canReview !== false && !order.value?.reviewBlockedReason && !awaitingClose.value
  && Number(order.value?.remainingExpected ?? 1) > 0)
let photoLoad = 0
let ordersRevision = 0
let disposed = false
let swipe = null
let resumedCheck = ''

function orderKey(item) {
  return item.workorderId + ':' + item.attemptNo
}

function pendingKey(key) {
  const module = props.testCopy ? 'packaging-qc-test' : props.packaging ? 'packaging-qc' : 'stamping'
  return 'forgeflow-' + module + '-review:' + session.user?.userId + ':' + key
}

function readPending(key) {
  try {
    return JSON.parse(sessionStorage.getItem(pendingKey(key))) || null
  } catch {
    return null
  }
}

function savePending(key, pending) {
  try {
    if (pending) sessionStorage.setItem(pendingKey(key), JSON.stringify(pending))
    else sessionStorage.removeItem(pendingKey(key))
  } catch {
    // Retain the draft in this workbench if browser storage is unavailable.
  }
}

function readBatchNo(key) {
  if (props.packaging || !key) return null
  try { return sessionStorage.getItem(pendingKey(key) + ':batch') } catch { return null }
}

function saveBatchNo(key, batchNo) {
  if (props.packaging || !key) return
  try {
    const storageKey = pendingKey(key) + ':batch'
    if (batchNo) sessionStorage.setItem(storageKey, batchNo)
    else sessionStorage.removeItem(storageKey)
  } catch {
    // The open workbench can retain the batch without browser storage.
  }
}

function newDraft(pending = null, key = null) {
  const batchNo = pending?.batchNo || readBatchNo(key) || uuidV4()
  saveBatchNo(key, batchNo)
  return {
    batchNo, photoReady:false, photoId:pending?.photoId, photoVersion:pending?.version,
    expected:pending?.expected ?? '',
    whole:pending?.photoPass === false && (pending.rejected == null || pending.rejected === pending.actual),
    rejected:pending?.rejected ?? '',
    photoPass:pending?.photoPass ?? null,
    quantityPass:pending?.quantityPass ?? null,
    reason:pending?.reason || '',
    variance:pending && !pending.quantityPass ? (pending.actual > pending.expected ? 'excess' : 'shortage') : null,
    difference:pending && !pending.quantityPass ? Math.abs(pending.expected - pending.actual) : '',
    pending, error:'', notice:''
  }
}

function isPassed(batch) {
  return batch.photoPass && batch.quantityPass
}

function recordReason(batch) {
  const reason = batch.reason?.trim()
  if (!reason) return ''
  if (batch.shortage > 0 && reason === '缺 ' + batch.shortage + ' 件') return ''
  if (batch.excess > 0 && reason === '多 ' + batch.excess + ' 件') return ''
  return reason
}

function moveOrder(direction) {
  if (saving.value || loading.value) return false
  const next = orders.value[position.value + direction]
  if (!next) return false
  selectedId.value = String(next.workorderId)
  return true
}

function navigateByKey(event) {
  if (event.target !== event.currentTarget) return
  const direction = event.key === 'ArrowLeft' ? -1 : event.key === 'ArrowRight' ? 1 : 0
  if (direction && moveOrder(direction)) event.preventDefault()
}

function startSwipe(event) {
  swipe = null
  if (event.touches.length !== 1 || event.target.closest?.('input,textarea,select,label')) return
  const touch = event.touches[0]
  swipe = { id:touch.identifier, x:touch.clientX, y:touch.clientY, axis:'' }
}

function trackSwipe(event) {
  if (!swipe) return
  if (event.touches.length !== 1) {
    swipe = null
    return
  }
  if (swipe.axis) return
  const touch = event.touches[0]
  const x = Math.abs(touch.clientX - swipe.x), y = Math.abs(touch.clientY - swipe.y)
  if (x > 12 && x > y * 1.4) swipe.axis = 'horizontal'
  else if (y > 12 && y >= x) swipe.axis = 'vertical'
}

function endSwipe(event) {
  const start = swipe
  swipe = null
  if (!start || start.axis === 'vertical') return
  const touch = Array.from(event.changedTouches).find(item => item.identifier === start.id)
  if (!touch) return
  const x = touch.clientX - start.x, y = touch.clientY - start.y
  if (Math.abs(x) < 52 || Math.abs(x) < Math.abs(y) * 1.5) return
  if (moveOrder(x < 0 ? 1 : -1) && event.cancelable) event.preventDefault()
}

function clearPhotos() {
  photoLoad++
  for (const photo of Object.values(photos.value)) {
    if (photo.url) URL.revokeObjectURL(photo.url)
  }
  photos.value = {}
}

async function loadPhotos(current) {
  clearPhotos()
  if (!current) return
  const active = photoLoad
  const prefix = endpoint + '/' + current.workorderId + '/photos/'
  await Promise.all((current.photos || []).map(async photo => {
    try {
      const url = prefix + String(photo.photoId)
      if (!/^[1-9]\d*$/.test(String(photo.photoId)) || (photo.contentUrl && photo.contentUrl !== url)) {
        throw new Error(photoLabel + '地址无法识别')
      }
      const blob = await api(url, { responseType:'blob' })
      if (photoLoad === active) photos.value[photo.photoId] = { url:URL.createObjectURL(blob) }
    } catch (err) {
      if (photoLoad === active) photos.value[photo.photoId] = { error:err.message }
    }
  }))
}

function photoSource(item) {
  const prefix=endpoint+'/'+item.workorderId+'/photos/'
  return {key:item.workorderId,title:`${item.serialNo || item.orderNo} · ${photoLabel}`,
    loadList:async()=> (item.photos || []).map(photo=>({...photo,id:photo.photoId})),
    loadImage(photo,_thumbnail,signal){
      const path=prefix+String(photo.photoId)
      if(!/^[1-9]\d*$/.test(String(photo.photoId)) || photo.contentUrl && photo.contentUrl!==path) throw Error(photoLabel+'地址无法识别')
      return api(path,{responseType:'blob',timeoutMs:60000,signal})
    }}
}
function openPhoto(photo) {
  if(!photos.value[photo.photoId]?.url)return
  const list=(saving.value||loading.value||draft.value?.pending||route.query.resumeCheck?[order.value]:orders.value).filter(item=>item.photos?.length)
  photoGroup.value={sources:list.map(photoSource),index:list.findIndex(item=>item.workorderId===order.value.workorderId)}
  photoGallery.value?.open(order.value.photos.findIndex(item=>item.photoId===photo.photoId))
}
function selectPhotoOrder(source){
  galleryOpen.value=false
  if (!source || saving.value || loading.value || String(source.key)===selectedId.value) return
  const next=orders.value.find(item=>String(item.workorderId)===String(source.key))
  if(!next)return
  search.value=String(next.serialNo || '')
  selectedId.value=String(next.workorderId)
}

function editPhotoReason() {
  if (!draft.value || saving.value || loading.value || draft.value.pending) return
  draft.value.photoPass = false
  void nextTick(() => reasonInput.value?.focus())
}

function passPhoto() {
  draft.value.photoPass = true
  draft.value.reason = ''
  draft.value.whole = false
  draft.value.rejected = ''
}

function loadResume(current, data, id) {
  if (!current || !data || String(data.id) !== id) throw new Error('未找到本轮待续交批次，请在质量中心刷新核对。')
  const key = orderKey(current)
  const pending = drafts.get(key)?.pending || readPending(key)
  const resume = resumeInspection(current, data, pending)
  if (resume.pending) savePending(key, resume.pending)
  drafts.set(key, { ...newDraft(resume.pending, key), ...resume })
  saveBatchNo(key, resume.batchNo)
  resumedCheck = id
}

async function load() {
  if (galleryOpen.value) { refreshPending.value=true; return }
  if (loading.value || saving.value) return
  const revision = ordersRevision
  loading.value = true
  error.value = ''
  try {
    const query = search.value.trim().toLowerCase()
    const normalOrders = api(endpoint, { query: arrivalDates.value })
    const searchedOrder = !copyTrial && stageHandoffEnabled && query
      ? api(endpoint, { query:{ search:query, ...arrivalDates.value } })
      : Promise.resolve(null)
    const id = route.query.resumeCheck
    const resume = !copyTrial && typeof id === 'string' && /^[1-9]\d*$/.test(id) && id !== resumedCheck
    const [normalResponse, searchResponse, resumeResponse] = await Promise.all([normalOrders, searchedOrder,
      resume ? api('/mes/quality/checks/' + id + '/resume') : null])
    if (disposed || revision !== ordersRevision) return
    if (id !== route.query.resumeCheck) { refreshPending.value = true; return }
    const data = normalResponse.data
    if (!Array.isArray(data) || searchResponse && !Array.isArray(searchResponse.data))
      throw new Error('无法读取' + orderLabel + '，请重试')
    if (searchResponse) {
      const ids = new Set(data.map(item => String(item.workorderId)))
      data.push(...searchResponse.data.filter(item => !ids.has(String(item.workorderId))))
    }
    const serial = item => String(item.serialNo ?? '').toLowerCase()
    const match = query && (data.find(item => serial(item) === query) || data.find(item => serial(item).includes(query)))
    const located = arrivalFocus.value.flatMap(id => {
      const item = data.find(row => serial(row) === id || String(row.workorderId) === id)
      return item ? [item] : []
    })
    const locatedIds = new Set(located.map(item => String(item.workorderId)))
    const current = resume ? data.find(item => String(item.workorderId) === String(resumeResponse?.data?.orderId))
      : props.packaging && query && !match ? null
      : match || data.find(item => String(item.workorderId) === selectedId.value) || located[0] || data[0]
    orders.value = [...located, ...data.filter(item => !locatedIds.has(String(item.workorderId)))]
    const currentId = current ? String(current.workorderId) : null
    if (selectedId.value === currentId) handoff.value?.refresh()
    if (resume || match) listOpen.value = false
    else if (query) listOpen.value = true
    selectedId.value = currentId
    if (resume) loadResume(current, resumeResponse?.data, id)
    else if (query && !match) error.value = props.packaging && !copyTrial
      ? '未找到该流水号。请核对号码，并请上一道工序确认是否已交到包装品检。' : '没有找到对应的流水号'
  } catch (err) {
    if (!disposed && revision === ordersRevision) error.value = err.message
  } finally {
    if (!disposed) loading.value = false
  }
}

function reloadMouldReceipt(received) {
  const id = String(received.workorderId)
  ++ordersRevision
  if (received.mouldReceiptArchived) {
    refreshPending.value = true
    return
  }
  if (received.mouldReturned) {
    const index = orders.value.findIndex(item => String(item.workorderId) === id)
    if (index === -1) return
    const previous = orders.value[index]
    const key = orderKey(previous)
    if (Number(previous.attemptNo) !== Number(received.attemptNo)) {
      refreshPending.value = true
      return
    }
    orders.value = orders.value.filter(item => String(item.workorderId) !== id)
    drafts.delete(key)
    savePending(key, null)
    saveBatchNo(key, null)
    if (selectedId.value === id) {
      const next = orders.value[Math.min(index, orders.value.length - 1)]
      selectedId.value = next ? String(next.workorderId) : null
      search.value = ''
    }
    receiptFeedback.value = '流水号 ' + (previous.serialNo || id) + ' 已退回刻模。'
    return
  }
  receiptFeedback.value = ''
  orders.value = orders.value.map(item => String(item.workorderId) === id ? received : item)
  handoff.value?.refresh()
}

function selectArrival(serial) {
  if (saving.value) return
  const match = orders.value.find(item => String(item.serialNo) === serial || String(item.workorderId) === serial)
  if (match) {
    search.value = ''
    openReview(match)
  }
  else if (serial) {
    search.value = serial
    return load()
  }
}

function reviewPayload(current, review) {
  const expected = Number(review.expected)
  if (!Number.isSafeInteger(expected) || expected < 1) throw new Error('请填写本批应检数')
  if (props.packaging && current.remainingExpected != null && expected > current.remainingExpected)
    throw new Error('本单还需品检 ' + current.remainingExpected + ' 件，请核对本批应检数')
  if (props.packaging && current.remainingInitial != null && expected > current.remainingInitial)
    throw new Error('还可初检 ' + current.remainingInitial + ' 件。返工件请在原批次复检通过后确认放行')
  if (review.photoPass === null || review.quantityPass === null) throw new Error('请选择' + qualityLabel + '和数量的判定')
  const reason = review.photoPass ? '' : review.reason.trim()
  if (!review.photoPass && !reason) throw new Error('请填写' + qualityLabel + '不通过的原因')
  let actual = expected
  if (!review.quantityPass) {
    if (!review.variance) throw new Error('请选择缺件或多件')
    const difference = Number(review.difference)
    if (!Number.isSafeInteger(difference) || difference < 1) throw new Error('请填写正整数件数')
    actual += review.variance === 'excess' ? difference : -difference
    if (actual < 0) throw new Error('缺件数不能超过本批应检数')
    if (!Number.isSafeInteger(actual)) throw new Error('请核对多件数')
  }
  const body = { batchNo:review.batchNo, attemptNo:current.attemptNo, expected, actual,
    photoPass:review.photoPass, quantityPass:review.quantityPass, reason }
  if (supportsPartial.value && !review.photoPass) body.rejected = packagingRejected(review, actual)
  if (review.resume) body.resumeCheckId = review.resume.id
  const rejected = review.photoPass ? 0 : body.rejected ?? actual
  if (review.resume && (actual !== review.resume.actual || rejected !== review.resume.rejected))
    throw new Error('待续交原批次的实检和不良件数不能修改，请主管核实后撤销重办。')
  return body
}

async function submit(release = null) {
  const current = order.value
  if (current?.lotBased) return
  const review = draft.value
  if (!current || !review || photoIssue(release || review) || mouldReceiptPending.value || (!release && !review.pending && (!canReview.value || !photoReviewReady.value))
    || (release && (!props.packaging || review.pending || release.releaseBlockedReason || !releases.value.includes(release)))
    || saving.value || loading.value) return
  const key = orderKey(current)
  review.error = ''
  review.notice = ''
  try {
    if (!review.pending) {
      const body = release ? {batchNo:release.batchNo,attemptNo:current.attemptNo,releaseRecheck:true} : reviewPayload(current,review)
      review.pending = addPackingEvidence(body, release || review)
      savePending(key, review.pending)
    }
  } catch (err) {
    review.error = err.message
    return
  }
  const payload = review.pending
  const released = payload.releaseRecheck && releases.value.find(batch => batch.batchNo === payload.batchNo)
  saving.value = true
  try {
    const { data } = await api(endpoint + '/' + current.workorderId + '/reviews', { method:'POST', body:payload })
    if (!data || String(data.workorderId) !== String(current.workorderId)) {
      review.error = '结果尚未确认，请重试保存原记录'
      return
    }
    savePending(key, null)
    saveBatchNo(key, null)
    if (disposed) return
    orders.value = orders.value.map(item => String(item.workorderId) === String(current.workorderId) ? data : item)
    const saved = newDraft(null, orderKey(data))
    const goesToNextStage = current.nextStageName && (!props.packaging || data.remainingExpected === 0)
    let destination = goesToNextStage ? '至' + current.nextStageName : ''
    if (props.packaging && data.canBox) destination = '，请核对后装箱'
    else if (props.packaging && data.flowStatus === 'WAIT_CLOSE') destination = '，待核对发货'
    const original = data.batches?.find(batch => batch.batchNo === payload.batchNo)
    if (payload.releaseRecheck) saved.notice = '复检已放行' + (released ? ' ' + released.readyToRelease + ' 件' : '') + destination
    else if (isPassed(payload)) saved.notice = '已放行 ' + payload.actual + ' 件' + destination
    else if (original?.reworkReserved > 0) {
      saved.notice = '已放行 ' + original.initialReleased + ' 件，' + original.reworkReserved + ' 件待返工。请在质量中心完成返工和复检。'
    } else if (original?.initialReleased > 0) {
      saved.notice = '已放行 ' + original.initialReleased + ' 件，另有 ' + original.rejected + ' 件不良。请处理后重新品检。'
    } else saved.notice = props.packaging ? '已记录不通过。请联系上道工序处理，核实后重新品检。' : '已保存不通过记录'
    drafts.set(orderKey(data), saved)
    if (!release && review.resume && route.query.resumeCheck === String(review.resume.id))
      void router.replace({ query:{ ...route.query, resumeCheck:undefined } })
    handoff.value?.refresh()
  } catch (err) {
    if (!err.uncertain && err.code !== 401) {
      review.pending = null
      savePending(key, null)
    }
    if (!disposed) review.error = err.message
  } finally {
    if (!disposed) saving.value = false
  }
}

watch(draftKey, key => {
  recordsOpen.value = false
  if (key && !drafts.has(key)) drafts.set(key, newDraft(readPending(key), key))
})
watch(() => inList.value ? '' : JSON.stringify([selectedId.value, order.value?.photos || []]), () => loadPhotos(inList.value ? null : order.value))
useArrivalRefresh([props.packaging ? 'FORGEFLOW-N020' : 'FORGEFLOW-N005'], () => { if (!copyTrial) refreshPending.value = true })
watch([refreshPending, loading, saving, galleryOpen], ([pending, reading, writing, viewing]) => {
  if (!pending || reading || writing || viewing) return
  refreshPending.value = false
  void load()
})
watch(arrivalFocus, ([serial]) => { if (!copyTrial && serial) void selectArrival(serial) })
useVisibleArrivals(route,()=>copyTrial || routingArrival.value || loading.value || error.value
  ? [] : inList.value ? orders.value : [order.value])
watch(() => route.query.resumeCheck, id => {
  if (!copyTrial && id) {
    search.value = String(route.query.search || '')
    void load()
  }
})
onMounted(load)
onBeforeUnmount(() => {
  disposed = true
  clearPhotos()
})
</script>

<template>
  <section class="inspection-workbench">
    <StageHandoffWorkbench ref="handoff" :order-id="!copyTrial && !inList ? order?.workorderId : undefined"
      :stage-ids="order?.stageId ? [order.stageId] : []" @changed="load"
      v-slot="{enabled,canShow,actionCount,visibleStages,open}">
    <header class="workbench-heading">
      <div class="workbench-title">
        <h1>{{ title }}</h1>
        <StageHandoffButtons v-for="stage in enabled ? visibleStages : []" :key="stage.stageId" :stage-name="title"
          :can-receive="canShow(stage, 'receive')" :can-makeup="canShow(stage, 'makeup')" :count="actionCount(stage)"
          :disabled-reason="busyReason || (error ? '订单读取失败，请重新查找后再操作。' : '')"
          :disabled="loading || saving || Boolean(error)" @receive="open('receive',stage.stageId)" @makeup="open('makeup',stage.stageId)" />
        <p v-if="enabled && visibleStages.some(stage => stage.exceptionPendingCount > 0)" class="workbench-handoff-notice">
          异常收货待{{ order?.previousStageName || '上游' }}审批。<template v-if="packaging">请联系对方在「补报审批」确认后再整单交出。</template>
        </p>
      </div>
      <form class="search" :class="{'with-date-range': !copyTrial}" :aria-label="'查找' + orderLabel" @submit.prevent="load">
        <input v-model="search" type="search" aria-label="搜索流水号" placeholder="搜索流水号" maxlength="100">
        <DateRangeFilter v-if="!copyTrial" :model-value="arrivalDates" label="到岗日期"
          :disabled="loading || saving" @update:model-value="setArrivalDates" />
        <button type="submit" :disabled="loading || saving">查询</button>
        <small v-if="busyReason" class="action-reason action-reason--row" role="status">{{ busyReason }}</small>
      </form>
    </header>
    <DateRangeSummary v-if="!copyTrial" :model-value="arrivalDates" label="到岗" :disabled="loading || saving"
      @clear="setArrivalDates({dateFrom:'',dateTo:''})" />
    <StageHandoffOrderSearch v-if="packaging && !copyTrial && stageHandoffEnabled" workbench="PACKAGING"
      :workshop-codes="['FORGEFLOW-N020']" :initial-search="search" @changed="load()" />
    <slot name="before-orders" />
    <ArrivalSelection v-if="!copyTrial && !routingArrival" :selected="String(order?.serialNo || '')" @select="selectArrival" />
    <StampingMaterialRouting v-if="!packaging && session.can('badge:progress:report:any')" @routed="load()" />
    <p v-if="standaloneTrial" class="copy-trial-note">图稿用于模拟品检，操作只影响试用副本。</p>
    <p v-if="receiptFeedback" class="feedback success" role="status">{{ receiptFeedback }}</p>
    <p v-if="error" class="feedback failure" role="alert">{{ error }}</p>
    <p v-else-if="loading && !orders.length" class="empty-note" role="status">正在读取{{ orderLabel }}…</p>
    <p v-else-if="!order" class="empty-note">当前没有可品检的订单<template v-if="packaging && !copyTrial">。已到货请查找完整流水号，并联系上道工序确认交接。</template></p>

    <nav v-if="inList" class="floor-queue" :aria-label="orderLabel + '列表'">
      <div class="queue-columns" aria-hidden="true">
        <span>流水号 / 图号</span><span>{{ summaryLabel }}</span><span>应检总数</span><span>当前状态</span><span>操作</span>
      </div>
      <button v-for="item in orders" :key="orderKey(item)" class="queue-entry" type="button"
        :disabled="loading || saving" @click="openReview(item)">
        <span class="queue-id"><strong>{{ item.serialNo || item.workorderId }}</strong>{{ item.designNo }}</span>
        <span class="queue-note">{{ (packaging ? item.packagingRequirements : item.material) || '待核对' }}</span>
        <span class="queue-count">{{ item.quantity == null ? '数量待核对' : item.quantity + ' 件' }}</span>
        <span class="queue-state">{{ reviewState(item) }}
          <small v-if="item.reviewBlockedReason" class="action-reason">{{ item.reviewBlockedReason }}</small>
        </span>
        <span class="queue-action">查看订单</span>
      </button>
    </nav>
    <template v-else-if="order && draft">
      <button v-if="orders.length > 1" type="button" class="queue-back" :disabled="loading || saving"
        @click="listOpen = true">返回列表</button>
      <nav class="order-nav" :aria-label="'切换' + orderLabel">
        <button type="button" aria-keyshortcuts="ArrowLeft" :disabled="position <= 0 || loading || saving" @click="moveOrder(-1)">上一单</button>
        <select v-model="selectedId" class="order-picker" :aria-label="'选择' + orderLabel" :disabled="loading || saving">
          <option v-for="(item,index) in orders" :key="item.workorderId" :value="String(item.workorderId)">
            第 {{ index + 1 }} / {{ orders.length }} 单　{{ item.serialNo || item.workorderId }}
          </option>
        </select>
        <button type="button" aria-keyshortcuts="ArrowRight" :disabled="position >= orders.length - 1 || loading || saving" @click="moveOrder(1)">下一单</button>
        <small v-if="navigationReason" class="action-reason action-reason--row" role="status">{{ navigationReason }}</small>
      </nav>
      <article class="inspection inspection-sheet" :class="{ 'stamping-sheet':!packaging }" :aria-label="'当前' + orderLabel" tabindex="0"
        @keydown="navigateByKey" @touchstart.passive="startSwipe" @touchmove.passive="trackSwipe"
        @touchend="endSwipe" @touchcancel="swipe = null">
        <div class="sheet-identity">
          <MobileOrderArt v-if="!copyTrial" :order-id="order.workorderId" :serial-no="order.serialNo || order.orderNo" :orders="saving || loading || draft?.pending || route.query.resumeCheck ? [] : orders" @gallery-open="galleryOpen=true" @gallery-close="selectPhotoOrder" />
          <dl class="order-summary" :class="{ 'packaging-summary':packaging }" aria-label="订单资料">
          <div><dt>流水号</dt><dd :title="order.serialNo">{{ order.serialNo || '—' }}</dd></div>
          <div v-if="!packaging"><dt>行业</dt><dd :title="order.industry">{{ order.industry || '—' }}</dd></div>
          <div><dt>{{ summaryLabel }}</dt><dd :title="summaryValue" :class="{ 'failure-text':packaging && !summaryValue }">{{ summaryValue || (packaging ? '未填写，请向开单人员核对' : '—') }}</dd></div>
          <div v-if="packing"><dt>配件要求</dt><dd>{{ order.accessoryRequirements || '未填写，请向开单人员核对' }}</dd></div>
          <div><dt>{{ packing ? '客户订购' : '应检总数' }}</dt><dd>{{ order.quantity == null ? '—' : order.quantity + ' 件' }}</dd></div>
          </dl>
        </div>
        <div class="review-grid">
          <section class="photo-panel" aria-labelledby="inspection-photos-title">
            <h2 id="inspection-photos-title">{{ photoLabel }}</h2>
            <p v-if="!order.photos?.length" class="muted">暂无{{ photoLabel }}<template v-if="packaging && canReview">，可按包装要求核对实物。</template></p>
            <div v-else class="photos">
              <div v-for="(photo, index) in order.photos" :key="photo.photoId" class="photo-slot">
                <button v-if="photos[photo.photoId]?.url" class="photo-thumb" type="button"
                  :aria-label="'放大' + photoLabel + ' ' + (index + 1)"
                  @click="openPhoto(photo)">
                  <img :src="photos[photo.photoId].url" alt="">
                </button>
                <p v-else-if="photos[photo.photoId]?.error" class="feedback failure photo-status" role="alert">
                  {{ packaging && canReview ? '图稿暂时打不开，可按包装要求核对实物。' : photos[photo.photoId].error }}
                </p>
                <p v-else class="muted photo-status" role="status">载入中…</p>
              </div>
            </div>

          </section>
          <ImageGallery ref="photoGallery" photo :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>photoGroup" @open="galleryOpen=true" @close="selectPhotoOrder" />
          <MouldReceiptPanel v-if="!packaging" :key="orderKey(order)" class="sheet-receipt"
            :order="order" @received="reloadMouldReceipt" />
          <section class="review-panel" aria-label="品检操作">
            <h2>{{ packaging ? '品检' : '件数品检' }}</h2>
            <div v-if="order.lotBased" class="recheck-release">
              <router-link v-if="router.hasRoute('lots')" :to="{name:'lots',query:{id:order.workorderId}}">按批次清点、专检与处置</router-link>
              <p v-for="lot in order.lotRows" :key="lot.lotId">{{ lot.batchNo }} · {{ lotStates[lot.state] || '待核' }} {{ lot.quantity }} 件</p>
            </div>
            <ShippingPhoto v-if="!order.lotBased && needsFinalPhoto" :key="draftKey+':'+order.version" v-model="packingPhotoId"
              :order-id="order.workorderId" :version="order.version" purpose="PACKAGING" :disabled="loading || saving" :disabled-reason="busyReason" />
            <div v-for="batch in order.lotBased ? [] : releases" :key="batch.batchNo" class="recheck-release">
              <strong>复检通过 {{ batch.readyToRelease }} 件</strong>
              <p>原批次 {{ batch.batchNo }} · 初检 {{ batch.actual }} 件 · 已放行 {{ batch.initialReleased }} 件</p>
              <button class="save-review" type="button" :disabled="loading || saving || !!draft.pending || !!batch.releaseBlockedReason || !!photoIssue(batch)"
                @click="submit(batch)">确认放行 {{ batch.readyToRelease }} 件</button>
              <small v-if="busyReason || batch.releaseBlockedReason || draft.pending || photoIssue(batch)" class="failure-text action-reason" role="status">
                {{ busyReason || batch.releaseBlockedReason || photoIssue(batch) || '请先重试本机待确认的品检记录。' }}
              </small>
            </div>
            <p v-if="order.lotBased || mouldReceiptPending || (!canReview && !draft.pending)" :class="mouldReceiptPending || (order.reviewBlockedReason && !releases.length) ? 'failure-text action-reason' : 'muted'" role="status">{{ reviewStatus }}</p>
            <form v-else novalidate @submit.prevent="submit()">
              <p v-if="draft.resume" class="resume-summary" role="status">
                续交原批次 {{ draft.batchNo }}，实检 {{ draft.resume.actual }} 件，不良 {{ draft.resume.rejected }} 件。请核对原表再提交。
                <strong v-if="draft.resume.missing" class="failure-text">原表明细未留存，请主管核对原批次和实物。</strong>
              </p>
              <p v-if="packagingHint && !draft.pending" class="muted">{{ packagingHint }}</p>
              <StampingInspectionPhotos v-if="!packaging && !draft.pending" :key="draft.batchNo"
                :order-id="order.workorderId" :attempt-no="order.attemptNo" :batch-no="draft.batchNo"
                :disabled="saving || loading" :disabled-reason="busyReason" @ready="ready => { draft.photoReady = ready }" />
              <fieldset class="draft-fields" :disabled="loading || saving || !!draft.pending">
                <label class="field">
                  <span>本批应检数<span v-if="order.remainingExpected != null" class="muted">（剩余 {{ order.remainingInitial ?? order.remainingExpected }} 件）</span></span>
                  <input v-model="draft.expected" type="number" inputmode="numeric" min="1" step="1">
                </label>
                <fieldset class="decision" :disabled="!photoReviewReady">
                  <legend>{{ qualityLabel }}判定</legend>
                  <button type="button" :aria-pressed="draft.photoPass === true" @click="passPhoto">通过</button>
                  <button type="button" class="reject" :aria-pressed="draft.photoPass === false" @click="editPhotoReason">不通过</button>
                </fieldset>
                <fieldset class="decision" :disabled="!photoReviewReady">
                  <legend>数量判定</legend>
                  <button type="button" :aria-pressed="draft.quantityPass === true" @click="draft.quantityPass = true">通过</button>
                  <button type="button" class="reject" :aria-pressed="draft.quantityPass === false" @click="draft.quantityPass = false">不通过</button>
                </fieldset>
                <div v-if="supportsPartial && draft.photoPass === false" class="rejected-pieces">
                  <label class="field">不良件数
                    <input v-model="draft.rejected" type="number" inputmode="numeric" min="1" step="1" placeholder="填写件数"
                      @input="draft.whole = false">
                  </label>
                  <button type="button" :aria-pressed="draft.whole" @click="draft.whole = true; draft.rejected = ''">整批不通过</button>
                  <small v-if="draft.whole">本批实际清点的全部件数将记为不良。</small>
                  <small v-else-if="draft.quantityPass && draft.rejected > 0 && Number(draft.expected) >= Number(draft.rejected)">
                    初检合格 {{ draft.expected - draft.rejected }} 件，不良 {{ draft.rejected }} 件。
                  </small>
                  <small v-if="draft.quantityPass === false" class="failure-text">数量有差异，本次只登记结果，暂不放行。</small>
                </div>
                <label v-if="draft.photoPass === false" class="field inline-reason">{{ qualityLabel }}不通过原因
                  <textarea ref="reasonInput" v-model="draft.reason" rows="2" maxlength="500"></textarea>
                </label>
                <div v-if="draft.quantityPass === false" class="variance">
                  <fieldset class="decision">
                    <legend>数量差异</legend>
                    <button type="button" :aria-pressed="draft.variance === 'shortage'" @click="draft.variance = 'shortage'">缺</button>
                    <button type="button" :aria-pressed="draft.variance === 'excess'" @click="draft.variance = 'excess'">多</button>
                  </fieldset>
                  <label v-if="draft.variance" class="field">{{ draft.variance === 'shortage' ? '缺件数' : '多件数' }}
                    <input v-model="draft.difference" type="number" inputmode="numeric" min="1" step="1">
                  </label>
                </div>
              </fieldset>
              <small v-if="busyReason || draft.pending || !photoReviewReady || photoIssue(draft)" class="action-reason" role="status">
                {{ busyReason || photoIssue(draft) || (draft.pending ? '上次结果待确认，暂不能修改，请点重试保存原品检记录。' : '请先上传本批品检照片，再判定并保存。') }}
              </small>
              <button class="save-review" type="submit" :disabled="loading || saving || !!photoIssue(draft) || (!draft.pending && !photoReviewReady)">
                {{ saving ? '正在保存…' : draft.pending ? '重试保存' : draft.resume ? '核对并续交原批次' : '保存品检结果' }}
              </button>
            </form>
            <PackagingBoxes v-if="packing && (order.canAddFinalPhoto || order.canBox || order.boxes?.length || order.stageStatus === 'DONE' || order.remainingExpected === 0)"
              :key="draftKey+':'+order.version" :order="order" :wait="busyReason || (draft.pending ? '请先核实待确认品检结果。' : '')"
              @busy="saving = $event" @saved="boxSaved" />
            <p v-if="draft.error" class="feedback failure" role="alert">{{ draft.error }}</p>
            <p v-if="draft.notice" class="feedback success" role="status">{{ draft.notice }}</p>
          </section>
        </div>
        <details :key="draftKey" class="records" aria-labelledby="inspection-records-title" @toggle="recordsOpen = $event.target.open">
          <summary id="inspection-records-title">审核记录（{{ order.batches?.length || 0 }}）</summary>
          <p v-if="!order.batches?.length" class="muted">暂无审核记录</p>
          <ul v-else>
            <li v-for="batch in order.batches" :key="batch.batchNo">
              <div class="record-name"><strong :class="isPassed(batch) || batch.recheckReleased > 0 ? 'passed-text' : 'failure-text'">
                {{ isPassed(batch) || batch.recheckReleased > 0 ? '已放行' : batch.initialReleased > 0 ? '部分放行' : '不通过' }}
              </strong><span>应检 {{ batch.expected }} 件</span>
                <strong v-if="batch.shortage > 0" class="failure-text">缺 {{ batch.shortage }} 件</strong>
                <strong v-if="batch.excess > 0" class="failure-text">多 {{ batch.excess }} 件</strong>
              </div>
              <div class="record-decisions">{{ qualityLabel }}{{ batch.photoPass ? '通过' : '不通过' }} · 数量{{ batch.quantityPass ? '通过' : '不通过' }}</div>
              <div v-if="packaging && batch.rejected > 0" class="record-decisions">
                原批次 {{ batch.batchNo }} · 不良 {{ batch.rejected }} 件 · 初检放行 {{ batch.initialReleased }} 件 · 复检放行 {{ batch.recheckReleased }} 件
              </div>
              <p v-if="recordReason(batch)" class="record-reason">{{ recordReason(batch) }}</p>
              <p v-if="batch.nextStageName" class="record-destination">已进入{{ batch.nextStageName }}</p>
              <InspectionBatchPhotoList v-if="!packaging && recordsOpen && batch.photos?.length" :order-id="order.workorderId"
                :photos="batch.photos" submitted />
            </li>
          </ul>
        </details>
      </article>
    </template>
    </StageHandoffWorkbench>
  </section>
</template>

<style scoped>
.inspection-workbench:has(.floor-queue) { max-width:1460px; }
.inspection-workbench { --work-ink:#18372d; --work-line:#d7e3db; color:var(--work-ink); max-width:1050px; margin-inline:auto; }
.mould-shell .inspection-workbench { padding:14px 12px 32px; }
.workbench-heading { display:grid; gap:6px; margin:0 0 6px; }
.workbench-title { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
.workbench-handoff-notice { flex-basis:100%; margin:0; color:#795512; font-size:12px; }
.workbench-heading h1 { margin:0; font-size:var(--mes-heading,20px); }
.copy-trial-note { margin:0 0 10px; padding:8px 10px; border-radius:6px; background:#f6eedc; color:#664c20; font-size:13px; }
.search { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:7px; min-width:0; width:min(100%, 340px); }
.search.with-date-range { grid-template-columns:minmax(0,1fr) auto auto; }
.search input, .field input, .field textarea { width:100%; min-width:0; min-height:44px; padding:8px 10px; border:1px solid #bfcfc5; border-radius:7px; background:#fff; color:inherit; font:inherit; }
.search button[type=submit], .save-review { min-height:44px; padding:8px 14px; border:0; border-radius:7px; color:white; background:#145d52; font-weight:650; white-space:nowrap; cursor:pointer; }
.inspection-workbench :is(input,textarea,button,select,summary,[tabindex]):focus-visible { outline:3px solid #529e88; outline-offset:2px; }
.inspection-workbench button:disabled { opacity:.5; cursor:default; }
.order-nav { display:grid; grid-template-columns:auto 1fr auto; gap:8px; align-items:center; text-align:center; margin:0 0 8px; color:#476057; font-size:13px; }
.order-nav button { min-height:44px; padding:6px 12px; border:1px solid #cbdad0; border-radius:7px; background:#fff; color:#145d52; font:inherit; cursor:pointer; }
.order-picker { width:100%; min-width:0; min-height:44px; padding:5px 6px; border:1px solid #cbdad0;
  border-radius:7px; background:#fff; color:var(--work-ink); font:inherit; font-variant-numeric:tabular-nums; }
.inspection, .photo-panel, .review-panel { min-width:0; }
.inspection { touch-action:pan-y pinch-zoom; outline-offset:3px; }
.order-summary { display:grid; grid-template-columns:1.05fr 1.15fr .9fr .85fr; gap:5px; margin:0;
  padding:10px 12px; border-bottom:1px solid var(--work-line); }
.order-summary.packaging-summary { grid-template-columns:1.05fr 1.9fr .85fr; }
.order-summary div { min-width:0; }
.order-summary dt, .order-summary dd { overflow-wrap:anywhere; }
.order-summary dt { margin-bottom:3px; font-size:11px; color:#527065; }
.order-summary dd { margin:0; font-size:clamp(12px, 3.5vw, 16px); font-weight:700; font-variant-numeric:tabular-nums; }
.review-grid { display:grid; grid-template-columns:minmax(0, 1fr); grid-template-areas:'photo' 'review'; align-items:start; }
.photo-panel, .review-panel { padding:8px; }
.records { padding:0 8px; }
.inspection-workbench h2 { margin:0 0 5px; font-size:15px; }
.photos { display:flex; flex-wrap:wrap; gap:7px; }
.photo-thumb { display:block; width:60px; height:60px; padding:0; border:1px solid var(--work-line); border-radius:6px; background:#edf3ef; overflow:hidden; cursor:zoom-in; }
.photo-thumb:focus-visible { outline-offset:-3px; }
.photo-thumb img { display:block; width:100%; height:100%; object-fit:contain; }
.photo-status { max-width:160px; margin:0; }
.original-photo { display:block; max-width:100%; height:auto; margin-inline:auto; }
.field { display:grid; gap:4px; min-width:0; margin-bottom:8px; font-weight:600; font-size:13px; }
.field input, .field textarea { font-size:16px; font-weight:400; }
.draft-fields, .decision { min-width:0; margin:0; padding:0; border:0; }
.decision { display:grid; grid-template-columns:repeat(2,minmax(0, 1fr)); gap:7px; margin-bottom:8px; padding-top:4px; }
.decision legend { padding:0; font-weight:600; font-size:13px; }
.decision button { min-height:44px; padding:3px 5px; border:1px solid var(--work-line); border-radius:6px; color:var(--work-ink); background:#fff; cursor:pointer; }
.decision button[aria-pressed="true"] { border-color:#42917d; background:#e7f3ea; color:#185643; font-weight:650; }
.decision .reject[aria-pressed="true"] { border-color:#c98272; background:#fff0ec; color:#922f28; }
.variance { display:grid; grid-template-columns:minmax(0, 1fr) minmax(0, 1fr); gap:8px; align-items:start; }
.save-review { display:block; width:100%; }
.rejected-pieces { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:5px 10px; align-items:end; grid-column:1 / -1; margin-bottom:8px; }
.rejected-pieces .field { margin:0; }
.rejected-pieces small { grid-column:1 / -1; }
.rejected-pieces button { min-height:44px; padding:4px 10px; border-radius:7px; background:white; border:1px solid #c98272; color:#922f28; cursor:pointer; }
.rejected-pieces button[aria-pressed=true] { color:white; background:#922f28; }
.recheck-release,.resume-summary { overflow-wrap:anywhere; background:#eef7f4; padding:10px; border-radius:8px; margin:0 0 10px; font-size:13px; }
.recheck-release p { margin:6px 0; }
.feedback { padding:8px 10px; margin:8px 0; border-radius:6px; font-size:13px; line-height:1.45; overflow-wrap:anywhere; }
.failure { color:#922f28; background:#fff0ec; }
.success { color:#24614a; background:#e7f3ea; }
.records ul { list-style:none; padding:0; margin:0; }
.records li { display:grid; gap:5px; padding:9px 0; border-top:1px solid var(--work-line); overflow-wrap:anywhere; }
.record-name { display:flex; gap:8px; flex-wrap:wrap; }
.record-decisions { color:#4e675c; font-size:13px; }
.record-reason, .record-destination { margin:0; font-size:13px; }
.failure-text { color:#922f28; }
.passed-text { color:#21624d; }
.inspection-sheet { overflow:hidden; border:1px solid var(--work-line); border-top:3px solid #2c7160;
  border-radius:8px; background:#fff; }
.stamping-sheet .review-grid { grid-template-areas:'photo' 'receipt' 'review'; }
.photo-panel { grid-area:photo; }
.review-panel { grid-area:review; }
.review-panel, .records { border-top:1px solid var(--work-line); }
.stamping-sheet :deep(.sheet-receipt) { grid-area:receipt; margin:0; padding:10px 12px;
  border:0; border-top:1px solid var(--work-line); border-radius:0; }
.review-panel > p,.review-panel form > .muted,.photo-panel > .muted { margin:0 0 5px; font-size:13px; line-height:1.45; overflow-wrap:anywhere; }
.review-panel :deep(.batch-photo > p:not([role])) { color:#922f28; }
.draft-fields { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); column-gap:10px; }
.draft-fields > :is(.field,.variance) { grid-column:1 / -1; }
.draft-fields > .field:first-child { grid-template-columns:1fr minmax(82px,110px); align-items:center; }
.inline-reason textarea { resize:vertical; }
.records summary { display:list-item; cursor:pointer; line-height:44px; font-size:14px; font-weight:650; }
.inline-photo { margin:10px 0 0; }
.inline-photo img { max-height:min(52vh,390px); object-fit:contain; }
.inline-photo figcaption { margin-top:6px; color:#4e675c; overflow-wrap:anywhere; font-size:13px; }
.close-inline-photo { display:block; margin:0 0 7px auto; min-height:44px; padding:4px 9px;
  color:#145d52; background:#fff; border:1px solid var(--work-line); border-radius:6px; cursor:pointer; }
@media(max-width:689px) {
  .photo-panel { display:flex; align-items:center; flex-wrap:wrap; gap:6px; }
  .photo-panel h2,.photo-panel > .muted { margin:0; }
  .photo-panel .photos,.photo-panel > p { flex:1 1 60px; min-width:0; }
  .photo-slot { max-width:100%; overflow-wrap:anywhere; }
  .inline-photo { flex-basis:100%; margin:0; }
  .review-panel :deep(.batch-photo) { gap:4px; margin-bottom:6px; padding:6px; }
  .stamping-sheet :deep(.sheet-receipt) { padding:8px; }
}
@media(min-width:360px) and (max-width:689px) {
  .stamping-sheet .review-grid { grid-template-columns:minmax(100px, .68fr) minmax(0, 1.32fr);
    grid-template-areas:'photo receipt' 'review review'; }
  .stamping-sheet :deep(.sheet-receipt) { align-self:stretch; border-top:0; border-left:1px solid var(--work-line); }
  .stamping-sheet .review-grid:has(.inline-photo) { grid-template-areas:'photo photo' 'receipt receipt' 'review review'; }
  .stamping-sheet .review-grid:has(.inline-photo) :deep(.sheet-receipt) { border-top:1px solid var(--work-line); border-left:0; }
}
@media(min-width:690px) {
  .mould-shell .inspection-workbench { padding:22px 18px 36px; }
  .workbench-heading { display:flex; justify-content:space-between; align-items:center; }
  .review-grid { grid-template-columns:minmax(0, .7fr) minmax(0, 1.3fr); grid-template-areas:'photo review'; }
  .photo-panel, .review-panel, .order-summary { padding:10px; }
  .photo-thumb { width:78px; height:78px; }
  .review-panel { border-top:0; }
  .photo-panel { align-self:stretch; border-right:1px solid var(--work-line); }
  .stamping-sheet .review-grid { grid-template-areas:'photo receipt' 'photo review'; }
  .stamping-sheet :deep(.sheet-receipt) { border-top:0; }
  .stamping-sheet .review-panel { border-top:1px solid var(--work-line); }
}
.sheet-identity { display:contents }
@media(max-width:900px) {
  .sheet-identity { display:flex; gap:9px; padding:8px; align-items:center; border-bottom:1px solid var(--work-line) }
  .sheet-identity .order-summary { border:0; flex:1; min-width:0; grid-template-columns:repeat(2,minmax(0,1fr)); padding:0 }
  .order-summary div:first-child dd { font-size:18px; line-height:1.2 }
  .order-summary div:last-child { grid-area:1/2; text-align:right }
  .order-summary div:last-child dd { font-size:15px }
  .order-summary div:not(:first-child,:last-child) { display:flex; align-items:baseline; gap:5px }
  .order-summary dt { margin:0; flex-shrink:0; font-size:12px }
  .sheet-identity .packaging-summary div:nth-child(2) { grid-column:1/-1 }
  .stamping-sheet :deep(.sheet-receipt :is(input,select,button)) { min-height:44px }
}
@media(min-width:901px) {
  .inspection-workbench { font-size:14px }
  .inspection-workbench :is(.field input,.decision button,.save-review,.rejected-pieces button,.close-inline-photo) {
    min-height:var(--mes-control,34px); padding-block:5px; border-radius:5px; font-size:14px;
  }
  .inspection-workbench :deep(.batch-photo) { grid-template-columns:auto 1fr; align-items:center; padding:6px 8px; }
  .inspection-workbench :deep(.batch-photo > :not(h3,.batch-photo-actions)) { grid-column:1/-1 }
  .inspection-workbench :deep(.batch-photo button) { min-height:var(--mes-control,34px) }
  .records summary { line-height:36px }
  .records li { grid-template-columns:repeat(2,minmax(0,1fr)); align-items:baseline }
  .records li > :is(p,.record-decisions + .record-decisions) { grid-column:1/-1 }
}
</style>
