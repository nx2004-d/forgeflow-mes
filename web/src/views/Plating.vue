<script setup>
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import ScanSearchField from '../components/ScanSearchField.vue'
import PlatingMobile from './PlatingMobile.vue'
import PlatingArtwork from '../components/PlatingArtwork.vue'
import { platingEntry, reviewPlating, saveEntry } from '../plating-review'
import '../styles/plating-focus.css'
import { platingMobileEnabled, platingMobileHomeEnabled } from '../feature-flags'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useImagePreview } from '../image-preview'
import ImageGallery from '../components/ImageGallery.vue'
import {scopedGallerySource,focusGalleryRow} from '../order-gallery'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { readQrPayload } from '../mould-intake'
import { operationJournal } from '../operations'
import { batchKindLabel, cleanRows, dateText, eventText, handoffStatus, number, qty, unassignedReceiptHint, withReturnTotals } from '../plating-records'
import { createSourceRequestGate, defaultPlatingColor, findSourceRow, initialSourceSelection, outboundBatchText, sourceLineValid, sourceOptionLabel, syncSourceSelection } from '../plating-sources'
import { isArrivalLane, platingScanFields, platingScanFromQr, scanLane } from '../plating-scan'
import { isSupportedProgressImage } from '../progress-image-upload'
import { arrivalSerials, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'
import { uuidV4 } from '../uuid'
import { useSession } from '../session'
import ArrivalSelection from '../components/ArrivalSelection.vue'
import PhotoCropDialog from '../components/PhotoCropDialog.vue'
import CoatingBatch from '../components/CoatingBatch.vue'
import CoatingUnmatched from '../components/CoatingUnmatched.vue'
import PlatingTasks from '../components/PlatingTasks.vue'

const endpoint = '/mes/plating'
const session = useSession()
const route = useRoute()
const router = useRouter()
const canPlatingWork = computed(() => session.can('mes:plating:work','mes:plating:manage'))
const canReviewProof = computed(() => session.can('mes:plating:manage','mes:coating:review'))
const mobileProof = computed(() => platingMobileEnabled && canPlatingWork.value && canReviewProof.value && route.query.lane === 'COAT_PROOF')
const mobileWorkbench = computed(() => route.query.resumeCheck !== undefined ||
  (platingMobileEnabled && canPlatingWork.value && (platingMobileHomeEnabled || route.query.workbench === 'mobile' || route.query.lane === 'HANDOFF')
    && !mobileProof.value && !['HANDOFF_REVIEW','SHORTAGE','SCAN_REVIEW','EXCEPTION'].includes(route.query.lane)))
const canReceive = computed(() => session.can('badge:flow:receive'))
const canApproveMakeup = computed(() => session.can('mes:coating:reconcile'))
const approverOnly = computed(() => canApproveMakeup.value && !canPlatingWork.value && !canReceive.value)
const proofOnly = computed(() => canReviewProof.value && !canPlatingWork.value && !canReceive.value && !canApproveMakeup.value)
const receiverOnly = computed(() => !canPlatingWork.value && canReceive.value)
const canManage = computed(() => session.can('mes:plating:manage'))
const stages = [['BEFORE','电镀前'], ['AFTER','电镀后']]
const mainLanes = [['RETURN','待回货'], ['INSPECTION','待质检'], ['HANDOFF','待交接']]
const extraLanes = [
  ['EXCEPTION','异常待处理'], ['HANDOFF_REVIEW','交接待核对'],
  ['SCAN_REVIEW','批次待核对'], ['SHORTAGE','首次未回处理'], ['CORRECTION','更正确认']
]
function reviewLine(query) {
  const field = {HANDOFF_REVIEW:'handoffLineId',SHORTAGE:'dispatchLineId',EXCEPTION:'inspectionId'}[query.lane]
  if (typeof field !== 'string') return null
  if (query[field] === undefined && query.stage === undefined) return null
  const stage = query.stage === 'FORGEFLOW-N008' ? 'BEFORE' : query.stage === 'FORGEFLOW-N009' ? 'AFTER' : ''
  return { lane:query.lane, field, id:query[field], stage, serial:query.serialNo }
}
const focusedLine = computed(() => reviewLine(route.query))
const initialScan = platingScanFields(route.query)
const stageKey = ref(initialScan?.stageKey || 'BEFORE')
const scopeReady = ref(false), scopeLoading = ref(false), scopeError = ref('')
const grantedStageKeys = ref([])
const grantedStages = computed(() => stages.filter(([key]) => grantedStageKeys.value.includes(key)))
const canViewQueues = computed(() => scopeReady.value && (canReceive.value || canApproveMakeup.value || canReviewProof.value || grantedStages.value.length > 0))
const initialLane = mainLanes.find(([key]) => key === initialScan?.lane && (key !== 'INSPECTION' || canManage.value))?.[0]
const requestedLane = scanLane(route.query.lane)
const supportsTasks = computed(() => (canPlatingWork.value && grantedStages.value.length > 0) || canReceive.value)
const tasksMode = ref(!hasRouteOperation(route.query))
const proofUnavailable = computed(() => tasksMode.value && stageKey.value === 'AFTER'
  && grantedStageKeys.value.includes('AFTER') && !canReviewProof.value)
const showTasks = computed(() => supportsTasks.value && tasksMode.value && !proofUnavailable.value)
const tasks = ref(null), taskSearch = ref('')
const lane = ref(requestedLane === 'EXCEPTION_RECEIPT' && canReceive.value
  || requestedLane === 'MAKEUP_REVIEW' && canApproveMakeup.value
  || requestedLane === 'COAT_PROOF' && canReviewProof.value
  ? requestedLane : approverOnly.value ? 'MAKEUP_REVIEW' : proofOnly.value ? 'COAT_PROOF'
    : receiverOnly.value ? 'HANDOFF' : initialLane || 'RETURN')
const coatingLane = computed(() => isArrivalLane(lane.value))
const makeupLane = computed(() => lane.value === 'MAKEUP_REVIEW')
const proofLane = computed(() => lane.value === 'COAT_PROOF')
const coatingLot = ref(null), coatingBusy = ref(false)
const arrivalHandoff = ref(null)
let coatingDetailSeq = 0
const search = ref('')
const rows = ref([]), total = ref(0), page = ref(1), pageSize = ref(20)
const loading = ref(false), error = ref(''), notice = ref('')
const supplierBalances = ref([])
const selectedOrders = ref(new Map())
const dialog = ref(''), target = ref(null), detail = ref(null)
const posting = ref(false), dialogError = ref('')
const proofUrls = ref({}), proofBusy = ref(false), selectedProof = ref(null)
const artworkGallery=ref(null), galleryGroup=ref(null)
const { url:proofUrl, error:proofPreviewError, loading:proofLoading, downloading:proofDownloading, open:openProof, close:closeProof, download:downloadProof } = useImagePreview()
const proofNotice = ref(''), proofError = ref('')
const uploadInput = ref(null), photoCamera = ref(null), photoReturnId = ref(null)
const photoDraft = ref(null), proofReviewOpen = ref(false), proofCropIndex = ref(null)
const pendingPhotoUpload = ref(null)
const proofCropFile = computed(() => photoDraft.value?.files[proofCropIndex.value] || null)
const savingReason = computed(() => proofBusy.value ? '正在上传电镀照片，请稍候。' : posting.value ? '正在提交电镀记录，请稍候。' : '')
const photoReason = computed(() => !canManage.value ? '请由有电镀管理权限的人员上传照片。'
  : savingReason.value || (pendingPhotoUpload.value ? '上次照片结果待确认，请先重试原照片上传。' : ''))
const canChoosePhoto = computed(() => !photoReason.value)
const submission = operationJournal(sessionStorage, session.user?.userId || session.user?.userName || 'operator', 'plating-submission')
const pendingAction = ref(submission.read())
const canRetryHere = computed(() => {
  if (!focusedLine.value) return true
  const row = rows.value[0], request = pendingAction.value
  if (!row || !request) return false
  if (focusedLine.value.lane === 'EXCEPTION')
    return request.url === stagePath('/inspections/' + row.inspectionId + '/exception-decision')
  return focusedLine.value.lane === 'HANDOFF_REVIEW'
    ? request.url === stagePath('/handoff-lines/' + row.handoffLineId + '/review')
    : request.url === stagePath('/dispatches/' + row.dispatchId + '/shortage-resolution')
      && String(request.body.dispatchLineId) === String(row.dispatchLineId)
})
const submissionReason = computed(() => posting.value ? '正在提交电镀记录，请稍候。'
  : pendingAction.value && !canRetryHere.value ? '这条明细不能重试其他批次的提交，请按页首提示核对原记录。'
  : pendingAction.value ? '上次提交结果待确认，请先在页首重试原提交。' : '')
const coatingReason = computed(() => coatingBusy.value ? '正在读取镀层批次，请稍候。' : '')
const recoveryError = ref('')
const receiverStageTotals = ref({ BEFORE:0, AFTER:0 })
const pendingApprovalCount = ref(null)
const form = reactive({ supplierName:'', targetType:'', nextStageId:'', nextReceiverId:'', sentAt:localNow(), expectedReturnAt:'', receivedAt:localNow(), inspectedAt:localNow(), handoffAt:localNow(), lines:[], quantity:'', resolutionType:'REMAKE', confirmedNoMoreSupply:false, reason:'', recordType:'', recordId:'', field:'', newValue:'' })
const handoffReceivers = computed(() => {
  const lines = form.lines.filter(line => number(line.quantity) > 0)
  return cleanRows(lines[0]?.receivers).filter(person => lines.every(line =>
    id(line.nextStageId) === id(lines[0].nextStageId) && cleanRows(line.receivers).some(other => id(other.userId) === id(person.userId))))
})
const scan = reactive({ batch:'', color:'', result:null, error:'', busy:false })
const quickLanes = computed(() => {
  const available = approverOnly.value || proofOnly.value ? [] : receiverOnly.value || (!grantedStages.value.length && canReceive.value)
    ? mainLanes.slice(2) : canManage.value ? mainLanes : mainLanes.filter(([key]) => key !== 'INSPECTION')
  return [
    ...available,
    ...(canReceive.value ? [['EXCEPTION_RECEIPT','异常收货']] : []),
    ...(canApproveMakeup.value ? [['MAKEUP_REVIEW','补报审批']] : []),
    ...(canReviewProof.value ? [['COAT_PROOF','镀层凭证']] : [])
  ]
})
const pendingRecords = computed(() => extraLanes.filter(([key]) => {
  if (key === 'CORRECTION') return canReceive.value
  return canManage.value
}))
const laneOptions = computed(() => [...quickLanes.value, ...pendingRecords.value, ...(grantedStages.value.length ? [['SEND','待外发']] : [])])
const primaryStages = computed(() => stages.filter(([key]) => grantedStageKeys.value.includes(key) || key === 'AFTER' && canReviewProof.value))
const taskStage = computed(() => grantedStageKeys.value.includes(stageKey.value) ? stageKey.value : 'ALL')
const primaryStage = computed(() => proofLane.value ? 'AFTER' : stageKey.value)
const isPrimaryView = computed(() => showTasks.value || proofLane.value || proofUnavailable.value)
const handoffOperations = computed(() => quickLanes.value.filter(([key]) => key === 'EXCEPTION_RECEIPT' || key === 'MAKEUP_REVIEW'))
const laneLabel = computed(() => laneOptions.value.find(([key]) => key === lane.value)?.[1] || '')
const showScanner = computed(() => quickLanes.value.some(([key]) => key === lane.value))
const stageLabel = computed(() => coatingLane.value ? '电镀 → 上色' : receiverOnly.value
  ? lane.value === 'CORRECTION' ? '待确认更正' : '待确认交接'
  : stageKey.value === 'BEFORE' ? '电镀前' : '电镀后')
const pages = computed(() => receiverOnly.value && !coatingLane.value
  ? Math.max(1, Math.ceil(receiverStageTotals.value.BEFORE / pageSize.value), Math.ceil(receiverStageTotals.value.AFTER / pageSize.value))
  : Math.max(1, Math.ceil(total.value / pageSize.value)))
const chosenOrderList = computed(() => [...selectedOrders.value.values()])
let requestSeq = 0, scanSeq = 0, detailSeq = 0, reminderSeq = 0, searchTimer, reminderTimer
const sourceGate = createSourceRequestGate()
const replateTargets = { INTERNAL:'厂内返镀', ORIGINAL_SUPPLIER:'原供应商返镀', OTHER_SUPPLIER:'其他供应商返镀' }
const correctionFields = {
  DISPATCH:{ sentQuantity:'外发数量', supplierName:'供应商' },
  RETURN:{ quantity:'回货数量', receivedAt:'回货时间' },
  INSPECTION:{ quantity:'质检数量', qualifiedQuantity:'合格数量', replateQuantity:'返镀数量', defectQuantity:'异常数量' },
  HANDOFF:{ quantity:'交出数量', receivedQuantity:'接收实数' }
}
const formActions = {
  dispatch:['创建外发单','确认外发送出'], return:['登记本次回货','确认本次回货'],
  replateDispatch:['安排返镀','确认安排返镀'], replateReturn:['登记返镀回货','确认返镀实回'],
  inspect:['回货质检','保存质检结果'], handoff:['交下一道','确认交接'],
  confirm:['确认接收实数','确认接收数量'], handoffReview:['核对交接差额','保存核对记录'],
  routeConfirmation:['确认下一工序','保存工序路线'],
  shortage:['处理首次未回','提交短少处理'], correction:['申请更正','提交更正申请'],
  exception:['记录主管决定','记录主管决定'], detail:['外发与回货记录'], artwork:['订单图稿']
}

function localNow() {
  const date = new Date()
  date.setMinutes(date.getMinutes() - date.getTimezoneOffset())
  return date.toISOString().slice(0,16)
}
function id(value) { return value == null ? '' : String(value) }
function rowKey(row) {
  if (coatingLane.value) return row.returnLineId
  if (lane.value === 'HANDOFF') return row.rowType === 'READY' ? 'ready-' + row.returnId : 'handoff-' + row.handoffId
  return row.reviewId ?? row.handoffLineId ?? row.correctionId ?? row.inspectionId ?? row.returnId ?? row.dispatchLineId ?? row.dispatchId ?? row.workorderId
}
function isOverdue(row) {
  if (!row.expectedReturnAt || number(row.pendingQuantity ?? row.pendingReturnQuantity) <= 0) return false
  return new Date(String(row.expectedReturnAt).slice(0,10) + 'T23:59:59') < new Date()
}
function stagePath(path) { return endpoint + path }
function listError(failure) {
  return failure.code === 403 ? '当前账号无权查看此工序的数据。' : failure.message
}
async function loadScope() {
  if (mobileWorkbench.value) return
  if (receiverOnly.value || approverOnly.value || proofOnly.value) {
    scopeReady.value = true
    routeScan()
    return
  }
  if (scopeLoading.value) return
  scopeLoading.value = true
  scopeError.value = ''
  try {
    const { data } = await api(stagePath('/scope'))
    if (!Array.isArray(data?.stageKeys)) throw new Error('电镀阶段权限响应无法识别，请重试。')
    grantedStageKeys.value = data.stageKeys
    if (!grantedStages.value.length && !coatingLane.value) {
      if (canReceive.value) lane.value = 'HANDOFF'
      else if (canApproveMakeup.value) lane.value = 'MAKEUP_REVIEW'
      else if (canReviewProof.value) lane.value = 'COAT_PROOF'
    }
    if (grantedStages.value.length && !grantedStageKeys.value.includes(stageKey.value)) stageKey.value = grantedStages.value[0][0]
    scopeReady.value = true
    routeScan()
    if (showTasks.value && stageKey.value === 'AFTER' && canReviewProof.value) selectPrimaryStage('AFTER')
  } catch (failure) {
    scopeError.value = listError(failure)
  } finally { scopeLoading.value = false }
}
async function refreshApprovalReminder(reloadOnChange = false) {
  if (!canApproveMakeup.value || document.hidden) return
  const seq = ++reminderSeq
  try {
    const { data } = await api('/mes/coating/reminders')
    if (seq !== reminderSeq) return
    const previous = pendingApprovalCount.value
    pendingApprovalCount.value = number(data.pendingApprovalCount)
    if (reloadOnChange && previous !== pendingApprovalCount.value && makeupLane.value) void loadRows(page.value)
  } catch { /* An unavailable reminder still leaves the approval queue available. */ }
}
function refreshApprovalOnFocus() { void refreshApprovalReminder(true) }
async function loadRows(nextPage = 1) {
  if (mobileWorkbench.value || !canViewQueues.value || showTasks.value || proofUnavailable.value) return
  const seq = ++requestSeq
  loading.value = true; error.value = ''
  try {
    if (focusedLine.value) {
      const focus = focusedLine.value
      rows.value = []; total.value = 0; page.value = 1
      if (!focus.stage || typeof focus.id !== 'string' || !/^[1-9]\d{0,18}$/.test(focus.id)
        || typeof focus.serial !== 'string' || !focus.serial.trim() || focus.serial.length > 128) {
        throw Error('批次链接不完整，请返回车间任务重新进入。')
      }
      if (!canManage.value || !grantedStageKeys.value.includes(focus.stage)) {
        throw Error('当前账号无权处理该阶段的电镀异常，请联系主管核实。')
      }
      // The workbench searches multiple fields. Only the original line may be handled.
      for (let pageNum = 1; ; pageNum++) {
        const {data} = await api(stagePath('/workbench'), {query:{
          stageKey:focus.stage, lane:focus.lane, search:focus.serial, pageNum, pageSize:50
        }})
        if (seq !== requestSeq) return
        const batch = cleanRows(data.rows)
        const match = batch.find(row => String(row[focus.field]) === focus.id
          && (row.serialNo == null || String(row.serialNo) === focus.serial))
        if (match) {
          rows.value = [match]; total.value = 1
          return
        }
        if (!batch.length || pageNum * (number(data.pageSize) || 50) >= number(data.total)) return
      }
    } else if (coatingLane.value) {
      const { data } = await api('/mes/coating/workbench', { query:{
        pageNum:nextPage, pageSize:pageSize.value, search:search.value.trim(), arrivalOnly:!proofLane.value || undefined,
        pendingMakeup:makeupLane.value || undefined, pendingProof:proofLane.value || undefined
      } })
      if (seq !== requestSeq) return
      rows.value = cleanRows(data.rows)
      total.value = number(data.total ?? rows.value.length)
      page.value = nextPage
    } else if (lane.value === 'SCAN_REVIEW') {
      const { data } = await api(stagePath('/scan-review'), { query:{ stageKey:stageKey.value, pageNum:nextPage, pageSize:pageSize.value } })
      if (seq !== requestSeq) return
      rows.value = cleanRows(data.rows)
      total.value = number(data.total)
      page.value = nextPage
    } else if (receiverOnly.value) {
      const pair = await Promise.allSettled(['BEFORE','AFTER'].map(stage => api(stagePath('/workbench'), {
        query:{ stageKey:stage, lane:lane.value, pageNum:nextPage, pageSize:pageSize.value, search:search.value.trim() }
      })))
      if (seq !== requestSeq) return
      if (pair.every(response => response.status === 'rejected')) throw pair[0].reason
      const [before,after] = pair.map(response => response.status === 'fulfilled' ? response.value.data || {} : {})
      error.value = pair.map((response,index) => response.status === 'rejected'
        ? `${index === 0 ? '电镀前' : '电镀后'} · ${listError(response.reason)}` : '').filter(Boolean).join(' ')
      receiverStageTotals.value = { BEFORE:number(before.total), AFTER:number(after.total) }
      rows.value = [...cleanRows(before.rows), ...cleanRows(after.rows)]
        .sort((a,b) => String(b.handoffAt || '').localeCompare(String(a.handoffAt || '')))
      total.value = receiverStageTotals.value.BEFORE + receiverStageTotals.value.AFTER
      page.value = nextPage
    } else {
      const { data } = await api(stagePath('/workbench'), { query:{ stageKey:stageKey.value, lane:lane.value, pageNum:nextPage, pageSize:pageSize.value, search:search.value.trim(), ...(canFilterArrival.value ? arrivalDates.value : {}) } })
      if (seq !== requestSeq) return
      const results = cleanRows(data.rows)
      rows.value = lane.value === 'RETURN' ? results.map(withReturnTotals) : results
      supplierBalances.value = cleanRows(data.supplierBalances)
      total.value = number(data.total); page.value = number(data.pageNum) || nextPage
      pageSize.value = number(data.pageSize) || pageSize.value
    }
  } catch (failure) {
    if (seq === requestSeq) {
      error.value = listError(failure); rows.value = []; total.value = 0; supplierBalances.value = []
      receiverStageTotals.value = { BEFORE:0, AFTER:0 }
    }
  } finally { if (seq === requestSeq) loading.value = false }
}
function setStage(value) {
  if (receiverOnly.value || !grantedStageKeys.value.includes(value)) return
  if (stageKey.value === value) return
  stageKey.value = value; selectedOrders.value.clear(); detail.value = null; notice.value = ''
  clearScanResult()
}
function setLane(value) {
  if (!laneOptions.value.some(([key]) => key === value)) return
  if (lane.value === value) return
  closeCoating()
  lane.value = value; page.value = 1; selectedOrders.value.clear(); detail.value = null; notice.value = ''
  clearScanResult()
}
function clearScanResult() {
  if (coatingBusy.value) closeCoating()
  scanSeq++
  scan.result = null
  scan.error = ''
  scan.busy = false
}
function hasRouteOperation(query) {
  return Boolean(reviewLine(query) || platingScanFields(query) || isArrivalLane(scanLane(query.lane)) || arrivalSerials(query.arrivals).length)
}
function routeScan() {
  if (!canViewQueues.value) return
  if (focusedLine.value) {
    const focus = focusedLine.value
    closeDialog()
    setTasksMode(false)
    setStage(focus.stage)
    lane.value = focus.lane
    return
  }
  const serial = arrivalSerials(route.query.arrivals)[0]
  if (serial) {
    const targetStage = route.query.stage === 'FORGEFLOW-N009' ? 'AFTER' : 'BEFORE'
    if (!grantedStageKeys.value.includes(targetStage)) {
      error.value = `当前账号无权登记${stages.find(([key]) => key === targetStage)[1]}外发。`
      return
    }
    tasksMode.value = false
    setStage(targetStage)
    setLane('SEND')
    search.value = serial
    return
  }
  if (scanLane(route.query.lane) === 'COAT_PROOF' && !canReviewProof.value) {
    selectPrimaryStage(grantedStageKeys.value.includes('AFTER') ? 'AFTER' : stageKey.value)
    error.value = '当前账号没有登记镀层凭证的权限。'
    return
  }
  const fields = platingScanFields(route.query)
  if (fields || isArrivalLane(scanLane(route.query.lane))) {
    tasksMode.value = false
    if (fields) void lookupScan(fields)
    else setLane(scanLane(route.query.lane))
  }
}
async function lookupScan(fields = platingScanFields(scan)) {
  if (!canViewQueues.value) return
  if (!fields) {
    scan.error = '请输入有效的批次号。'
    return
  }
  if (fields.lane && !quickLanes.value.some(([key]) => key === fields.lane)) {
    clearScanResult()
    scan.error = fields.lane === 'INSPECTION' ? '请交由电镀总管理员质检。' : '当前账号无权查看此工序的数据。'
    return
  }
  if (!isArrivalLane(fields.lane || lane.value) && fields.stageKey && !receiverOnly.value && !grantedStageKeys.value.includes(fields.stageKey)) {
    clearScanResult()
    const label = stages.find(([key]) => key === fields.stageKey)?.[1]
    scan.error = `当前账号无权查看${label}的数据。`
    return
  }
  if (fields.stageKey) setStage(fields.stageKey)
  if (fields.lane) setLane(fields.lane)
  scan.batch = fields.batch
  scan.color = fields.color
  const seq = ++scanSeq
  scan.busy = true
  scan.result = null
  scan.error = ''
  try {
    if (coatingLane.value) {
      const { data } = await api('/mes/coating/lookup', { query:{ code:fields.batch, arrivalOnly:!proofLane.value || undefined } })
      if (seq !== scanSeq) return
      const candidates = cleanRows(data.rows)
      const matches = fields.color ? candidates.filter(row => row.platingColor === fields.color) : candidates
      if (candidates.length && !matches.length) {
        scan.result = { status:'REJECTED', reason:'电镀颜色与批次记录不一致，请核对实物。' }
        return
      }
      const missing = proofLane.value ? '未找到可核验的回厂批次。' : '暂未识别批次，可记录实物并交班组长核对。'
      scan.result = { status:'COATING', matches, code:fields.batch, needsSelection:data.status !== 'MATCH' || matches.length !== 1, reason:data.reason || (matches.length ? '核对实物后选择回货批次。' : missing) }
      if (data.status === 'MATCH' && matches.length === 1) {
        const handoff = /^H-(\d+)$/i.exec(fields.batch)?.[1]
        await openCoating(matches[0], handoff)
      }
      return
    }
    const query = { batch:fields.batch, color:fields.color, lane:lane.value }
    if (fields.stageKey || !receiverOnly.value) query.stageKey = fields.stageKey || stageKey.value
    const { data } = await api(stagePath('/scan'), { query })
    if (seq === scanSeq) scan.result = { ...data, query }
  } catch (failure) {
    if (seq === scanSeq) scan.error = failure.message
  } finally {
    if (seq === scanSeq) scan.busy = false
  }
}
async function scanPhoto(file) {
  if (scan.busy) return
  const seq = ++scanSeq
  scan.busy = true
  scan.error = ''
  scan.result = null
  try {
    const fields = platingScanFromQr(await readQrPayload(file), lane.value)
    if (seq !== scanSeq) return
    if (!fields) throw new Error('未读到批次二维码，请重新拍摄或手输批次号。')
    await lookupScan(fields)
  } catch (failure) {
    if (seq === scanSeq) scan.error = failure.message || '无法读取二维码图片。'
  } finally {
    if (seq === scanSeq) scan.busy = false
  }
}
function checkExceptionalArrival() {
  const fields = platingScanFields(scan)
  if (fields) void lookupScan({ ...fields, lane:'EXCEPTION_RECEIPT' })
}
function isReceivingMatch(match) {
  return (match.mode || scan.result?.mode) === 'RECEIVE' || !!match.handoffLineId
}
function coatingCandidates(row) {
  return cleanRows(row.lines).filter(line => line.handoffLineId && (line.nextStageName || row.nextStageName || '').includes('上色'))
}
function receiptLockReason(row) {
  if (!canReceive.value || row.canReceive === false) return '请由有接收权限的收货人核对实数并签收。'
  return coatingBusy.value && coatingCandidates(row).length ? coatingReason.value : ''
}
async function receiveHandoff(row) {
  if (receiptLockReason(row)) return
  const candidates = coatingCandidates(row)
  if (!candidates.length) return openDialog('confirm',row)
  const seq = ++coatingDetailSeq
  coatingBusy.value = true
  error.value = ''
  try {
    const replies = await Promise.all(candidates.map(line => api('/mes/coating/lookup', { query:{ code:'H-' + line.handoffLineId, arrivalOnly:true } })))
    if (seq !== coatingDetailSeq) return
    const matches = [...new Map(replies.flatMap(reply => cleanRows(reply.data?.rows))
      .filter(lot => number(lot.pendingMakeupQuantity) > 0).map(lot => [lot.returnLineId,lot])).values()]
    if (!matches.length) return openDialog('confirm',row)
    tasksMode.value = false
    setLane('EXCEPTION_RECEIPT')
    if (matches.length === 1) return await openCoating(matches[0])
    scan.result = { status:'COATING', matches, reason:'请核对实物后选择本次接收的回货批次。' }
  } catch (failure) {
    if (seq === coatingDetailSeq) error.value = failure.message
  } finally {
    if (seq === coatingDetailSeq) coatingBusy.value = false
  }
}
async function openCoating(row, handoffLineId = null) {
  if (!row?.returnLineId) return
  const seq = ++coatingDetailSeq
  coatingBusy.value = true
  error.value = ''
  try {
    const { data } = await api('/mes/coating/lots/' + row.returnLineId, { query:{ arrivalOnly:!proofLane.value || undefined } })
    if (seq === coatingDetailSeq) {
      arrivalHandoff.value = handoffLineId
      coatingLot.value = data
    }
  } catch (failure) {
    if (seq === coatingDetailSeq) error.value = failure.message
  } finally {
    if (seq === coatingDetailSeq) coatingBusy.value = false
  }
}
function closeCoating() {
  coatingDetailSeq++
  coatingLot.value = null
  arrivalHandoff.value = null
  coatingBusy.value = false
}
async function coatingSaved(response) {
  coatingLot.value = response.data
  scan.result = null
  await Promise.all([loadRows(page.value), refreshApprovalReminder()])
}
function canOpenScannedTask(match) {
  if (lane.value === 'INSPECTION') return canManage.value
  if (lane.value === 'HANDOFF' && isReceivingMatch(match)) return canReceive.value
  return canPlatingWork.value
}
async function openScannedTask(match) {
  if (scan.busy || !match || !canOpenScannedTask(match)) return
  const seq = ++scanSeq
  scan.busy = true
  scan.error = ''
  try {
    if (lane.value === 'HANDOFF') {
      if (isReceivingMatch(match)) {
        await receiveHandoff({ ...match, lines:[match] })
      } else {
        const { lines, ...identity } = match
        prepareHandoff({ ...identity, rowType:'READY', lines:cleanRows(lines).map(line => ({ ...identity, ...line })) })
      }
      return
    }
    const { data } = await api(stagePath('/dispatches/' + match.dispatchId))
    if (seq !== scanSeq) return
    const dispatch = data.dispatch || {}
    if (lane.value === 'INSPECTION') {
      const receipt = cleanRows(data.returns).find(item => id(item.returnId) === id(match.returnId))
      const line = cleanRows(receipt?.lines).find(item => id(item.returnLineId) === id(match.returnLineId))
      if (!line) throw new Error('这个回货批次的任务已变化，请重新查找。')
      openDialog('inspect', { ...dispatch, ...receipt, ...match, lines:[line] })
    } else if (match.replateDispatchId) {
      const replate = cleanRows(data.replateDispatches ?? dispatch.replateDispatches)
        .find(item => id(item.replateDispatchId) === id(match.replateDispatchId))
      if (!replate) throw new Error('这个返镀批次的任务已变化，请重新查找。')
      openDialog('replateReturn', replate)
    } else {
      const line = cleanRows(dispatch.lines).find(item => id(item.dispatchLineId) === id(match.dispatchLineId))
      if (!line) throw new Error('这个外发批次的任务已变化，请重新查找。')
      openDialog('return', { ...dispatch, ...match, lines:[line] })
    }
  } catch (failure) {
    if (seq === scanSeq) scan.error = failure.message
  } finally {
    if (seq === scanSeq) scan.busy = false
  }
}
async function recordScanReview() {
  if (scan.result?.status !== 'REVIEW' || posting.value || pendingAction.value) return
  try {
    const response = await sendSubmission(stagePath('/scan-review'), scan.result.query)
    scan.result = null
    notice.value = `已登记批次待核对${response.data?.reviewId ? ' #' + response.data.reviewId : ''}，数量仍按原记录显示。`
  } catch (failure) {
    scan.error = failure.message
  }
}
const dateFilters = ref({})
const canFilterArrival = computed(() => !receiverOnly.value && ['SEND','INSPECTION'].includes(lane.value))
const arrivalDates = computed(() => dateFilters.value[lane.value] || { dateFrom:'', dateTo:'' })
function setArrivalDates(range) {
  dateFilters.value[lane.value] = range
  selectedOrders.value = new Map()
  queryRows()
}
function queryRows() {
  clearTimeout(searchTimer)
  loadRows(1)
}
function scheduleSearch() { clearTimeout(searchTimer); searchTimer = setTimeout(() => loadRows(1), 220) }
function toggleOrder(order, checked) {
  const next = new Map(selectedOrders.value)
  if (checked) next.set(id(order.workorderId), order); else next.delete(id(order.workorderId))
  selectedOrders.value = next
}
function isSelected(order) { return selectedOrders.value.has(id(order.workorderId)) }
function openDialog(name, row = null) {
  if (['inspect','replateDispatch'].includes(name) && !canManage.value) return
  detailSeq++
  dialog.value = name; target.value = row; dialogError.value = ''; notice.value = ''
  proofNotice.value = ''; proofError.value = ''
  Object.assign(form, { supplierName:'', targetType:'', nextStageId:'', sentAt:localNow(), expectedReturnAt:'', receivedAt:localNow(), inspectedAt:localNow(), handoffAt:localNow(), lines:[], quantity:'', resolutionType:'REMAKE', confirmedNoMoreSupply:false, reason:'', recordType:'', recordId:'', field:'', newValue:'' })
  if (name === 'dispatch') {
    const orders = row ? [row] : chosenOrderList.value
    form.lines = orders.map(order => ({
      ...order, quantity:String(order.quantity ?? ''), sourceBatch:'', sourceKind:'', selectedRemaining:null,
      sources:[], sourcesLoading:true, sourcesError:'', outboundBatchNo:null,
      platingColor:defaultPlatingColor(order, null, order.platingColor, false), platingColorTouched:false,
      batchKind:order.batchKind || ''
    }))
    void loadDispatchSources()
  } else if (['return','replateReturn','inspect'].includes(name)) {
    const pending = {return:'pendingReturnQuantity',replateReturn:'pendingQuantity',inspect:'pendingInspectionQuantity'}[name]
    const lines = name === 'replateReturn' ? [row] : cleanRows(row.lines)
    form.lines = lines.filter(line => number(line[pending]) > 0).map(line => platingEntry(session.user?.userId,
      { dispatchNo:row.dispatchNo, supplierName:row.supplierName, ...line }, line[pending], name === 'inspect'))
  } else if (name === 'replateDispatch') {
    form.quantity = String(row.replateToDispatchQuantity ?? '')
  } else if (name === 'handoff') {
    form.nextReceiverId = ''
    form.lines = cleanRows(row.lines).filter(line => number(line.qualifiedUnhandedQuantity) > 0 && !line.routeIssue && (line.nextStageName || row.nextStageName))
      .map(line => ({ ...line, quantity:String(line.qualifiedUnhandedQuantity) }))
    if (!form.lines.length) dialogError.value = row.routeIssue || row.lines?.find(line => line.routeIssue)?.routeIssue || '请主管确认下一工序路线及可交接数量。'
  } else if (name === 'confirm') {
    form.lines = (row?.lines || []).filter(line => !line.receivedAt && line.receivedQuantity == null)
      .map(line => ({ ...line, receivedQuantity:'', remark:'' }))
  } else if (name === 'shortage') {
    form.confirmedNoMoreSupply = false
  } else if (name === 'correction') {
    form.recordType = row?.recordType || ''
    form.recordId = id(row?.recordId || (form.recordType === 'RETURN' ? row?.returnId : row?.dispatchId))
    form.field = row?.field || ''
    form.newValue = row?.newValue == null ? '' : String(row.newValue)
  }
  if (name === 'detail' && row) { detail.value = null; loadDetail(row) }
}
function closeDialog() {
  if (posting.value || proofBusy.value) return
  detailSeq++
  sourceGate.invalidate()
  closeProofDialog()
  closeProofReview()
  dialog.value = ''; target.value = null; dialogError.value = ''
}
async function loadDispatchSources() {
  if (dialog.value !== 'dispatch' || !form.lines.length) return
  const workorderIds = form.lines.map(line => line.workorderId).filter(value => value != null)
  if (!workorderIds.length) return
  const seq = sourceGate.next()
  try {
    const { data } = await api(stagePath('/dispatch-sources'), {
      query:{ stageKey:target.value?.stageKey || stageKey.value, workorderIds:workorderIds.join(',') }
    })
    if (!sourceGate.current(seq) || dialog.value !== 'dispatch') return
    const rows = Array.isArray(data) ? data : []
    for (const line of form.lines) {
      const sourceRow = findSourceRow(rows, line.workorderId)
      Object.assign(line, initialSourceSelection(sourceRow, line.sourceBatch))
      line.platingColor = defaultPlatingColor(line, sourceRow, line.platingColor, line.platingColorTouched)
    }
  } catch (failure) {
    if (!sourceGate.current(seq) || dialog.value !== 'dispatch') return
    const message = failure?.message || '无法读取可用来源批次，请重试。'
    for (const line of form.lines) {
      Object.assign(line, { sources:[], sourcesLoading:false, sourcesError:message, sourceBatch:'', sourceKind:'', selectedRemaining:null })
    }
  }
}
function setRejected(line, value) {
  const count = Number(value), total = Number(line.quantity)
  line.rejectedQuantity = value
  line.qualifiedQuantity = value !== '' && Number.isSafeInteger(count) && count >= 0
    && Number.isSafeInteger(total) && count <= total ? String(total - count) : ''
}
function enteredInspection(line) {
  return line.qualifiedQuantity !== '' || line.rejectedQuantity !== ''
}
function quantityReason(value, max, label, min = 1) {
  const count = Number(value)
  if (max < min) return '没有可登记的' + label + '，请返回核对批次记录。'
  if (!Number.isSafeInteger(count) || count < min) return '请填写' + label + '，须为 ' + min + ' 到 ' + max + ' 之间的整数。'
  if (count > max) return label + '超出 ' + (count - max) + ' 件，请核对后修改，最多 ' + max + ' 件。'
  return ''
}
function inspectionReason(line) {
  const total = Number(line.quantity)
  const issue = quantityReason(total, number(line.pendingInspectionQuantity), '本次检验数量')
  if (issue) return issue
  const counts = [line.qualifiedQuantity, line.rejectedQuantity]
  if (counts.some(value => value === '' || !Number.isSafeInteger(Number(value)) || Number(value) < 0 || Number(value) > total))
    return '请按本次检验数量填写不合格件数，须为 0 到 ' + total + ' 的整数。'
  if (Number(counts[1]) > 0 && !line.remark.trim()) return '请填写本批不合格原因。'
  const gap = total - Number(counts[0]) - Number(counts[1])
  return gap ? '合格与不合格合计' + (gap > 0 ? '还差 ' : '超出 ') + Math.abs(gap) + ' 件，请核对判定件数。' : ''
}
function returnIdentity(line) {
  return {
    reviewVersion:line.reviewVersion, dispatchLineId:line.dispatchLineId, sourceBatch:line.sourceBatch || undefined,
    platingColor:line.platingColor || undefined, supplierName:line.supplierName || target.value.supplierName
  }
}
function formBody() {
  const selected = target.value
  const request = (path, body) => ({ url:stagePath(path), body })
  if (dialog.value === 'dispatch') return request('/dispatches', {
    stageKey:selected?.stageKey || stageKey.value, supplierName:form.supplierName.trim(), sentAt:form.sentAt, expectedReturnAt:form.expectedReturnAt || undefined,
    lines:form.lines.map(line => ({
      workorderId:line.workorderId, stageId:line.stageId, stageVersion:line.stageVersion, attemptNo:line.attemptNo,
      quantity:Number(line.quantity), sourceBatch:line.sourceBatch.trim(), platingColor:line.platingColor.trim(), batchKind:line.batchKind
    }))
  })
  if (dialog.value === 'return') return request('/dispatches/' + selected.dispatchId + '/returns', {
    receivedAt:form.receivedAt, lines:form.lines.filter(line => number(line.quantity) > 0)
      .map(line => ({ ...returnIdentity(line), quantity:Number(line.quantity) }))
  })
  if (dialog.value === 'replateDispatch') return request('/returns/' + selected.returnId + '/replate-dispatches', {
    returnLineId:selected.returnLineId, quantity:Number(form.quantity), targetType:form.targetType,
    supplierName:form.targetType === 'OTHER_SUPPLIER' ? form.supplierName.trim() : undefined,
    sentAt:form.sentAt, expectedReturnAt:form.expectedReturnAt || undefined
  })
  if (dialog.value === 'replateReturn') return request('/dispatches/' + selected.dispatchId + '/returns', {
    receivedAt:form.receivedAt, lines:[{
      ...returnIdentity(selected), replateDispatchId:selected.replateDispatchId,
      sourceReturnLineId:selected.sourceReturnLineId, quantity:Number(form.lines[0].quantity)
    }]
  })
  if (dialog.value === 'inspect') return request('/returns/' + selected.returnId + '/inspect', {
    inspectedAt:form.inspectedAt, lines:form.lines.filter(enteredInspection).map(line => ({
      returnLineId:line.returnLineId, reviewVersion:line.reviewVersion, quantity:Number(line.quantity), qualifiedQuantity:Number(line.qualifiedQuantity),
      replateQuantity:Number(line.rejectedQuantity), defectQuantity:0, remark:+line.rejectedQuantity ? line.remark.trim() : ''
    }))
  })
  if (dialog.value === 'handoff') return request('/returns/' + selected.returnId + '/handoffs', {
    handoffAt:form.handoffAt, nextReceiverId:form.nextReceiverId, lines:form.lines.filter(line => number(line.quantity) > 0)
      .map(line => ({ inspectionId:line.inspectionId, quantity:Number(line.quantity) }))
  })
  if (dialog.value === 'confirm') return request('/handoffs/' + selected.handoffId + '/confirm', {
    ...(selected.adminOverride === true ? { adminOverride:true } : {}),
    lines:form.lines.filter(line => line.receivedQuantity !== '').map(line => ({
      handoffLineId:line.handoffLineId, receivedQuantity:Number(line.receivedQuantity), remark:(line.remark || '').trim()
    }))
  })
  if (dialog.value === 'handoffReview') return request('/handoff-lines/' + selected.handoffLineId + '/review', { note:form.reason.trim() })
  if (dialog.value === 'routeConfirmation') return request('/stages/' + selected.stageId + '/route-confirmation', {
    nextStageId:form.nextStageId, note:form.reason.trim()
  })
  if (dialog.value === 'shortage') return request('/dispatches/' + selected.dispatchId + '/shortage-resolution', {
    dispatchLineId:selected.dispatchLineId, resolutionType:form.resolutionType,
    confirmedNoMoreSupply:form.confirmedNoMoreSupply, reason:form.reason.trim()
  })
  if (dialog.value === 'correction') return request('/corrections', {
    recordType:form.recordType, recordId:form.recordId, field:form.field, newValue:form.newValue, reason:form.reason.trim()
  })
  if (dialog.value === 'exception') return request('/inspections/' + selected.inspectionId + '/exception-decision', { note:form.reason.trim() })
  return null
}
function lineReason(lines, check, empty) {
  if (!form.lines.length) return '没有可处理的明细，请返回工作台核对批次和数量。'
  if (!lines.length) return empty
  for (const line of lines) {
    const reason = check(line)
    if (reason) return form.lines.length > 1 ? '第 ' + (form.lines.indexOf(line) + 1) + ' 行，' + reason : reason
  }
  return ''
}
const actionReason = computed(() => {
  const action = dialog.value
  if (['return','replateReturn','inspect'].includes(action)) {
    if (!form.lines.length || form.lines.some(line => !line.reviewVersion)) return '批次资料已变化，请刷新后重新核对。'
    if (form.lines.some(line => line.changed)) return '请先核对已变化的批次。'
    if (action === 'return' && form.lines.some(line => line.quantity < 0)) return '实收不能为负数，未到货请填 0。'
  }
  if (action === 'dispatch') {
    if (!form.supplierName.trim()) return '请填写外发供应商。'
    if (!form.sentAt) return '请选择外发时间。'
    return lineReason(form.lines, line => {
      if (!Number.isSafeInteger(Number(line.quantity)) || Number(line.quantity) <= 0) return '请填写正整数的送出数量。'
      if (line.sourcesLoading) return '正在读取可用来源，请稍候。'
      if (line.sourcesError || !line.sources?.length) return '没有可用来源，请返回工作台核对批次后重试。'
      if (!line.sourceBatch) return '请选择来源批次。'
      if (!sourceLineValid(line)) return '请核对来源批次，送出数量不能超过本批剩余件数。'
      if (!line.platingColor.trim()) return '请填写本批电镀颜色。'
      return line.batchKind ? '' : '请选择大货或样品。'
    })
  }
  if (action === 'return' || action === 'handoff') {
    const handoff = action === 'handoff'
    if (handoff && !form.handoffAt) return '请选择交接时间。'
    if (!handoff && !form.receivedAt) return '请选择本次签收时间。'
    const label = handoff ? '本次交接数量' : '本次实收数量'
    const lines = form.lines.filter(line => line.quantity !== '' && number(line.quantity) > 0)
    if (handoff && lines.length) {
      if (!handoffReceivers.value.length) return lines.length > 1 ? '下一工序或可选签收人不同，请分开交接。' : '请主管为下一工序分配有签收权限的其他在岗人员。'
      if (!handoffReceivers.value.some(person => id(person.userId) === id(form.nextReceiverId))) return '请选择下一工序的签收人。'
    }
    return lineReason(lines, line => quantityReason(line.quantity, number(handoff ? line.qualifiedUnhandedQuantity : line.pendingReturnQuantity), label),
      '请至少填写一行' + label + '，须为正整数。')
  }
  if (action === 'replateDispatch') {
    if (!form.sentAt) return '请选择返镀送出时间。'
    if (!form.targetType) return '请选择返镀去向。'
    if (form.targetType === 'OTHER_SUPPLIER' && !form.supplierName.trim()) return '请填写返镀供应商。'
    return quantityReason(form.quantity, number(target.value?.replateToDispatchQuantity), '返镀数量')
  }
  if (action === 'replateReturn') return form.receivedAt
    ? quantityReason(form.lines[0].quantity, number(target.value?.pendingQuantity), '返镀实收数量') : '请选择返镀签收时间。'
  if (action === 'inspect') {
    if (!form.inspectedAt) return '请选择质检时间。'
    return lineReason(form.lines.filter(enteredInspection), inspectionReason, '请填写不合格件数，无不良请填 0。')
  }
  if (action === 'confirm') return lineReason(form.lines.filter(line => line.receivedQuantity !== ''),
    line => quantityReason(line.receivedQuantity, number(line.quantity), '接收实数', 0), '请至少填写一批接收实数，未收到请填 0。')
  if (!canManage.value) return '请联系有电镀管理权限的人员处理。'
  if (action === 'routeConfirmation' && !form.nextStageId) return '请按工单路线选择下一工序。'
  if (action === 'shortage' && !form.confirmedNoMoreSupply) return '请先向供应商核实，确认无法补回后勾选。'
  if (action === 'correction') {
    if (!correctionFields[form.recordType]?.[form.field] || !form.recordId) return '缺少更正记录或字段，请返回原记录重新选择。'
    if (!form.newValue.trim()) return '请填写更正后内容。'
  }
  const label = { handoffReview:'核对记录', routeConfirmation:'确认依据', shortage:'处理原因', correction:'更正原因', exception:'主管决定或备注' }[action]
  if (!label) return '任务状态已变化，请返回工作台刷新。'
  return form.reason.trim() ? '' : '请填写' + label + '。'
})
function clearSubmittedDrafts(body) {
  const submitted = new Set(body?.lines?.map(line => line.reviewVersion))
  for (const line of form.lines) {
    if (line.reviewVersion && submitted.has(line.reviewVersion)) line.draft?.clear()
  }
}
async function submit() {
  if (posting.value || proofBusy.value || pendingAction.value || actionReason.value) return
  const request = formBody()
  if (!request) return
  try {
    if (['return','replateReturn','inspect'].includes(dialog.value)) {
      const inspect = dialog.value === 'inspect'
      posting.value = true
      try {
        if (!await reviewPlating(inspect ? form.lines.filter(enteredInspection) : form.lines, inspect)) return
      } finally { posting.value = false }
    }
    const response = await sendSubmission(request.url, request.body)
    clearSubmittedDrafts(request.body)
    notice.value = successReceipt(response)
    if (dialog.value === 'dispatch') selectedOrders.value.clear()
    scan.result = null
    closeDialog(); await refreshWorkbench()
  } catch (failure) { await submissionFailure(failure) }
}
async function submissionFailure(failure) {
  if (focusedLine.value && [403,409].includes(failure.code)) {
    closeDialog()
    await refreshWorkbench()
    recoveryError.value = failure.message
  } else if (dialog.value) dialogError.value = failure.message
  else recoveryError.value = failure.message
}
function successReceipt(response) {
  const receipt = response.data || {}
  const codes = receipt.replateDispatchId ? ['RPD-' + receipt.replateDispatchId] : cleanRows(receipt.lines).flatMap(line => {
    if (line.handoffLineId) return ['H-' + line.handoffLineId]
    if (line.returnLineId) return ['R-' + line.returnLineId]
    return []
  })
  const message = receipt.message || '操作已记账。'
  if (codes.length) return message + ' 批次 ' + codes.join('、')
  return response.operationId ? message + ' 回执号 ' + response.operationId : message
}
async function sendSubmission(url, body) {
  submission.prepare(url, body)
  return transmitSubmission()
}
async function transmitSubmission() {
  posting.value = true
  dialogError.value = ''
  recoveryError.value = ''
  pendingAction.value = submission.read()
  const operationId = pendingAction.value?.body.operationId
  try {
    const response = await submission.send((url, options) => api(url, {
      ...options, headers:{ 'Idempotency-Key':options.body.operationId }
    }))
    return { ...response, operationId }
  } finally {
    posting.value = false
    pendingAction.value = submission.read()
  }
}
async function retrySubmission() {
  if (posting.value || !pendingAction.value || !canRetryHere.value) return
  const {url,body} = pendingAction.value
  const coatingWrite = url.startsWith('/mes/coating/lots/')
  try {
    const response = await transmitSubmission()
    clearSubmittedDrafts(body)
    if (coatingWrite && coatingLane.value) coatingLot.value = response.data
    notice.value = url === '/mes/coating/unmatched' && response.data?.reviewId
      ? '已登记实物，待班组长核对 · #' + response.data.reviewId : successReceipt(response)
    selectedOrders.value.clear()
    scan.result = null
    closeDialog()
    await Promise.all([refreshWorkbench(), refreshApprovalReminder()])
  } catch (failure) { await submissionFailure(failure) }
}
async function loadDetail(row) {
  const seq = ++detailSeq
  dialogError.value = ''
  try {
    const { data } = await api(stagePath('/dispatches/' + row.dispatchId))
    if (seq !== detailSeq) return
    detail.value = data
    await loadProofs(data.returns || [], seq)
  } catch (failure) {
    if (seq === detailSeq) dialogError.value = failure.message
  }
}
async function loadProofs(returns, seq) {
  Object.values(proofUrls.value).forEach(url => URL.revokeObjectURL(url))
  proofUrls.value = {}
  const photos = returns.flatMap(item => (item.photos || []).map(photo => ({ ...photo, returnId:item.returnId })))
  for (const photo of photos) {
    try {
      const blob = await api(proofPath(photo.returnId, photo.photoId), { query:{thumbnail:true}, responseType:'blob' })
      if (seq !== detailSeq) return
      proofUrls.value = { ...proofUrls.value, [photo.photoId]:URL.createObjectURL(blob) }
    } catch { /* Keep a readable photo entry and allow retry from the detail. */ }
  }
}
function proofPath(returnId, photoId) {
  return stagePath('/returns/' + returnId + '/photos/' + photoId + '/content')
}
function viewProof(returnId, photo) {
  selectedProof.value = photo
  return openProof(proofPath(returnId, photo.photoId), { filename:photo.originalName || '回货凭证' })
}
function closeProofDialog() {
  selectedProof.value = null
  closeProof()
}
function showArtwork(order) {
  const queue=tasks.value?.focusOrders || rows.value.filter(row=>row.serialNo)
  const list=queue.some(row=>String(row.serialNo)===String(order.serialNo))?queue:[order]
  const sources=[...new Map(list.map(row=>[String(row.serialNo),scopedGallerySource(String(row.serialNo),row.serialNo,stagePath('/eligible-orders/'+encodeURIComponent(row.serialNo)+'/artwork'))])).values()]
  galleryGroup.value={sources,index:Math.max(0,sources.findIndex(source=>source.key===String(order.serialNo)))}
  artworkGallery.value?.open()
}
function selectArtworkOrder(source){if(source)tasks.value?.selectGalleryOrder(source)}
function finishArtwork(source){if(!source)return;if(tasks.value)tasks.value.finishGalleryOrder(source);else focusGalleryRow(document.querySelector('.plating-card'),source.key)}
function choosePhotos(returnId, input) {
  if (!returnId || !canChoosePhoto.value) return
  photoReturnId.value = returnId
  input?.click()
}
function selectPhotos(event) {
  const files = [...(event.target.files || [])]
  event.target.value = ''
  const returnId = photoReturnId.value
  photoReturnId.value = null
  if (!files.length || !returnId || !canChoosePhoto.value) return
  proofNotice.value = ''; proofError.value = ''
  if (files.length > 10 || files.some(file => !file.size || !isSupportedProgressImage(file))) {
    proofError.value = '请选择 1 至 10 张 PNG/JPEG 照片，每张不超过 10 MB。'
    return
  }
  photoDraft.value = { returnId, files }
  proofReviewOpen.value = true
}
function applyProofCrop(file) {
  if (proofCropFile.value && canChoosePhoto.value && isSupportedProgressImage(file)) {
    photoDraft.value.files[proofCropIndex.value] = file
  }
  proofCropIndex.value = null
}
function closeProofReview() {
  if (proofBusy.value) return
  proofReviewOpen.value = false
  proofCropIndex.value = null
  photoDraft.value = null
}
async function uploadPhotos() {
  if (!canManage.value || proofBusy.value || posting.value || proofCropFile.value) return
  if (!pendingPhotoUpload.value) {
    if (!photoDraft.value) return
    const { returnId, files } = photoDraft.value
    pendingPhotoUpload.value = { returnId, files:[...files], operationId:uuidV4() }
    photoDraft.value = null
  }
  proofBusy.value = true; proofError.value = ''; proofNotice.value = ''
  try {
    const { returnId, files, operationId } = pendingPhotoUpload.value
    const body = new FormData(); body.append('operationId', operationId)
    files.forEach(file => body.append('file', file))
    await api(stagePath('/returns/' + returnId + '/photos'), { method:'POST', body, headers:{ 'Idempotency-Key':operationId } })
    proofNotice.value = `已上传 ${files.length} 张照片`
    pendingPhotoUpload.value = null
    proofReviewOpen.value = false
    if (dialog.value === 'detail' && target.value?.dispatchId) await loadDetail(target.value)
  } catch (failure) { proofError.value = failure.message }
  finally { proofBusy.value = false }
}
function actionFor(row) {
  if (lane.value === 'RETURN') return openDialog('return', row)
  if (lane.value === 'INSPECTION') return openDialog('inspect', row)
  if (lane.value === 'HANDOFF') return row.rowType === 'READY' ? prepareHandoff(row) : receiveHandoff(row)
  if (lane.value === 'SHORTAGE') return openDialog('shortage', row)
  if (lane.value === 'CORRECTION') return confirmCorrection(row)
}
async function confirmCorrection(row) {
  if (!session.can('badge:flow:receive') || posting.value || pendingAction.value) return
  error.value = ''
  try {
    await sendSubmission(stagePath('/corrections/' + row.correctionId + '/confirm'), { accepted:true, reason:'接收方核对确认' })
    notice.value = '更正已确认并生效'; await loadRows(page.value)
  } catch (failure) { error.value = failure.message }
}
function prepareHandoff(row) {
  if (platingMobileEnabled && canPlatingWork.value) {
    // Management links still open this workbench. Dispatch the exact inspection through the mobile picker.
    const line = row.lines?.length === 1 ? row.lines[0] : null
    return router.push({path:'/plating',query:{lane:'HANDOFF',inspectionId:line?.inspectionId}})
  }
  openDialog('handoff',row)
}
function setTasksMode(value) {
  tasksMode.value = value
  notice.value = ''
  error.value = ''
  clearScanResult()
}
function openOperation(value) {
  if (!laneOptions.value.some(([key]) => key === value)) return
  setTasksMode(false)
  setLane(value)
  search.value = ''
}
function selectPrimaryStage(value) {
  setStage(value)
  if (value === 'AFTER' && canReviewProof.value) {
    openOperation('COAT_PROOF')
    return
  }
  closeCoating()
  setLane(receiverOnly.value ? 'HANDOFF' : 'RETURN')
  setTasksMode(true)
}
function openTaskScan(fields) {
  setTasksMode(false)
  void lookupScan(fields)
}
function openTask(task) {
  if (task.action === 'dispatch') return openDialog('dispatch', { ...task.target, stageKey:task.stageKey })
  if (task.action === 'handoff') return prepareHandoff(task.target)
  if (task.action === 'confirm') return receiveHandoff(task.target)
  openDialog(task.action,task.target)
}
function refreshWorkbench() {
  return showTasks.value ? tasks.value?.refresh() : loadRows(page.value)
}
watch([stageKey,lane,canViewQueues,showTasks,proofUnavailable,focusedLine,mobileWorkbench], () => {
  requestSeq++
  loading.value = false
  rows.value = []; total.value = 0; supplierBalances.value = []
  receiverStageTotals.value = { BEFORE:0, AFTER:0 }
  if (mobileWorkbench.value) return closeCoating()
  void loadRows(1)
  void refreshApprovalReminder()
})
watch(search, scheduleSearch)
useVisibleArrivals(route,()=>{
  if (mobileWorkbench.value || loading.value || error.value || showTasks.value || lane.value!=='SEND' ||
    stageKey.value!==(route.query.stage==='FORGEFLOW-N009'?'AFTER':'BEFORE')) return []
  return rows.value.filter(row=>String(row.serialNo)===search.value.trim())
})
watch(() => route.query, (next, previous) => {
  if (mobileWorkbench.value) return
  if (!scopeReady.value) return void loadScope()
  if (supportsTasks.value && hasRouteOperation(previous) && !hasRouteOperation(next)) selectPrimaryStage(primaryStage.value)
  else routeScan()
})
watch(() => route.query.arrivals, (current, previous) => {
  if (!current && arrivalSerials(previous).includes(search.value)) search.value = ''
})
useArrivalRefresh(['FORGEFLOW-N008', 'FORGEFLOW-N009'], () => { void refreshWorkbench() })
onMounted(() => {
  void loadScope()
  if (canApproveMakeup.value) {
    window.addEventListener('focus', refreshApprovalOnFocus)
    document.addEventListener('visibilitychange', refreshApprovalOnFocus)
    reminderTimer = window.setInterval(refreshApprovalOnFocus, 30000)
  }
})
onBeforeUnmount(() => {
  clearTimeout(searchTimer); requestSeq++; scanSeq++; detailSeq++; reminderSeq++
  window.removeEventListener('focus', refreshApprovalOnFocus)
  document.removeEventListener('visibilitychange', refreshApprovalOnFocus)
  window.clearInterval(reminderTimer)
  Object.values(proofUrls.value).forEach(url => URL.revokeObjectURL(url))
})
</script>

<template>
  <PlatingMobile v-if="mobileWorkbench" />
  <template v-else>
  <section class="plating-workspace" aria-label="电镀工作台">
    <div class="plating-page" :class="{'plating-task-page':showTasks && canPlatingWork}">
      <header class="plating-heading">
        <h1>电镀工作台</h1>
        <button v-if="focusedLine" type="button" class="plating-secondary" @click="router.replace(pendingAction ? {path:'/plating',query:{lane}} : '/plating')">返回电镀待办</button>
        <button v-else-if="mobileProof && (platingMobileHomeEnabled || route.query.workbench === 'mobile')" type="button" class="plating-secondary"
          @click="router.replace(platingMobileHomeEnabled ? '/plating' : '/plating?workbench=mobile')">返回移动待办</button>
        <button v-else-if="canViewQueues && supportsTasks && !isPrimaryView" type="button" class="plating-secondary"
          @click="selectPrimaryStage(primaryStage)">返回待办</button>
      </header>

      <p v-if="scopeLoading" class="plating-empty" role="status">正在读取电镀阶段权限…</p>
      <div v-else-if="scopeError" class="plating-notice error" role="alert">
        {{ scopeError }} <button type="button" @click="loadScope">重试</button>
      </div>
      <p v-else-if="scopeReady && !canViewQueues" class="plating-empty" role="status">当前账号尚未分配电镀阶段。</p>

      <template v-if="canViewQueues">
      <div v-if="pendingAction" class="plating-notice error plating-recovery" role="status">
        上次提交结果待确认。
        <button v-if="canRetryHere" type="button" :disabled="posting" @click="retrySubmission">{{ posting ? '正在确认…' : '重试原提交' }}</button>
        <small v-else class="action-reason">请返回电镀待办，核对上一笔记录后重试。</small>
        <small v-if="posting" class="action-reason action-reason--row" role="status">{{ submissionReason }}</small>
      </div>
      <p v-if="recoveryError" class="plating-notice error" role="alert">{{ recoveryError }}</p>
      <div v-if="!focusedLine && primaryStages.length" class="plating-stage-switch" role="group" aria-label="电镀阶段">
        <button v-for="[value,labelText] in primaryStages" :key="value" type="button"
          :aria-pressed="primaryStage===value && isPrimaryView" @click="selectPrimaryStage(value)">{{ labelText }}</button>
      </div>
      <div v-if="!focusedLine && handoffOperations.length" class="plating-lanes" role="group" aria-label="工序额外操作">
        <button v-for="[value,labelText] in handoffOperations" :key="value" type="button"
          :aria-pressed="!showTasks && lane===value" :class="{active:!showTasks && lane===value}" @click="openOperation(value)">
          {{ labelText }}<span v-if="value==='MAKEUP_REVIEW' && pendingApprovalCount>0" class="plating-reminder-count">
            <span class="sr-only">待审批 </span>{{ qty(pendingApprovalCount) }}
          </span>
        </button>
      </div>
      <details v-if="!focusedLine && pendingRecords.length && (showTasks || pendingRecords.some(([key]) => key === lane))"
        class="plating-more" :open="pendingRecords.some(([key]) => key === lane)">
        <summary>管理待办</summary>
        <div class="plating-lanes" role="group" aria-label="管理待办">
          <button v-for="[value,labelText] in pendingRecords" :key="value" type="button"
            :aria-pressed="!showTasks && lane===value" :class="{active:!showTasks && lane===value}" @click="openOperation(value)">{{ labelText }}</button>
        </div>
      </details>
      <template v-if="proofUnavailable">
        <h2 class="plating-queue-heading">镀层凭证</h2>
        <p class="plating-empty" role="status">当前账号没有登记镀层凭证的权限。</p>
      </template>
      <template v-else-if="showTasks">
        <ArrivalSelection :selected="taskSearch" @select="serial => tasks?.findSerial(serial)" />
        <p v-if="notice" class="plating-notice success" role="status">{{ notice }}</p>
        <p v-if="error" class="plating-notice error" role="alert">{{ error }}</p>
        <PlatingTasks :key="taskStage" ref="tasks" :stages="grantedStages" :stage="taskStage" :initial-search="taskSearch"
          :can-view-artwork="canPlatingWork" @preview="showArtwork"
          :can-receive="canReceive" :can-manage="canManage"
          :can-view-handoffs="!coatingLane && !approverOnly && !proofOnly"
          :busy="posting || coatingBusy || !!pendingAction" :busy-reason="submissionReason || coatingReason"
          @searched="term => { taskSearch = term }" @action="openTask" @scan="openTaskScan" />
      </template>
      <template v-else>
      <h2 class="plating-queue-heading">{{ laneLabel }}</h2>
      <ArrivalSelection v-if="!focusedLine && !coatingLane" :selected="search" @select="serial => { search = serial }" />

      <section v-if="showScanner" class="plating-scanner" aria-label="扫码核对批次">
        <form class="plating-scan-form" @submit.prevent="lookupScan()">
          <ScanSearchField :disabled="scan.busy" camera-label="电镀批次二维码相机"
            album-label="电镀批次二维码图片" @select="scanPhoto">
            <input v-model="scan.batch" type="text" maxlength="120" aria-label="手输批次号"
              :placeholder="coatingLane ? '输入回货批次、订单号或流水号' : '手输批次号'" autocomplete="off" @input="clearScanResult">
          </ScanSearchField>
          <button type="submit" class="plating-primary" :disabled="scan.busy || !scan.batch.trim()">查找</button>
          <small v-if="scan.busy || !scan.batch.trim()" class="action-reason action-reason--row" role="status">
            {{ scan.busy ? '正在核对批次，请稍候再查找或扫码。' : coatingLane ? '请先输入回货批次、订单号或流水号，也可扫码。' : '请先输入批次号，也可扫码。' }}
          </small>
        </form>
        <div v-if="!coatingLane" class="plating-scan-actions">
          <details class="plating-scan-color">
            <summary>核对颜色</summary>
            <label><span class="sr-only">电镀颜色核对</span><input v-model="scan.color" type="text" maxlength="120" placeholder="输入实物颜色" @input="clearScanResult" @keydown.enter.prevent="lookupScan()"></label>
          </details>
        </div>
        <p v-if="scan.error" class="plating-notice error" role="alert">{{ scan.error }}</p>
        <section v-if="scan.result?.status==='MATCH'" class="plating-scanned-result" aria-label="批次核对结果">
          <div v-for="match in scan.result.matches || []" :key="match.handoffLineId || match.returnLineId || match.replateDispatchId || match.dispatchLineId" class="plating-match">
            <dl class="plating-identity">
              <div><dt>流水号</dt><dd>{{ match.serialNo || '—' }}</dd></div>
              <div><dt>图号</dt><dd>{{ match.designNo || '—' }}</dd></div>
              <div><dt>批次</dt><dd>{{ match.sourceBatch || '—' }} <small>{{ batchKindLabel(match.batchKind) }}</small></dd></div>
              <div><dt>电镀颜色</dt><dd>{{ match.platingColor || '—' }}</dd></div>
              <div><dt>供应商</dt><dd>{{ match.supplierName || '—' }}</dd></div>
              <div><dt>待处理</dt><dd>{{ qty(match.quantity) }} 件</dd></div>
            </dl>
            <p v-if="match.receiptBatch && match.receiptBatch !== match.sourceBatch" class="plating-help">回货批次 {{ match.receiptBatch }}</p>
            <template v-if="match.routeIssue">
              <p class="plating-notice error">{{ match.routeIssue }}</p>
              <button v-if="canManage && match.routeCandidates?.length" type="button" class="plating-secondary" @click="openDialog('routeConfirmation',match)">确认下一工序</button>
            </template>
            <button v-else-if="canOpenScannedTask(match)" type="button" class="plating-primary" :disabled="scan.busy" @click="openScannedTask(match)">{{ lane==='RETURN' ? '登记实收' : lane==='INSPECTION' ? '登记质检' : isReceivingMatch(match) ? '确认接收实数' : '发起交接' }}</button>
            <small v-if="scan.busy && !match.routeIssue && canOpenScannedTask(match)" class="action-reason" role="status">正在核对批次，请稍候。</small>
          </div>
        </section>
        <section v-else-if="scan.result?.status==='COATING'" class="plating-match" aria-label="异常收货批次核对">
          <p class="plating-help">{{ scan.result.reason }}</p>
          <button v-for="match in scan.result.matches" :key="match.returnLineId" type="button" class="plating-secondary" :disabled="coatingBusy" @click="openCoating(match)">选择 R-{{ match.returnLineId }} · {{ match.sourceBatch }} · {{ match.platingColor }} · {{ qty(match.quantity) }} 件</button>
          <small v-if="coatingBusy && scan.result.matches.length" class="action-reason" role="status">{{ coatingReason }}</small>
          <CoatingUnmatched v-if="lane==='EXCEPTION_RECEIPT' && canReceive && !scan.busy && scan.result.needsSelection" :batch="scan.result.code" :submit-arrival="sendSubmission" :disabled="posting || !!pendingAction" :disabled-reason="submissionReason" />
        </section>
        <div v-else-if="scan.result" class="plating-notice error" role="status">
          {{ scan.result.reason || '批次须核对。' }}
          <button v-if="scan.result.status==='REVIEW' && lane==='HANDOFF' && canReceive" type="button" :disabled="posting || !!pendingAction" @click="checkExceptionalArrival">实物已到，上一道未报</button>
          <button v-else-if="scan.result.status==='REVIEW'" type="button" :disabled="posting || !!pendingAction" @click="recordScanReview">登记待核对</button>
          <small v-if="scan.result.status==='REVIEW' && submissionReason" class="action-reason" role="status">{{ submissionReason }}</small>
        </div>
      </section>

      <form v-if="!focusedLine && lane!=='SCAN_REVIEW'" class="plating-search-row" aria-label="电镀清单查询" @submit.prevent="queryRows">
        <label class="plating-search"><span class="sr-only">搜索订单、批次或供应商</span><input v-model="search" type="search" placeholder="搜索订单、流水号、批次或供应商"></label>
        <DateRangeFilter v-if="canFilterArrival" :model-value="arrivalDates" label="到岗日期" @update:model-value="setArrivalDates" />
        <button v-if="canFilterArrival" class="plating-query" type="submit">查询</button>
        <span v-else class="plating-total">{{ total }} 条</span>
      </form>
      <div v-if="!focusedLine && canFilterArrival" class="plating-date-summary">
        <DateRangeSummary :model-value="arrivalDates" label="到岗" @clear="setArrivalDates({dateFrom:'',dateTo:''})" />
        <span class="plating-total">{{ total }} 条</span>
      </div>
      <p v-if="notice" class="plating-notice success" role="status">{{ notice }}</p>
      <div v-if="error" class="plating-notice error" role="alert">{{ error }} <button type="button" @click="loadRows(page)">重试</button></div>
      <section v-if="lane==='RETURN' && supplierBalances.length" class="plating-supplier-balances" aria-label="供应商待回货">
        <div v-for="balance in supplierBalances" :key="balance.internal ? 'INTERNAL' : balance.supplierName" class="plating-supplier-balance">
          <strong>{{ balance.internal ? '厂内返镀' : balance.supplierName }}</strong>
          <dl><div><dt>首次待回</dt><dd>{{ qty(balance.firstPendingQuantity) }}</dd></div>
            <div><dt>返镀待回</dt><dd>{{ qty(balance.replatePendingQuantity) }}</dd></div>
            <div><dt>{{ balance.internal ? '厂内待完工' : '供应商手上' }}</dt><dd>{{ qty(balance.totalPendingQuantity) }}</dd></div></dl>
        </div>
      </section>
      <p v-if="loading && !rows.length" class="plating-empty" role="status">正在读取{{ stageLabel }}任务…</p>
      <p v-else-if="focusedLine && !error && !rows.length && !notice" class="plating-notice error" role="alert">指定明细已处理、已变化或不在当前岗位范围，请返回车间任务核对。</p>
      <p v-else-if="!error && !rows.length" class="plating-empty">{{ proofLane ? '当前没有待拍照的镀层凭证。' : '暂无' + laneLabel + '任务' }}</p>

      <ol v-else-if="rows.length" class="plating-list" :class="{ 'plating-focused': focusedLine }" :aria-busy="loading">
        <li v-for="row in rows" :key="rowKey(row)" class="plating-card" :data-gallery-order="row.serialNo">
          <template v-if="coatingLane">
            <header class="plating-card-head"><div><strong>{{ row.designNo || row.orderNo || row.sourceBatch }}</strong><small>#{{ row.serialNo }} · R-{{ row.returnLineId }}</small></div></header>
            <p class="plating-batch-id">{{ row.sourceBatch }} · {{ row.platingColor }}</p>
            <div v-if="proofLane" class="plating-metrics"><span>待拍照凭证 <b>{{ qty(row.quantity) }}</b> 件</span></div>
            <div v-else class="plating-metrics">
              <span>实收 <b>{{ qty(row.physicalQuantity) }}</b></span>
              <span>已关联交接 <b>{{ qty(row.handedQuantity) }}</b></span>
              <span v-if="row.differenceQuantity>0">差额待核对 <b>{{ qty(row.differenceQuantity) }}</b></span>
            </div>
            <p v-if="row.needsPackageReview" class="plating-notice error">{{ row.reviewReason }}</p>
            <p v-if="row.pendingMakeupQuantity>0">待补报审批 {{ qty(row.pendingMakeupQuantity) }} 件</p>
            <small v-if="row.releaseBlockReason" class="action-reason" role="status">{{ row.releaseBlockReason }}</small>
            <button type="button" class="plating-secondary full" :disabled="coatingBusy" @click="openCoating(row)">
              {{ proofLane ? '拍照上传凭证' : makeupLane ? '查看原收货回执' : '核对批次' }}
            </button>
            <small v-if="coatingBusy" class="action-reason" role="status">{{ coatingReason }}</small>
          </template>
          <template v-else-if="lane==='SEND'">

            <header class="plating-card-head">
              <label class="plating-select"><input type="checkbox" :checked="isSelected(row)" @change="toggleOrder(row,$event.target.checked)"><span>选择订单外发</span></label>
              <button v-if="row.serialNo" type="button" class="plating-link" @click="showArtwork(row)">查看图稿</button>
            </header>
            <div class="plating-order-id"><strong>{{ row.orderNo || row.designNo || '未命名单' }}</strong><small v-if="row.serialNo">#{{ row.serialNo }}</small></div>
            <p class="plating-summary">{{ row.productName || '产品待补' }} <span>计划 {{ qty(row.quantity) }} 件</span></p>
            <p class="plating-requirement"><b>电镀要求</b>{{ row.platingRequirements || '订单未填写电镀要求' }}</p>
            <p class="plating-next">下一工序：{{ row.nextStageName || '按生产流程确认' }}</p>
          </template>
          <template v-else-if="lane==='RETURN'">
            <header class="plating-card-head">
              <div><strong>{{ row.supplierName || '供应商待补' }}</strong><small>{{ row.dispatchNo || '外发单' }} · {{ stageLabel }}</small></div>
              <span v-if="isOverdue(row)" class="plating-badge overdue">回货逾期</span>
            </header>
            <p class="plating-date">外发 {{ row.sentAt || '—' }}<span v-if="row.expectedReturnAt"> · 约定回厂 {{ row.expectedReturnAt }}</span></p>
            <div class="plating-metrics">
              <span>首次实收 <b>{{ qty(row.returnedQuantity) }}</b></span><span>首次未回 <b>{{ qty(row.firstPendingQuantity) }}</b></span>
              <span>待质检 <b>{{ qty(row.pendingInspectionQuantity) }}</b></span><span>待返镀 <b>{{ qty(row.pendingReplateQuantity) }}</b></span>
              <span>已交接 <b>{{ qty(row.handedOffQuantity) }}</b></span><span>交接待核对 <b>{{ qty(row.handoffReviewQuantity) }}</b></span>
              <span>可交接 <b>{{ qty(row.totals?.qualifiedUnhandedQuantity) }}</b></span>
            </div>
            <div v-for="replate in row.replateDispatches || []" :key="replate.replateDispatchId" class="plating-line plating-return-replate">
              <div class="plating-order-id"><strong>{{ replateTargets[replate.targetType] || '返镀' }}</strong><small>{{ replate.supplierName }}</small></div>
              <p>{{ replate.sourceBatch || '批次待核对' }} · RPD-{{ replate.replateDispatchId }} · 返镀待回 {{ qty(replate.pendingQuantity) }} 件</p>
              <p v-if="replate.expectedReturnAt">约定回货 {{ dateText(replate.expectedReturnAt) }}<span v-if="isOverdue(replate)" class="plating-badge overdue">返镀逾期</span></p>
              <button v-if="number(replate.pendingQuantity)>0" type="button" class="plating-secondary" @click="openDialog('replateReturn',replate)">登记返镀回货</button>
            </div>
            <div class="plating-card-actions">
              <button type="button" class="plating-secondary" @click="openDialog('detail',row)">回货记录与返镀</button>
              <button v-if="number(row.pendingReturnQuantity)>0" type="button" class="plating-primary" @click="openDialog('return',row)">登记本次回货</button>
            </div>
          </template>
          <template v-else-if="lane==='INSPECTION'">
            <header class="plating-card-head"><div><strong>{{ row.supplierName || '供应商待补' }}</strong><small>{{ row.dispatchNo }} · 回货 {{ dateText(row.receivedAt) || '—' }}</small></div><span class="plating-badge">{{ row.lines?.some(line => line.isReplate) ? '待复检' : '待质检' }}</span></header>
            <div v-for="line in row.lines || []" :key="line.returnLineId" class="plating-line">
              <div class="plating-order-id"><strong>{{ line.orderNo || line.designNo || '订单' }}</strong><small v-if="line.serialNo">#{{ line.serialNo }}</small></div>
              <p>{{ line.sourceBatch || '批次待核对' }} · {{ line.platingColor || '颜色待核对' }} · {{ batchKindLabel(line.batchKind) }}<span v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)"> · 外发批次 {{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</span></p>
              <p>回货批次 R-{{ line.returnLineId }} · 本批实收 {{ qty(line.quantity) }}，待检 {{ qty(line.pendingInspectionQuantity) }}</p>
            </div>
            <div class="plating-card-actions"><button type="button" class="plating-secondary" @click="openDialog('detail',row)">凭证与记录</button><button v-if="canManage" type="button" class="plating-secondary" @click="openDialog('correction',{...row,recordType:'RETURN',field:'receivedAt'})">申请更正</button><button type="button" class="plating-primary" @click="actionFor(row)">登记质检</button></div>
          </template>
          <template v-else-if="lane==='EXCEPTION'">
            <p v-if="focusedLine" class="plating-help">{{stageLabel}} · 质检记录 {{row.inspectionId}}</p>
            <header class="plating-card-head"><div><strong>{{ row.supplierName || '供应商待补' }}</strong><small>{{ row.dispatchNo }} · 回厂 {{ dateText(row.receivedAt) || '—' }} · 品检 {{ dateText(row.inspectedAt) || '—' }}</small></div><span class="plating-badge overdue">异常待主管处理</span></header>
            <div class="plating-order-id"><strong>{{ row.orderNo || row.designNo || '订单' }}</strong><small v-if="row.serialNo">#{{ row.serialNo }}</small></div>
            <p class="plating-summary">{{ row.productName || '' }} · 本次检验 {{ qty(row.quantity) }} 件</p>
            <div class="plating-metrics"><span>合格 <b>{{ qty(row.qualifiedQuantity) }}</b></span><span>返镀待定 <b>{{ qty(row.replateQuantity) }}</b></span><span>异常挂起 <b>{{ qty(row.defectQuantity) }}</b></span></div>
            <p v-if="row.remark" class="plating-help">异常记录：{{ row.remark }}</p>
            <p class="plating-help">异常数量暂不进入可交接量，等待主管另行决定。</p>
            <ul v-if="row.decisionNotes?.length" class="plating-events"><li v-for="note in row.decisionNotes" :key="note.decisionId">{{ note.createdAt }} · 主管决定：{{ note.note }}</li></ul>
            <div class="plating-card-actions"><button v-if="row.serialNo" type="button" class="plating-secondary" @click="showArtwork(row)">查看订单图稿</button><button type="button" class="plating-secondary" @click="openDialog('detail',{...row,dispatchId:row.dispatchId})">查看回厂凭证与检验记录</button><button v-if="canManage" type="button" class="plating-primary" :disabled="!!focusedLine && !!pendingAction" @click="openDialog('exception',row)">记录主管决定</button></div>
          </template>
          <template v-else-if="lane==='HANDOFF'">
            <header class="plating-card-head">
              <div><strong>{{ row.nextStageName || '工序交接' }}</strong><small>{{ row.stageKey==='AFTER' ? '电镀后' : '电镀前' }} · {{ row.dispatchNo }}<span v-if="row.nextReceiverName"> · {{ row.nextReceiverName }}</span><span v-if="row.handoffAt"> · {{ dateText(row.handoffAt) }}</span></small></div>
              <span class="plating-badge" :class="{overdue:handoffStatus(row)==='交接待核对'}">{{ handoffStatus(row) }}</span>
            </header>
            <p v-if="row.rowType==='WAITING_CONFIRM' && !row.nextReceiverId && !row.adminOverride" class="plating-help">{{ unassignedReceiptHint }}</p>
            <div v-for="line in row.lines || []" :key="line.handoffLineId || line.inspectionId" class="plating-line">
              <div class="plating-order-id"><strong>{{ line.orderNo || line.designNo || '订单' }}</strong><small v-if="line.serialNo">#{{ line.serialNo }}</small></div>
              <p v-if="line.sourceBatch || line.platingColor">{{ line.sourceBatch }} · {{ line.platingColor }} · {{ batchKindLabel(line.batchKind) }}<span v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)"> · 外发批次 {{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</span></p>
              <template v-if="row.rowType==='READY'">
                <p>合格待交 {{ qty(line.qualifiedUnhandedQuantity) }} 件<span v-if="line.nextStageName"> · {{ line.nextStageName }}</span><span v-if="line.nextReceiverName"> · {{ line.nextReceiverName }}</span></p>
                <template v-if="line.routeIssue || !line.nextStageName && !row.nextStageName">
                  <p class="plating-notice error">{{ line.routeIssue || '请主管确认下一工序路线。' }}</p>
                  <button v-if="canManage && line.routeCandidates?.length" type="button" class="plating-secondary" @click="openDialog('routeConfirmation',line)">确认下一工序</button>
                </template>
                <template v-else>
                  <button type="button" class="plating-secondary" :disabled="loading || number(line.qualifiedUnhandedQuantity)<=0" @click="prepareHandoff({...row,lines:[line]})">发起交接</button>
                  <small v-if="loading || number(line.qualifiedUnhandedQuantity)<=0" class="action-reason" role="status">
                    {{ loading ? '正在更新交接记录，请稍候。' : '暂无合格待交件，请核对本批质检和交接记录。' }}
                  </small>
                </template>
              </template>
              <template v-else>
                <p>交接批次 H-{{ line.handoffLineId }} · 交出 {{ qty(line.quantity) }} 件</p>
                <p v-if="line.receivedQuantity != null">接收实数 {{ qty(line.receivedQuantity) }} 件<span v-if="line.receiverName"> · {{ line.receiverName }}</span></p>
                <p v-if="number(line.handoffReviewQuantity)>0">交接待核对 {{ qty(line.handoffReviewQuantity) }} 件</p>
              </template>
            </div>
            <div class="plating-card-actions">
              <button v-if="!receiverOnly && row.dispatchId" type="button" class="plating-secondary" @click="openDialog('detail',row)">批次与返镀</button>
              <template v-if="row.rowType!=='READY' && row.canReceive && row.lines?.some(line => line.receivedQuantity == null)">
                <button type="button" class="plating-primary" :disabled="!!receiptLockReason(row)" @click="actionFor(row)">确认接收实数</button>
                <small v-if="receiptLockReason(row)" class="action-reason action-reason--row" role="status">{{ receiptLockReason(row) }}</small>
              </template>
            </div>
          </template>
          <template v-else-if="lane==='HANDOFF_REVIEW'">
            <p v-if="focusedLine" class="plating-help">{{ stageLabel }} · 交接明细 H-{{ row.handoffLineId }}</p>
            <header class="plating-card-head"><div><strong>{{ row.designNo || '交接明细' }} · #{{ row.serialNo }}</strong><small>{{ row.sourceBatch }} · {{ row.platingColor }} · {{ row.nextStageName }}</small></div>
              <span class="plating-badge overdue">{{ row.status==='REVIEW_NOTED' ? '已记录核对' : '交接待核对' }}</span></header>
            <div class="plating-metrics"><span>交出 <b>{{ qty(row.quantity) }}</b></span><span>实收 <b>{{ qty(row.receivedQuantity) }}</b></span><span>待核对 <b>{{ qty(row.handoffReviewQuantity) }}</b></span></div>
            <p class="plating-help">实收确认 {{ row.receiverName || row.receivedBy || '—' }} · {{ dateText(row.receivedAt) }}</p>
            <ul v-if="row.reviewNotes?.length" class="plating-events">
              <li v-for="(note,index) in row.reviewNotes" :key="note.reviewId || index">{{ dateText(note.createdAt) }} · {{ note.actorName || note.createdBy }} · {{ note.note }}</li>
            </ul>
            <div class="plating-card-actions">
              <button type="button" class="plating-secondary" @click="openDialog('detail',row)">外发批次记录</button>
              <button v-if="canManage" type="button" class="plating-primary" :disabled="!!focusedLine && !!pendingAction" @click="openDialog('handoffReview',row)">记录差额核对</button>
            </div>
          </template>
          <template v-else-if="lane==='SCAN_REVIEW'">
            <header class="plating-card-head"><div><strong>{{ row.batch }}</strong><small>{{ row.color || '颜色未提供' }} · {{ mainLanes.find(([key]) => key===row.lane)?.[1] }}</small></div><span class="plating-badge overdue">批次待核对</span></header>
            <p class="plating-help">{{ row.reason }}</p><p class="plating-help">{{ row.recordedBy || '—' }} · {{ dateText(row.recordedAt) }}</p>
          </template>
          <template v-else-if="lane==='SHORTAGE'">
            <p v-if="focusedLine" class="plating-help">{{ stageLabel }} · 流水号 {{ row.serialNo }} · 外发明细 {{ row.dispatchLineId }}</p>
            <header class="plating-card-head"><div><strong>{{ row.supplierName }} · {{ row.dispatchNo }}</strong><small>{{ row.orderNo || row.designNo }} · 外发 {{ qty(row.sentQuantity) }} · 实回 {{ qty(row.returnedQuantity) }}</small></div><span class="plating-badge overdue">待处理短少</span></header>
            <p class="plating-summary">尚未回 {{ qty(row.pendingReturnQuantity) }} 件；未确认无法补回前，请继续保留为未回。</p>
            <button v-if="canManage" type="button" class="plating-primary full" :disabled="!!focusedLine && !!pendingAction" @click="openDialog('shortage',row)">处理短少</button>
            <p v-else class="plating-help">由指定管理人员确认补做或短数结案。</p>
          </template>
          <template v-else>
            <header class="plating-card-head"><div><strong>{{ row.dispatchNo || row.orderNo || '业务记录' }}</strong><small>{{ row.supplierName || row.nextStageName || '待核对' }}</small></div><span class="plating-badge">接收方待核对</span></header>
            <p class="plating-summary">{{ row.field || row.recordType }}：{{ row.oldValue }} → {{ row.newValue }}</p>
            <p class="plating-help">更正原因：{{ row.reason || '—' }}</p>
            <template v-if="canReceive">
              <button type="button" class="plating-primary full" :disabled="posting || !!pendingAction" @click="confirmCorrection(row)">确认并同步更正</button>
              <small v-if="submissionReason" class="action-reason" role="status">{{ submissionReason }}</small>
            </template>
          </template>
          <small v-if="canManage && focusedLine && pendingAction" class="action-reason" role="status">{{ submissionReason }}</small>
          <div v-if="['RETURN','ALL'].includes(lane) && row.lines?.length" class="plating-inline-lines">
            <details><summary>订单明细 {{ row.lines.length }} 条</summary><ul><li v-for="line in row.lines" :key="line.dispatchLineId">
              <span>{{ line.designNo || line.orderNo }} · #{{ line.serialNo }} · {{ batchKindLabel(line.batchKind) }}</span>
              <span>{{ line.sourceBatch || '批次待核对' }} · {{ line.platingColor || '颜色待核对' }}</span>
              <span>送 {{ qty(line.sentQuantity) }} / 首次实收 {{ qty(line.returnedQuantity) }} / 首次未回 {{ qty(line.pendingReturnQuantity) }}</span>
              <button v-if="canManage && number(line.pendingReturnQuantity)>0" type="button" class="plating-link" @click="openDialog('shortage',{...row,...line})">首次未回处理</button>
            </li></ul></details>
          </div>
        </li>
      </ol>

      <nav v-if="pages>1" class="plating-pagination" aria-label="电镀任务分页">
        <button type="button" :disabled="loading||page<=1" @click="loadRows(page-1)">上一页</button>
        <span>{{ page }} / {{ pages }}</span>
        <button type="button" :disabled="loading||page>=pages" @click="loadRows(page+1)">下一页</button>
        <small v-if="loading||page<=1||page>=pages" class="action-reason action-reason--row" role="status">
          {{ loading ? '正在读取任务，请稍候再翻页。' : page<=1 ? '已是第一页，可点下一页。' : '已是最后一页，可点上一页。' }}
        </small>
      </nav>
      <footer v-if="lane==='SEND'" class="plating-footer">
        <span>已选 {{ selectedOrders.size }} 款
          <small v-if="!selectedOrders.size" class="action-reason" role="status">请先勾选要外发的订单。</small>
        </span>
        <button type="button" class="plating-primary" :disabled="!selectedOrders.size" @click="openDialog('dispatch')">创建外发单</button>
      </footer>
      </template>
      <CoatingBatch v-if="coatingLot" :lot="coatingLot" :review-mode="makeupLane" :proof-mode="proofLane" :handoff-line-id="arrivalHandoff"
        :posting="posting" :pending="!!pendingAction" :send="sendSubmission" :retry="retrySubmission"
        :retry-error="recoveryError" @close="closeCoating" @saved="coatingSaved" />
      </template>
    </div>

    <el-dialog :model-value="!!dialog" :title="formActions[dialog]?.[0] || '电镀记录'" width="min(620px, calc(100% - 20px))" :close-on-click-modal="false" :close-on-press-escape="!proofBusy" :show-close="!proofBusy" @update:model-value="value=>{if(!value)closeDialog()}">
      <div v-if="dialog==='dispatch'" class="plating-form">
        <label>供应商<input v-model="form.supplierName" maxlength="120" placeholder="本张外发单对应一家供应商"></label>
        <label>外发时间<input v-model="form.sentAt" type="datetime-local"></label>
        <label>约定回厂日期<input v-model="form.expectedReturnAt" type="date"></label>
        <section v-for="line in form.lines" :key="line.workorderId" class="plating-form-line">
          <strong>{{ line.orderNo }} <small>#{{ line.serialNo }}</small></strong><span>{{ line.productName }} · {{ line.platingRequirements || '未填电镀要求' }}</span>
          <label>本次送出数量<input v-model="line.quantity" type="number" min="1" step="1" inputmode="numeric"></label>
          <div class="plating-source-field">
            <span class="plating-source-title">外发批次
              <small v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)" class="plating-outbound-batch">{{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</small>
              <small v-else-if="line.sourcesLoading" class="plating-help">正在生成…</small>
            </span>
            <span class="plating-help">按本订单当前电镀工序的外发顺序由系统自动生成，保存后不可手工修改。</span>
          </div>
          <div class="plating-source-field">
            <span class="plating-source-title">来源批次</span>
            <span v-if="line.sourcesLoading" class="plating-help" role="status">正在读取可用来源…</span>
            <p v-else-if="line.sourcesError" class="plating-notice error" role="alert">{{ line.sourcesError }}</p>
            <span v-else-if="line.sources?.length === 1" class="plating-source-fixed">{{ sourceOptionLabel(line.sources[0]) }}</span>
            <label v-else-if="line.sources?.length > 1">选择来源批次<select v-model="line.sourceBatch" @change="syncSourceSelection(line)">
              <option value="">请选择来源批次</option>
              <option v-for="source in line.sources" :key="source.sourceBatch" :value="source.sourceBatch">{{ sourceOptionLabel(source) }}</option>
            </select></label>
            <p v-else class="plating-notice error" role="alert">当前订单没有可用来源批次。</p>
          </div>
          <label>电镀颜色<input v-model="line.platingColor" maxlength="120" placeholder="填写本批电镀颜色" @input="line.platingColorTouched = true"></label>
          <label>批次类别<select v-model="line.batchKind"><option value="">请选择</option><option value="BULK">大货</option><option value="SAMPLE">样品</option></select></label>
        </section>
        <p class="plating-help">来源批次由系统按订单当前可用批次列出；一张外发单只选一家供应商，订单分行记录送出数量。</p>
      </div>
      <div v-else-if="dialog==='return' || dialog==='replateReturn'" class="plating-form">
        <p><strong>{{ target?.supplierName }}</strong> · {{ target?.dispatchNo }}</p>
        <small v-if="form.lines.length>1" class="plating-help">请逐批核对，未到货的明细填 0 或清空，本次不登记。</small>
        <section v-for="line in form.lines" :key="line.dispatchLineId" class="plating-form-line" @input="saveEntry(line)">
          <PlatingArtwork standard :row="line" style="width:84px" @preview="showArtwork"/>
          <strong>{{ line.designNo || line.orderNo }} <small>#{{ line.serialNo }}</small></strong>
          <span>{{ line.sourceBatch }} · {{ line.platingColor }} · {{ batchKindLabel(line.batchKind) }} · 明细 #{{ line.dispatchLineId }} {{ outboundBatchText(line.outboundBatchNo,line.isRemake) }}</span>
          <span v-if="line.replateDispatchId">原回货 R-{{ line.sourceReturnLineId }} · 返镀单 RPD-{{ line.replateDispatchId }}</span>
          <span>应收 {{ qty(line.expected) }} 件 · 按本批{{ line.replateDispatchId ? '返镀' : '外发' }}未回量预填，可修改</span>
          <small v-if="line.draft?.warning" class="action-reason" role="alert">{{ line.draft.warning }}</small>
          <small v-else-if="line.restored">已恢复本批手填草稿，请核对实物。</small>
          <small v-if="line.changed || posting || pendingAction" class="action-reason" role="status">{{ line.changed ? '工单、图稿或余量已变化，请先核对最新资料。' : submissionReason }}</small>
          <button v-if="line.changed" type="button" class="plating-secondary" @click="line.draft.clear(); line.changed=false">本批资料有变，放弃旧草稿并按最新数据重核</button>
          <label>{{ line.replateDispatchId ? '本次返镀实收' : '本次实收数量' }}<input v-model="line.quantity" :disabled="posting || !!pendingAction || line.changed" type="number" :min="line.replateDispatchId ? 1 : 0" :max="line.expected" step="1" inputmode="numeric"></label>
        </section>
        <details class="plating-form-options"><summary>修改签收时间</summary><label>本次签收时间<input v-model="form.receivedAt" type="datetime-local"></label></details>
        <p class="plating-help">签收后另行质检，未收部分继续待回。</p>
      </div>
      <div v-else-if="dialog==='replateDispatch'" class="plating-form">
        <p><strong>{{ target?.designNo || target?.orderNo }}</strong> · {{ target?.sourceBatch }} · 原回货 R-{{ target?.returnLineId }}</p>
        <label>返镀去向<select v-model="form.targetType"><option value="">请选择实际返镀地点</option><option v-for="(labelText,value) in replateTargets" :key="value" :value="value">{{ labelText }}</option></select></label>
        <label v-if="form.targetType==='OTHER_SUPPLIER'">返镀供应商<input v-model="form.supplierName" maxlength="120" placeholder="填写实际接货厂家"></label>
        <p v-else-if="form.targetType==='ORIGINAL_SUPPLIER'" class="plating-help">原供应商 {{ target?.supplierName }}</p>
        <label>本次安排返镀数量<input v-model="form.quantity" type="number" min="1" :max="target?.replateToDispatchQuantity" step="1" inputmode="numeric"></label>
        <details class="plating-form-options"><summary>设置时间</summary><label>返镀送出时间<input v-model="form.sentAt" type="datetime-local"></label><label>约定回货日期<input v-model="form.expectedReturnAt" type="date"></label></details>
      </div>
      <div v-else-if="dialog==='inspect'" class="plating-form">
        <p><strong>{{ target?.supplierName }}</strong> · {{ target?.dispatchNo }}</p>
        <div class="plating-form-line">
          <div class="plating-photo-actions">
            <button type="button" class="plating-secondary" :disabled="!canChoosePhoto" @click="choosePhotos(target?.returnId, photoCamera)">拍照上传质检照片</button>
            <button type="button" class="plating-secondary" :disabled="!canChoosePhoto" @click="choosePhotos(target?.returnId, uploadInput)">从相册选择质检照片</button>
          </div>
          <p v-if="proofNotice" class="plating-help" role="status">{{ proofNotice }}</p>
          <p v-if="proofError" class="plating-notice error" role="alert">{{ proofError }}</p>
          <button v-if="pendingPhotoUpload" type="button" class="plating-secondary" :disabled="proofBusy || posting" @click="uploadPhotos">重试 R-{{ pendingPhotoUpload.returnId }} 的照片上传</button>
          <small v-if="!canChoosePhoto" class="action-reason" role="status">{{ photoReason }}</small>
        </div>
        <section v-for="line in form.lines" :key="line.returnLineId" class="plating-form-line" @input="saveEntry(line)">
          <PlatingArtwork standard :row="line" style="width:84px" @preview="showArtwork"/>
          <small v-if="line.draft?.warning" class="action-reason" role="alert">{{ line.draft.warning }}</small>
          <small v-else-if="line.restored">已恢复本批手填草稿，请核对实物。</small>
          <small v-if="line.changed || posting || pendingAction" class="action-reason" role="status">{{ line.changed ? '工单、图稿或余量已变化，请先核对最新资料。' : submissionReason }}</small>
          <button v-if="line.changed" type="button" class="plating-secondary" @click="line.draft.clear(); line.changed=false">本批资料有变，放弃旧草稿并按最新数据重核</button>
          <strong>{{ line.designNo || line.orderNo }} <small>#{{ line.serialNo }}</small></strong>
          <span>R-{{ line.returnLineId }} · {{ line.sourceBatch }} · {{ line.platingColor }}<span v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)"> · 外发批次 {{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</span></span>
          <span>{{ line.isReplate ? '本批待复检' : '本批待质检' }} {{ qty(line.pendingInspectionQuantity) }} 件</span>
          <div class="plating-quantity-grid">
            <label>不合格<input :value="line.rejectedQuantity" type="number" min="0" :max="line.quantity" step="1"
              inputmode="numeric" :disabled="line.changed || posting || !!pendingAction" @input="setRejected(line,$event.target.value)"></label>
            <label>合格<input :value="line.qualifiedQuantity" type="number" readonly placeholder="按实检减不良计算"></label>
          </div>
          <label v-if="+line.rejectedQuantity>0">不合格原因<input v-model="line.remark" :disabled="line.changed || posting || !!pendingAction" maxlength="500" placeholder="请按现场情况填写"></label>
          <small class="plating-help">合格件继续交接，不合格件打回返镀。</small>
          <details class="plating-form-options">
            <summary>分次质检</summary>
            <label>本次检验数量<input :value="line.quantity" type="number" min="1" :max="line.pendingInspectionQuantity" step="1"
              inputmode="numeric" :disabled="line.changed || posting || !!pendingAction"
              @input="line.quantity=$event.target.value;setRejected(line,line.rejectedQuantity)"></label>
          </details>
        </section>
        <details class="plating-form-options"><summary>修改质检时间</summary><label>质检时间<input v-model="form.inspectedAt" type="datetime-local"></label></details>
      </div>
      <div v-else-if="dialog==='handoff'" class="plating-form">
        <section v-for="line in form.lines" :key="line.inspectionId" class="plating-form-line">
          <strong>{{ line.designNo || line.orderNo }} <small>#{{ line.serialNo }}</small></strong>
          <span>可交接 {{ qty(line.qualifiedUnhandedQuantity ?? line.qualifiedQuantity) }} 件 · {{ line.nextStageName || target?.nextStageName }}<span v-if="line.nextReceiverName"> · {{ line.nextReceiverName }}</span></span>
          <label>本次交接数量<input v-model="line.quantity" type="number" min="0" :max="line.qualifiedUnhandedQuantity ?? line.qualifiedQuantity" step="1" inputmode="numeric"></label>
        </section>
        <label>下一工序签收人
          <select v-model="form.nextReceiverId" :disabled="!handoffReceivers.length || posting || !!pendingAction">
            <option value="" disabled>请选择签收人</option>
            <option v-for="person in handoffReceivers" :key="person.userId" :value="person.userId">{{ person.nickName }}</option>
          </select>
        </label>
        <details class="plating-form-options"><summary>修改交接时间</summary><label>交接时间<input v-model="form.handoffAt" type="datetime-local"></label></details>
      </div>
      <div v-else-if="dialog==='confirm'" class="plating-form">
        <p v-if="target?.adminOverride === true" class="plating-help">管理员代签收，会记录您的账号和实收件数。</p>
        <p v-else-if="!target?.nextReceiverId" class="plating-help">{{ unassignedReceiptHint }}</p>
        <section v-for="line in form.lines" :key="line.handoffLineId" class="plating-form-line">
          <strong>{{ line.designNo || line.orderNo }} <small>#{{ line.serialNo }}</small></strong>
          <span>H-{{ line.handoffLineId }} · 交出 {{ qty(line.quantity) }} 件</span>
          <label>接收实数<input v-model="line.receivedQuantity" type="number" min="0" :max="line.quantity" step="1" inputmode="numeric"></label>
          <template v-if="line.receivedQuantity!=='' && number(line.receivedQuantity)<number(line.quantity)">
            <p class="plating-help">差额 {{ qty(number(line.quantity)-number(line.receivedQuantity)) }} 件进入交接待核对。</p>
            <label>差异说明<textarea v-model="line.remark" maxlength="300" rows="2" placeholder="选填"></textarea></label>
          </template>
        </section>
      </div>
      <div v-else-if="dialog==='handoffReview'" class="plating-form">
        <p><strong>{{ target?.designNo }} · H-{{ target?.handoffLineId }}</strong> · 交接待核对 {{ qty(target?.handoffReviewQuantity) }} 件</p>
        <label>核对记录<textarea v-model="form.reason" maxlength="500" rows="3" placeholder="填写核对结果或现场处理进展"></textarea></label>
        <p class="plating-help">保存后保留差额，供车间确认后续处理规则。</p>
      </div>
      <div v-else-if="dialog==='routeConfirmation'" class="plating-form">
        <p><strong>{{ target?.designNo || target?.orderNo }}</strong> · #{{ target?.serialNo }}</p>
        <label>下一工序<select v-model="form.nextStageId">
          <option value="">从工单路线选择</option>
          <option v-for="candidate in target?.routeCandidates || []" :key="candidate.stageId" :value="candidate.stageId">{{ candidate.stageName }}</option>
        </select></label>
        <label>确认依据<textarea v-model="form.reason" maxlength="500" rows="3" placeholder="记录车间确认的订单路线"></textarea></label>
      </div>
      <div v-else-if="dialog==='shortage'" class="plating-form">
        <p><strong>{{ target?.orderNo || target?.designNo }}</strong> · 外发 {{ qty(target?.sentQuantity) }} · 实回 {{ qty(target?.returnedQuantity) }} · 尚未回 {{ qty(target?.pendingReturnQuantity) }}</p><label>处理方式<select v-model="form.resolutionType"><option value="REMAKE">安排补做</option><option value="CLOSE_SHORT">按短数结案</option></select></label><label class="plating-check"><input v-model="form.confirmedNoMoreSupply" type="checkbox">已确认供应商无法补回</label><label>原因<textarea v-model="form.reason" maxlength="500" rows="3" placeholder="记录确认情况和处理原因"></textarea></label><p class="plating-help">只有确认无法补回后，才能登记补做或按短数结案。</p>
      </div>
      <div v-else-if="dialog==='correction'" class="plating-form">
        <p><strong>{{ correctionFields[form.recordType]?.[form.field] }}</strong> · 记录 {{ form.recordId }}</p>
        <label>更正后内容<input v-model="form.newValue" maxlength="500" :type="form.field==='receivedAt' ? 'datetime-local' : form.field==='supplierName' ? 'text' : 'number'"></label>
        <label>更正原因<textarea v-model="form.reason" maxlength="500" rows="3"></textarea></label>
        <p class="plating-help">更正保留原值、原因、经办人和时间。已交接记录由接收方核对。</p>
      </div>
      <div v-else-if="dialog==='exception'" class="plating-form"><p><strong>{{ target?.orderNo || target?.designNo }}</strong> · 异常挂起 {{ qty(target?.defectQuantity) }} 件</p><label>主管决定/备注<textarea v-model="form.reason" maxlength="500" rows="4" placeholder="记录主管判断与后续安排"></textarea></label><p class="plating-help">本次只记录决定，不会解除挂起，也不会改变可交接数量或订单流程。</p></div>
      <div v-else-if="dialog==='detail'" class="plating-detail">
        <p v-if="dialogError" class="plating-notice error" role="alert">{{ dialogError }}</p>
        <p v-if="proofNotice" class="plating-help" role="status">{{ proofNotice }}</p>
        <p v-if="proofError" class="plating-notice error" role="alert">{{ proofError }}</p>
        <button v-if="pendingPhotoUpload" type="button" class="plating-secondary" :disabled="proofBusy || posting" @click="uploadPhotos">重试 R-{{ pendingPhotoUpload.returnId }} 的照片上传</button>
        <small v-if="pendingPhotoUpload && savingReason" class="action-reason" role="status">{{ savingReason }}</small>
        <p v-if="!detail && !dialogError">正在读取外发记录…</p>
        <template v-else>
          <header><strong>{{ detail.dispatch?.supplierName }} · {{ detail.dispatch?.dispatchNo }}</strong><span>{{ stageLabel }} · {{ dateText(detail.dispatch?.sentAt) }}</span></header>
          <section v-for="line in detail.dispatch?.lines || []" :key="line.dispatchLineId" class="plating-form-line">
            <strong>来源批次 {{ line.sourceBatch }} · {{ batchKindLabel(line.batchKind) }}<span v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)"> · 外发批次 {{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</span></strong>
            <span>{{ line.designNo }} · #{{ line.serialNo }} · {{ line.platingColor }}</span>
            <span>外发 {{ qty(line.sentQuantity) }} · 首次实收 {{ qty(line.returnedQuantity) }} · 首次未回 {{ qty(line.pendingReturnQuantity) }}</span>
            <button v-if="canManage" type="button" class="plating-link" @click="openDialog('correction',{ recordType:'DISPATCH', recordId:line.dispatchLineId, field:'sentQuantity' })">申请更正外发数量</button>
          </section>
          <section v-for="receipt in detail.returns || []" :key="receipt.returnId" class="plating-form-line">
            <strong>回货记录 · {{ dateText(receipt.receivedAt) }} <small v-if="receipt.receiverName">{{ receipt.receiverName }}</small></strong>
            <div v-for="line in receipt.lines || []" :key="line.returnLineId" class="plating-line">
              <p><b>R-{{ line.returnLineId }}</b> · {{ line.designNo || line.orderNo }} · {{ line.isReplate ? '返镀实收' : '首次实收' }} {{ qty(line.quantity) }} 件<span v-if="outboundBatchText(line.outboundBatchNo, line.isRemake)"> · 外发批次 {{ outboundBatchText(line.outboundBatchNo, line.isRemake) }}</span></p>
              <p v-for="inspection in line.inspections || []" :key="inspection.inspectionId">合格 {{ qty(inspection.qualifiedQuantity) }} · 返镀 {{ qty(inspection.replateQuantity) }} · 异常 {{ qty(inspection.defectQuantity) }}<span v-if="inspection.actorName"> · {{ inspection.actorName }}</span></p>
              <button v-if="canManage && number(line.replateToDispatchQuantity)>0" type="button" class="plating-primary" @click="openDialog('replateDispatch',{ ...detail.dispatch, ...receipt, ...line })">打回返镀 {{ qty(line.replateToDispatchQuantity) }} 件</button>
              <button v-if="canManage" type="button" class="plating-link" @click="openDialog('correction',{ recordType:'RETURN', recordId:line.returnLineId, field:'quantity' })">申请更正回货数量</button>
            </div>
            <div v-if="receipt.photos?.length" class="plating-proof-grid"><figure v-for="photo in receipt.photos" :key="photo.photoId">
              <button type="button" class="plating-link" :aria-label="'查看 ' + (photo.originalName || '回货凭证')" @click="viewProof(receipt.returnId, photo)"><img v-if="proofUrls[photo.photoId]" :src="proofUrls[photo.photoId]" alt=""><span v-else>查看凭证</span></button><figcaption>{{ photo.originalName || '回货凭证' }}</figcaption>
            </figure></div>
            <div v-if="canManage" class="plating-photo-actions">
              <button type="button" class="plating-secondary" :disabled="!canChoosePhoto" @click="choosePhotos(receipt.returnId, photoCamera)">拍照上传回货凭证</button>
              <button type="button" class="plating-secondary" :disabled="!canChoosePhoto" @click="choosePhotos(receipt.returnId, uploadInput)">从相册选择回货凭证</button>
            </div>
            <small v-if="canManage && !canChoosePhoto" class="action-reason" role="status">{{ photoReason }}</small>
          </section>
          <section v-for="replate in detail.replateDispatches || []" :key="replate.replateDispatchId" class="plating-form-line">
            <strong>RPD-{{ replate.replateDispatchId }} · {{ replateTargets[replate.targetType] }} · {{ replate.supplierName }}</strong>
            <span>原回货 R-{{ replate.sourceReturnLineId }} · 返镀 {{ qty(replate.quantity) }} · 待回 {{ qty(replate.pendingQuantity) }}</span>
            <span v-if="replate.actorName">{{ replate.actorName }} · {{ dateText(replate.sentAt) }}</span>
            <button v-if="number(replate.pendingQuantity)>0" type="button" class="plating-secondary" @click="openDialog('replateReturn',replate)">登记返镀回货</button>
          </section>
          <section v-if="detail.handoffs?.length" class="plating-form-line">
            <strong>工序交接</strong>
            <div v-for="handoff in detail.handoffs" :key="handoff.handoffId" class="plating-line">
              <p>{{ handoff.nextStageName }} · {{ handoff.nextReceiverName || '' }} · {{ dateText(handoff.handoffAt) }}</p>
              <p v-for="line in handoff.lines || []" :key="line.handoffLineId">H-{{ line.handoffLineId }} · 交出 {{ qty(line.quantity) }} · {{ line.receivedQuantity==null ? '待实收' : '实收 '+qty(line.receivedQuantity) }}<span v-if="line.handoffReviewQuantity"> · 待核对 {{ qty(line.handoffReviewQuantity) }}</span></p>
            </div>
          </section>
          <section v-if="detail.events?.length" class="plating-events">
            <strong>操作记录</strong>
            <p v-for="(event,index) in detail.events" :key="event.eventId || index">{{ dateText(event.createdAt) }} · {{ event.actorName || event.actorId || '—' }} · {{ eventText(event) }}</p>
          </section>
        </template>
      </div>
      <p v-if="dialogError && !['detail'].includes(dialog)" class="plating-notice error" role="alert">{{ dialogError }}</p>
      <template #footer>
        <template v-if="canManage && ['inspect','detail'].includes(dialog)">
          <input ref="photoCamera" type="file" accept="image/png,image/jpeg" capture="environment" hidden aria-label="电镀凭证相机" @change="selectPhotos">
          <input ref="uploadInput" type="file" accept="image/png,image/jpeg" multiple hidden aria-label="电镀质检照片文件" @change="selectPhotos">
        </template>
        <template v-if="dialog==='detail'">
          <button type="button" class="plating-secondary" :disabled="proofBusy" @click="closeDialog">关闭</button>
          <small v-if="proofBusy" class="action-reason" role="status">{{ savingReason }}</small>
        </template>
        <template v-else>
          <button type="button" class="plating-secondary" :disabled="posting || proofBusy" @click="closeDialog">{{ pendingAction ? '返回工作台' : '取消' }}</button>
          <button v-if="pendingAction" type="button" class="plating-primary" :disabled="posting || !canRetryHere" @click="retrySubmission">{{ posting ? '正在确认…' : '重试原提交' }}</button>
          <button v-else type="button" class="plating-primary" :disabled="posting || proofBusy || !!actionReason" @click="submit">{{ posting ? '提交中…' : formActions[dialog]?.[1] || '确认' }}</button>
          <small v-if="pendingAction && !canRetryHere" class="action-reason" role="status">{{ submissionReason }}</small>
          <small v-else-if="savingReason || (!pendingAction && actionReason)" class="action-reason" role="status">{{ savingReason || actionReason }}</small>
        </template>
      </template>
    </el-dialog>
    <ImageGallery ref="artworkGallery" :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>galleryGroup" @order-change="selectArtworkOrder" @close="finishArtwork" />
    <el-dialog :model-value="proofReviewOpen" title="上传电镀照片" append-to-body width="min(520px, calc(100% - 24px))" :close-on-click-modal="!proofBusy" :close-on-press-escape="!proofBusy" :show-close="!proofBusy" @update:model-value="value => { if (!value) closeProofReview() }">
      <p v-if="photoDraft || pendingPhotoUpload">回货批次 R-{{ (photoDraft || pendingPhotoUpload).returnId }}</p>
      <ul v-if="photoDraft || pendingPhotoUpload" class="plating-photo-files">
        <li v-for="(file, index) in (photoDraft || pendingPhotoUpload).files" :key="index">
          <span>{{ file.name }}</span>
          <button v-if="photoDraft" type="button" class="plating-secondary" :aria-label="'裁剪 ' + file.name" @click="proofCropIndex=index">裁剪</button>
        </li>
      </ul>
      <p v-if="proofError" class="plating-notice error" role="alert">{{ proofError }}</p>
      <template #footer>
        <button type="button" class="plating-secondary" :disabled="proofBusy" @click="closeProofReview">{{ pendingPhotoUpload ? '关闭并保留记录' : '取消' }}</button>
        <button type="button" class="plating-primary" :disabled="proofBusy || posting || !!proofCropFile" @click="uploadPhotos">{{ proofBusy ? '上传中…' : pendingPhotoUpload ? '重试原照片上传' : '确认上传' }}</button>
        <small v-if="savingReason || proofCropFile" class="action-reason" role="status">{{ savingReason || '请先完成或取消裁剪，再上传照片。' }}</small>
      </template>
    </el-dialog>
    <PhotoCropDialog :file="proofCropFile" @apply="applyProofCrop" @close="proofCropIndex=null" />
    <el-dialog :model-value="Boolean(selectedProof)" title="回货凭证" append-to-body width="min(840px, calc(100% - 24px))" @update:model-value="value => { if (!value) closeProofDialog() }">
      <div class="plating-artwork"><p v-if="proofLoading" role="status">正在读取图片…</p><p v-if="proofPreviewError" role="alert" class="plating-notice error">{{ proofPreviewError }}</p><img v-if="proofUrl" :src="proofUrl" :alt="selectedProof?.originalName || '回货凭证'"></div>
      <template #footer>
        <button type="button" class="plating-secondary" :disabled="proofDownloading" @click="downloadProof">下载原图</button>
        <small v-if="proofDownloading" class="action-reason" role="status">正在下载原图，请稍候。</small>
      </template>
    </el-dialog>
  </section>
