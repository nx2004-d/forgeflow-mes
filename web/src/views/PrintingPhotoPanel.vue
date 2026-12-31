<script setup>
import { computed, inject, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useImagePreview } from '../image-preview'
import { api } from '../api'
import { removeStaged, stageFileBatch, stagedFiles } from '../artwork-store'
import { operationJournal } from '../operations'
import { visibleArrivalsKey } from '../production-arrivals'
import { useSession } from '../session'
import { printingApi, printingStatus, printingTypes, taskLabel, printingCodes, sampleAssigned } from '../printing'
import PrintingMovementActions from '../components/PrintingMovementActions.vue'
import { uuidV4 } from '../uuid'
import PrintingPhotoCapture from './PrintingPhotoCapture.vue'
import PrintingTaskDetails from './PrintingTaskDetails.vue'

const props = defineProps({ order:{ type:Object, required:true },
  backLabel:String, assignment:Object, refreshKey:Number, receiptPending:Boolean, receiving:Boolean, receiptError:String })
const emit = defineEmits(['back','changed','receive','moved','reload'])

const session = useSession()
const user = session.user.userId
const scope = `printing-photo:${props.order.workorderId}`
const endpoint = `${printingApi}/orders/${props.order.workorderId}/photos`
const completionJournal = operationJournal(sessionStorage,user,`${scope}:complete`)
const title = ref(null), photoGrid = ref(null), capture = ref(null)
const photoSection = ref(null), reportSection = ref(null), quantityInput = ref(null)
const markViewed = inject(visibleArrivalsKey, null)
const loading = ref(true), restoring = ref(true), busy = ref(false)
const loadError = ref(''), restoreError = ref(''), uploadError = ref(''), notice = ref('')
const photos = ref([]), pending = ref([]), images = ref({})
const addOpen = ref(false), discardOpen = ref(false), explicitlyRejected = ref(false)
const viewer = ref(null), enlarged = ref(false)
const { url:viewerUrl, error:viewerError, downloading:viewerDownloading, open:openImage, close:closeImage, download:downloadImage } = useImagePreview()
const imageRequests = new Map()
const workflow = ref(null), workflowLoading = ref(true), workflowError = ref('')
const typeSaving = ref(false), typeError = ref(''), proposedType = ref(null)
const finishing = ref(false), completionError = ref(''), completionNotice = ref('')
const receiptTask = ref(null)
const pendingCompletion = ref(completionJournal.read()), selectedTaskIds = ref([]), quantity = ref('')
const blocked = computed(() => busy.value || restoring.value || Boolean(restoreError.value) || typeSaving.value || finishing.value || props.receiving)
const captureBlocked = computed(() => Boolean(pending.value.length || pendingCompletion.value || workflowError.value))
const waitReason = computed(() => {
  if (busy.value) return '正在处理照片，请稍候。'
  if (typeSaving.value) return '正在保存生产类型，请稍候。'
  if (finishing.value) return '正在报工，请等提交完成。'
  if (props.receiving) return '正在更新收料记录，请稍候。'
  if (restoring.value) return '正在读取待传照片，请稍候。'
  return restoreError.value ? '本地照片未读到，请点「重试读取待传照片」。' : ''
})
const captureReason = computed(() => {
  if (workflowLoading.value) return '正在读取报工明细，请稍候。'
  if (workflowError.value) return '明细未读到，请点「重试报工明细」。'
  if (pendingCompletion.value) return '上次报工待确认，请点「重试原报工」。'
  if (pending.value.length) return '还有 ' + pending.value.length + ' 张待传照片，请点「重试原照片」。'
  return ''
})
const movement = ref(null)
const editing = computed(() => movement.value?.editing || (blocked.value && !props.order.stageOnly) || addOpen.value || proposedType.value || quantity.value
  || pending.value.length || pendingCompletion.value)
defineExpose({ editing })
const productionType = computed(() => workflow.value?.productionType || null)
const tasks = computed(() => workflow.value?.tasks || [])
const photoSaveStatus = computed(() => {
  if (!notice.value || pendingCompletion.value || completionNotice.value) return ''
  if (workflowError.value) return '照片已保存，工序状态待刷新'
  return (workflow.value?.overallStatus || props.order.overallStatus) === 'DONE'
    ? '照片已保存' : '照片已保存，工序未完工'
})
const pendingTasks = computed(() => tasks.value.filter(task=>['READY','IN_PROGRESS','PARTIAL','EXCEPTION'].includes(task.status)))
const eligibleTasks = computed(() => productionType.value ? pendingTasks.value.filter(task =>
  task.type===productionType.value || task.id===workflow.value?.reclassifiableTaskId) : [])
const eligibleIds = computed(() => new Set(eligibleTasks.value.map(task => task.id)))
const selectedTasks = computed(() => eligibleTasks.value.filter(task => selectedTaskIds.value.includes(task.id)))
const finishesSelectedOnly = computed(() => selectedTasks.value.length>0 && !wouldCompleteOrder(selectedTasks.value))
const remainingTargets = computed(() => [...new Set(selectedTasks.value.filter(task => task.targetQty != null)
  .map(task => Number(task.targetQty)-Number(task.completedQty || 0)))])
