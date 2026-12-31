<script setup>
import { useListDate } from '../use-mobile'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowReactive, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Refresh, User } from '@element-plus/icons-vue'
import { api } from '../api'
import { useSession } from '../session'
import ScanSearchField from '../components/ScanSearchField.vue'
import StageHandoffOrderSearch from '../components/StageHandoffOrderSearch.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import { stageHandoffEnabled } from '../feature-flags'
import ImageGallery from '../components/ImageGallery.vue'
import { indexedGallerySource } from '../order-gallery'
import { normalizeOrderNo, readOrderQr } from '../mould-intake'
import { matchesPrintingArrival, printingApi, printingStatus, printingTypes, printingSteps, printingCodes, printingStepText, sampleAssigned } from '../printing'
import { arrivalSerials, useArrivalRefresh } from '../production-arrivals'
import PrintingMovementActions from '../components/PrintingMovementActions.vue'
import PrintingDispatchIntake from './PrintingDispatchIntake.vue'
import PrintingPhotoPanel from './PrintingPhotoPanel.vue'
import PrintingTasks from './PrintingTasks.vue'

const listDate = useListDate()
const route = useRoute(), router = useRouter()
const session = useSession()
const canManage = computed(() => session.can('mes:printing:manage'))
const intake = ref(null), inboxTop = ref(null), photoPanel = ref(null), newNotice = ref('')
const people = ref([]), search = ref(''), taskStatus = ref('OPEN'), activityDate = ref('')
const keyword = computed(() => search.value.trim().replace(/^(?:#(?=\s*\d+$)|p(?=\s*\d{6}[A-Z]\d))/i, '').trim())
function peopleFromQuery({ personId, personIds }) {
  const value = personIds || personId
  if (typeof value !== 'string') return []
  const ids = value.split(',')
  return ids.length <= 100 && ids.every(id => /^[1-9]\d{0,18}$/.test(id)) ? [...new Set(ids)] : []
}

const selectedPeople = ref(peopleFromQuery(route.query))
const personFilter = computed(() => {
  const ids = selectedPeople.value
  return ids.length > 1 ? { personIds:ids.join(',') } : { personId:ids[0] }
})
const selectedNames = computed(() => people.value.filter(person => selectedPeople.value.includes(String(person.id)))
  .map(person => person.name).join('、'))
watch(() => [route.query.personId,route.query.personIds], () => {
  const routePeople = peopleFromQuery(route.query)
  if (routePeople.join(',') !== selectedPeople.value.join(',')) selectedPeople.value = routePeople
})
const pickerOpen = ref(false), peopleError = ref(''), peopleLoading = ref(false)
const selectedOrder = ref(null), artworkGallery = ref(null), galleryGroup = ref(null)
const taskQueue = ref(null), handoff = ref(null)
const newAssignments = ref([]), receiving = ref(null), assignmentError = ref(''), queueLoading = ref(true)
const queueByOrder = computed(() => new Map(newAssignments.value.map(row => [String(row.workorderId), row])))
const selectedAssignment = computed(() => {
  const order = selectedOrder.value
  if (!order) return
  // 提前收料时样品和送印可同时在办，送印记录不能覆盖样品的派送、收料限制。
  const id = String(order.workorderId)
  const sample = newAssignments.value.find(row => row.stageCode === printingCodes[0] && String(row.workorderId) === id)
  const arrival = order.arrival || order
  return sample || (arrival.dispatch && arrival) || queueByOrder.value.get(id)
})
const activeStep = ref(arrivalStep())
const currentStep = computed(() => printingSteps.find(step => step.code === activeStep.value))
const requestedArrivals = computed(() => new Set(!keyword.value ? arrivalSerials(route.query.arrivals) : []))
const dispatchNotice = computed(() => requestedArrivals.value.size && route.query.arrivalKind === 'PRINTING_DISPATCH')
const arrivalsOnly = computed(() => Boolean(currentStep.value || requestedArrivals.value.size))
const arrivalsLoading = computed(() => queueLoading.value || Boolean(canManage.value && (!intake.value || intake.value.dispatchBusy)))
const stepOrders = computed(() => {
  // 同一工单可能同时有样品和送印待办。工序分开计数，派送只使用管理接口返回的本轮记录。
  const stages = new Map()
  if (canManage.value) {
    for (const row of intake.value?.dispatchRows || []) {
      stages.set(printingCodes[0] + ':' + row.workorderId, {
        ...row, stageCode:printingCodes[0], sampleAssigned:false, needsDispatch:1, dispatch:row
      })
    }
  }
  for (const row of newAssignments.value) {
    const key = row.stageCode + ':' + row.workorderId
    if (!stages.has(key) && matchesPrintingArrival(row,keyword.value)) stages.set(key,row)
  }
  return [...stages.values()]
})
const arrivals = computed(() => stepOrders.value.filter(row => {
  if (requestedArrivals.value.size && !requestedArrivals.value.has(String(row.serialNo || row.workorderId))) return false
  if (currentStep.value) return row.stageCode === activeStep.value
  if (requestedArrivals.value.size) return dispatchNotice.value ? Boolean(row.dispatch) : sampleAssigned(row)
  if (row.dispatch) return !selectedPeople.value.length
  if (!awaitsReceipt(row)) return false
  return !selectedPeople.value.length || !row.personIds
    || String(row.personIds).split(',').some(id => selectedPeople.value.includes(id))
}))

function awaitsReceipt(row) {
  return sampleAssigned(row) && row.stageStatus === 'WAIT_RECEIVE'
}

function arrivalStep() {
  return ['PRINTING_ASSIGNED','PRINTING_DISPATCH'].includes(route.query.arrivalKind) ? '' :
    printingCodes.includes(route.query.stage) ? route.query.stage : ''
}
watch([() => route.query.arrivalKind, () => route.query.arrivals, () => route.query.stage], async ([,arrivals]) => {
  if (!arrivals) return
  activeStep.value = arrivalStep()
  ++lookupSequence
  lookupBusy.value = false
  lookupError.value = ''
  lookupBatches.value = []
  search.value = ''
  if (selectedOrder.value) {
    if (photoPanel.value?.editing || handoff.value?.editing) {
      const ids = arrivalSerials(arrivals)
      newNotice.value = ids.length === 1 ? '返回查看新单 #' + ids[0] : '返回查看新单'
      return
    }
    selectedOrder.value = null
  }
  await nextTick()
  inboxTop.value?.scrollIntoView({block:'start'})
})
const dispatchEndpoint = printingApi + '/dispatch-queue'
const handoffRefresh = ref(0)
let assignmentRequest = 0, queueRequest

function chooseStep(code) {
  activeStep.value = code
  if (route.query.arrivals || route.query.stage) void router.replace({ name:'printing',
    query:{ ...route.query, arrivals:undefined, stage:undefined, arrivalKind:undefined } })
}

function hasReportPanel(row) {
  return row?.designNo && (row.stageCode === printingCodes[0] ? sampleAssigned(row) : Boolean(row.personName))
}

function openStep(row,event) {
  openOrder({ ...row, stageOnly:!hasReportPanel(row) },event)
  if (selectedOrder.value.stageOnly && row.designNo && row.workorderId)
    void findExistingPhotoOrder(selectedOrder.value)
}

// Some older orders have a confirmed screen archive but no reporting task.
// Never delay the handoff while checking the existing, exact upload permission.
async function findExistingPhotoOrder(order) {
  // 首页置顶的待派送单可能有其他页的大货任务。只按当前工单核实，不凭流水号开放拍照。
  if (order.stageCode === printingCodes[0]) {
    try {
      const { data } = await api(printingApi + '/orders/' + order.workorderId + '/photos/workflow')
      if (disposed || selectedOrder.value !== order) return
      if (Array.isArray(data?.tasks) && data.tasks.length) {
        selectedOrder.value = { ...order, stageOnly:false }
        return
      }
    } catch {
      // 旧单仍可按原有网版档案核实。
    }
    if (disposed || selectedOrder.value !== order) return
  }
  if (!order.serialNo) return
  try {
    const { data } = await api(printingApi + '/archive', {
      query:{ unassignedOnly:true, search:order.serialNo, page:1 }
    })
    if (disposed || selectedOrder.value !== order) return
    const match = combineArchiveRows(data.rows || []).find(item =>
      String(item.workorderId)===String(order.workorderId) && item.designNo===order.designNo && item.canUpload)
    if (match) selectedOrder.value = { ...order, stageOnly:false, isUnassigned:true }
  } catch {
    // Movement-only orders remain usable without the optional screen index.
  }
}

function refreshHandoffOrders() {
  handoffRefresh.value++
  for (const [id,image] of thumbnails) if (image.error === missingArtwork) thumbnails.delete(id)
  void intake.value?.refresh()
  handoff.value?.refresh()
  void loadAssignments()
  void taskQueue.value?.refresh()
}

function loadAssignments() {
  queueRequest = readAssignments()
  return queueRequest
}

async function readAssignments() {
  const request = ++assignmentRequest
  queueLoading.value = true
  try {
    const { data } = await api(dispatchEndpoint + '/my-orders')
    if (!Array.isArray(data)) throw new Error('工序待办暂时无法读取，请重试。')
    if (request === assignmentRequest) {
      newAssignments.value = data.map(row => ({ stageCode:printingCodes[0], ...row }))
      assignmentError.value = ''
      if (selectedOrder.value?.stageOnly) {
        const row = selectedAssignment.value
        if (hasReportPanel(row)) selectedOrder.value = { ...selectedOrder.value, ...row, stageOnly:false }
      }
    }
  } catch (failure) {
    if (request === assignmentRequest) {
      newAssignments.value = []
      assignmentError.value = failure.message
    }
  } finally {
    if (request === assignmentRequest) queueLoading.value = false
  }
}

function focusReport(row) {
  if (selectedOrder.value) return
  if (!row.workorderId || !row.designNo?.trim()) {
    lookupError.value = '缺少工单或图号，请管理员先核对 #' + (row.serialNo || row.workorderId) + ' 的开单资料。'
    return
  }
  // 派送记录已包含工单 ID，详情按此 ID 读取报工记录，不再用流水号二次搜索。
  lookupError.value = ''
  openOrder(row)
}

async function receiveAssignment(row) {
  if (!awaitsReceipt(row) || receiving.value !== null || queueLoading.value) return
  receiving.value = row.workorderId
  assignmentError.value = ''
  try {
    await api(dispatchEndpoint + '/receive', { method:'POST',
      body:{ workorderId:row.workorderId, stageId:row.stageId, attemptNo:row.attemptNo } })
    row.stageStatus = 'IN_PROGRESS'
    focusReport(row)
    refreshHandoffOrders()
  } catch (failure) {
    assignmentError.value = failure.message
  } finally {
    receiving.value = null
  }
}

useArrivalRefresh(printingCodes, refreshHandoffOrders)
const lookupError = ref(''), lookupBusy = ref(false)
const lookupBatches = ref([])
const missingArtwork = '开单图稿待核对'
const archiveRows = ref([]), archiveBusy = ref(false), archiveError = ref('')
const archivePage = ref(1), archivePages = ref(1)
const thumbnails = shallowReactive(new Map())
let sourceButton, observer
let disposed = false
let archiveRequest = 0, archiveTimer
let lookupSequence = 0

function combineArchiveRows(rows) {
  const result = new Map()
  for (const row of rows) {
    for (const order of row.orders) {
      const key = String(order.workorderId)
      if (!result.has(key)) result.set(key,{
        ...order, designNo:row.designNo, overallStatus:'UNASSIGNED', isUnassigned:true,
        names:new Set(), sources:new Set(), canUpload:false
      })
      const card = result.get(key)
      if (row.personName) card.names.add(row.personName)
      for (const source of row.sourceNames || []) card.sources.add(source)
      card.canUpload ||= Boolean(row.designNo && row.personName) && row.personKnown !== false
    }
  }
  return Array.from(result.values(), ({names,sources,...order}) => ({
    ...order, personName:[...names].join('、'), sourceNames:[...sources],
    overallStatus:names.size ? 'AWAITING_REPORT_SETUP' : 'UNASSIGNED'
  }))
}
const unassignedOrders = computed(() => combineArchiveRows(archiveRows.value))

async function loadUnassigned(page = 1) {
  clearTimeout(archiveTimer)
  const request = ++archiveRequest
  archiveBusy.value = true
  archiveError.value = ''
  archiveRows.value = []
  try {
    const { data } = await api(printingApi + '/archive', {
      query:{ ...personFilter.value, search:keyword.value, activityDate:activityDate.value, page, unassignedOnly:true }
    })
    if (request !== archiveRequest) return
    archivePage.value = data.page
    archivePages.value = Math.max(1,Math.ceil(data.total/data.pageSize))
    if (page > archivePages.value) return loadUnassigned(archivePages.value)
    archiveRows.value = data.rows
  } catch (error) {
    if (request === archiveRequest) archiveError.value = error.message
  } finally {
    if (request === archiveRequest) archiveBusy.value = false
  }
}

watch([taskStatus,personFilter,keyword,activityDate], ([status]) => {
  clearTimeout(archiveTimer)
  archiveRequest++
  archiveRows.value = []
  if (status !== 'ALL') return
  archiveBusy.value = true
  archiveTimer = setTimeout(loadUnassigned,240)
})

async function loadPeople() {
  peopleLoading.value = true
  peopleError.value = ''
  try {
    const { data } = await api(printingApi + '/people')
    people.value = data.filter(person => ![false,0,'0'].includes(person.active))
  } catch (error) { peopleError.value = error.message }
  finally { peopleLoading.value = false }
}

function setSelectedPeople(ids) {
  selectedPeople.value = ids
  return router.replace({ name:'printing', query:{ ...route.query, arrivals:undefined, stage:undefined, arrivalKind:undefined, personId:undefined, personIds:undefined, ...personFilter.value } })
}

function togglePerson(id) {
  const key = String(id)
  const ids = selectedPeople.value
  if (!ids.includes(key) && ids.length >= 100) return
  return setSelectedPeople(ids.includes(key) ? ids.filter(person => person !== key) : [...ids,key])
}

function clearPeople() {
  search.value = ''
  return setSelectedPeople([])
}

function orderIdentity(order) {
  return order.rootSerialNo ? `${order.rootSerialNo} · ${order.batchCode}` : order.serialNo || order.designNo
}

function matchesModification(order) {
  return activityDate.value && activityDate.value === order.orderModifiedOn && activityDate.value !== order.orderUploadedOn
}

function hasArtwork(order) {
  // 到站记录未标记是否有图稿，沿用按工单鉴权的图稿接口按需取图。
  if (!order.workorderId || thumbnails.get(String(order.workorderId))?.error === missingArtwork) return false
  return order.hasArtwork === true || (order.arrival && order.hasArtwork == null)
}

function artworkPath(id) {
  return printingApi + '/orders/' + id + '/artwork'
}

async function loadThumbnail(id) {
  if (thumbnails.has(id)) return
  thumbnails.set(id, { url:'', error:'' })
  try {
    const blob = await api(artworkPath(id),{responseType:'blob'})
    if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('图稿无法预览')
    const url = URL.createObjectURL(blob)
    if (disposed) URL.revokeObjectURL(url)
    else thumbnails.set(id,{url,error:''})
  } catch (error) {
    if (!disposed) thumbnails.set(id,{url:'',error:error.code === 404 ? missingArtwork : '图稿加载失败'})
  }
}

const vThumbnail = {
  mounted(element, binding) {
    const id = String(binding.value)
    if (thumbnails.has(id)) return
    if (typeof IntersectionObserver === 'undefined') {
      loadThumbnail(id)
      return
    }
    observer ||= new IntersectionObserver(entries => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue
        observer.unobserve(entry.target)
        loadThumbnail(entry.target.dataset.artworkId)
      }
    },{rootMargin:'100px'})
    observer.observe(element)
  },
  unmounted(element) { observer?.unobserve(element) }
}

function openArtwork(order) {
  const queue = taskQueue.value?.displayOrders || []
  const list = queue.some(row => row.workorderId === order.workorderId) ? queue : [order]
  const sources = list.filter(row => hasArtwork(row)).map(row => indexedGallerySource(
    row.workorderId, orderIdentity(row), artworkPath(row.workorderId), row.artworkCount))
  galleryGroup.value = {sources,index:Math.max(0,sources.findIndex(source => source.key === order.workorderId))}
  artworkGallery.value?.open()
}
function selectArtworkOrder(source) { if (source) taskQueue.value?.selectGalleryOrder(source.key) }
function finishArtwork(source) { if (source) taskQueue.value?.finishGalleryOrder(source.key) }

function orderStages(order) {
  const types = new Map()
  const step = cardStage(order)?.stageCode || order.printingStage
  for (const task of order.tasks || []) {
    if (step && ['DONE','SKIPPED'].includes(task.status)) continue
    if (!types.has(task.type)) types.set(task.type, [])
    types.get(task.type).push(task)
  }
  return [...types].map(([type,tasks]) => {
    const pending = tasks.filter(task => !['DONE','SKIPPED'].includes(task.status))
    const label = type==='SAMPLE' ? (step===printingCodes[0] && types.size===1 ? '' : '样品') : printingTypes[type] || '类型待确认'
    if (tasks.every(task => task.status==='SKIPPED')) return {type,label,quantity:'无需执行'}
    if (!pending.length) return {type,label,quantity:'剩余 0 件'}
    if (pending.some(task => task.targetQty == null)) return {type,label,quantity:step ? '待清点' : '剩余件数待核对'}
    const counts = pending.map(task => Math.max(0,Number(task.targetQty)-Number(task.completedQty || 0)))
    const min = Math.min(...counts), max = Math.max(...counts)
    return {type,label,quantity:'剩余 '+(min===max ? min : min+'–'+max)+' 件'}
  })
}

function cardStage(order) {
  return order.arrival || queueByOrder.value.get(String(order.workorderId))
}

function stageName(order) {
  const row = cardStage(order)
  if (row?.stageCode === printingCodes[0]) return ''
  return printingSteps.find(step => step.code === (row?.stageCode || order.printingStage))?.label
}

function dispatchName(order) {
  const row = cardStage(order)
  if (row?.dispatch) return ''
  return (row || order).personName || (order.arrival ? '' : '派送待确认')
}

function hasPhotoOrder(order) {
  return Boolean(order.tasks?.length || order.canUpload === true)
}

function openCard(order,event) {
  // 待派送的样品和已有的大货任务可能在同一张卡上，打开详情时保留已核实的拍照入口。
  if (order.arrival && !hasPhotoOrder(order)) openStep(order.arrival,event)
  else openOrder(order,event)
}

async function lookupOrder(search, field, request) {
  while (queueLoading.value && request === lookupSequence) await queueRequest
  if (request !== lookupSequence) return
  const matches = order => String(order[field] ?? '').toUpperCase() === search.toUpperCase() && Boolean(order.workorderId)
  const rootField = field === 'serialNo' ? 'rootSerialNo' : 'rootOrderNo'
  const matchesRoot = order => order.batchCode && order.partialBatchState !== 'SPLIT' &&
    String(order[rootField] ?? '').toUpperCase() === search.toUpperCase() && Boolean(order.workorderId)
  const candidates = new Map()
  function addCandidates(orders, step = false) {
    for (const order of orders.filter(matchesRoot)) {
      const key = String(order.workorderId)
      if (!candidates.has(key) || (step && order.stageCode === activeStep.value)) candidates.set(key,{order,step})
    }
  }
  const active = newAssignments.value.filter(matches)
  if (new Set(active.map(row => String(row.workorderId))).size > 1) throw new Error('找到多张同号订单，请在列表核对。')
  if (active.length) {
    openStep(active.find(row => row.stageCode === activeStep.value) || active[0])
    return
  }
  addCandidates(newAssignments.value,true)
  const dispatchRows = (intake.value?.allDispatchRows || []).map(row => ({...row,stageCode:printingCodes[0],dispatch:row}))
  addCandidates(dispatchRows,true)
  let exactOrder
  for (const [path, filters, orders] of [
    ['/tasks', {groupByOrder:1, status:'ALL'}, rows => rows],
    ['/archive', {unassignedOnly:true}, combineArchiveRows]
  ]) {
    let page = 1, totalPages = 1
    do {
      const { data } = await api(printingApi + path,{query:{...filters,search,page}})
      if (request !== lookupSequence) return
      const pageOrders = orders(data.rows || [])
      addCandidates(pageOrders.filter(row => row.designNo && row.canUpload !== false))
      const exact = pageOrders.filter(row => matches(row) && row.partialBatchState !== 'SPLIT')
      const identities = new Set(exact.map(order => String(order.workorderId)))
      if (identities.size > 1) throw new Error('找到多张同号订单，请在列表核对。')
      if (exact[0]?.designNo && exact[0].canUpload !== false) {
        exactOrder = exactOrder || exact[0]
        if (!exactOrder.partialBatchState) {
          openOrder(exactOrder)
          return
        }
      }
      totalPages = data.pageSize ? Math.ceil(data.total / data.pageSize) : 1
    } while (++page <= totalPages)
  }
  if (candidates.size) {
    lookupBatches.value = [...candidates.values()]
    if (lookupBatches.value.length === 1) selectLookupBatch(lookupBatches.value[0])
    return
  }
  if (exactOrder) { openOrder(exactOrder); return }
  if (dispatchRows.some(matches)) {
    if (field !== 'serialNo') search.value = String(dispatchRows.find(matches).serialNo)
    chooseStep('')
    taskQueue.value?.showArrivals(true)
    if (selectedPeople.value.length) await setSelectedPeople([])
    return
  }
  if (field === 'serialNo') {
    throw new Error('没查到 #' + search + ' 的报工任务。请核对流水号，或请印刷负责人在“印刷待办”查单。')
  }
  throw new Error('找不到可上传图片的对应印刷订单。请核对完整流水号，联系印刷负责人查看派送和上道交出记录。')
}

async function selectLookupBatch(candidate) {
  lookupBatches.value = []
  if (candidate.order.dispatch) {
    search.value = String(candidate.order.serialNo)
    chooseStep('')
    taskQueue.value?.showArrivals(true)
    if (selectedPeople.value.length) await setSelectedPeople([])
    await nextTick()
    intake.value?.choose(candidate.order.dispatch)
    return
  }
  if (candidate.step) openStep(candidate.order)
  else openOrder(candidate.order)
}

async function findOrder(search, field) {
  const request = ++lookupSequence
  lookupError.value = ''
  lookupBatches.value = []
  lookupBusy.value = true
  try { await lookupOrder(search,field,request) }
  catch (error) { if (request === lookupSequence) lookupError.value = error.message }
  finally { if (request === lookupSequence) lookupBusy.value = false }
}

function submitSearch() {
  if (taskQueue.value?.displayOrders.some(order => order.arrival && String(order.serialNo) === keyword.value)) {
    lookupError.value = ''
    return
  }
  if (/^[1-9]\d{0,17}$/.test(keyword.value)) void findOrder(keyword.value,'serialNo')
}

async function scanPhoto(file) {
  if (!file || lookupBusy.value) return
  const request = ++lookupSequence
  lookupError.value = ''
  lookupBatches.value = []
  lookupBusy.value = true
  try {
    const code = await readOrderQr(file)
    if (request !== lookupSequence) return
    if (!code) throw new Error('未读到生产单二维码，请重拍或输入流水号。')
    await lookupOrder(code,'orderNo',request)
  } catch (error) {
    if (request === lookupSequence) lookupError.value = error.message || '无法读取二维码照片，请重拍或输入流水号。'
  } finally { if (request === lookupSequence) lookupBusy.value = false }
}

void loadAssignments()
watch(() => route.query.qr, qr => {
  const orderNo = normalizeOrderNo(qr)
  if (orderNo) void findOrder(orderNo,'orderNo')
}, {immediate:true})

function openOrder(order,event) {
  lookupBatches.value = []
  if (event) {
    lookupSequence++
    lookupBusy.value = false
    lookupError.value = ''
  }
  sourceButton = event?.currentTarget
  selectedOrder.value = order
}

async function closeOrder() {
  selectedOrder.value = null
  newNotice.value = ''
  if (route.query.qr) await router.replace({name:'printing',query:{...route.query,qr:undefined}})
  await nextTick()
  if (route.query.arrivals || !sourceButton) inboxTop.value?.scrollIntoView({block:'start'})
  else if (sourceButton?.isConnected) sourceButton.focus()
  else taskQueue.value?.focus()
}

async function onPhotoChanged({ latestPhotoAt, overallStatus, reported }) {
  if (!selectedOrder.value) return
  selectedOrder.value = { ...selectedOrder.value, latestPhotoAt:latestPhotoAt ?? selectedOrder.value.latestPhotoAt,
    overallStatus:overallStatus || selectedOrder.value.overallStatus }
  if (reported) {
    const inProgress = Boolean(selectedAssignment.value || selectedOrder.value.printingStage)
    handoffRefresh.value++
    handoff.value?.refresh()
    await loadAssignments()
    if (overallStatus === 'DONE') taskStatus.value = inProgress || queueByOrder.value.has(String(selectedOrder.value?.workorderId)) ? 'OPEN' : 'DONE'
  }
  await Promise.all([
    taskQueue.value?.refresh(),
    taskStatus.value === 'ALL' ? loadUnassigned(archivePage.value) : undefined
  ])
}

onMounted(loadPeople)
onBeforeUnmount(() => {
  disposed = true
  lookupSequence++
  clearTimeout(archiveTimer)
  archiveRequest++
  observer?.disconnect()
  for (const state of thumbnails.values()) if (state.url) URL.revokeObjectURL(state.url)
})
</script>

<template>
  <PrintingPhotoPanel v-if="selectedOrder" ref="photoPanel" :back-label="newNotice" :key="selectedOrder.workorderId" :order="selectedOrder"
    :assignment="selectedAssignment"
    :refresh-key="handoffRefresh" @moved="refreshHandoffOrders"
    :receipt-pending="awaitsReceipt(selectedAssignment)"
    :receiving="receiving !== null || queueLoading" :receipt-error="assignmentError" @reload="refreshHandoffOrders"
    @receive="receiveAssignment(selectedAssignment)" @back="closeOrder" @changed="onPhotoChanged">
    <template v-if="stageHandoffEnabled && selectedOrder.workorderId" #handoff>
      <div class="printing-handoff">
        <StageHandoffWorkbench ref="handoff" :order-id="selectedOrder.workorderId" :workshop-codes="printingCodes"
          stage-actions grouped group-name="印刷" @changed="refreshHandoffOrders" />
      </div>
    </template>
  </PrintingPhotoPanel>
  <section v-show="!selectedOrder" class="mould-workspace dispatch-workspace" aria-label="印刷订单">
    <div ref="inboxTop" class="page artwork-board">
      <header class="page-heading">
        <h1>印刷订单</h1>
        <button class="refresh-orders" type="button" :disabled="arrivalsLoading || receiving!==null" @click="refreshHandoffOrders">
          <el-icon aria-hidden="true"><Refresh /></el-icon>刷新进度
        </button>
      </header>
      <small v-if="arrivalsLoading || receiving!==null" class="action-reason" role="status">
        {{ receiving!==null ? '正在确认收料，请等收料完成再刷新。' : '正在读取印刷待办，请稍候。' }}
      </small>
      <form class="search-bar" role="search" @submit.prevent="submitSearch">
        <ScanSearchField class="search-wrap" label="扫码" camera-label="拍摄印刷订单二维码" album-label="印刷订单二维码图片"
          :disabled="lookupBusy" @select="scanPhoto">
          <svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/></svg>
          <input v-model="search" class="search-input" @input="lookupError='';lookupBatches=[];++lookupSequence;lookupBusy=false" type="search" maxlength="128" autocomplete="off"
            autocapitalize="off" :spellcheck="false" enterkeyhint="search" aria-label="图号 / 流水号 / 色号"
            :placeholder="currentStep ? '图号 / 流水号 / 订单号' : '图号 / #流水号 / 色号'">
        </ScanSearchField>
      </form>
      <small v-if="lookupBusy" class="action-reason" role="status">正在查找印刷订单…请等查找完成再扫码。</small>
      <p v-if="lookupError" class="notice error" role="alert">{{ lookupError }}</p>
      <section v-if="lookupBatches.length" class="notice" aria-label="选择印刷批次">
        <strong>同一订单有多个印刷批次，请核对实物后选择。</strong>
        <div v-for="candidate in lookupBatches" :key="candidate.order.workorderId" style="margin-top:8px">
          <button type="button" class="button ghost" @click="selectLookupBatch(candidate)">{{candidate.order.batchCode}} · {{candidate.order.batchQuantity}} 件 · {{candidate.order.serialNo}}</button>
        </div>
        <button type="button" class="button ghost" @click="lookupBatches=[]">取消选择</button>
      </section>
      <div class="step-tabs" role="group" aria-label="按印刷工序查待办">
        <button v-for="step in printingSteps" :key="step.code" type="button" :aria-pressed="activeStep===step.code"
          @click="chooseStep(activeStep===step.code ? '' : step.code)">
          {{ step.label }} <b>{{ queueLoading || assignmentError ? '—' : stepOrders.filter(row => row.stageCode===step.code).length }}</b>
        </button>
      </div>
      <PrintingTasks ref="taskQueue" v-model:status="taskStatus" v-model:activity-date="activityDate"
        @reported="loadAssignments"
        :person-filter="personFilter" :search="keyword" :arrivals="arrivals"
        :arrivals-only="arrivalsOnly" :arrivals-loading="arrivalsLoading"
        :arrivals-error="Boolean(assignmentError || intake?.dispatchError)"
        :unassigned-orders="unassignedOrders" :unassigned-loading="archiveBusy">
        <template #notices>
          <div v-if="arrivalsOnly" class="queue-heading">
            <strong>{{ currentStep?.label }}{{ requestedArrivals.size ? '通知订单' : '待办' }}</strong>
            <button v-if="currentStep && requestedArrivals.size" type="button" @click="chooseStep(activeStep)">本工序全部</button>
            <button v-if="currentStep" type="button" @click="chooseStep('')">返回订单列表</button>
            <router-link v-else :to="{name:'printing'}" @click="taskQueue.showArrivals(dispatchNotice)">
              {{ dispatchNotice ? '全部待派送' : '返回印刷待办' }}
            </router-link>
          </div>
          <PrintingDispatchIntake v-if="canManage" ref="intake" :search="keyword" @created="refreshHandoffOrders" />
          <p v-if="assignmentError" class="notice error" role="alert">
            {{ assignmentError }} <button type="button" class="refresh-orders" @click="loadAssignments">重新读取</button>
          </p>
        </template>
        <template #empty-arrivals>
          <p v-if="currentStep">{{ keyword || requestedArrivals.size ? '没有匹配的待办，请核对流水号或刷新进度。' : '暂无待办。' }}{{ currentStep.empty }}</p>
          <p v-else-if="dispatchNotice">这批订单已不在待派送列表，请查看收料或报工记录。</p>
          <p v-else>这批订单已不在接收列表，请查看报工记录。</p>
        </template>
        <template #filter>
          <div class="person-filter">
            <span v-if="selectedNames" class="selected-people">只看 {{ selectedNames }}</span>
            <button v-if="selectedPeople.length" type="button" class="button ghost" @click="clearPeople">查看全部</button>
            <button type="button" class="button ghost" aria-haspopup="dialog" @click="pickerOpen = true">
              <el-icon aria-hidden="true"><User /></el-icon>按人查单
            </button>
          </div>
        </template>
        <template #archive-pagination>
          <p v-if="taskStatus === 'ALL' && archiveError" class="notice error" role="alert">
            {{ archiveError }} <button type="button" class="button ghost" @click="loadUnassigned(archivePage)">重试订单</button>
          </p>
          <nav v-if="taskStatus === 'ALL' && archivePages>1 && !archiveError" class="queue-pagination" aria-label="无报工任务订单分页">
            <button type="button" class="button ghost" :disabled="archiveBusy || archivePage<=1" @click="loadUnassigned(archivePage-1)">上一页</button>
            <span class="muted">无报工任务 {{ archivePage }} / {{ archivePages }}</span>
            <button type="button" class="button ghost" :disabled="archiveBusy || archivePage>=archivePages" @click="loadUnassigned(archivePage+1)">下一页</button>
            <small v-if="archiveBusy || archivePage<=1 || archivePage>=archivePages" class="action-reason action-reason--row" role="status">
              {{ archiveBusy ? '正在读取订单，请稍候。' : archivePage<=1 ? '已是首页，请点下一页。' : '已是末页，请点上一页。' }}
            </small>
          </nav>
        </template>
        <template #thumbnail="{order}">
          <span v-if="hasArtwork(order)" v-thumbnail="order.workorderId" :data-artwork-id="order.workorderId">
            <img v-if="thumbnails.get(String(order.workorderId))?.url" :src="thumbnails.get(String(order.workorderId)).url" alt="">
            <template v-else>图稿</template>
          </span>
          <span v-else>无图稿</span>
        </template>
        <template #order-card="{order,focused}">
          <button v-if="hasArtwork(order)" v-thumbnail="order.workorderId"
            type="button" class="thumb order-artwork" :data-artwork-id="order.workorderId"
            :aria-label="focused ? '放大图稿' : '查看图稿 ' + orderIdentity(order)" @click="openArtwork(order)">
            <img v-if="thumbnails.get(String(order.workorderId))?.url" :src="thumbnails.get(String(order.workorderId)).url" alt="">
            <span v-else>{{ thumbnails.get(String(order.workorderId))?.error || '图稿加载中' }}</span>
          </button>
          <span v-else class="thumb order-artwork">{{ missingArtwork }}</span>
          <div class="card-identity">
            <button v-if="order.designNo && order.workorderId && order.canUpload !== false && (!order.arrival?.dispatch || hasPhotoOrder(order) || queueByOrder.has(String(order.workorderId)))"
              type="button" class="order-number" :aria-label="focused ? '查看本单 ' + orderIdentity(order) : awaitsReceipt(order.arrival) ? '打开订单 ' + orderIdentity(order) : undefined"
              @click="openCard(order,$event)">
              {{ order.serialNo ? (focused ? '' : '#') + (order.rootSerialNo || order.serialNo) : '查看订单' }}
            </button>
            <strong v-else>{{ order.serialNo ? (focused ? '' : '#') + (order.rootSerialNo || order.serialNo) : '流水号待核对' }}</strong>
            <span v-if="order.rootSerialNo" class="card-status">{{order.batchCode}} · 本批 {{order.batchQuantity}} 件 · 批次流水 {{order.serialNo}}</span>
            <div class="card-spec">
              <span>{{ focused && order.designNo ? '图号 ' : '' }}{{ order.designNo || '图号待核对' }}</span>
              <span v-if="!order.arrival?.dispatch && (dispatchName(order) || order.orderUploadedOn)"><span>{{ dispatchName(order) }}</span><time v-if="matchesModification(order)"
                :datetime="order.orderModifiedOn" :title="'订单修改 ' + order.orderModifiedOn"> · 改 {{ listDate(order.orderModifiedOn).slice(-5) }}</time><time
                v-else-if="order.orderUploadedOn" :datetime="order.orderUploadedOn"
                :title="'订单上传 ' + order.orderUploadedOn"> · {{ listDate(order.orderUploadedOn).slice(-5) }}</time></span>
            </div>
            <div class="print-status">
              <span v-if="order.arrival?.dispatch" class="card-status pending-dispatch">待派送</span>
              <span v-else-if="awaitsReceipt(order.arrival)" class="card-status pending-receipt">样品待收料</span>
              <span v-else-if="order.printingStage || cardStage(order)" class="card-status">
                {{ stageName(order) }}
                <span v-if="cardStage(order)" :class="{shortfall:cardStage(order).stageCode===printingCodes[2]}">{{ printingStepText(cardStage(order)) }}</span>
              </span>
              <span v-if="(!order.printingStage && !cardStage(order)) || order.overallStatus==='EXCEPTION'" class="card-status" :data-status="order.overallStatus">{{ printingStatus(order.overallStatus) }}</span>
            </div>
            <ul v-if="order.tasks?.length && !order.arrival?.dispatch" class="card-stages" aria-label="生产类型和剩余件数">
              <li v-for="stage in orderStages(order)" :key="stage.type"><b v-if="stage.label">{{ stage.label }}</b> <span>{{ stage.quantity }}</span></li>
            </ul>
            <span v-else-if="!order.arrival" class="stage-unknown">生产类型和剩余件数待核对</span>
            <small v-if="!order.designNo || !order.workorderId || (!order.arrival && order.canUpload === false)" class="action-reason" role="status">
              {{ !order.designNo ? '请开单员补图号' : !order.workorderId ? '请开单员核对工单号' : '请印刷负责人核对派送' }}
            </small>
          </div>
          <template v-if="order.arrival?.dispatch && canManage">
            <button type="button" class="button primary upload-button" aria-haspopup="dialog"
              :disabled="intake?.dispatchBusy || intake?.saving != null || !!intake?.dispatchError"
              @click="intake.choose(order.arrival.dispatch)">选人派送</button>
            <small v-if="intake?.dispatchBusy || intake?.saving != null || intake?.dispatchError" class="action-reason" role="status">
              {{ intake.dispatchBusy ? '正在读取派送名单，请稍候。' : intake.saving != null ? '正在保存派送，请稍候。' : '派送名单未读到，请重新读取。' }}
            </small>
          </template>
          <template v-else-if="awaitsReceipt(order.arrival)">
            <button type="button" class="button primary upload-button"
              :disabled="receiving!==null || queueLoading || lookupBusy" @click="receiveAssignment(order.arrival)">
              {{ receiving===order.workorderId ? '收料中…' : '确认收料' }}
            </button>
            <small v-if="receiving!==null || queueLoading || lookupBusy" class="action-reason" role="status">
              {{ receiving!==null ? '正在确认收料，请稍候。' : queueLoading ? '正在读取待办，请稍候。' : '正在查单，请稍候。' }}
            </small>
          </template>
          <template v-else-if="order.arrival && requestedArrivals.size && !currentStep">
            <button type="button" class="button primary upload-button" :disabled="lookupBusy" @click="focusReport(order.arrival)">
              {{ focused ? '查看本单报工' : '查看报工' }}
            </button>
            <small v-if="lookupBusy" class="action-reason" role="status">正在查单，请稍候。</small>
          </template>
          <button v-else-if="order.arrival || (order.designNo && order.workorderId && order.canUpload !== false)" type="button" class="button primary upload-button open-order"
            :aria-label="focused ? '办理本单 ' + orderIdentity(order) : '打开订单 ' + orderIdentity(order)" @click="openCard(order,$event)">打开订单</button>
          <details v-if="order.sourceNames?.length" class="card-sources">
            <summary>来源（{{ order.sourceNames.length }}）</summary>
            <ul><li v-for="source in order.sourceNames" :key="source">{{ source }}</li></ul>
          </details>
        </template>
      </PrintingTasks>
      <StageHandoffOrderSearch v-if="stageHandoffEnabled" workbench="PRINTING" :workshop-codes="printingCodes"
        :initial-search="keyword" @changed="refreshHandoffOrders">
        <template #result-actions="{ row }">
          <PrintingMovementActions :order-id="row.workorderId" :refresh-key="handoffRefresh" @changed="refreshHandoffOrders" />
        </template>
      </StageHandoffOrderSearch>
    </div>

    <el-dialog v-model="pickerOpen" title="按人查单" width="min(360px, calc(100vw - 24px))">
      <div class="person-options">
        <p v-if="peopleError" class="person-error" role="alert">
          {{ peopleError }} <button type="button" @click="loadPeople">重试人员</button>
        </p>
        <p v-else-if="peopleLoading" class="person-error" role="status">正在读取人员…</p>
        <p v-else-if="!people.length" class="person-error action-reason" role="status">暂无可选人员，请管理员先启用印刷人员。</p>
        <button v-for="person in people" :key="person.id" type="button"
          :aria-pressed="selectedPeople.includes(String(person.id))" @click="togglePerson(person.id)">{{ person.name }}</button>
        <small v-if="selectedPeople.length >= 100" class="action-reason action-reason--row" role="status">已选满 100 人，请先取消部分人员。</small>
      </div>
      <template #footer>
        <button type="button" class="button primary" @click="pickerOpen = false">完成</button>
      </template>
    </el-dialog>
    <ImageGallery ref="artworkGallery" :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>galleryGroup" @order-change="selectArtworkOrder" @close="finishArtwork" />
  </section>
</template>

<style scoped src="./mould-workspace.css"></style>
<style scoped src="./artwork-board.css"></style>
<style scoped>
.dispatch-workspace { min-height:calc(100dvh - 58px); }
.printing-handoff { padding:0 12px 12px; }
.step-tabs { margin-bottom:8px; display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); border:1px solid #b6cec0; border-radius:8px; background:white; overflow:hidden; }
.step-tabs button { display:flex; justify-content:center; align-items:center; flex-wrap:wrap; gap:4px; min-height:var(--control-height); padding:5px 2px;
  font-size:14px; font-weight:700; border:0; border-right:1px solid var(--line); background:none; color:var(--green-dark); }
.step-tabs button:last-child { border-right:0; }
.step-tabs button[aria-pressed=true] { background:var(--green); color:white; }
.step-tabs button:focus-visible { outline-offset:-4px; }
.step-tabs b { padding:2px 5px; min-width:22px; font-size:13px; color:var(--green); background:var(--green-soft); border-radius:5px; }
.queue-heading { display:flex; align-items:center; gap:10px; margin-bottom:6px; font-size:14px; }
.queue-heading strong { margin-right:auto; }
.queue-heading button, .queue-heading a, .refresh-orders { display:inline-flex; align-items:center; min-height:44px;
  padding:4px 0; gap:5px; border:0; background:none; color:var(--green); font-size:14px; }
.dispatch-workspace .page { scroll-margin-top:64px; }
.page-heading .refresh-orders { min-height:var(--control-height); }
.queue-pagination { flex-wrap:wrap; }
.person-filter { display:flex; align-items:center; flex-wrap:wrap; gap:5px; color:var(--green-dark); font-size:13px; }
.person-filter .button { display:inline-flex; align-items:center; justify-content:center; gap:5px; min-height:var(--control-height); padding:4px 8px; font-size:13px; }
.person-filter .el-icon { font-size:16px; }
.selected-people { overflow-wrap:anywhere; }
.order-artwork { display:grid; align-items:center; width:100%; height:auto; min-height:44px; aspect-ratio:4 / 3; border-radius:6px; color:var(--muted); font-size:11px; text-align:center; }
.card-identity { display:grid; align-content:start; gap:3px; overflow-wrap:anywhere; color:var(--muted); font-size:13px; line-height:1.24; font-variant-numeric:tabular-nums; }
.card-spec { display:contents; }
.card-identity strong, .card-identity .order-number { color:var(--green-dark); font-size:16px; font-weight:700; }
.order-number { justify-self:start; min-width:0; padding:0; border:0; background:none; text-align:left;
  color:inherit; font:inherit; font-weight:700; cursor:pointer; }
.order-number:focus-visible { outline:2px solid #529e88; outline-offset:2px; }
.card-stages { display:grid; gap:2px; margin:2px 0 0; padding:0; list-style:none; }
.card-stages b { color:var(--green-dark); }
.card-stages span { display:inline-block; max-width:100%; text-wrap:balance; }
.card-stages:empty { display:none; }
.print-status { display:contents; }
.card-status { color:var(--green-dark); font-weight:700; }
.card-status.pending-dispatch, .card-status.pending-receipt { justify-self:start; padding:2px 4px; border-radius:4px; }
.pending-dispatch { background:#fff2d6; color:#805000; }
.pending-receipt { background:var(--green-soft); color:var(--green); }
.card-status span { display:block; }
.card-status span.shortfall { color:#9b3e20; font-weight:700; }
.card-status[data-status="EXCEPTION"] { color:#973d29; }
.upload-button { min-height:var(--action-height); width:100%; padding:5px 2px; border-radius:6px; font-size:14px; }
.card-sources { color:var(--muted); font-size:11px; overflow-wrap:anywhere; }
.card-sources summary { min-height:44px; padding-top:10px; cursor:pointer; }
.card-sources ul { margin:0; padding-inline-start:12px; }
.person-options { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:8px; }
.person-options button { min-height:44px; padding:4px; border:1px solid #d4e0d6; border-radius:8px; background:#f5f9f5; color:#19543d; font:inherit; font-weight:650; }
.person-options button[aria-pressed=true] { border-color:#347555; background:#e1eee6; }
.person-options button:focus-visible { outline:2px solid #347555; outline-offset:2px; }
.person-options p { grid-column:1 / -1; margin:0; }
@media (max-width:900px) {
  .order-artwork { height:60px; aspect-ratio:1; border-radius:7px; background:white; }
  .card-identity { display:flex; align-items:center; flex-wrap:wrap; gap:2px 6px; min-width:0; line-height:1.4; color:#4f6662; }
  .card-identity strong, .card-identity .order-number { order:-1; font-size:18px; line-height:24px; color:#173b35; }
  .card-status, .card-status.pending-dispatch, .card-status.pending-receipt {
    order:-1; padding:1px 5px; border-radius:4px; font-size:12px; font-weight:600; background:#dcf6ea; color:#006345;
  }
  .card-status span { display:inline; }
  .card-status:is([data-status="DONE"],[data-status="COMPLETE"],[data-status="SKIPPED"]) { background:#eceef0; color:#535c65; }
  .card-status[data-status="EXCEPTION"], .card-status span.shortfall, .card-help { background:#ffebe9; color:#b42318; }
  .card-spec, .card-stages { display:flex; flex:0 0 100%; flex-wrap:wrap; gap:2px 8px; margin:0; }
  .card-spec time { white-space:nowrap; }
  .card-stages { color:#163d37; }
  .card-sources { grid-column:1 / -1; font-size:13px; }
}
@media (max-width:619px) {
  .person-filter { flex:auto; justify-content:space-evenly; }
  .person-filter .button { flex:auto; }
}
.dispatch-workspace .page-heading h1 { --floor-title:clamp(22px,2vw,26px); }
span.order-artwork { text-wrap:balance; }
@media (max-width:379px) {
  .person-filter .el-icon { display:none; }
  .person-filter .button { padding-inline:4px; }
}
#printing-orders .open-order { background:transparent; border:1px solid #b7d2c9; color:var(--green); }
#printing-orders .open-order:hover { background:var(--green-soft); }
@media (min-width:901px) {
  .dispatch-workspace .artwork-board { max-width:1460px; margin-inline:auto; }
  .step-tabs { max-width:600px; }
  #printing-orders .order-artwork { height:52px; aspect-ratio:auto; font-size:12px; line-height:1.35; }
  #printing-orders span.order-artwork { background:transparent; border:0; }
  #printing-orders .card-identity {
    grid-column:2 / 6;
    grid-template-columns:subgrid;
    grid-template-rows:auto auto;
    align-items:center;
    column-gap:inherit;
    font-size:14px;
    line-height:1.4;
  }
  #printing-orders .card-identity > strong, #printing-orders .card-identity > .order-number { grid-area:1 / 1; font-size:17px; }
  #printing-orders .card-spec > span:first-child { grid-area:2 / 1; font-size:13px; }
  #printing-orders .card-spec > span + span { grid-area:1 / 2 / 3; }
  #printing-orders .print-status { display:grid; grid-area:1 / 3 / 3; gap:3px; }
  #printing-orders .card-stages, #printing-orders .stage-unknown { grid-area:1 / 4 / 3; margin:0; }
  #printing-orders .action-reason, #printing-orders .card-sources { grid-column:2 / -1; }
  #printing-orders .upload-button { grid-area:1 / 6; min-height:38px; }
}
</style>