</template>
</template>

<style scoped src="./plating-workspace.css"></style>
<style scoped>
.plating-recovery, .plating-pagination { flex-wrap:wrap; }
.plating-pagination { text-align:center; }
</style>
<style scoped>
.plating-queue-heading { margin:10px 0; font-size:19px; line-height:1.3; }
.plating-stage-switch button:only-child { grid-column:1/-1; }
.plating-photo-actions { display:flex; flex-wrap:wrap; gap:8px; }
.plating-photo-files { display:grid; gap:8px; list-style:none; margin:0; padding:0; }
.plating-photo-files li { display:flex; align-items:center; justify-content:space-between; gap:12px; }
.plating-photo-files li span { min-width:0; overflow-wrap:anywhere; }
.plating-photo-files li button { flex:none; }
.plating-source-field { display:grid; gap:6px; }
.plating-source-title { font-weight:600; }
.plating-source-title small { margin-left:6px; font-weight:600; color:#2a6f4f; }
.plating-source-fixed { overflow-wrap:anywhere; }
</style>

<style scoped>
.plating-date-summary{display:flex;align-items:center;justify-content:space-between;gap:8px;margin:4px 0 8px}
.plating-date-summary > .plating-total:only-child{margin-left:auto}
.plating-search-row .plating-search{min-width:0}
.plating-query{min-height:44px;white-space:nowrap}
</style>