const needsQuantity = computed(() => remainingTargets.value.some(remaining => remaining>0)
  || (productionType.value==='SAMPLE' && selectedTasks.value.some(task => !Number(task.completedQty))))
const showQuantity = computed(() => needsQuantity.value || selectedTasks.value.some(task => task.targetQty == null))
const hasPhotoEvidence = computed(() => Boolean(productionType.value && workflow.value?.hasSavedPhotos))
const reusingPhotoEvidence = computed(() => hasPhotoEvidence.value && !workflow.value.evidenceTypes.includes(productionType.value))
const hasPhotoDrafts = computed(() => Boolean(capture.value?.hasDrafts))
const currentStep = ref(props.order.printingStage || props.order.stageCode)
const stageBlock = ref('')
function updateStage(current, stages, reason) {
  currentStep.value = current?.workshopCodeSnapshot
  stageBlock.value = reason
  markViewed?.(row => String(props.order.workorderId) === row.workorderId && printingCodes.includes(row.stageCode)
    && stages.some(stage => String(stage.stageId) === row.stageId && stage.attemptNo === row.attemptNo
      && (stage.stageId === current?.stageId || stage.stageStatus === 'DONE')))
}
const needsDispatch = computed(() => props.assignment?.stageCode===printingCodes[0] && !sampleAssigned(props.assignment))
const unverifiedReceipt = computed(() => !props.assignment && currentStep.value===printingCodes[0])
const reportBlocked = computed(() => props.receiptPending || needsDispatch.value || unverifiedReceipt.value)
const samplesReported = computed(() => tasks.value.some(task => task.type==='SAMPLE' && task.status==='DONE')
  && !pendingTasks.value.some(task => task.type==='SAMPLE'))
const needsSamplePhoto = computed(() => !productionType.value || !hasPhotoEvidence.value && !hasPhotoDrafts.value)
const sampleHint = computed(() => {
  if (props.receiving || (!props.order.stageOnly && blocked.value)) return waitReason.value
  if (unverifiedReceipt.value && samplesReported.value) return '样品已报工。请去印刷经手人核对接收，未收到待办时请负责人查看交接进度。'
  if (unverifiedReceipt.value) return '还没核实本轮派送和收料，请刷新进度。仍无记录时，请印刷负责人核对派送。'
  if (needsDispatch.value) return Number(props.assignment.needsDispatch)
    ? '还没派送样品。请印刷负责人在「印刷待办」找到这张订单，点「选人派送」，再刷新。'
    : '本轮没有可报的样品任务。请印刷负责人核对派送人员和样品任务状态。'
  if (props.receiptPending) return '收到实物后，先核对流水号，再点「确认收料」。'
  if (!props.order.designNo) return '订单缺图号，请开单员补齐图号，再重新打开订单。'
  if (workflowLoading.value) return '正在核对本单报工记录…'
  if (workflowError.value) return '报工明细未读到，请在下方重试读取。'
  if (pendingCompletion.value) return '上次报工未确认，请点「重试原报工」，不用重新填写。'
  if (pending.value.length) return '还有 ' + pending.value.length + ' 张照片待确认，请先重试原照片。'
  if (!pendingTasks.value.some(task => task.type==='SAMPLE')) {
    return samplesReported.value
      ? '样品已报工。请刷新进度，若仍未转出，请印刷负责人核对本轮任务和交接审批。'
      : '缺少可报工的样品任务，请印刷负责人核对本轮派送和生产类型。'
  }
  if (productionType.value==='BULK') return '当前选择了大货。做样品时，请先切换到「样品」，再核对色号和件数。'
  if (needsSamplePhoto.value)
    return '核对流水号和色号，拍照或从相册选样品照片，再填实际完成件数。'
  if (!selectedTasks.value.length) return '在报工明细勾选这次做好的样品，核对色号和件数。'
  if (remainingTargets.value.length>1) return '各项剩余件数不同，请按色号分开报工。'
  const remaining = remainingTargets.value[0]
  if (remaining>0) return '每项还差 ' + remaining + ' 件。做齐后填实际件数，未做齐可返回列表用「批量报工」登记部分完成。'
  return '按实物填写本次每项完成件数，点完工后查看下一步。'
})
const sampleAction = computed(() => {
  if (currentStep.value!==printingCodes[0] || stageBlock.value || reportBlocked.value || props.order.stageOnly
    || !sampleAssigned(props.assignment) || !pendingTasks.value.some(task=>task.type==='SAMPLE')
    || workflowLoading.value || captureBlocked.value || productionType.value==='BULK') return ''
  if (needsSamplePhoto.value) return addOpen.value && productionType.value ? '' : '添加样品照片'
  return selectedTasks.value.length && showQuantity.value ? '填写完成件数' : '核对报工明细'
})
const readyToReport = computed(() => !reportBlocked.value && !blocked.value && !workflowLoading.value
  && !captureBlocked.value && selectedTasks.value.length>0
  && (hasPhotoDrafts.value ? capture.value.readyToSave : hasPhotoEvidence.value))
const reportReason = computed(() => {
  if (blocked.value) return waitReason.value
  if (needsDispatch.value && Number(props.assignment.needsDispatch)) return '样品尚未派送，请找印刷负责人。核实派送并确认收料后可以报工。'
  if (reportBlocked.value) return sampleHint.value
  if (captureReason.value) return captureReason.value
  if (hasPhotoDrafts.value) return capture.value.saveReason
  if (!hasPhotoEvidence.value) return '添加' + photoType(productionType.value) + '照片后可点完工。'
  return ''
})
const latestDate = computed(() => String(workflow.value?.latestPhotoAt || props.order.latestPhotoAt || '').match(/^\d{4}-\d{2}-\d{2}/)?.[0])
let observer, disposed = false, listRequest = 0, workflowRequest = 0

watch(eligibleTasks, eligible => {
  selectedTaskIds.value = eligible.length===1 ? [eligible[0].id] : selectedTaskIds.value.filter(id => eligibleIds.value.has(id))
})
watch([productionType,() => selectedTaskIds.value.join(',')], () => { quantity.value = '' })

function photoType(type) {
  return type === 'SAMPLE' ? '样品' : printingTypes[type] || type
}

function reportType(task) {
  return task.id===workflow.value?.reclassifiableTaskId && productionType.value ? productionType.value : task.type
}

function wouldCompleteOrder(selection) {
  const ids = new Set(selection.map(task=>task.id))
  return tasks.value.every(task=>['DONE','SKIPPED'].includes(task.status) || ids.has(task.id))
}

function setWorkflow(data) {
  if (!Array.isArray(data?.tasks) || !Array.isArray(data.evidenceTypes) || typeof data.hasSavedPhotos!=='boolean') {
    throw new Error('无法确认生产类型和报工明细')
  }
  workflow.value = data
  return data
}

async function loadWorkflow() {
  const request = ++workflowRequest
  workflowLoading.value = true
  workflowError.value = ''
  try {
    const { data } = await api(`${endpoint}/workflow`)
    if (!disposed && request===workflowRequest) return setWorkflow(data)
  } catch (error) {
    if (!disposed && request===workflowRequest) workflowError.value = error.message
  } finally { if (!disposed && request===workflowRequest) workflowLoading.value = false }
}

function refreshDetail() {
  emit('reload')
  if (props.order.stageOnly || hasPhotoDrafts.value || pending.value.length || pendingCompletion.value) return
  void loadWorkflow()
  void loadPhotos()
}

function requestType(type) {
  if (blocked.value || workflowLoading.value || captureBlocked.value || type===productionType.value) return
  typeError.value = ''
  if (productionType.value) proposedType.value = type
  else persistType(type)
}

async function persistType(type) {
  if (typeSaving.value || !type) return
  typeSaving.value = true
  typeError.value = ''
  try {
    const { data } = await api(`${endpoint}/workflow`,{
      method:'POST',body:{productionType:type,expectedProductionType:productionType.value}
    })
    if (!disposed) setWorkflow(data)
  } catch (error) {
    if (error.code===409 || error.uncertain) await loadWorkflow()
    if (!disposed && productionType.value!==type) typeError.value = error.message
  } finally {
    typeSaving.value = false
    proposedType.value = null
  }
}

async function finishSelected() {
  if (!readyToReport.value) return
  completionError.value = ''
  const photosToSave = hasPhotoDrafts.value ? capture.value.capturePayload() : null
  const amount = quantity.value === '' ? null : Number(quantity.value)
  if (remainingTargets.value.length>1) {
    completionError.value = '所选任务的剩余数量不同，请分开完成'
    return
  }
  if (amount !== null && (!Number.isSafeInteger(amount) || amount<1 || amount>1000000000)) {
    completionError.value = '请输入 1 至 10 亿的整数数量'
    return
  }
  if (needsQuantity.value && amount === null) {
    completionError.value = '请填写本次每项完成数量'
    return
  }
  if (remainingTargets.value.length && (amount ?? 0)!==remainingTargets.value[0]) {
    completionError.value = `每项本次完成数量应为 ${remainingTargets.value[0]}`
    return
  }
  const request = {
    productionType:productionType.value,items:selectedTasks.value.map(({id,version})=>({id,version})),
    ...(amount !== null ? {quantity:amount} : {})
  }
  const [firstTask] = selectedTasks.value
  if (firstTask.type!==request.productionType) request.previousProductionType = firstTask.type
  const completesOrder = !finishesSelectedOnly.value
  if (photosToSave && !await saveConfirmed(photosToSave)) return
  if (disposed) return
  if (photosToSave && (workflowError.value || productionType.value!==request.productionType || !hasPhotoEvidence.value)) {
    completionError.value = '照片已保存，请核对报工明细后再点完工。'
    return
  }
  if (completesOrder && !wouldCompleteOrder(request.items)) {
    completionError.value = '还有其他报工任务待完成，请重新核对。'
    return
  }
  try {
    pendingCompletion.value = completionJournal.prepare(`${endpoint}/complete`,request)
  } catch (error) {
    completionError.value = error.message
    return
  }
  await sendCompletion()
}

async function sendCompletion() {
  if (blocked.value || !pendingCompletion.value) return
  finishing.value = true
  completionError.value = ''
  completionNotice.value = ''
  try {
    const { data } = await completionJournal.send(api, result => {
      if (!Number.isSafeInteger(result.data?.count) || typeof result.data?.overallStatus !== 'string') {
        throw new Error('报工结果尚未确认，请重试原报工')
      }
    })
    if (disposed) return
    const fresh = await loadWorkflow()
    if (disposed) return
    completionNotice.value = `已收到完工回执，已完成 ${data.count} 项报工`
    selectedTaskIds.value = eligibleTasks.value.length===1 ? [eligibleTasks.value[0].id] : []
    emit('changed', {latestPhotoAt:fresh?.latestPhotoAt ?? workflow.value?.latestPhotoAt,
      overallStatus:fresh?.overallStatus ?? data.overallStatus, reported:true})
    if (props.assignment) title.value?.scrollIntoView({block:'start'})
  } catch (error) {
    completionError.value = error.message
    if (error.code===409) await loadWorkflow()
  } finally {
    pendingCompletion.value = completionJournal.read()
    finishing.value = false
  }
}

function imageFor(photoId) {
  if (images.value[photoId]) return Promise.resolve(images.value[photoId])
  if (imageRequests.has(photoId)) return imageRequests.get(photoId)
  const request = api(`${endpoint}/${photoId}`,{ query:{thumbnail:true}, responseType:'blob' }).then(blob => {
    if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('图片无法预览')
    if (disposed) return ''
    const url = URL.createObjectURL(blob)
    images.value = { ...images.value, [photoId]:url }
    return url
  }).finally(() => imageRequests.delete(photoId))
  imageRequests.set(photoId,request)
  return request
}

function observePhotos() {
  observer?.disconnect()
  const tiles = photoGrid.value?.querySelectorAll('[data-photo-id]') || []
  if (typeof IntersectionObserver === 'undefined') {
    for (const tile of Array.from(tiles).slice(0,6)) imageFor(tile.dataset.photoId).catch(() => {})
    return
  }
  observer = new IntersectionObserver(entries => {
    for (const entry of entries) {
      if (!entry.isIntersecting) continue
      observer.unobserve(entry.target)
      imageFor(entry.target.dataset.photoId).catch(() => {})
    }
  },{ rootMargin:'80px' })
  for (const tile of tiles) observer.observe(tile)
}

async function loadPhotos() {
  const request = ++listRequest
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await api(endpoint)
    if (disposed || request !== listRequest) return
    photos.value = Array.isArray(data) ? data : []
  } catch (error) {
    if (!disposed && request === listRequest) loadError.value = error.message
  } finally {
    if (!disposed && request === listRequest) {
      loading.value = false
      await nextTick()
      if (!disposed) observePhotos()
    }
  }
}

async function restorePending() {
  restoring.value = true
  restoreError.value = ''
  try { pending.value = await stagedFiles(user,scope) }
  catch { restoreError.value = '无法读取本地待传照片，请重试读取' }
  finally { restoring.value = false }
}

function openAdd() {
  if (blocked.value || workflowLoading.value) return
  uploadError.value = ''
  typeError.value = ''
  notice.value = ''
  addOpen.value = true
}

async function nextSampleAction() {
  if (blocked.value || !sampleAction.value) return
  if (!productionType.value) await persistType('SAMPLE')
  if (disposed || productionType.value!=='SAMPLE') return
  if (!hasPhotoEvidence.value && !hasPhotoDrafts.value) {
    openAdd()
    await nextTick()
    photoSection.value?.scrollIntoView({block:'start'})
    return
  }
  reportSection.value?.scrollIntoView({block:'center'})
  quantityInput.value?.focus({preventScroll:true})
}

async function savePhotos(payload) {
  if (!await saveConfirmed(payload) || !props.assignment || disposed) return
  addOpen.value = false
  await nextTick()
  if (currentStep.value===printingCodes[0] && !reportBlocked.value)
    reportSection.value?.scrollIntoView({block:'nearest'})
}

async function uploadStaged() {
  let saved = 0, linkedHere = 0
  explicitlyRejected.value = false
  for (const record of [...pending.value]) {
    if (disposed) break
    const form = new FormData()
    form.append('operationId',record.operationId)
    form.append('designNo',record.designNo)
    form.append('remark',record.caption)
    if (record.productionType) {
      form.append('productionType',record.productionType)
      form.append('designMode',record.designMode)
      form.append('targetOrderIds',record.targetOrderIds)
      form.append('captureBatchId',record.captureBatchId)
    }
    form.append('file',record.file,record.file.name)
    try {
      const { data } = await api(endpoint,{ method:'POST',body:form,timeoutMs:90000 })
      if (data?.photoSaved !== true || data.progressApplied !== false) throw new Error('照片保存结果尚未确认')
      await removeStaged(record)
      pending.value = pending.value.filter(item => item.key !== record.key)
      saved++
      if (!record.targetOrderIds || record.targetOrderIds.split(',').includes(String(props.order.workorderId))) {
        linkedHere++
      }
    } catch (error) {
      explicitlyRejected.value = [400,403,404,409,413,415].includes(error.code) && !error.uncertain
      uploadError.value = error.message
      break
    }
  }
  if (saved && !disposed) {
    notice.value = linkedHere===saved ? `${props.assignment ? '本次' : ''}已上传 ${saved} 张照片` : `已保存 ${saved} 张照片，本订单关联 ${linkedHere} 张`
    const [,fresh] = await Promise.all([loadPhotos(),loadWorkflow()])
    if (!disposed && linkedHere) emit('changed', {latestPhotoAt:fresh?.latestPhotoAt,
      overallStatus:fresh?.overallStatus})
  }
  return saved>0 && !pending.value.length
}

async function saveConfirmed({ productionType, remark, files }) {
  if (!files.length || blocked.value || captureBlocked.value || productionType!==workflow.value?.productionType) return
  const captureBatchId = uuidV4()
  const targetOrderIds = String(props.order.workorderId)
  uploadError.value = ''
  notice.value = ''
  busy.value = true
  try {
    const staged = await stageFileBatch(user,scope,files.map((file,position) => ({
      file, caption:remark, metadata:{ designNo:props.order.designNo, productionType, designMode:'SINGLE', targetOrderIds, captureBatchId, position }
    })))
    if (disposed) return
    pending.value = staged
    capture.value?.clearDrafts()
    return await uploadStaged()
  } catch {
    uploadError.value = '本地暂存失败，照片仍在此处，请重试保存照片。'
  } finally { busy.value = false }
}

async function retry() {
  if (blocked.value || !pending.value.length) return
  busy.value = true
  uploadError.value = ''
  notice.value = ''
  try { await uploadStaged() }
  finally { busy.value = false }
}

async function discardRejected() {
  const first = pending.value[0]
  if (!first || blocked.value || !explicitlyRejected.value) return
  busy.value = true
  try {
    await removeStaged(first)
    pending.value = pending.value.filter(item => item.key !== first.key)
    discardOpen.value = false
    explicitlyRejected.value = false
    uploadError.value = ''
  } catch { uploadError.value = '无法移除这张本地照片，请重试' }
  finally { busy.value = false }
}

function viewPhoto(photo) {
  viewer.value = photo
  enlarged.value = false
  return openImage(`${endpoint}/${photo.id}`, { filename:photo.originalName || '印刷照片', originalOnly:true })
}

function closeViewer() {
  viewer.value = null
  closeImage()
}

function startPhotoPanel() {
  if (props.order.stageOnly) return
  void loadPhotos()
  void restorePending()
  void loadWorkflow()
}
watch(() => props.order.stageOnly, startPhotoPanel)
onMounted(() => {
  title.value?.focus()
  startPhotoPanel()
})
onBeforeUnmount(() => {
  disposed = true
  observer?.disconnect()
  for (const url of Object.values(images.value)) URL.revokeObjectURL(url)
})
</script>

<template>
  <section class="mould-workspace printing-photo-workspace" aria-label="印刷订单详情">
    <div class="page detail-page">
      <div class="detail-actions">
        <button type="button" class="button ghost" :disabled="busy || typeSaving || finishing || receiving"
          @click="emit('back')">‹ {{ backLabel || '返回订单' }}</button>
        <button type="button" class="button ghost" :disabled="blocked && !order.stageOnly || receiving"
          @click="refreshDetail">刷新进度</button>
        <small v-if="busy || typeSaving || finishing || receiving || (blocked && !order.stageOnly)" class="action-reason action-reason--row" role="status">{{ waitReason }}</small>
      </div>
      <article class="printing-sheet">
        <header class="detail-head sheet-header">
          <div class="detail-order">
            <h1 ref="title" class="page-title" tabindex="-1">{{ order.designNo || order.orderNo || '印刷订单' }}</h1>
            <span v-if="order.serialNo" class="serial">#{{ order.serialNo }}</span>
          </div>
          <span class="row-status detail-status">
            {{ (assignment || order).personName ? '派送给 ' + (assignment || order).personName : '派送待确认' }}
            <time v-if="latestDate" :datetime="latestDate"> · {{ latestDate }}</time>
          </span>
        </header>
        <PrintingMovementActions ref="movement" :order-id="order.workorderId" :refresh-key="refreshKey" :assignment="assignment"
          :stage-code="currentStep" :sample-hint="sampleHint" :busy="blocked && !order.stageOnly"
          :busy-reason="waitReason"
          @stage="updateStage" @changed="emit('moved')" />
        <button v-if="sampleAction" class="button primary sample-next" type="button" :disabled="blocked"
          @click="nextSampleAction">{{ sampleAction }}</button>
        <small v-if="sampleAction && blocked" class="action-reason sheet-message" role="status">{{ waitReason }}</small>
        <div v-if="receiptPending || receiptError" class="sheet-receive">
          <p v-if="receiptError" class="notice error" role="alert">{{ receiptError }}
            <button type="button" class="button ghost" @click="emit('reload')">刷新待办</button>
          </p>
          <button v-if="receiptPending" class="button primary" type="button" :disabled="receiving" @click="emit('receive')">
            {{ receiving ? '正在确认…' : '确认收料' }}
          </button>
          <small v-if="receiptPending && receiving" class="action-reason" role="status">正在更新收料记录，请稍候。</small>
        </div>
        <router-link v-if="needsDispatch && Number(assignment.needsDispatch) && session.can('mes:printing:manage')"
          class="button primary dispatch-link" :to="{name:'printing',query:{arrivalKind:'PRINTING_DISPATCH',arrivals:order.serialNo || order.workorderId}}">去派送样品</router-link>
        <template v-if="!order.stageOnly">
        <fieldset v-if="workflow" class="sheet-types" :disabled="blocked || workflowLoading || captureBlocked">
          <legend>{{ !productionType && pendingTasks.length && !receiptPending ? '先选样品或大货，再添加照片' : '生产类型' }}</legend>
          <button v-for="type in ['SAMPLE','BULK']" :key="type" class="button ghost" type="button"
            :aria-pressed="productionType === type" @click="requestType(type)">{{ photoType(type) }}</button>
            <small v-if="blocked || workflowLoading || captureBlocked" class="action-reason action-reason--row" role="status">{{ waitReason || captureReason }}</small>
        </fieldset>
        <p v-if="typeError" class="sheet-message notice error" role="alert">{{ typeError }}</p>

        <section ref="photoSection" class="photo-section" aria-labelledby="printing-photo-heading">
          <header class="photo-heading">
            <div>
              <h2 id="printing-photo-heading">印刷照片</h2>
              <p class="muted">已上传 {{ photos.length }} 张</p>
            </div>
            <button v-if="!addOpen" class="button ghost" type="button" :disabled="blocked || workflowLoading"
              @click="openAdd">＋ 添加照片</button>
          </header>
          <small v-if="!addOpen && (blocked || workflowLoading)" class="action-reason" role="status">{{ waitReason || captureReason }}</small>
          <p v-if="loadError" class="notice error" role="alert">
            {{ loadError }} <button class="button ghost" type="button" :disabled="loading" @click="loadPhotos">重试读取</button>
            <small v-if="loading" class="action-reason" role="status">正在读取照片，请稍候。</small>
          </p>
          <p v-if="restoreError" class="notice error" role="alert">
            {{ restoreError }} <button class="button ghost" type="button" :disabled="restoring" @click="restorePending">重试读取待传照片</button>
            <small v-if="restoring" class="action-reason" role="status">正在读取待传照片，请稍候。</small>
          </p>
          <p v-if="loading && !photos.length" class="muted" role="status">正在读取照片…</p>
          <p v-else-if="!loadError && !photos.length" class="muted">暂无印刷照片</p>
          <ul v-if="photos.length" ref="photoGrid" class="photo-grid">
            <li v-for="(photo,index) in photos" :key="photo.id" class="photo-item">
              <button type="button" class="photo-tile" :data-photo-id="photo.id" :aria-expanded="viewer?.id === photo.id"
                :aria-label="'预览第 ' + (index + 1) + ' 张印刷照片'" @click="viewPhoto(photo)">
                <img v-if="images[photo.id]" :src="images[photo.id]" alt="" decoding="async">
                <span v-else class="tile-placeholder">查看照片</span>
              </button>
              <div v-if="photo.productionType" class="photo-badges">
                <span>{{ photoType(photo.productionType) }}</span>
                <span v-if="photo.backupStatus==='VERIFIED'">已备份</span>
              </div>
              <p v-if="photo.remark" class="photo-remark muted">{{ photo.remark }}</p>
            </li>
          </ul>
          <section v-if="viewer" class="inline-viewer" aria-label="印刷照片预览">
            <div class="viewer-actions">
              <button v-if="viewerUrl" class="button ghost" type="button" @click="enlarged = !enlarged">{{ enlarged ? '缩小' : '放大' }}</button>
              <button v-if="viewerUrl" class="button ghost" type="button" :disabled="viewerDownloading" @click="downloadImage">下载原图</button>
              <button class="button ghost" type="button" @click="closeViewer">收起预览</button>
              <small v-if="viewerUrl && viewerDownloading" class="action-reason action-reason--row" role="status">正在下载原图，请稍候。</small>
            </div>
            <p v-if="viewerError" class="notice error" role="alert">
              {{ viewerError }} <button class="button ghost" type="button" @click="viewPhoto(viewer)">重试预览</button>
            </p>
            <p v-else-if="!viewerUrl" class="muted" role="status">正在读取图片…</p>
            <div v-if="viewerUrl" class="viewer-image">
              <img :class="{ enlarged }" :src="viewerUrl" :alt="viewer.originalName || '印刷照片'">
            </div>
            <div v-if="viewer.productionType" class="photo-badges">
              <span>{{ photoType(viewer.productionType) }}</span>
              <span v-if="viewer.backupStatus==='VERIFIED'">已备份</span>
            </div>
            <p v-if="viewer.recognizedDesignNos?.length" class="photo-remark muted">识别到 {{ viewer.recognizedDesignNos.join(' / ') }}</p>
            <ul v-if="viewer.targetOrders?.length" class="photo-targets">
              <li v-for="target in viewer.targetOrders" :key="target.workorderId">
                {{ target.designNo }}<template v-if="target.serialNo"> · #{{ target.serialNo }}</template>
              </li>
            </ul>
            <p v-if="viewer.remark" class="photo-remark muted">{{ viewer.remark }}</p>
          </section>
          <PrintingPhotoCapture v-if="addOpen" ref="capture" :saving="busy" :finishing="finishing"
            :save-error="uploadError" :capture-blocked="captureBlocked" :production-type="productionType"
            :blocked-reason="waitReason || captureReason"
            :type-saving="typeSaving || workflowLoading" @close="addOpen=false" @confirm="savePhotos" />
          <p v-if="busy" class="notice" role="status">正在处理照片，剩余 {{ pending.length }} 张…</p>
          <div v-else-if="notice" class="notice success" role="status">
            <p v-if="photoSaveStatus">{{ photoSaveStatus }}</p>
            <p>{{ notice }}</p>
          </div>
          <div v-if="pending.length && !busy" class="notice pending-notice" role="status">
            <span>{{ pending.length }} 张照片等待上传确认</span>
            <button class="button ghost" type="button" :disabled="blocked" @click="retry">重试原照片</button>
            <button v-if="explicitlyRejected" class="button ghost" type="button" @click="discardOpen = true">移除被拒照片</button>
            <small v-if="blocked" class="action-reason action-reason--row" role="status">{{ waitReason }}</small>
          </div>
          <p v-if="!addOpen && uploadError" class="notice error" role="alert">{{ uploadError }}</p>
        </section>

        <section ref="reportSection" class="photo-section reporting-section" aria-labelledby="printing-photo-report-heading">
          <div class="photo-heading">
            <h2 id="printing-photo-report-heading">报工明细</h2>
          </div>
          <p v-if="workflowLoading" class="muted" role="status">正在读取报工明细…</p>
          <p v-else-if="workflowError" class="notice error" role="alert">
            {{ workflowError }} <button type="button" class="button ghost" @click="loadWorkflow">重试报工明细</button>
          </p>
          <template v-else>
            <p v-if="!tasks.length" class="muted">暂无报工任务</p>
            <ul v-else class="photo-report-tasks">
              <li v-for="task in tasks" :key="task.id" class="photo-report-task">
                <label>
                  <input v-if="eligibleIds.has(task.id)" v-model="selectedTaskIds" type="checkbox" :value="task.id"
                    :aria-label="taskLabel({...task,type:reportType(task)})" :disabled="blocked || !!pendingCompletion">
                  <span>{{ photoType(reportType(task)) }}<template v-if="task.color || task.colorRaw"> · {{ task.color || task.colorRaw }}</template></span>
                </label>
                <span>{{ printingStatus(task.status) }}
                  <template v-if="task.targetQty != null"> · {{ task.completedQty || 0 }}/{{ task.targetQty }}</template>
                  <template v-else-if="task.completedQty"> · {{ task.completedQty }} 件</template>
                  <button v-if="task.status === 'DONE'" type="button" class="button ghost" @click="receiptTask=task">查看报工回执</button>
                </span>
              </li>
              <li v-if="eligibleTasks.length && (blocked || pendingCompletion)" class="action-reason">{{ waitReason || captureReason }}</li>
            </ul>
            <small v-if="reportBlocked && !samplesReported && !selectedTasks.length" class="action-reason" role="status">核实派送并确认收料后可以报工。</small>
            <small v-else-if="eligibleTasks.length && !selectedTasks.length && !pendingCompletion && !blocked" class="action-reason" role="status">
              {{ captureReason || '请先勾选本次完工的任务。' }}
            </small>
            <p v-if="eligibleTasks.length && reusingPhotoEvidence" class="muted">已上传的照片仍可用于本订单报工。</p>
            <p v-if="finishesSelectedOnly" class="muted">还有其他报工任务待完成。</p>
          </template>
          <form v-if="selectedTasks.length && !pendingCompletion" class="photo-report-form" novalidate @submit.prevent="finishSelected">
            <label v-if="showQuantity" class="photo-report-quantity">
              本次每项完成数量
              <input ref="quantityInput" v-model="quantity" type="number" inputmode="numeric" min="1" max="1000000000" step="1"
                :required="needsQuantity" :disabled="blocked || reportBlocked" @input="completionError = ''">
            </label>
            <button class="button primary report-submit" type="submit" :disabled="!readyToReport">
              {{ finishing ? '正在报工…' : finishesSelectedOnly ? '所选任务完工' : '完工' }}
            </button>
            <small v-if="!readyToReport" class="action-reason" role="status">{{ reportReason }}</small>
          </form>
          <button v-if="pendingCompletion" class="button primary report-submit" type="button"
            :disabled="blocked" @click="sendCompletion">{{ finishing ? '正在报工…' : '重试原报工' }}</button>
          <small v-if="pendingCompletion" class="action-reason" role="status">{{ waitReason || '上次报工待确认，请点「重试原报工」。' }}</small>
          <p v-if="completionError" class="notice error" role="alert">{{ completionError }}</p>
          <p v-if="completionNotice" class="notice success" role="status">{{ completionNotice }}</p>
        </section>
        </template>
        <slot name="handoff" />
      </article>
    </div>

    <PrintingTaskDetails :task="receiptTask" mode="history" receipt @close="receiptTask=null" />

    <el-dialog :model-value="!!proposedType" title="更改生产类型" width="min(440px, calc(100% - 24px))" append-to-body
      :show-close="!typeSaving" :close-on-click-modal="false" :close-on-press-escape="!typeSaving"
      @update:model-value="value => { if (!value) proposedType = null }">
      <p>将本订单生产类型从 {{ photoType(productionType) }} 更改为 {{ photoType(proposedType) }}？</p>
      <p v-if="workflow?.reclassifiableTaskId" class="muted">点击完工时按{{ photoType(proposedType) }}报工。</p>
      <p v-if="workflow?.hasSavedPhotos" class="muted">已上传的照片仍可用于本订单报工。</p>
      <template #footer>
        <button class="button ghost" type="button" :disabled="typeSaving" @click="proposedType = null">取消</button>
        <button class="button primary" type="button" :disabled="typeSaving" @click="persistType(proposedType)">确认更改</button>
        <small v-if="typeSaving" class="action-reason" role="status">正在保存生产类型，请稍候。</small>
      </template>
    </el-dialog>

    <el-dialog v-model="discardOpen" title="移除本地待传照片" width="min(440px, calc(100% - 24px))" append-to-body>
      <p class="muted">{{ pending[0]?.file?.name }}</p>
      <template #footer>
        <button class="button ghost" type="button" :disabled="busy" @click="discardOpen = false">取消</button>
        <button class="button danger" type="button" :disabled="busy" @click="discardRejected">确认移除</button>
        <small v-if="busy" class="action-reason" role="status">正在处理照片，请等处理完成。</small>
      </template>
    </el-dialog>


  </section>
</template>

<style scoped src="./mould-workspace.css"></style>
<style scoped>
.printing-photo-workspace { min-height:calc(100dvh - 58px); }
.printing-photo-workspace .detail-page { padding:14px 12px 24px; }
.detail-actions { display:flex; flex-wrap:wrap; justify-content:space-between; gap:8px; margin-bottom:12px; }
.printing-sheet { border:1px solid var(--line); border-top:3px solid #2c7160; border-radius:8px; background:var(--white); }
.sheet-header { align-items:start; gap:8px; margin:0; padding:12px; border:0; }
.sheet-header .detail-order { min-width:0; }
.sheet-header .page-title { font-size:clamp(18px,4.6vw,24px); overflow-wrap:anywhere; }
.detail-head .row-status { flex:none; max-width:43%; overflow-wrap:anywhere; }
.photo-section, .sheet-receive { padding:12px; border-top:1px solid var(--line); }
.sample-next { margin:0 12px 8px; width:calc(100% - 24px); }
.sheet-receive .primary { width:100%; }
.dispatch-link { margin:8px 12px; text-decoration:none; }
.sheet-types { display:flex; gap:8px; flex-wrap:wrap; min-width:0; margin:0 12px 10px; padding:0; border:0; }
.sheet-types legend { margin-bottom:4px; font-size:13px; font-weight:650; }
.sheet-types button { min-width:80px; }
.sheet-types button[aria-pressed="true"] { color:#104937; background:#e7f1e9; border-color:#347555; }
.sheet-message { margin-inline:12px; }
.photo-heading { display:flex; align-items:center; justify-content:space-between; gap:8px; margin-block-end:12px; }
.photo-heading h2 { font-size:18px; margin-bottom:2px; }
.photo-report-tasks { margin:0; padding:0; list-style:none; }
.photo-report-task { display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:6px; }
.photo-report-task { padding:3px 0; font-size:13px; border-bottom:1px solid var(--line); }
.photo-report-task label { display:inline-flex; align-items:center; gap:6px; min-height:36px; overflow-wrap:anywhere; }
.photo-report-task input { accent-color:#16543c; }
.photo-report-form { display:grid; gap:8px; margin-top:10px; }
.photo-report-quantity { display:grid; grid-template-columns:1fr minmax(82px, 110px); align-items:center; gap:8px; font-size:13px; }
.photo-report-quantity input { min-width:0; min-height:44px; padding:4px 8px; border:1px solid var(--line); border-radius:6px; font:inherit; font-size:16px; }
.report-submit { width:100%; min-height:44px; }
.inline-viewer { margin-top:10px; }
.viewer-actions { display:flex; flex-wrap:wrap; justify-content:flex-end; gap:6px; margin-bottom:7px; }
.photo-remark { margin-top:4px; overflow-wrap:anywhere; }
.pending-notice { display:flex; align-items:center; gap:6px; flex-wrap:wrap; }
.photo-badges { display:flex; flex-wrap:wrap; gap:3px; margin-top:5px; }
.photo-badges span { padding:2px 4px; background:#e7f1e9; color:#103e2e; border-radius:5px; font-size:11px; }
.photo-targets { display:flex; flex-wrap:wrap; gap:3px 12px; margin:5px 0; padding:0; list-style:none; font-size:13px; overflow-wrap:anywhere; }
.viewer-image { max-height:65vh; overflow:auto; background:#f3f6f3; border-radius:8px; }
.viewer-image img { display:block; margin:auto; max-width:100%; max-height:65vh; object-fit:contain; }
.viewer-image img.enlarged { width:170%; max-width:none; max-height:none; }
@media(min-width:560px){.printing-photo-workspace .detail-page{padding-inline:24px}}
</style>
