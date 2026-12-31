<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowReactive, watch } from 'vue'
import { ArrowLeft, ArrowRight, ArrowDown } from '@element-plus/icons-vue'
import { useRoute } from 'vue-router'
import { api, coloringApi, label } from '../api'
import DepartmentRework from '../components/DepartmentRework.vue'
import { coloringResume, coloringResumeRow, qualityRecordId } from '../quality-center'
import { COLORING_BLOCK, feedbackStageLabel, feedbackTargets } from '../coloring-feedback'
import { coloringOnly } from '../router'
import { coloringReceiptSummary, hasPlatingTask } from '../coloring-guidance'
import ArrivalSelection from '../components/ArrivalSelection.vue'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import ScanSearchField from '../components/ScanSearchField.vue'
import ImageGallery from '../components/ImageGallery.vue'
import ColoringFocus from '../components/ColoringFocus.vue'
import ColoringArtworkCell from '../components/ColoringArtworkCell.vue'
import StageHandoffOrderSearch from '../components/StageHandoffOrderSearch.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import PlatingReceipts from '../components/PlatingReceipts.vue'
import { stageHandoffEnabled, platingMobileEnabled } from '../feature-flags'
import { arrivalSerials, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'
import { coloringRetryKey } from '../coloring-retry'
import { assignmentCounts, assignmentReceipt, assignmentSnapshot, checkAssignment } from '../coloring-assignment'
import { coloringSubmission, inspectionReceipt } from '../coloring-submission'
import { pendingFileRequest } from '../artwork-store'
import { reviewBatch } from '../smart-review'
import { smartDraft } from '../smart-draft'
import { loadColoringPage } from '../coloring-pagination'
import { useSession } from '../session'
import { useMobile } from '../use-mobile'
import { uuidV4 } from '../uuid'
import { startCameraScan, stopCameraScan, scanSupported } from '../coloring-scan'
import { coloringScanMatch, scanError, scanTarget } from '../scan-order'
import { readQrPayload } from '../mould-intake'
import { dateRange } from '../filter-dates'

// The client already carries the /api/coloring base; paths stay relative to it.
const endpoint = ''
const mobile = useMobile()

// ---------- 手机重载后接回现场 ----------
// 手机上点「拍照 / 上传」会把页面切到后台，相机回来时浏览器可能整页重载，
// 于是筛选、页码、列表位置和正在看的任务全丢。把这几样存进 sessionStorage，
// 重载后原样接上。
const VIEW_STATE_KEY = 'coloring:view'
const KNOWN_STATUSES = ['未完成', '已完成', '反馈', '待收料', '未分工', '待进度', '待质检', '待报工', '待返工', 'ROUTE_REWORK']

function readViewState() {
  try {
    const raw = sessionStorage.getItem(VIEW_STATE_KEY)
    return raw ? JSON.parse(raw) || {} : {}
  } catch (e) {
    return {}
  }
}

function writeViewState(patch) {
  try {
    sessionStorage.setItem(VIEW_STATE_KEY, JSON.stringify({ ...readViewState(), ...patch }))
  } catch (e) {
    // 无痕模式或存储被禁用时按普通浏览处理，不影响页面本身。
  }
}

const route = useRoute()
const session = useSession()

const restoredView = readViewState()
// 从扫码链接进来时，以链接为准，不套用上次的筛选。
// （?job= 只用于重载后接回同一个任务，筛选仍按存下来的来。）
const urlPointsToOneOrder = Boolean(route.query.arrivals || route.query.serialNo || route.query.orderNo || route.query.resumeCheck !== undefined)
const restoredStatus = urlPointsToOneOrder ? '未完成' : String(restoredView.status || '')
const filters = reactive({
  search: arrivalSerials(route.query.arrivals)[0] || String(route.query.serialNo || '')
    || (urlPointsToOneOrder ? '' : String(restoredView.search || '')),
  status: restoredStatus==='整单返工' ? 'ROUTE_REWORK' : KNOWN_STATUSES.includes(restoredStatus) ? restoredStatus : '未完成'
})
const appliedSearch = ref((filters.search || String(route.query.orderNo || '')).trim())
const jobDates = ref(dateRange(urlPointsToOneOrder ? null : restoredView.jobDates))
const jobDatesActive = computed(() => !!jobDates.value.dateFrom)
const canSeeReceipts = computed(() => session.can('badge:flow:receive'))
const receipts = ref(null), receiptNotice = ref(''), receiptTarget = ref(null)
const receiptCount = computed(() => receipts.value?.matchCount || 0)
const receiptsReady = computed(() => !canSeeReceipts.value || receipts.value?.ready)
let searchTimer
const canReadOrderArt = computed(() => session.can('mes:order:artwork:read') &&
  session.can('mes:pro:workorder:list','mes:pro:workorder:query','badge:progress:board'))
const taskImages = shallowReactive(Object.create(null))
const singleMode = ref(false)
const focusKey = ref(null)
function setImage(key, cell) {
  if (cell) taskImages[key] = cell
  else delete taskImages[key]
}
function galleryOrders(key, detail = false) {
  if (detail && (hasDraft() || saving.value || progressUploading.value || resumedInspection.value)) return undefined
  const list = rows.value.filter(row => (!detail || row.kind === 'PRODUCTION') && ( row.kind === 'INTAKE' && canReadOrderArt.value || row.artworkCount > 0))
    .map(row => ({ key: row.key, source: taskImages[row.key]?.gallerySource?.() })).filter(row => row.source)
  const index = list.findIndex(row => row.key === key)
  return index < 0 ? undefined : { sources: list.map(row => row.source), index }
}
function selectGalleryOrder(source) {
  if (source?.key) focusKey.value = source.key
}
async function finishGallery(source, detail = false) {
  const row = rows.value.find(item => item.key === source?.key)
  if (!source) return
  if (!row) {
    if (detail && detailDialog.value?.open && !saving.value) dismissBatch()
    singleMode.value = false
    focusKey.value = null
    error.value = '刚查看的任务状态已变化，请刷新列表并重新选择工单。'
    return
  }
  focusKey.value = row.key
  if (detail && row.kind === 'PRODUCTION' && row.id !== selected.value?.id && !hasDraft() && !saving.value) {
    activeBatch.value = row
    selected.value = null
    expandedSections.value = {}
    reportResult.value = null
    feedbackFormOpen.value = false
    feedbackHistoryOpen.value = false
    Object.assign(feedbackForm, { content: '', direction: 'TO_PREVIOUS', targetStage: '' })
    detailContent.value.scrollTop = 0
    notice.value = ''
    const card = [...document.querySelectorAll('.task-card')].find(item => item.dataset.galleryKey===row.key)
    if (listPosition && card) listPosition.trigger = card.querySelector('.task-meta') || card
    writeViewState({ jobId: row.id })
    syncJobInUrl(row.id)
    await loadDetail(row)
  } else if (!detail && !singleMode.value) {
    await nextTick()
    const element = [...document.querySelectorAll('.task-card')].find(card => card.dataset.galleryKey === row.key)
    element?.scrollIntoView({ block: 'center' })
    flashReturnedCard(element?.querySelector('.task-meta'))
    document.querySelectorAll('.task-card[data-gallery-selected]').forEach(card=>card.removeAttribute('data-gallery-selected'))
    element?.setAttribute('data-gallery-selected','true')
  }
}
const rows = ref([]), selected = ref(null), loading = ref(false), saving = ref(false)
const reworkPendingCount = ref(0)
const page = ref(urlPointsToOneOrder ? 1 : Math.max(1, Number(restoredView.page) || 1)), pageSize = ref(12), total = ref(0)
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))
const jumpDialog = ref(null), jumpPage = ref(1)
const pageBusy = computed(() => loading.value || saving.value)
const jumpValid = computed(() => Number.isInteger(jumpPage.value) && jumpPage.value >= 1 && jumpPage.value <= pageCount.value)
const pageControlReason = computed(() => loading.value ? '正在读取任务，请稍候。'
  : saving.value ? '正在保存，请稍候。' : pageCount.value === 1 ? '当前只有一页。'
  : page.value === 1 ? '已是第一页。' : page.value >= pageCount.value ? '已是最后一页。' : '')

function openPageJump() {
  jumpPage.value = page.value
  jumpDialog.value?.showModal()
}

function submitPageJump() {
  if (pageBusy.value || !jumpValid.value) return
  jumpDialog.value.close()
  if (jumpPage.value !== page.value) return load(jumpPage.value, true)
}
const error = ref(''), notice = ref('')
const retryPage = ref(null)
const detailDialog = ref(null), detailContent = ref(null), batchPanel = ref(null)
const detailError = ref(''), activeBatch = ref(null)
const expandedSections = ref({})
const reportResult = ref(null)
// Opening a card from the feedback filter shows the feedback stream only; the
// operator is reviewing messages, not walking the production steps.
const feedbackOnly = ref(false)
const receipt = reactive({ receivedQty: '' })
const assignment = reactive({ workerName: '', quantity: '' })
const pendingAssignment = ref(null), assignmentReview = ref(false), assignmentConflict = ref('')
// 分人质检：每个分到活的人一行，各自录入合格/不合格/待返工数量。
const inspectionRows = ref([])
const resumedInspection = ref(null)
const missingResumePhoto = computed(() => resumedInspection.value?.sourcePhoto && !inspectionPhotoTotal())
// 质检照片按人上传：assignmentId -> [{ file, url }]。照片和它证明的那批活绑在一起，
// 提交时按顺序带上 photoOwners，后端据此写 assignment_id。
const inspectionDrafts = ref({})
const pending = reactive({inspection:null, photo:null})
const missing = reactive({inspection:false, photo:false})
const submissionTitles = {inspection:'质检', photo:'照片'}
const INSPECTION_PHOTO_LIMIT = 6
const INSPECTION_PHOTO_TOTAL = 20
const progressFiles = reactive({})
// Order-level feedback
const feedbackForm = reactive({ content: '', direction: 'TO_PREVIOUS', targetStage: '' })
const feedbackFormOpen = ref(false), feedbackHistoryOpen = ref(false)
const feedbackContentInput = ref(null)
const progressUploading = ref('')
const photoWaitReason = computed(() => saving.value ? '正在保存，请稍候。'
  : progressUploading.value ? '正在上传照片，请等上传完成后再选照片。'
  : pending.photo ? '原照片待确认，请先在任务上方查询照片回执。' : '')
// 列表按账号开放扫码，详情始终以服务端返回的操作权限为准。
const detailUser = ref(session.user?.userId)
const viewMode = computed(() => selected.value
  ? selected.value.canOperate !== true || detailUser.value !== session.user?.userId
  : Number(session.user?.userId) !== 1 && !session.roles.includes('coloring_operator'))
let listRequest = 0
let detailRequest = 0
let listPosition = null
let listPositionPending = 0

// Progress filter follows the process review: 未完成 / 已完成 / 反馈.
// The three filters sit next to each other above the production task list.
const statusTabs = ['未完成', '已完成', '反馈']
// 「未完成」再点一下弹出细分。后端 statusCode() 本来就认这些中文值，
// 之前只是没给入口；第一项是"全部未完成"，也就是原来的行为。
const unfinishedOptions = [
  { value: '未完成', label: '全部未完成' },
  { value: '待收料', label: '待收料' },
  { value: '未分工', label: '未分工' },
  { value: '待进度', label: '待作业记录' },
  { value: '待质检', label: '待质检' },
  { value: '待报工', label: '待报工' },
  { value: '待返工', label: '待返工' },
  { value: 'ROUTE_REWORK', label: '返工任务' }
]
const unfinishedValues = new Set(unfinishedOptions.map(item => item.value))
// 选了细分项时主按钮「未完成」照样高亮，否则看不出还停在这一组。
const unfinishedActive = computed(() => unfinishedValues.has(filters.status))
const submenuOpen = ref(false)
// 细分项不显示在按钮上，就在条数前标明当前范围。
const scopeLabel = computed(() => (unfinishedActive.value && filters.status !== '未完成') ? `${unfinishedOptions.find(item => item.value === filters.status)?.label || filters.status} · ` : '')

/** Pick one of the top-level filters and apply it. */
function pickStatus(status) {
  submenuOpen.value = false
  return switchStatus(status)
}

/** 第一次点＝全部未完成；已经在这一组里时，再点才展开细分。 */
function pickUnfinished() {
  if (!unfinishedActive.value) {
    submenuOpen.value = false
    return switchStatus('未完成')
  }
  submenuOpen.value = !submenuOpen.value
}

function pickUnfinishedOption(value) {
  submenuOpen.value = false
  if (filters.status === value) return Promise.resolve()
  return switchStatus(value)
}

// 点菜单外面或按 Esc 收起，避免浮层挡着任务列表。
function onDocumentPointerDown(event) {
  if (!submenuOpen.value) return
  if (event.target instanceof Element && event.target.closest('.status-tab-wrap')) return
  submenuOpen.value = false
}
function onDocumentKeydown(event) {
  if (event.key === 'Escape') submenuOpen.value = false
}

// scan intake
const scanning = ref(false), intakeMsg = ref(''), videoEl = ref(null)
const manualOrder = ref(''), scanRow = ref(null)
const scanPanelOpen = ref(false)
const readingScanPhoto = ref(false)
let scanFileRequest = 0
const pendingReportId = ref('')

// assignment editing
const editingAssignment = ref(null)
const editForm = reactive({ workerName: '', quantity: '' })
// Voided split rows are hidden by default; the operator can reveal them.
const showVoided = ref(false)
const voidedAssignments = computed(() => (selected.value?.assignments || []).filter(a => a.voided))
const visibleAssignments = computed(() => {
  const rows = selected.value?.assignments || []
  return showVoided.value ? rows : rows.filter(a => !a.voided)
})

// photo management
const photoUrls = reactive({})
const photoErrors = reactive({})
const photoPreviewReason = photo => photoErrors[photo.id]
  ? photoErrors[photo.id] + ' 请重新打开任务或核对原件。' : '照片加载中，请稍候。'
const photoViewer = ref(null)
const photoViewerDialog = ref(null)
let photoGeneration = 0

const assignmentSummary = computed(() => selected.value?.assignmentSummary || { total: 0, assigned: 0, remain: 0, phase: 'UNASSIGNED' })
// 每个人的质检进度：分得多少、已检多少、还差多少。
const inspectionProgress = computed(() => selected.value?.inspectionProgress || [])
// 全单还差多少件没有质检。
const pendingInspect = computed(() => selected.value?.inspectionPendingQuantity
  ?? inspectionProgress.value.reduce((sum, row) => sum + (row.remaining || 0), 0))
// 旧的整批质检没有分工编号，逐人余额未扣除这些记录。只修正显示，不改变分人录入和校验。
const hasLegacyInspection = computed(() => selected.value?.inspections?.some(row => row.assignment_id === null))
const displayedPendingInspect = computed(() => {
  const job = selected.value
  if (!hasLegacyInspection.value || job.inspectionPendingQuantity != null) return pendingInspect.value
  const received = receivedOf(job) ?? job.quantity
  if (received == null) return '待核对'
  const settled = job.inspections.reduce((sum, row) =>
    sum + Number(row.passed_qty || 0) + Number(row.rejected_qty || 0) - Number(row.rework_qty || 0), 0)
  return Math.max(0, received - settled)
})
const usesSampleReceipt = computed(() => selected.value?.inspectionReceiptQuantity != null)
// 全单已检出的合格合计，质检段与报工段共用同一口径。
const inspectedPassed = computed(() => (selected.value?.inspections || []).reduce((sum, i) => sum + (i.passed_qty || 0), 0))

// The backend owns the serial flow: it tells the page which step is open.
// A step that is not open shows its history only, without any input control.
const flags = computed(() => selected.value?.stepFlags || {})
const step = computed(() => selected.value?.currentStep || '')
const canReceive = computed(() => !viewMode.value && flags.value.canReceive === true && !receiptAssignedElsewhere(selected.value))
const canAssign = computed(() => !viewMode.value && !pendingAssignment.value && flags.value.canAssign === true)
const canEditAssign = computed(() => !viewMode.value && !pendingAssignment.value && flags.value.canEditAssign === true)
const canProgress = computed(() => !viewMode.value && flags.value.canProgress === true)
const pendingReports = computed(() => {
  if (!selected.value || selected.value.status === 'DONE') return []
  const reported = new Set((selected.value.reports || []).map(r => r.inspection_id))
  return (selected.value.inspections || []).filter(i => i.passed_qty > 0 && !reported.has(i.inspection_id))
})
// 报工数量取全单合格合计，分人质检后每个人的合格数都要算进来。
const reportableGood = inspectedPassed
const canInspect = computed(() => !viewMode.value && flags.value.canInspect === true && pendingInspect.value > 0)
const canReport = computed(() => !viewMode.value && flags.value.canReport === true && pendingReports.value.length > 0)
// The inspection photos can be corrected until the batch is reported.
const canEditInspectionPhoto = computed(() => !resumedInspection.value && !viewMode.value && selected.value && selected.value.status !== 'DONE')
const reportSelection = computed(() => pendingReports.value.find(i => String(i.inspection_id) === String(pendingReportId.value)) || pendingReports.value[0] || null)
const reportPhotos = computed(() => (selected.value?.inspections || []).flatMap(item => item.photos || []))
const detailArtwork = ref(null)
const colorLabel = computed(() => [selected.value?.color_name, selected.value?.color_code].filter(Boolean).join(' · '))
const roundLabel = computed(() => selected.value?.rework?.round ? '返工第 '+selected.value.rework.round+' 轮'
  : selected.value?.attemptNo ? '第 '+selected.value.attemptNo+' 轮' : '轮次待核对')
function reviewColoring(rows, action) {
  const job = selected.value
  return reviewBatch({
    stage:canInspect.value ? '上色质检' : '上色报工',
    rows:rows.map(row=>({
      serialNo:job.serialNo, imageUrl:job.artworkCount===1 ? detailArtwork.value?.thumbnail : '',
      batch:[job.batchCode || job.batchNo,roundLabel.value].filter(Boolean).join(' · '),
      ...row, detail:[colorLabel.value,row.detail].filter(Boolean).join(' · ')
    })),
    warnings:[!job.color_code && '未登记色号，请对照图稿核实潘通色号。',
      !job.artworkCount && '未找到图稿，请先核对生产单。',
      job.artworkCount>1 && '有多张图稿，请逐张核实本批有效原稿。',
      job.rework && '返工批次，请核对本轮实物及处理要求。'].filter(Boolean),
    action
  })
}

// Production progress: 上色过程, 上色打样过程 and 上色打样样品.
const progressNodes = computed(() => (selected.value?.progress || []).filter(node =>
  (node.available && node.uploadable) || node.completed || node.photos?.length))
const needsAssignment = computed(() => canAssign.value && assignmentSummary.value.remain > 0
  && (!canProgress.value || selected.value.platingPending))
const receiptSummary = computed(() => coloringReceiptSummary(selected.value))
const completeReason = computed(() => {
  if (flags.value.canCompleteProgress !== false) return ''
  const hints = receiptSummary.value?.hints
  if (!hints?.length) return receiptSummary.value ? '交接记录待确认，请刷新收料状态或请主管核对。' : '工序尚未放行，请上色负责人核对。'
  return hints.map(({ quantity, next }) => quantity + ' 件需' + next.replace(/^请/, '')).join('')
})
const canGoToPlating = computed(() => platingMobileEnabled && selected.value?.serialNo && !coloringOnly(session)
  && session.can('mes:plating:manage', 'mes:plating:work')
  && hasPlatingTask(receiptSummary.value?.hints || [], session.can('mes:plating:manage')))
const canGoToReceipt = computed(() => canSeeReceipts.value && selected.value?.serialNo
  && receiptSummary.value?.receiptQuantity > 0 && receipts.value?.canReceiveOrder(selected.value))

const orderStages = computed(() => selected.value?.stages || [])
const detailSteps = [
  { key: 'RECEIVE', name: '收料', hint: '核对实物并确认收料。' },
  { key: 'ASSIGN', name: '分工', hint: '按实收件数安排人员。' },
  { key: 'PROGRESS', name: '作业记录', hint: '线下完成上色与打样后，上传对应照片并确认完成。' },
  { key: 'INSPECT', name: '质检', hint: '上色粗检，按人核对合格、不合格和返工数量，报工后交由上色样品品检进行细检。' },
  { key: 'REPORT', name: '报工', hint: '核对合格件数后提交报工。' }
]
const currentStepIndex = computed(() => {
  if (selected.value?.status === 'DONE') return detailSteps.length
  if (step.value) return detailSteps.findIndex(item => item.key === step.value)
  if (canReceive.value) return 0
  if (canAssign.value) return 1
  if (canProgress.value) return 2
  if (canInspect.value) return 3
  if (canReport.value) return 4
  return { WAIT_RECEIVE: 0, WAIT_ASSIGN: 1, WAIT_INSPECT: 3, REWORK: 3, WAIT_REPORT: 4 }[selected.value?.status] ?? -1
})
const currentStepInfo = computed(() => detailSteps[currentStepIndex.value])
const currentStepHint = computed(() => {
  if (selected.value?.status === 'DONE') return '上色作业已经完成，可查看交接与历史记录。'
  if (currentStepIndex.value === 0 && receiptAssignedElsewhere(selected.value)) return reworkReceiverHint(selected.value)
  if (viewMode.value) return '当前账号仅可查看任务进度。'
  if (currentStepIndex.value === 2 && receiptSummary.value) return '完成已收材料的线下作业后，即可上传作业照片。'
  if (selected.value?.inspectionBlockedReason && currentStepIndex.value === 3) return selected.value.inspectionBlockedReason
  if (selected.value?.reportBlockedReason && currentStepIndex.value === 4) return selected.value.reportBlockedReason
  return currentStepInfo.value?.hint || '请核对当前工序状态。'
})
const completedHandoff = computed(() => selected.value?.nextStage || reportResult.value?.nextStage || null)
const completedReportQty = computed(() => selected.value?.reports?.at(-1)?.quantity ?? reportResult.value?.quantity)

function isStepComplete(key) {
  const index = detailSteps.findIndex(item => item.key === key)
  if (index < 0 || index >= currentStepIndex.value) return false
  // A later batch can reopen the split and a rework can reopen earlier steps.
  if (key === 'ASSIGN' && canAssign.value) return false
  if (key === 'PROGRESS' && canProgress.value) return false
  if (key === 'INSPECT' && canInspect.value) return false
  return true
}

function isStepCollapsed(key) {
  return isStepComplete(key) && key !== 'REPORT' && expandedSections.value[key] !== true
    && !(key === 'ASSIGN' && editingAssignment.value)
}

async function goToStep(key) {
  expandedSections.value[key] = true
  await nextTick()
  detailContent.value?.querySelector(`[data-step="${key}"]`)?.scrollIntoView({ block: 'start' })
}

function toggleStep(key) {
  expandedSections.value[key] = isStepCollapsed(key)
}

function stepState(key) {
  if (key === 'RECEIVE' && selected.value?.platingPending) return '待交接齐套'
  if (isStepComplete(key)) return '已完成'
  if (currentStepInfo.value?.key === key) return '当前步骤'
  if ((key === 'ASSIGN' && canEditAssign.value) || (key === 'PROGRESS' && canProgress.value) || (key === 'INSPECT' && canInspect.value)) return '可操作'
  return '待处理'
}
const feedbackTargetOptions = computed(() => feedbackTargets(orderStages.value, feedbackForm.direction))
function targetStageLabel(code) {
  return feedbackStageLabel(orderStages.value, code)
}

/**
 * History rows are read on a phone, where a full ISO stamp wraps the line.
 * The year is never ambiguous inside one order, so keep month, day and time.
 */
function stamp(value) {
  if (!value) return ''
  const text = String(value).replace('T', ' ')
  return text.length >= 16 ? text.slice(5, 16) : text
}

// Choosing a direction can invalidate the current target; drop it instead of
// keeping a stage the new direction cannot reach.
watch(() => feedbackForm.direction, () => {
  if (!feedbackForm.targetStage) return
  if (!feedbackTargetOptions.value.some(row => row.workshop_code === feedbackForm.targetStage)) {
    feedbackForm.targetStage = ''
  }
})

async function load(requestedPage = page.value, scrollToList = false) {
  const request = ++listRequest
  loading.value = true
  error.value = ''
  retryPage.value = null
  try {
    const query = { search: appliedSearch.value, pageSize: pageSize.value, ...jobDates.value }
    if (!query.search) query.status = filters.status
    const data = await loadColoringPage(requestedPage,
      pageNum => coloringApi(endpoint + '/task-board', { query: { ...query, pageNum } }),
      () => request === listRequest)
    if (!data || request !== listRequest) return
    rows.value = data.rows
    page.value = data.pageNum
    pageSize.value = data.pageSize
    total.value = data.total
    reworkPendingCount.value = Number(data.reworkPendingCount) || 0
    // 手机重载后要回到同一页、同一筛选，所以每次取完列表就记一次。
    writeViewState({ status: filters.status, search: appliedSearch.value, page: page.value, jobDates: jobDates.value })
    if (scrollToList) batchPanel.value?.scrollIntoView({ block: 'start', behavior: 'instant' })
  } catch (e) {
    if (request === listRequest) {
      retryPage.value = requestedPage
      error.value = e.message || '读取上色任务失败，请重试。'
    }
  } finally {
    if (request === listRequest) loading.value = false
  }
}

function search() {
  clearTimeout(searchTimer)
  receiptTarget.value = null
  receiptNotice.value = ''
  submenuOpen.value = false
  appliedSearch.value = filters.search.trim()
  return load(1)
}

function scheduleSearch() {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(search, 300)
}

function applyJobDates(dates) {
  jobDates.value = dateRange(dates)
  return search()
}

const rework = ref(null)
function refreshBoard() {
  void rework.value?.load()
  void receipts.value?.refresh()
  return filters.search.trim() === appliedSearch.value ? load() : search()
}

function afterReceipt(row, received, adminOverride) {
  filters.status = '未完成'
  // 批次和交接编号只在待签收列表中，签收后用流水号接着查生产任务。
  if (appliedSearch.value) filters.search = row?.serialNo || ''
  void search()
  receiptNotice.value = (row?.serialNo || '') + (adminOverride ? ' 已代签收 ' : ' 已签收 ') + received + ' 件。'
  if (received < row?.quantity) receiptNotice.value += '差额 ' + (row.quantity - received) + ' 件进入交接待核对。'
}

function selectArrival(serial) {
  filters.search = serial
  filters.status = '未完成'
  return search()
}

function showReworkTasks() {
  filters.search = ''
  filters.status = 'ROUTE_REWORK'
  return search()
}

const reworkStatuses = {
  PENDING: '待主管审批', WAIT_RETURN: '待退回', WAIT_RECEIVE: '待收料',
  IN_PROGRESS: '返工中', WAIT_REINSPECT: '待复检', DONE: '返工完成', REJECTED: '已驳回', CANCELED: '已取消'
}

function reworkStatus(row) {
  return reworkStatuses[row.rework?.status] || (row.batchCode?'批次返工':'整单返工')
}

function receiptAssignedElsewhere(row) {
  return !!row?.rework && (row.kind === 'INTAKE' || row.status === 'WAIT_RECEIVE') && row.rework.canReceive === false
}

function reworkReceiverHint(row) {
  return row?.rework?.receiverName
    ? `请由指定签收人 ${row.rework.receiverName} 确认返工收料。`
    : '当前账号无法确认本次返工收料，请联系主管核对。'
}

function openReworkHistory(event) {
  if (saving.value || progressUploading.value || (hasDraft() && !window.confirm('离开会清除本次尚未保存的填写内容。确定查看历史作业吗？'))) {
    event.preventDefault()
  }
}

function receivedOf(job) {
  return job.receivedQty ?? job.received_qty
}

function remainingOf(job) {
  const received = receivedOf(job)
  return job.remainingQty ?? (received != null && job.assignedQty != null ? received - job.assignedQty : null)
}

function cardStatus(row) {
  if ((mobile.value || row.rework) && row.kind === 'INTAKE') return '待收料'
  if (row.currentStep === 'PROGRESS' || row.todo === '待进度') return '待作业记录'
  return row.kind === 'DESIGN' ? '设计订单' : row.todo || '生产任务'
}

const taskActions = { RECEIVE: '收料', ASSIGN: '分工', PROGRESS: '作业记录', INSPECT: '质检', REPORT: '报工' }

function secondaryNumber(row) {
  const order = row.orderNo || row.workOrderNo
  return order && order !== (row.designNo || row.model) ? order : row.batchNo
}

function taskAction(row) {
  if (receiptAssignedElsewhere(row)) return '详情'
  if (row.kind === 'INTAKE') return '收料'
  if (!appliedSearch.value && filters.status === '反馈') return '反馈'
  return viewMode.value ? '详情' : taskActions[row.currentStep] || '详情'
}

function switchStatus(status) {
  receiptNotice.value = ''
  filters.status = status
  return load(1)
}

function hasDraft(includeInspection = true) {
  if (viewMode.value) return false
  if (feedbackForm.content.trim()) return true
  if (selected.value?.status === 'WAIT_RECEIVE') return receipt.receivedQty !== String(selected.value.quantity)
  if (!pendingAssignment.value && (assignment.workerName || assignment.quantity)) return true
  if (editingAssignment.value) return true
  if (includeInspection && canInspect.value && !pending.inspection && inspectionTouched()) return true
  return false
}

/**
 * 记住列表停在哪，返回时原样放回去。
 * 手机浏览器关闭全屏弹层时会解除 body 的滚动锁，位置常常被重置到顶部，
 * 所以必须在打开前先存下来；扫码和手动录入进来的详情也要存。
 */
function rememberListPosition(trigger) {
  listPosition = { left: window.scrollX, top: window.scrollY, trigger: trigger || null }
}

/**
 * 把窗口滚动钉在某个位置。弹层解锁滚动锁、缩略图后加载都会把位置顶走，
 * 所以隔几帧再补几次；用户一动手（滑动/点击/按键）立刻让位。
 */
function pinScroll(top, left = 0, onApplied) {
  let handedOver = false
  const handOver = () => { handedOver = true; detach() }
  const detach = () => {
    window.removeEventListener('wheel', handOver)
    window.removeEventListener('touchstart', handOver)
    window.removeEventListener('pointerdown', handOver)
    window.removeEventListener('keydown', handOver)
  }
  const apply = () => {
    if (handedOver) return
    window.scrollTo({ left, top, behavior: 'instant' })
    if (onApplied) onApplied()
  }
  window.addEventListener('wheel', handOver, { passive: true })
  window.addEventListener('touchstart', handOver, { passive: true })
  window.addEventListener('pointerdown', handOver, { passive: true })
  window.addEventListener('keydown', handOver)
  apply()
  requestAnimationFrame(() => requestAnimationFrame(apply))
  setTimeout(() => { apply(); detach() }, 180)
  setTimeout(() => { apply(); detach() }, 450)
}

/** 关掉详情后把列表放回原位；卡片还在就顺手把焦点还给它。 */
function restoreListPosition() {
  const saved = listPosition
  listPosition = null
  if (!saved) return
  const token = ++listPositionPending
  pinScroll(saved.top, saved.left, () => {
    if (token !== listPositionPending) return
    const trigger = saved.trigger
    if (!trigger || !trigger.isConnected) return
    // 只把焦点还给按钮；还给输入框会在手机上弹起键盘。
    if (trigger.tagName === 'BUTTON') trigger.focus({ preventScroll: true })
    // 列表在详情期间可能重新取过数据，卡片位置会挪动；挪出屏幕就拉回视野。
    const rect = trigger.getBoundingClientRect()
    if (rect.top < 0 || rect.bottom > window.innerHeight) {
      trigger.scrollIntoView({ block: 'nearest', behavior: 'instant' })
    }
  })
  flashReturnedCard(saved.trigger)
}

/** 刚返回的那张卡片闪一下边框，位置被内容变化带偏时也一眼能找到。 */
function flashReturnedCard(el) {
  if (!el || !el.isConnected || !el.classList) return
  el.classList.remove('just-returned')
  void el.offsetWidth
  el.classList.add('just-returned')
  setTimeout(() => el.classList.remove('just-returned'), 1400)
}

function closeBatch() {
  if (saving.value) return
  const cacheInspection = canInspect.value && !pending.inspection && inspectionTouched() && !resumedInspection.value
  if (hasDraft()) {
    const message = cacheInspection
      ? '返回或刷新后，质检照片需重新选择。' + (hasDraft(false) ? '其他未保存的内容会清除。' : '')
      : '返回列表会清除尚未保存的填写内容。'
    if (!window.confirm(message + '确定返回吗？')) return
  }
  if (cacheInspection) saveInspectionDraft()
  dismissBatch()
}

function dismissBatch() {
  detailRequest++
  photoGeneration++
  progressUploading.value = ''
  pending.photo = pending.inspection = null
  pendingAssignment.value = null
  assignmentReview.value = false
  detailDialog.value.close()
  resumedInspection.value = null
  selected.value = null
  activeBatch.value = null
  feedbackOnly.value = false
  feedbackFormOpen.value = false
  feedbackHistoryOpen.value = false
  Object.assign(feedbackForm, { content: '', direction: 'TO_PREVIOUS', targetStage: '' })
  detailError.value = ''
  notice.value = ''
  expandedSections.value = {}
  reportResult.value = null
  photoViewer.value = null
  releasePhotos()
  releaseInspectionDrafts()
  // 详情不再占着现场，重载后就不该再把它拉回来。
  writeViewState({ jobId: null })
  syncJobInUrl(null)
}

// ---------- 拍照 / 上传期间的返回保护 ----------
// 相机和相册打开时页面会切到后台，个别安卓浏览器（微信、QQ 内置浏览器）
// 等选择器关掉后会把手机关联的「返回」再投递给页面。那时收到 cancel
// 不能把整个任务详情关掉——用户只是不想拍了。
let pickerOpen = false
let pickerGuardUntil = 0

function onFilePickerClick(event) {
  const target = event.target
  if (target instanceof HTMLInputElement && target.type === 'file') {
    pickerOpen = true
    pickerGuardUntil = Date.now() + 60000
  }
}

function onFilePickerDone() {
  if (!pickerOpen) return
  pickerOpen = false
  pickerGuardUntil = Date.now() + 2000
}

/** 详情弹层的返回：选择器刚关掉的这两秒内忽略，其余照常回列表。 */
function onDetailCancel() {
  if (Date.now() < pickerGuardUntil) return
  closeBatch()
}

/** 把当前任务写进地址栏，页面被手机回收重载后也能接回来。 */
function syncJobInUrl(jobId) {
  try {
    const url = new URL(window.location.href)
    if (jobId) url.searchParams.set('job', String(jobId))
    else url.searchParams.delete('job')
    if (!resumedInspection.value) url.searchParams.delete('resumeCheck')
    window.history.replaceState(window.history.state, '', url.pathname + url.search)
  } catch (e) {
    // 地址栏改不了不影响功能，sessionStorage 那条路仍然有效。
  }
}

function canOpenCard(row) {
  return row.kind === 'PRODUCTION' || (row.kind === 'INTAKE' && !viewMode.value && !receiptAssignedElsewhere(row))
}

async function openBatch(row, event, jumpToStep = false, proposedQty = null) {
  if (loading.value || saving.value || detailDialog.value.open) return
  if (!canOpenCard(row)) return
  if (event) rememberListPosition(event.currentTarget)
  if (row.kind === 'INTAKE') {
    closeScan()
    scanPanelOpen.value=true
    scanRow.value=row
    manualOrder.value=row.serialNo
    intakeMsg.value=''
    await nextTick()
    document.getElementById('coloring-scan-panel')?.scrollIntoView({block:'center'})
    return
  }
  activeBatch.value = row
  expandedSections.value = {}
  reportResult.value = null
  // The filter the list was loaded with decides how much of the detail is shown.
  feedbackOnly.value = !appliedSearch.value && filters.status === '反馈'
  feedbackHistoryOpen.value = feedbackOnly.value
  notice.value = ''
  detailDialog.value.showModal()
  detailContent.value.scrollTop = 0
  // 手机切去拍照可能整页重载，先把「在看哪个任务」落盘。
  writeViewState({ jobId: row.id })
  syncJobInUrl(row.id)
  await loadDetail(row)
  // This is a draft only. Never carry a stale quantity into a changed or restricted batch.
  if (selected.value?.id === row.id && canReceive.value && selected.value.status === 'WAIT_RECEIVE'
    && selected.value.quantity === row.quantity && Number.isSafeInteger(proposedQty) && proposedQty > 0) {
    receipt.receivedQty = String(proposedQty)
  }
  if (!jumpToStep || viewMode.value || feedbackOnly.value || selected.value?.id !== row.id) return
  await nextTick()
  // 列表过期时留在详情顶部，避免把人带到已结束的工序。
  if (step.value === row.currentStep && Object.hasOwn(taskActions, step.value)) {
    await goToStep(step.value)
  }
}

async function loadDetail(row, keepAssignment = false) {
  detailError.value = ''
  const request = ++detailRequest
  const user = session.user?.userId
  progressUploading.value = ''
  try {
    const detail = (await coloringApi(endpoint + '/jobs/' + row.id)).data
    if (request !== detailRequest || user!==session.user?.userId) return
    if (String(detail?.id)!==String(row.id)) throw new Error('任务编号不符，请重新读取任务。')
    const [inspection,photo] = await Promise.all(['inspection','photo'].map(kind=>
      coloringSubmission(user,row.id,kind,resumedInspection.value?.id).read())).catch(()=>{
      if (request===detailRequest) detailError.value='无法读取本地待确认记录，请检查浏览器存储并刷新后再操作。'
      return [null,null]
    })
    if (request !== detailRequest || user!==session.user?.userId) return
    const original = detail.canOperate===true && !resumedInspection.value && !feedbackOnly.value
      ? await readPendingAssignment(user,detail.id) : null
    if (request !== detailRequest || user!==session.user?.userId) return
    pending.inspection = inspection
    pending.photo = photo
    missing.inspection = missing.photo = false
    const keep = keepAssignment && detailUser.value===user && detail.canOperate===true && selected.value?.id===detail.id
    const changed = keep && assignmentSnapshot(selected.value)!==assignmentSnapshot(detail)
    resetInspectionRows(detail)
    detailUser.value = user
    selected.value = detail
    restoreInspectionDraft()
    Object.assign(receipt, { receivedQty: String(detail.quantity || '') })
    pendingAssignment.value = original
    assignmentReview.value = !!(keep && !original && (assignment.workerName || assignment.quantity)
      && (changed || assignmentReview.value))
    if (original) Object.assign(assignment, { workerName:original.workerName, quantity:String(original.quantity) })
    else if (!keep) Object.assign(assignment, { workerName: '', quantity: '' })
    if (changed && editingAssignment.value)
      detailError.value='实收或分工已变化。请核对最新分工后重新修改。'
    if (!keep || changed) cancelEdit()
    const reported = new Set((detail.reports || []).map(r => r.inspection_id))
    const firstPending = (detail.inspections || []).find(i => i.passed_qty > 0 && !reported.has(i.inspection_id))
    pendingReportId.value = firstPending ? String(firstPending.inspection_id) : ''
    loadPhotos(detail)
  } catch (e) {
    if (request === detailRequest) {
      if (resumedInspection.value) selected.value = null
      detailError.value = e.message
    }
  }
}

async function refreshProgress() {
  if (saving.value || progressUploading.value || !activeBatch.value) return
  if (canInspect.value && inspectionPhotoTotal() && !window.confirm('刷新后需要重新选择未提交的质检照片，确定刷新吗？')) return
  saving.value = true
  try {
    await Promise.all([loadDetail(activeBatch.value, true), receipts.value?.refresh()])
  } finally {
    saving.value = false
  }
}

function showPlating() {
  if (!canGoToPlating.value || (hasDraft() && !window.confirm('离开会清除尚未保存的内容。确定去电镀吗？'))) return
  // Use the same tab to keep the signed-in session and the job URL for Back.
  window.location.assign('/plating?batch=' + encodeURIComponent(selected.value.serialNo))
}

async function showReceipt() {
  if (!canGoToReceipt.value) return
  const { serialNo, workorderId } = selected.value
  const serial = String(serialNo)
  closeBatch()
  if (selected.value) return
  listPosition = null
  window.scrollTo({ top: 0, behavior: 'instant' })
  const loadingOrder = selectArrival(serial)
  // A different batch number can contain the same digits as this order.
  receiptTarget.value = { serialNo, workorderId }
  await Promise.all([loadingOrder, receipts.value?.refresh()])
  if (appliedSearch.value === serial && receiptsReady.value && !receiptCount.value) {
    receiptNotice.value = serial + ' 暂无待签收记录，请刷新任务查看进度。'
  }
}

function refreshAfterHandoff() {
  void load()
  if (activeBatch.value && !hasDraft()) void loadDetail(activeBatch.value)
}

function appendStore(user,id) {
  return pendingFileRequest(user,'coloring:'+id+':assignments:append')
}

// 只提交原表单和操作号，不发送 IndexedDB 的账号、键、作用域等本地字段。
function assignmentBody({workerName,quantity,operationId,expectedAssigned,expectedReceived}) {
  if (!operationId || !workerName || !Number.isSafeInteger(quantity) || quantity<=0)
    throw new Error('本地分工记录不完整，请先核对原分工记录。')
  return {workerName,quantity,operationId,...assignmentCounts({assigned:expectedAssigned,total:expectedReceived})}
}

async function readPendingAssignment(user,id) {
  const store=appendStore(user,id)
  const key=coloringRetryKey({userId:user,jobId:id,path:'assignments',scope:'append'})
  const legacy=readAssignment(key)
  let saved=await store.read()
  if (legacy && !saved) {
    // 先用旧编号原子迁移成功，再移除当前标签页的副本。
    try { saved=await store.prepare(assignmentBody(legacy),legacy.operationId) }
    catch (error) {
      saved=await store.read()
      if (!saved) throw error
    }
  }
  if (legacy && saved?.operationId===legacy.operationId) clearAssignment(key,legacy.operationId)
  return saved ? assignmentBody(saved) : null
}

function readAssignment(key) {
  const operationId = sessionStorage.getItem(key)
  if (!operationId) return null
  const draft = JSON.parse(sessionStorage.getItem(key+':draft'))
  if (!draft?.workerName || !Number.isSafeInteger(draft.quantity) || draft.quantity<=0)
    throw new Error('本地分工记录不完整，请先核对原分工记录。')
  return {...draft,operationId}
}

function clearAssignment(key,operationId) {
  if (sessionStorage.getItem(key)!==operationId) return
  sessionStorage.removeItem(key)
  sessionStorage.removeItem(key+':draft')
}

async function refreshAssignments(id) {
  pendingAssignment.value = null
  assignmentConflict.value = ''
  assignmentReview.value = false
  Object.assign(assignment,{workerName:'',quantity:''})
  selected.value = null
  await Promise.all([load(),loadDetail({id})])
}

async function checkOriginalAssignment() {
  const payload=pendingAssignment.value
  if (!selected.value || !payload || saving.value || progressUploading.value || viewMode.value) return
  const id=selected.value.id, user=session.user?.userId, request=detailRequest
  const current=()=>request===detailRequest && id===selected.value?.id && user===session.user?.userId
  saving.value=true
  detailError.value=notice.value=''
  try {
    const {data}=await coloringApi(endpoint+'/jobs/'+id+'/assignments/receipt/'+encodeURIComponent(payload.operationId))
    if (!current()) return
    const message=assignmentReceipt(data,id,payload)
    if (message===null && assignmentConflict.value!==payload.operationId) {
      detailError.value='尚未查到原分工，请重试原分工，勿另行追加。'
      return
    }
    await appendStore(user,id).clear(payload.operationId)
    if (!current()) return
    notice.value=message || '原分工提交冲突，已确认未入账。请核对最新分工，确需新增时重新填写。'
    await refreshAssignments(id)
  } catch(e) {
    if (current()) detailError.value='分工结果未确认，已保留本次分工。'+(e.message || '请稍后再查。')
  } finally { saving.value=false }
}

function retryOriginalAssignment() {
  if (pendingAssignment.value) return sendAssignment()
}

async function sendAssignment(fields=null) {
  const id=selected.value?.id, user=session.user?.userId, request=detailRequest
  if (!id || !user || viewMode.value || saving.value || progressUploading.value || assignmentReview.value) return
  const current=()=>request===detailRequest && id===selected.value?.id && user===session.user?.userId
  const store=appendStore(user,id)
  saving.value=true
  let payload
  try {
    // 由 add 决定哪一个标签页能首次提交。同一任务的其他页面只能核对该笔记录。
    const saved=fields ? await store.prepare({...fields,...assignmentCounts(selected.value.assignmentSummary)})
      : await store.read()
    if (!current()) return
    if (!fields && (!saved || saved.operationId!==pendingAssignment.value?.operationId)) {
      notice.value='其他页面已处理原分工，请核对最新记录。'
      await refreshAssignments(id)
      return
    }
    payload=assignmentBody(saved)
  } catch(e) {
    const existing=await store.read().catch(()=>null)
    if (!current()) return
    if (existing?.operationId) {
      pendingAssignment.value=assignmentBody(existing)
      detailError.value='已有分工待确认，本次未发送。请查询原分工回执。'
    } else detailError.value='无法暂存本次分工，尚未发送。请检查浏览器存储并核对原记录。'
    return
  } finally { saving.value=false }
  return act('assignments',payload,{scope:'append',store,retry:!fields})
}

async function act(path, payload, options = {}) {
  if (!selected.value || saving.value) return false
  const id = selected.value.id
  // The retry key must separate the different targets of one path, otherwise a
  // second node of the same path would reuse the first request id and be
  // discarded as a replay.
  const scope = options.scope === undefined ? '' : String(options.scope)
  const userId = session.user?.userId
  const key = coloringRetryKey({ userId, jobId: id, path, scope })
  const previousStep = step.value
  const append = path === 'assignments'
  const assignmentWrite = append || /^assignments\/\d+$/.test(path)
  let original, operationId, acknowledged=false
  try {
    if (append) {
      if (!options.store || viewMode.value) return false
      operationId=payload.operationId
      original=options.retry
    } else if (assignmentWrite) {
      if (!canEditAssign.value) return false
      original = readAssignment(key)
      if (original && (original.workerName !== payload.workerName || original.quantity !== payload.quantity)) {
        Object.assign(editForm, {workerName:original.workerName, quantity:String(original.quantity)})
        detailError.value = '上次分工提交结果尚未确认，已恢复原填写内容，请重试原提交。'
        return false
      }
      payload = original || payload
      sessionStorage.setItem(key+':draft',JSON.stringify(payload))
    }
    if (!append) {
      operationId = original?.operationId || sessionStorage.getItem(key) || uuidV4()
      sessionStorage.setItem(key,operationId)
      payload = {...payload,operationId}
    }
  } catch(e) {
    detailError.value='无法暂存本次操作，尚未发送。请检查本地存储并核对原记录。'+e.message
    return false
  }
  saving.value = true
  detailError.value = ''
  notice.value = ''
  try {
    if (append) assignmentConflict.value = ''
    const response = await coloringApi(endpoint + '/jobs/' + id + '/' + path, { method: 'POST', body:payload })
    if (path==='reports') {
      const result=response.data
      if (userId!==session.user?.userId || id!==selected.value?.id) return false
      if (result?.operationId!==operationId || String(result.jobId)!==String(id)
          || result.quantity!==reportableGood.value || !result.flowAdvanced) {
        detailError.value='报工回执的工单、编号或数量未确认，请刷新核对或重试原操作。'
        return false
      }
    }
    if (assignmentWrite && userId!==session.user?.userId) return false
    const warning = append ? checkAssignment(response.data,id,payload) : ''
    if (assignmentWrite) {
      if (append) await options.store.clear(operationId)
      else clearAssignment(key,operationId)
      if (userId!==session.user?.userId) return false
      // The write succeeded even if the following detail refresh fails.
      if (append) {
        pendingAssignment.value = null
        assignmentConflict.value = ''
        Object.assign(assignment, { workerName: '', quantity: '' })
      }
      else cancelEdit()
    } else sessionStorage.removeItem(key)
    acknowledged=true
    if (path === 'receive') notice.value = '已确认收料，请按实收件数进行具体分工。'
    else if (append) notice.value = '分工已记录。'+warning
    else if (path.endsWith('/void')) notice.value = '该分工已作废，记录保留可追溯。'
    else if (path.startsWith('assignments/')) notice.value = '分工已更新。'
    else if (path === 'progress/complete') notice.value = '作业记录已完成。'
    else if (path === 'reports') {
      const data = response.data
      if (data?.flowAdvanced) {
        reportResult.value = { quantity: data.quantity, nextStage: data.flow?.nextStageName ? {
          workshopName: data.flow.nextStageName, status: data.flow.nextStageStatus
        } : null, flowStatus: data.flow?.flowStatus }
        notice.value = '上色报工完成，主工单进度已更新。'
      } else notice.value = '已保存。'
    }
    else if (path === 'feedbacks') notice.value = '反馈已提交。'
    else notice.value = '已保存。'
    await Promise.all([load(), loadDetail({ id })])
    if ((path === 'receive' || path === 'reports') && selected.value?.rework) window.dispatchEvent(new Event('forgeflow-rework-changed'))
    if (step.value && previousStep && step.value !== previousStep && !feedbackOnly.value) {
      expandedSections.value[previousStep] = false
      await goToStep(step.value === 'DONE' ? 'REPORT' : step.value)
    }
    return true
  } catch (e) {
    if (assignmentWrite && userId!==session.user?.userId) return false
    if (acknowledged) {
      detailError.value='操作已记录，刷新任务失败。请重新加载核对。'+e.message
      return true
    }
    if (assignmentWrite) {
      if (original || e.uncertain || ![400,403,404,409,460].includes(e.code)) {
        if (append) {
          pendingAssignment.value = payload
          if (original && !e.uncertain && e.code===409) assignmentConflict.value=operationId
        }
        detailError.value = e.message+'。已保留本次分工，'+(append ? '请查询原分工回执。' : '请重试原提交。')
        return false
      }
      if (append) await options.store.clear(operationId)
      else clearAssignment(key,operationId)
      if (userId!==session.user?.userId) return false
      if (e.code===409) {
        notice.value=(e.message || '分工已变化')+'。请核对最新分工后重新填写。'
        await refreshAssignments(id)
        return false
      }
    } else if (!e.uncertain && e.code!==401) sessionStorage.removeItem(key)
    detailError.value = e.message
    // The caller keeps the draft so a failed write does not lose the input.
    return false
  } finally {
    saving.value = false
  }
}

function submitReceive() {
  if (!canReceive.value) return
  const qty = Number(receipt.receivedQty)
  if (!Number.isSafeInteger(qty) || qty < 1) { detailError.value = '实收数量必须为大于零的整数。'; return }
  return act('receive', { receivedQty: qty })
}

function submitAssignment() {
  if (!canAssign.value || assignmentReview.value) return
  const qty = Number(assignment.quantity)
  if (!assignment.workerName.trim()) { detailError.value = '请填写分工人员姓名。'; return }
  if (!Number.isSafeInteger(qty) || qty < 1) { detailError.value = '分配数量必须为大于零的整数。'; return }
  const workerName = assignment.workerName.trim()
  return sendAssignment({workerName,quantity:qty})
}

function startEdit(item) {
  editingAssignment.value = item.id
  Object.assign(editForm, { workerName: item.worker_name, quantity: String(item.quantity) })
  detailError.value = ''
}

function cancelEdit() {
  editingAssignment.value = null
  Object.assign(editForm, { workerName: '', quantity: '' })
}

function submitEdit() {
  const qty = Number(editForm.quantity)
  if (!editForm.workerName.trim()) { detailError.value = '请填写分工人员姓名。'; return }
  if (!Number.isSafeInteger(qty) || qty < 1) { detailError.value = '分配数量必须为大于零的整数。'; return }
  const workerName = editForm.workerName.trim()
  const id = editingAssignment.value
  return act('assignments/' + id, { workerName, quantity: qty })
}

function voidAssignment(item) {
  if (!window.confirm('作废「' + item.worker_name + ' · ' + item.quantity + ' 件」这条分工？记录会保留以便追溯。')) return
  const worker = item.worker_name
  return act('assignments/' + item.id + '/void', {}).then(ok => {
    // 作废后该行默认隐藏，操作员看不到变化会以为没生效 —— 直接把作废记录展开出来。
    if (ok) {
      showVoided.value = true
      notice.value = '「' + worker + ' · ' + item.quantity + ' 件」已作废，记录保留可追溯。'
    }
    return ok
  })
}

// 展开质检录入行：每个分到活的人一行，默认把他的待检数量放进合格数量。
// initial 记住开表时的默认值，用来判断操作员是否真的改过东西 ——
// 合格数量被预填成待检数，不能拿「值不为零」当草稿的判据。
function resetInspectionRows(detail) {
  releaseInspectionDrafts()
  const check = resumedInspection.value
  const rows = check ? [coloringResumeRow(detail, check)] : detail?.inspectionProgress || []
  inspectionRows.value = rows.map(row => {
    const initial = check ? {
      passedQty: String(check.passed), rejectedQty: String(check.rejected),
      reworkQty: String(check.source?.reworkQty ?? ''), reason: check.source?.reason || ''
    } : {
      passedQty: '', rejectedQty: '', reworkQty: '', reason: ''
    }
    return {
      assignmentId: row.assignment_id,
      workerName: row.worker_name,
      assigned: row.quantity,
      inspected: row.inspected ?? (check ? '待核对' : 0),
      remaining: row.remaining || 0,
      ...initial,
      // 这个人之前已经传过的质检照片，只读展示，可在质检记录里替换或删除。
      photos: row.photos || [],
      initial
    }
  })
}

// ---------- 每人质检照片（草稿） ----------

function draftsOf(row) {
  return inspectionDrafts.value[row.assignmentId] || []
}

function inspectionPhotoTotal() {
  return Object.values(inspectionDrafts.value).reduce((sum, list) => sum + list.length, 0)
}

/** 换任务/关闭详情时释放预览用的 object URL，否则内存会一直涨。 */
function releaseInspectionDrafts() {
  for (const list of Object.values(inspectionDrafts.value)) {
    list.forEach(draft => URL.revokeObjectURL(draft.url))
  }
  inspectionDrafts.value = {}
}

function addInspectionPhotos(row, event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length) return
  detailError.value = ''
  const list = [...draftsOf(row)]
  for (const file of files) {
    if (list.length >= INSPECTION_PHOTO_LIMIT) {
      detailError.value = `「${row.workerName}」最多上传 ${INSPECTION_PHOTO_LIMIT} 张照片。`
      break
    }
    if (inspectionPhotoTotal() >= INSPECTION_PHOTO_TOTAL) {
      detailError.value = `一次质检最多上传 ${INSPECTION_PHOTO_TOTAL} 张照片。`
      break
    }
    list.push({ file, url: URL.createObjectURL(file) })
  }
  inspectionDrafts.value = { ...inspectionDrafts.value, [row.assignmentId]: list }
}

function removeInspectionDraft(row, index) {
  const list = [...draftsOf(row)]
  const [removed] = list.splice(index, 1)
  if (removed) URL.revokeObjectURL(removed.url)
  inspectionDrafts.value = { ...inspectionDrafts.value, [row.assignmentId]: list }
}

// 质检行是否被操作员改动过：与开表时的默认值逐项比较。
function inspectionTouched() {
  if (Object.values(inspectionDrafts.value).some(list => list.length)) return true
  return inspectionRows.value.some(row => {
    const initial = row.initial || { passedQty: '0', rejectedQty: '0', reworkQty: '0', reason: '' }
    return row.passedQty !== initial.passedQty
      || row.rejectedQty !== initial.rejectedQty
      || row.reworkQty !== initial.reworkQty
      || row.reason !== initial.reason
  })
}

const inspectionKey = () => [session.user.userId,selected.value.id,selected.value.batchNo,selected.value.attemptNo].join(':')
const inspectionSignature = () => JSON.stringify([selected.value.reviewVersion,pendingInspect.value,
  inspectionRows.value.map(row=>[row.assignmentId,row.workerName,row.assigned,row.inspected,row.remaining])])
const inspectionDraft = () => smartDraft(session.user.userId,'coloring-inspect:'+inspectionKey(),inspectionSignature())
watch([inspectionRows,inspectionDrafts],saveInspectionDraft,{deep:true})
function saveInspectionDraft() {
  if (!canInspect.value || resumedInspection.value || pending.inspection || !inspectionRows.value.length) return
  const draft=inspectionDraft()
  if (!inspectionTouched()) { draft.clear(); return }
  const entries=inspectionRows.value.map(({passedQty,rejectedQty,reworkQty,reason})=>({passedQty,rejectedQty,reworkQty,reason}))
  if (!draft.save({entries,hadPhotos:inspectionPhotoTotal()>0})) detailError.value='暂时无法保存草稿，离开前请保留填写内容。'
}
function restoreInspectionDraft() {
  if (resumedInspection.value || pending.inspection) return
  const stored=inspectionDraft().read()
  const cache = stored?.fields
  if (!cache) return
  if (!canInspect.value || stored.changed || cache.entries?.length!==inspectionRows.value.length) {
    detailError.value='任务图稿、分工或质检余量已变化，原草稿未套用，请按当前记录重新核对。'
    return
  }
  cache.entries.forEach(({passedQty,rejectedQty,reworkQty,reason},i)=>{
    const row = inspectionRows.value[i]
    Object.assign(row,{passedQty,rejectedQty,reworkQty,reason})
  })
  notice.value='已恢复本单未提交的质检草稿，请核对后再提交。'
  if (cache.hadPhotos) detailError.value='请重新附上原质检照片，并核对每人数量。'
}

function submitInspect() {
  if (!canInspect.value || pending.inspection || photoWaitReason.value) return
  const check = resumedInspection.value
  if (check && (inspectionRows.value.length !== 1 || inspectionRows.value[0].assignmentId !== check.assignmentId ||
      selected.value?.id !== check.jobId || !canInspect.value)) {
    detailError.value = '待交原表分工已变化，请回质量中心重新核对。'; return
  }
  if (missingResumePhoto.value) { detailError.value = '请重新附上本批次原质检照片。'; return }
  const items = []
  const photoEntries = []
  for (const row of inspectionRows.value) {
    const passed = Number(row.passedQty)
    const rejected = Number(row.rejectedQty)
    const rework = Number(row.reworkQty)
    if (check && (row.reworkQty === '' || passed !== check.passed || rejected !== check.rejected ||
        (check.source?.reworkQty != null && rework !== check.source.reworkQty))) {
      detailError.value = '请核实并填写原分工的实际待返工数量。'; return
    }
    if (![passed, rejected, rework].every(Number.isSafeInteger) || passed < 0 || rejected < 0 || rework < 0) {
      detailError.value = `「${row.workerName}」的质检数量必须为非负整数。`; return
    }
    if (rework > rejected) { detailError.value = `「${row.workerName}」待返工数量不能超过不合格数量。`; return }
    if (passed + rejected < 1) {
      // 照片是证据，必须挂在有质检记录的人名下，不能变成无主的图。
      if (draftsOf(row).length) {
        detailError.value = `「${row.workerName}」上传了照片，请同时填写他的质检数量。`; return
      }
      if (row.passedQty==='' && row.rejectedQty==='' && row.reworkQty==='' && !row.reason) continue
      detailError.value = `「${row.workerName}」本次质检至少 1 件，暂不质检请留空整行。`; return
    }
    if ([row.passedQty,row.rejectedQty,row.reworkQty].includes('')) {
      detailError.value = `「${row.workerName}」请填写合格、不合格及待返工数量，确实没有请填 0。`; return
    }
    if (!usesSampleReceipt.value && passed + rejected > row.remaining) {
      detailError.value = `「${row.workerName}」本次质检 ${passed + rejected} 件，超过其待检 ${row.remaining} 件。`; return
    }
    items.push({
      assignmentId: row.assignmentId,
      passedQty: passed,
      rejectedQty: rejected,
      reworkQty: rework,
      reason: (row.reason || '').trim()
    })
    // 文件按人顺序排在后面，photoOwners 就能一一对应。
    for (const draft of draftsOf(row)) photoEntries.push({ assignmentId: row.assignmentId, file: draft.file })
  }
  if (!items.length) { detailError.value = '请按人分别录入合格或不合格数量。'; return }
  if (usesSampleReceipt.value && items.reduce((sum, row) => sum + row.passedQty + row.rejectedQty, 0) > pendingInspect.value) {
    detailError.value = `本次质检合计超过待检的 ${pendingInspect.value} 件。`; return
  }
  return submitWithReceipt('inspection',{items,photoEntries,resumeCheckId:check?.id,reviewVersion:selected.value.reviewVersion || ''})
}

// ---------- photos ----------

function releasePhotos() {
  Object.values(photoUrls).forEach(url => URL.revokeObjectURL(url))
  Object.keys(photoUrls).forEach(key => delete photoUrls[key])
  Object.keys(photoErrors).forEach(key => delete photoErrors[key])
}

/** Load the thumbnails of every photo of the detail, so the boxes show the picture. */
async function loadPhotos(detail) {
  const epoch = ++photoGeneration
  releasePhotos()
  const all = []
  ;(detail.progress || []).forEach(node => (node.photos || []).forEach(p => all.push(p)))
  ;(detail.inspections || []).forEach(item => (item.photos || []).forEach(p => all.push(p)))
  ;(detail.reports || []).forEach(item => (item.photos || []).forEach(p => all.push(p)))
  const unique = [...new Map(all.map(photo => [photo.id, photo])).values()]
  await Promise.all(unique.map(async photo => {
    try {
      const blob = await coloringApi(photo.contentUrl, { responseType: 'blob' })
      if (epoch !== photoGeneration) return
      photoUrls[photo.id] = URL.createObjectURL(blob)
    } catch (e) {
      if (epoch === photoGeneration) photoErrors[photo.id] = e.message || '照片无法显示，请核对原文件。'
    }
  }))
}

async function openPhoto(photo, group, label) {
  const list = group?.length ? group : [photo]
  const serial = selected.value?.rootSerialNo || selected.value?.serialNo || activeBatch.value?.serialNo
  const round = selected.value?.rework?.round
  photoViewer.value = { list, title: [serial, round ? `第${round}轮返工` : '', label || '上色照片'].filter(Boolean).join(' · ') }
  await nextTick()
  photoViewerDialog.value?.open(Math.max(0, list.findIndex(item => item.id === photo.id)))
}
function loadViewedPhoto(photo, thumbnail, signal) {
  return coloringApi(photo.contentUrl, { responseType: 'blob', signal })
}

// ---------- production progress ----------

async function refreshPhotoList(id, current) {
  const detail = (await coloringApi(endpoint+'/jobs/'+id)).data
  if (!current()) return
  if (String(detail?.id)!==String(id)) throw new Error('照片所属任务不符，请重新读取任务。')
  if (selected.value.reviewVersion?.split('.')[0]!==detail.reviewVersion?.split('.')[0])
    throw new Error('上色任务、分工或数量已变化，请刷新重新核对。')
  selected.value.reviewVersion=detail.reviewVersion
  selected.value.progress = detail.progress
  selected.value.inspections = detail.inspections
  for (const row of inspectionRows.value) {
    const person = detail.inspectionProgress?.find(item=>item.assignment_id===row.assignmentId)
    if (person) row.photos = person.photos || []
  }
  void loadPhotos(detail)
}

async function submitWithReceipt(kind, fields=null, retry=false) {
  const photo = kind==='photo'
  const lookup = !fields && !retry
  const id = selected.value?.id, user = session.user?.userId, request = detailRequest
  if (!id || !user || saving.value || progressUploading.value || viewMode.value) return
  if (fields ? pending[kind] : !pending[kind] || (retry && !missing[kind])) return
  const current = () => request===detailRequest && id===selected.value?.id && user===session.user?.userId
  const operation = coloringSubmission(user,id,kind,resumedInspection.value?.id)
  const serial = selected.value.serialNo || selected.value.orderNo || id
  let record = pending[kind]
  if (photo) progressUploading.value = fields?.workshopCode || record.workshopCode
  else saving.value = true
  detailError.value = notice.value = ''
  missing[kind] = false
  try {
    if (fields) {
      if (!photo) {
        const rows=fields.items.map(item=>{
          const row=inspectionRows.value.find(r=>r.assignmentId===item.assignmentId)
          return { expected:usesSampleReceipt.value ? undefined : row.remaining,expectedLabel:'待检',
            actual:item.passedQty+item.rejectedQty,good:item.passedQty,bad:item.rejectedQty,
            detail:[row.workerName,'待返工 '+item.reworkQty+' 件','本次照片 '+draftsOf(row).length+' 张',item.reason].filter(Boolean).join(' · ') }
        })
        const total=rows.reduce((sum,row)=>sum+row.actual,0)
        if (!await reviewColoring(rows,'确认提交质检 '+total+' 件') || !current()) return
      }
      record = await operation.prepare(fields)
      if (!current()) return
      pending[kind] = record
    }
    const data = await operation.submit(coloringApi,record,lookup)
    if (data?.operationId!==record.operationId || String(data.jobId)!==String(id))
      throw new Error('操作编号或工单与回执不一致，请核对原回执。')
    const result = photo ? null : inspectionReceipt(data,record)
    if (result && !result.matches)
      throw new Error('回执与原质检人员或数量不符。'+result.message+'请联系主管核对更正。')
    if (photo && lookup && (!data.photoId || (data.replacedPhotoId??null)!==(record.replacedPhotoId??null)
        || (!record.replacedPhotoId && data.workshopCode!==record.workshopCode)))
      throw new Error('照片回执与原工序或替换对象不符，请联系主管核对。')
    await operation.clear(record)
    if (!current()) return
    pending[kind] = null
    if (photo) {
      notice.value = '订单 '+serial+' '+record.workshopName+(data.removed ? '照片曾上传成功，后续已删除或替换，未重复上传。'
        : record.replacedPhotoId ? '照片已替换，进度看板已同步。' : '照片已上传，进度看板已同步。')
      await Promise.all([load(),refreshPhotoList(id,current)])
    } else {
      if (!record.resumeCheckId) inspectionDraft().clear()
      releaseInspectionDrafts()
      if (record.resumeCheckId) {
        dismissBatch()
        await load()
        notice.value = '原表已续交，'+result.message+'请在质量中心查看质检记录。'
      } else {
        notice.value = '质检已记录。'+result.message
        // 已入账的数量不能在详情刷新失败后再次以新编号提交。
        inspectionRows.value = []
        selected.value = null
        await Promise.all([load(),loadDetail({id})])
        if (!selected.value && detailError.value && user===session.user?.userId && request+1===detailRequest)
          detailError.value='质检已入账，详情刷新失败，请重新加载，勿重复提交。'+detailError.value
        if (step.value==='REPORT') await goToStep('REPORT')
      }
    }
  } catch (e) {
    if (!current()) return
    if (!record) {
      detailError.value = '无法暂存本次提交，请检查浏览器存储并刷新任务核对，尚未发送。'
      return
    }
    if (!pending[kind]) { detailError.value='已收到回执，刷新任务失败。'+e.message; return }
    const staleResume = fields && record.resumeCheckId && [403,409].includes(e.code) && !e.uncertain
    const absent = lookup && e.code===404
    if (staleResume || (absent && (record.legacy || record.conflict))
        || (fields && !e.uncertain && [400,403,404,413,415,422,460].includes(e.code))) {
      await operation.clear(record)
      if (!current()) return
      pending[kind] = null
      if (staleResume) {
        dismissBatch()
        await load()
        error.value = [e.message,error.value].filter(Boolean).join(' ')
      } else detailError.value = absent ? '未查到原回执，请核对当前任务后重新填写。' : e.message
      return
    }
    if (absent) {
      missing[kind] = true
      detailError.value = '未查到原回执，请使用原编号和原内容重试。'
      return
    }
    if (!lookup && e.code===409 && !e.uncertain) pending[kind].conflict = true
    detailError.value = e.message+' 原请求已保留，请查询原回执。'
  } finally {
    if (photo) { if (current()) progressUploading.value='' }
    else saving.value=false
  }
}

function uploadProgressPhoto(node,event,photo=null) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || pending.photo) return
  return submitWithReceipt('photo',{file,workshopCode:node.workshopCode,workshopName:node.workshopName,replacedPhotoId:photo?.id})
}

/** Remove one photo of a node; it also disappears from the administrator board. */
async function deleteProgressPhoto(node, photo) {
  if (!window.confirm('删除这张照片？删除后管理员进度看板也不再显示。')) return
  if (!selected.value || saving.value) return
  saving.value = true
  detailError.value = ''
  notice.value = ''
  try {
    await coloringApi(endpoint + '/jobs/' + selected.value.id + '/progress/photos/' + photo.id + '/delete', {
      method: 'POST', body: { operationId: uuidV4() }
    })
    notice.value = '照片已删除。'
    await Promise.all([load(), loadDetail({ id: selected.value.id })])
  } catch (e) {
    detailError.value = e.message
  } finally {
    saving.value = false
  }
}

function completeProgressNode(node) {
  return act('progress/complete', { workshopCode: node.workshopCode }, { scope: node.workshopCode })
}

// ---------- inspection photos ----------
// The inspection photos live in the same table as the progress photos, so the
// replace and delete endpoints of the progress step also serve them.

function replaceInspectionPhoto(photo,event) {
  return uploadProgressPhoto({workshopCode:'INSPECT',workshopName:'质检'},event,photo)
}

async function deleteInspectionPhoto(photo) {
  if (!window.confirm('删除这张质检照片？删除后管理员进度看板也不再显示。')) return
  if (!selected.value || saving.value) return
  saving.value = true
  detailError.value = ''
  notice.value = ''
  try {
    await coloringApi(endpoint + '/jobs/' + selected.value.id + '/progress/photos/' + photo.id + '/delete', {
      method: 'POST', body: { operationId: uuidV4() }
    })
    notice.value = '质检照片已删除，进度看板已同步。'
    await Promise.all([load(), loadDetail({ id: selected.value.id })])
  } catch (e) {
    detailError.value = e.message
  } finally {
    saving.value = false
  }
}

async function submitReport(inspectionId) {
  if (!canReport.value || !inspectionId || saving.value || photoWaitReason.value) return
  const job=selected.value, quantity=reportableGood.value
  const workers=inspectionProgress.value.map(row=>row.worker_name+' 合格 '+row.passed+' 件').join('，')
  saving.value=true
  try {
    const confirmed=await reviewColoring([{
      expected:job.inspectionReceiptQuantity ?? job.received_qty,expectedLabel:'本批实收',
      actual:quantity,good:quantity,
      bad:job.inspections.every(item=>item.rejected_qty!=null)
        ? job.inspections.reduce((sum,item)=>sum+Number(item.rejected_qty),0) : undefined,
      detail:[workers,'质检照片 '+reportPhotos.value.length+' 张','按已登记的合格件数报工'].filter(Boolean).join(' · ')
    }],'确认提交本批 '+quantity+' 件')
    if (!confirmed || !canReport.value || selected.value!==job) return
  } finally { saving.value=false }
  const reviewVersion=job.reviewVersion || ''
  return act('reports',{inspectionId,reviewVersion},{scope:inspectionId+':'+reviewVersion})
}

// Order-level feedback is written from the coloring detail only.
async function toggleFeedbackForm() {
  feedbackFormOpen.value = !feedbackFormOpen.value
  if (feedbackFormOpen.value) {
    await nextTick()
    feedbackContentInput.value?.focus({ preventScroll: true })
  }
}

function cancelFeedback() {
  if (feedbackForm.content.trim() && !window.confirm('放弃本次尚未提交的反馈？')) return
  Object.assign(feedbackForm, { content: '', direction: 'TO_PREVIOUS', targetStage: '' })
  feedbackFormOpen.value = false
}

async function submitFeedback() {
  const content = feedbackForm.content.trim()
  if (!content) { detailError.value = '请填写反馈内容。'; return }
  const direction = feedbackForm.direction
  const targetStage = feedbackForm.targetStage.trim()
  // The retry key is derived from the whole message, so two different messages of
  // the same length never share an operation id and get dropped as a replay.
  const scope = 'feedback:' + direction + ':' + content
  const ok = await act('feedbacks', { content, direction, targetStage }, { scope })
  if (!ok) return
  feedbackForm.content = ''
  feedbackForm.targetStage = ''
  feedbackFormOpen.value = false
  feedbackHistoryOpen.value = true
}

// ---------- scan intake ----------

async function scanLookup(payload) {
  if (saving.value || !payload) return
  stopCameraScan()
  scanning.value = false
  scanPanelOpen.value = true
  scanRow.value = null
  const target = scanTarget(payload)
  if (!target) { intakeMsg.value = '无法识别唯一编号，请核对标签或手动输入。'; return }
  manualOrder.value = payload
  const before = { left:window.scrollX, top:window.scrollY, trigger:null }
  const request = ++scanFileRequest
  saving.value = true
  intakeMsg.value = ''
  try {
    const query = { search:target.orderNo || target.serialNo, pageNum:1, pageSize:100 }
    const {data} = await coloringApi(endpoint + '/task-board', { query })
    if (request !== scanFileRequest) return
    const row = coloringScanMatch(data,target)
    if (!row) throw new Error('未到本工序、订单不存在或无权限查看。请核对编号和交接进度。')
    if (row.kind === 'PRODUCTION' && !loading.value) {
      saving.value = false
      closeScan()
      listPosition = before
      await openBatch(row,null)
    } else scanRow.value = row
  } catch (e) {
    if (request === scanFileRequest) intakeMsg.value = scanError(e)
  } finally {
    saving.value = false
    readingScanPhoto.value = false
  }
}

async function intake(payload) {
  if (!payload || saving.value) return
  // 扫码和手动录入不是从卡片点进来的，位置在这里补记一次，
  // 否则返回时只能回到列表顶部。从待收料卡片进来时已经记过了，不要覆盖。
  if (!listPosition) {
    const trigger = document.activeElement
    rememberListPosition(trigger instanceof HTMLElement && trigger.tagName === 'BUTTON' ? trigger : null)
  }
  stopCameraScan()
  scanning.value = false
  saving.value = true
  intakeMsg.value = ''
  try {
    const response = await coloringApi(endpoint + '/scan', { method: 'POST', body: { payload } })
    closeScan()
    manualOrder.value = ''
    await load(1)
    if (response.data?.job?.id) {
      const row = response.data.job
      activeBatch.value = row
      detailDialog.value.showModal()
      detailContent.value.scrollTop = 0
      writeViewState({ jobId: row.id })
      syncJobInUrl(row.id)
      await loadDetail({ id: row.id })
    }
  } catch (e) {
    intakeMsg.value = e.message
    listPosition = null
  } finally {
    saving.value = false
  }
}

async function openScan() {
  manualOrder.value = ''
  scanPanelOpen.value = true
  scanRow.value = null
  intakeMsg.value = ''
  if (!scanSupported()) { intakeMsg.value = '当前设备不支持摄像头扫码，请手动输入工单号。'; return }
  scanning.value = true
  try {
    await nextTick()
    if (!scanning.value) return
    await startCameraScan(() => videoEl.value, scanLookup, { onError:e => {
      scanning.value = false
      intakeMsg.value = scanError(e)
    } })
  } catch (e) {
    if (!scanning.value) return
    scanning.value = false
    intakeMsg.value = e.message || '无法打开摄像头。'
  }
}
function closeScan() { stopCameraScan(); scanning.value = false; scanPanelOpen.value = false; scanRow.value = null }

async function readScanPhoto(file) {
  if (saving.value || readingScanPhoto.value) return
  closeScan()
  manualOrder.value = ''
  intakeMsg.value = ''
  readingScanPhoto.value = true
  const request = ++scanFileRequest
  try {
    const payload = await readQrPayload(file)
    if (request !== scanFileRequest) return
    if (!payload) throw new Error('图片中未找到工单二维码。')
    await scanLookup(payload)
  } catch (e) {
    if (request === scanFileRequest) intakeMsg.value = e.message || '无法读取二维码图片。'
  } finally {
    if (request === scanFileRequest) readingScanPhoto.value = false
  }
}

// ---------- 列表与详情的滚动记录 ----------

let listScrollTimer = 0
function onListScroll() {
  if (detailDialog.value && detailDialog.value.open) return
  clearTimeout(listScrollTimer)
  listScrollTimer = setTimeout(() => writeViewState({ scrollY: Math.round(window.scrollY) }), 250)
}

let detailScrollTimer = 0
function onDetailScroll() {
  const job = selected.value
  if (!job) return
  clearTimeout(detailScrollTimer)
  detailScrollTimer = setTimeout(() => {
    const top = detailContent.value ? Math.round(detailContent.value.scrollTop) : 0
    const map = { ...(readViewState().detailScroll || {}) }
    map[String(job.id)] = top
    writeViewState({ detailScroll: map })
  }, 250)
}

/** 详情内部也钉一下：任务详情里的照片和图纸是后加载的，会把停下来那一段顶走。 */
function pinDetailScroll(jobId) {
  const state = readViewState()
  const top = Number((state.detailScroll || {})[String(jobId)] || 0)
  if (!top) return
  const el = detailContent.value
  if (!el) return
  const apply = () => { if (detailContent.value === el) el.scrollTop = top }
  apply()
  requestAnimationFrame(() => requestAnimationFrame(apply))
  setTimeout(apply, 220)
  setTimeout(apply, 520)
}

/**
 * 页面被手机回收重载后，把刚才的现场接回来：
 * 列表回到原位置，正在看的任务重新打开并回到原来那一段。
 */
async function restoreAfterReload() {
  const state = readViewState()
  let jobId = Number(route.query.job || (!urlPointsToOneOrder && state.jobId) || 0)
  if (route.query.resumeCheck !== undefined) {
    const request = ++detailRequest
    writeViewState({ jobId: null })
    try {
      const checkId = qualityRecordId(route.query.resumeCheck)
      const result = await api('/mes/quality/checks/' + checkId + '/resume')
      if (request !== detailRequest || !detailDialog.value) return
      resumedInspection.value = coloringResume(route.query, result.data)
      jobId = resumedInspection.value.jobId
    } catch (e) {
      if (request === detailRequest) error.value = e.message
      return
    }
  }
  if (!urlPointsToOneOrder && Number(state.scrollY) > 0) pinScroll(Number(state.scrollY))
  if (!jobId) return
  activeBatch.value = { id: jobId }
  feedbackOnly.value = !resumedInspection.value && !appliedSearch.value && filters.status === '反馈'
  feedbackHistoryOpen.value = feedbackOnly.value
  detailDialog.value.showModal()
  await loadDetail({ id: jobId })
  await nextTick()
  if (!resumedInspection.value) pinDetailScroll(jobId)
}

useArrivalRefresh(['FORGEFLOW-N011', 'FORGEFLOW-N013', 'FORGEFLOW-N014'], () => {
  void receipts.value?.refresh()
  void load(1)
})
useVisibleArrivals(route,()=>{
  if (loading.value || error.value || activeBatch.value || appliedSearch.value!==filters.search.trim()) return []
  const visible=singleMode.value ? rows.value.filter(row=>row.key===focusKey.value) : rows.value
  return visible.filter(row=>String(row.serialNo)===appliedSearch.value)
})
watch(() => route.query.arrivals, (arrivals, previous) => {
  const serial = arrivalSerials(arrivals)[0]
  if (serial || arrivalSerials(previous).includes(filters.search)) void selectArrival(serial || '')
})
onMounted(async () => {
  document.addEventListener('pointerdown', onDocumentPointerDown)
  document.addEventListener('keydown', onDocumentKeydown)
  // 拍照/相册的开关要单独盯：点开时挂在捕获阶段，关闭时靠 change 或回到前台。
  document.addEventListener('click', onFilePickerClick, true)
  document.addEventListener('change', onFilePickerDone, true)
  window.addEventListener('focus', onFilePickerDone)
  window.addEventListener('scroll', onListScroll, { passive: true })
  await load(page.value)
  await restoreAfterReload()
})
onBeforeUnmount(() => {
  clearTimeout(searchTimer)
  document.removeEventListener('pointerdown', onDocumentPointerDown)
  document.removeEventListener('keydown', onDocumentKeydown)
  document.removeEventListener('click', onFilePickerClick, true)
  document.removeEventListener('change', onFilePickerDone, true)
  window.removeEventListener('focus', onFilePickerDone)
  window.removeEventListener('scroll', onListScroll)
  clearTimeout(listScrollTimer); clearTimeout(detailScrollTimer)
  detailRequest++; listRequest++; scanFileRequest++; closeScan(); photoGeneration++; releasePhotos(); releaseInspectionDrafts()
})
</script>

<template>
  <section class="coloring-page artwork-board" aria-labelledby="coloring-title">
    <header class="page-heading">
      <div>
        <div class="cf-heading">
          <h1 id="coloring-title">上色作业</h1>
        </div>
        <p v-if="viewMode">{{ canSeeReceipts ? '收货与进度查看' : '进度查看' }}</p>
      </div>
      <div class="header-actions">
        <button v-if="singleMode || rows.length" type="button" class="quiet cf-toggle" @click="singleMode=!singleMode">
          {{ singleMode ? '返回列表' : '单笔查看' }}
        </button>
        <button type="button" class="quiet" :disabled="loading" @click="refreshBoard">刷新</button>
      </div>
    </header>
    <small v-if="loading" class="action-reason" role="status">正在刷新上色任务，请稍候。</small>
    <DepartmentRework v-if="session.roles.includes('route_department_review')" ref="rework" />
    <aside v-if="reworkPendingCount > 0" class="rework-reminder" role="status">
      <div><strong>{{ reworkPendingCount }} 单返工待收料</strong><small>核对实物及主管安排后开始新一轮作业。</small></div>
      <button type="button" :disabled="loading || saving" @click="showReworkTasks">查看返工任务</button>
    </aside>
    <ArrivalSelection :selected="filters.search" @select="selectArrival" />

    <form class="search-bar" aria-label="搜索和筛选" @submit.prevent="search">
      <ScanSearchField class="search-wrap" label="扫码录入" :enabled="!viewMode" :disabled="saving || readingScanPhoto" live
        @open="closeScan(); intakeMsg = ''" @select="readScanPhoto" @live="openScan">
        <svg aria-hidden="true" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/></svg>
        <input v-model="filters.search" type="search" aria-label="搜索工单" @input="scheduleSearch"
          :placeholder="canSeeReceipts ? '搜流水号，含待签收和已完成' : '搜流水号，含已完成'" enterkeyhint="search">
      </ScanSearchField>
      <DateRangeFilter :model-value="jobDates" label="到岗日期" @update:model-value="applyJobDates" />
      <button type="submit" class="scan-button coloring-query">查询</button>
    </form>
    <DateRangeSummary :model-value="jobDates" label="生产任务 · 到岗" @clear="applyJobDates()" />
    <small v-if="!viewMode && (saving || scanning || readingScanPhoto)" class="action-reason" role="status">
      {{ saving ? '正在保存，请稍后扫码。' : readingScanPhoto ? '正在读取工单二维码。' : '摄像头已打开，请对准工单二维码或关闭摄像头。' }}
    </small>

    <section v-if="!viewMode && scanPanelOpen" id="coloring-scan-panel" class="intake scan-panel" aria-label="扫码与手动录入">
      <div class="scan-panel-heading"><strong>扫码录入</strong><button type="button" class="quiet" :disabled="saving" @click="closeScan(); intakeMsg = ''">关闭</button></div>
      <div v-if="scanning" class="scanner"><video ref="videoEl" playsinline muted></video></div>
      <button v-else type="button" class="quiet scan-retry" :disabled="saving" @click="openScan">开启摄像头</button>
      <form class="intake-row" @submit.prevent="scanLookup(manualOrder)">
        <input v-model.trim="manualOrder" aria-label="工单号" placeholder="流水号或完整工单号" enterkeyhint="go" :disabled="saving" @input="scanRow=null">
        <button type="submit" class="quiet" :disabled="!manualOrder || saving" aria-describedby="coloring-intake-hint">查单</button>
      </form>
      <small id="coloring-intake-hint" :class="!manualOrder ? 'action-reason' : 'intake-hint'">请对准单张标签或输入编号。扫码仅查单，未收料、未报工。</small>
      <section v-if="scanRow" aria-label="上色扫码核对">
        <strong>流水号 {{scanRow.serialNo}} · 上色 · {{scanRow.quantity ?? '待核对'}} 件</strong>
        <p>批次 {{scanRow.batchCode || scanRow.batchNo || '尚未生成'}}</p>
        <ColoringArtworkCell v-if="scanRow.kind==='INTAKE' && canReadOrderArt && scanRow.workorderId"
          :key="scanRow.key" :order-id="scanRow.workorderId" :serial-no="scanRow.serialNo" discover />
        <small v-else-if="scanRow.kind==='INTAKE'" class="action-reason">当前无可查看的图稿，请联系开单员核对。</small>
        <p v-if="receiptAssignedElsewhere(scanRow)" class="action-reason">{{reworkReceiverHint(scanRow)}}</p>
        <p v-else-if="scanRow.kind==='DESIGN'" class="action-reason">未到本工序，请等待上道交接。</p>
        <button v-else-if="canOpenCard(scanRow)" type="button" class="quiet" :disabled="loading || saving"
          @click="scanRow.kind==='INTAKE' ? intake(scanRow.payload) : openBatch(scanRow,$event)">
          {{scanRow.kind==='INTAKE'?'确认收料，核对实收数':'查看上色任务'}}
        </button>
        <small v-if="loading || saving" class="action-reason">正在核对任务，请稍候。</small>
      </section>
    </section>
    <p v-if="intakeMsg" class="action-reason" role="status">{{ intakeMsg }}</p>

    <div v-if="appliedSearch" class="search-summary">
      <strong role="status">搜索结果
        <template v-if="!loading && !error && receiptsReady">
          <template v-if="jobDatesActive">
            生产任务 {{ total }} 条<template v-if="canSeeReceipts"> · 待签收 {{ receiptCount }} 条</template>
          </template>
          <template v-else>共 {{ total + receiptCount }} 条</template>
        </template>
      </strong>
      <button type="button" class="quiet" @click="filters.search=''; search()">
        {{ receiptsReady && receipts?.totalCount > receiptCount ? '查看全部待签收（' + receipts.totalCount + '）' : '清除搜索' }}
      </button>
    </div>
    <p v-if="receiptNotice" class="feedback" role="status">{{ receiptNotice }}</p>
    <PlatingReceipts v-if="canSeeReceipts" ref="receipts" :search="appliedSearch" :target-order="receiptTarget" @received="afterReceipt" />
    <p v-else-if="session.roles.includes('coloring_operator')" class="receipt-role-note">
      当前账号可办理上色作业。如需签收电镀来料，请联系主管配置收料岗位权限及上色部门。
    </p>

    <StageHandoffOrderSearch v-if="stageHandoffEnabled" workbench="COLORING" :workshop-codes="COLORING_BLOCK"
      :initial-search="filters.search" @changed="refreshBoard" />
    <p v-if="error" class="feedback error" role="alert">
      {{ error }}
      <template v-if="retryPage !== null">
        <span v-if="rows.length">当前显示上次读取的任务。</span>
        <button type="button" class="quiet" :disabled="pageBusy" @click="load(retryPage)">重试加载</button>
      </template>
    </p>
    <p v-if="notice && !activeBatch" class="feedback" role="status">{{ notice }}</p>
    <section v-if="!appliedSearch || rows.length || (!receiptCount && receiptsReady)"
      ref="batchPanel" class="task-board" :aria-busy="loading" aria-labelledby="task-board-heading">
      <div class="list-heading">
      <div class="list-title"><h2 id="task-board-heading">生产任务</h2><span>{{ appliedSearch ? '全部状态 · ' : scopeLabel }}共 {{ total }} 条</span></div>
      <nav v-if="total > 0" class="quick-pagination" aria-label="快捷翻页">
        <button type="button" class="page-arrow" aria-label="上一页" title="上一页" :disabled="pageBusy || page <= 1"
          @click="load(page - 1, true)"><ArrowLeft aria-hidden="true" /></button>
        <button type="button" class="page-number" :aria-label="`跳转页码（第 ${page} 页，共 ${pageCount} 页）`"
          title="跳转页码" aria-haspopup="dialog" :disabled="pageBusy || pageCount <= 1" @click="openPageJump">
          {{ page }} / {{ pageCount }} <ArrowDown aria-hidden="true" />
        </button>
        <button type="button" class="page-arrow" aria-label="下一页" title="下一页" :disabled="pageBusy || page >= pageCount"
          @click="load(page + 1, true)"><ArrowRight aria-hidden="true" /></button>
        <small v-if="pageControlReason" class="action-reason quick-page-hint" role="status">{{pageControlReason}}</small>
      </nav>
      <div v-if="!appliedSearch" role="group" aria-label="进度筛选" class="status-tabs">
        <div class="status-tab-wrap">
          <button type="button" class="status-tab has-sub"
            :class="{ active: unfinishedActive }"
            :aria-pressed="unfinishedActive ? 'true' : 'false'"
            :aria-expanded="submenuOpen ? 'true' : 'false'"
            aria-haspopup="menu"
            @click="pickUnfinished">
            未完成
          </button>
          <ul v-if="submenuOpen" class="status-submenu" role="menu" aria-label="未完成细分">
            <li v-for="item in unfinishedOptions" :key="item.value" role="none">
              <button type="button" role="menuitemradio" class="submenu-item"
                :class="{ current: filters.status === item.value }"
                :aria-checked="filters.status === item.value ? 'true' : 'false'"
                @click="pickUnfinishedOption(item.value)">
                {{ item.label }}
              </button>
            </li>
          </ul>
        </div>
        <button v-for="tab in statusTabs.slice(1)" :key="tab" type="button" class="status-tab"
          :class="{ active: filters.status === tab }"
          :aria-pressed="filters.status === tab ? 'true' : 'false'" @click="pickStatus(tab)">
          {{ tab }}
        </button>
      </div>
      </div>
      <dialog ref="jumpDialog" class="page-jump-dialog" aria-label="跳转页码" @click.self="jumpDialog.close()">
        <form @submit.prevent="submitPageJump">
          <h3>跳转页码</h3>
          <label>页码<input v-model.number="jumpPage" type="number" inputmode="numeric" min="1" :max="pageCount" step="1" required autofocus></label>
          <small class="action-reason" role="status">{{ pageBusy ? pageControlReason : `请输入 1 至 ${pageCount} 的整数页码。` }}</small>
          <div class="page-jump-actions">
            <button type="button" class="quiet" @click="jumpDialog.close()">取消</button>
            <button type="submit" class="scan-button" :disabled="pageBusy || !jumpValid">跳转</button>
          </div>
        </form>
      </dialog>
      <small v-if="rows.length && (loading || saving)" class="action-reason" role="status">
        {{ saving ? '正在保存，请等保存完成再打开任务。' : '正在读取，请等列表更新后再打开任务。' }}
      </small>
      <ColoringFocus v-if="singleMode && rows.length && (!error || retryPage !== null)" v-model:current-key="focusKey"
        :rows="rows" :images="taskImages" :status="filters.status" :page="page"
        :busy="loading || saving" :viewing="viewMode" :action="taskAction" :label="cardStatus"
        :receipt-assigned-elsewhere="receiptAssignedElsewhere" :rework-receiver-hint="reworkReceiverHint" :rework-status="reworkStatus"
        :can-open="canOpenCard" @open="openBatch" />
      <div v-if="!mobile && !singleMode && rows.length" class="cf-columns" aria-hidden="true">
        <span>图稿</span><span>流水号 / 订单号</span><span>状态</span><span>数量</span><span>分工进度</span><span>操作</span>
      </div>
      <ul v-if="rows.length" v-show="!singleMode" class="task-card-grid" aria-label="上色任务">
        <li v-for="row in rows" :key="row.key" class="task-card" :data-gallery-key="row.key" :data-kind="row.kind" :data-status="row.status" :data-rework="row.rework ? 'true' : undefined">
          <ColoringArtworkCell
            :key="[row.kind,row.id,row.serialNo,row.artworkId,row.artworkCount].join(':')"
            :ref="cell => setImage(row.key,cell)"
            :job-id="row.kind === 'PRODUCTION' ? row.id : undefined"
            :order-id="row.kind === 'INTAKE' && canReadOrderArt ? row.workorderId : undefined"
            :discover="row.kind === 'INTAKE' && !!row.workorderId && canReadOrderArt"
            :serial-no="row.batchCode ? `${row.rootSerialNo || row.serialNo} · 批次 ${row.batchCode} · ${row.serialNo}` : row.rework ? `${row.serialNo} · 返工第${row.rework.round}轮` : row.serialNo" :order-key="row.key" @order-change="selectGalleryOrder" @gallery-close="finishGallery($event)"
            :order-sources="() => galleryOrders(row.key)"
            :design-serial-no="row.kind === 'DESIGN' ? row.serialNo : undefined"
            :count="row.kind === 'INTAKE' && canReadOrderArt ? undefined : row.artworkCount"
            :first-id="row.artworkId"
            tile
          />
          <component
            :is="canOpenCard(row) ? 'button' : 'div'"
            class="task-meta"
            :type="canOpenCard(row) ? 'button' : undefined"
            :aria-haspopup="canOpenCard(row) ? 'dialog' : undefined"
            :aria-label="canOpenCard(row) ? row.kind === 'INTAKE' ? `${row.serialNo} 确认收料` : row.serialNo || '查看上色任务' : undefined"
            :disabled="canOpenCard(row) ? loading || saving : undefined"
            @click="openBatch(row, $event)"
          >
            <span class="task-identity">
              <strong class="task-serial">{{ row.rootSerialNo || row.serialNo || '—' }}</strong>
              <span v-if="row.rework" class="rework-round">返工 · 第{{ row.rework.round }}轮</span>
              <span v-if="mobile" class="task-state">{{ cardStatus(row) }}</span>
            </span>
            <small v-if="row.batchCode" class="task-order">批次 {{row.batchCode}} · 操作流水号 {{row.serialNo}}</small>
            <small v-else-if="!mobile" class="task-order">{{ row.orderNo || row.workOrderNo || row.designNo || row.model }}</small>
            <span class="task-facts">
              <span v-if="!mobile" class="task-state">{{ cardStatus(row) }}</span>
              <span v-else-if="row.designNo || row.model" class="task-model">{{ row.designNo || row.model }}</span>
              <span v-if="row.quantity != null" class="task-quantity">{{ row.batchCode?'本批 '+row.quantity:row.kind === 'PRODUCTION' && row.orderQuantity != null ? '订单 ' + row.orderQuantity : row.platingPending ? row.platingOrderQuantity : row.quantity }}件</span>
            </span>
            <span v-if="row.kind === 'PRODUCTION' && row.status !== 'WAIT_RECEIVE' && receivedOf(row) != null" class="task-counts">
              <span>实收 <b>{{ receivedOf(row) }}</b></span>
              <span v-if="row.assignedQty != null">已分 <b>{{ row.assignedQty }}</b></span>
              <span v-if="remainingOf(row) != null && row.status !== 'DONE'" :class="{ 'count-pending': remainingOf(row) !== 0 }">{{ remainingOf(row) < 0 ? '超分' : '待分' }} <b>{{ Math.abs(remainingOf(row)) }}</b></span>
            </span>
            <span v-if="row.kind === 'PRODUCTION' && row.platingPending" class="task-waiting">{{ coloringReceiptSummary(row)?.status }}</span>
            <span v-if="row.rework && row.status !== 'DONE'" class="task-rework-state">{{ reworkStatus(row) }}<template v-if="row.rework.receiverName && !receiptAssignedElsewhere(row)"> · {{ row.rework.receiverName }}</template></span>
            <span v-if="receiptAssignedElsewhere(row) && row.kind !== 'INTAKE'" class="task-waiting">{{ reworkReceiverHint(row) }}</span>
            <small v-if="mobile && secondaryNumber(row)" class="task-order">{{ secondaryNumber(row) }}</small>
          </component>
          <button v-if="canOpenCard(row)" type="button" class="task-action" aria-haspopup="dialog"
            :aria-label="`${row.serialNo} ${taskAction(row)}`" :disabled="loading || saving"
            @click="openBatch(row, $event, true)">{{ taskAction(row) }}</button>
          <small v-if="!canOpenCard(row)" class="action-reason card-reason" role="status">
            {{ receiptAssignedElsewhere(row) ? reworkReceiverHint(row) : row.kind === 'DESIGN' ? '设计订单仅供查看，请在生产任务中操作。' : '仅可查看，请上色管理员收料。' }}
          </small>
        </li>
      </ul>
      <p v-else-if="!error" class="empty" role="status">
        {{ loading ? '正在读取任务…' : appliedSearch ? '没有找到这张单，请核对流水号或联系上一道工序确认交接。' : '当前筛选下没有生产任务' }}
      </p>
      <nav v-if="pageCount > 1" class="pagination" aria-label="任务分页">
        <div class="page-controls">
          <button type="button" class="quiet" :disabled="loading || page <= 1" @click="load(page - 1, true)">上一页</button>
          <span aria-live="polite">第 {{ page }} / {{ pageCount }} 页</span>
          <button type="button" class="quiet" :disabled="loading || page >= pageCount" @click="load(page + 1, true)">下一页</button>
          <small v-if="loading || page<=1 || page>=pageCount" class="action-reason action-reason--row" role="status">
            {{ loading ? '正在读取任务，请稍候。' : page<=1 ? '已是首页，请点下一页。' : '已是末页，请点上一页。' }}
          </small>
        </div>
      </nav>
    </section>

    <dialog ref="detailDialog" class="coloring-detail" aria-labelledby="coloring-batch-title" @cancel.prevent="onDetailCancel" @close="restoreListPosition">
      <header class="detail-bar">
        <div class="detail-bar-inner">
          <button type="button" class="quiet back-button" autofocus :disabled="saving" @click="closeBatch"><span aria-hidden="true">←</span> 返回列表</button>
          <small v-if="saving" class="action-reason" role="status">正在保存，请稍后返回。</small>
          <span v-else class="detail-bar-label">上色任务详情</span>
        </div>
      </header>
      <div ref="detailContent" class="detail-content" @scroll.passive="onDetailScroll">
        <article class="detail-body">
          <header class="detail-identity">
            <div class="detail-ident-row">
              <div>
                <h2 id="coloring-batch-title">{{ selected?.rootSerialNo || selected?.serialNo || activeBatch?.serialNo || '上色任务' }}</h2>
                <small v-if="selected?.batchCode">批次 {{selected.batchCode}} · 操作流水号 {{selected.serialNo}}</small>
                <p v-if="selected?.batchNo">批次 {{ selected.batchNo }}</p>
              </div>
              <ColoringArtworkCell v-if="selected?.id" ref="detailArtwork" :key="'detail:'+selected.id+':'+selected.artworkId+':'+selected.reviewVersion" :job-id="selected.id" :serial-no="selected.batchCode ? `${selected.rootSerialNo || selected.serialNo} · 批次 ${selected.batchCode} · ${selected.serialNo}` : selected.rework ? `${selected.serialNo} · 返工第${selected.rework.round}轮` : selected.serialNo" :order-key="'production:' + selected.id" :order-sources="() => galleryOrders('production:' + selected.id, true)" @gallery-close="finishGallery($event, true)" :count="selected.artworkCount" :first-id="selected.artworkId" />
            </div>
            <template v-if="selected && !feedbackOnly">
              <p>{{ roundLabel }} · 图号 {{ selected.orderDesignNo || '待核对' }} · 上色色号 {{ colorLabel || '未登记' }}</p>
              <small v-if="selected.artworkCount>1" class="action-reason">有多张图稿，请逐张核实本批有效原稿。</small>
              <small v-else-if="!selected.artworkCount" class="action-reason">未找到图稿，请联系开单员核实。</small>
              <small v-if="!selected.color_code" class="action-reason">请对照本批图稿核对潘通色号。</small>
              <p v-if="canInspect">本批待检 {{ displayedPendingInspect }} 件 · {{ inspectionRows.map(r=>r.workerName).join('、') }}</p>
              <p v-else-if="canReport">本批待报工 {{ reportableGood }} 件 · 按质检合格记录汇总</p>
            </template>
            <StageHandoffWorkbench v-if="stageHandoffEnabled && !feedbackOnly && !resumedInspection && selected?.workorderId"
              :order-id="selected.workorderId" :workshop-codes="COLORING_BLOCK" :dialog-container="detailDialog"
              stage-actions grouped @changed="refreshAfterHandoff" />
          </header>
          <p v-if="detailError" class="feedback error detail-message" role="alert">{{ detailError }}</p>
          <p v-if="notice && activeBatch" class="feedback detail-message" role="status">{{ notice }}</p>
          <section v-if="pendingAssignment && selected && !viewMode && !feedbackOnly && !resumedInspection" class="feedback detail-message">
            <strong>分工待确认 · {{ pendingAssignment.workerName }} {{ pendingAssignment.quantity }} 件</strong>
            <small class="action-reason">请核对原分工回执，勿重复追加。</small>
            <button type="button" :disabled="saving || !!progressUploading" @click="checkOriginalAssignment">查询原分工回执</button>
            <button type="button" :disabled="saving || !!progressUploading" @click="retryOriginalAssignment">重试原分工</button>
          </section>
          <template v-for="(title,kind) in submissionTitles" :key="kind">
            <section v-if="pending[kind] && selected && !viewMode" class="feedback detail-message">
              <strong>{{ title }}待确认</strong>
              <p v-if="kind==='photo'">{{ pending.photo.workshopName }} · {{ pending.photo.file.name }}</p>
              <template v-else>
                <p v-for="item in pending.inspection.items" :key="item.assignmentId">
                  {{ inspectionRows.find(row=>row.assignmentId===item.assignmentId)?.workerName || '分工 '+item.assignmentId }}
                  合格 {{ item.passedQty }} 件，不合格 {{ item.rejectedQty }} 件，待返工 {{ item.reworkQty }} 件。{{ item.reason }}
                </p>
                <p v-if="pending.inspection.photoEntries?.length">原质检照片 {{ pending.inspection.photoEntries.length }} 张</p>
              </template>
              <small class="action-reason">请先核对原回执，需更正时请联系主管。</small>
              <button type="button" :disabled="saving || !!progressUploading" @click="submitWithReceipt(kind)">查询{{ title }}回执</button>
              <button v-if="missing[kind]" type="button" :disabled="saving || !!progressUploading" @click="submitWithReceipt(kind,null,true)">重试原{{ title }}提交</button>
            </section>
          </template>
          <div v-if="!selected" class="detail-loading">
            <button v-if="detailError" type="button" @click="loadDetail(activeBatch)">重新加载</button>
            <p v-else role="status">正在读取任务详情…</p>
          </div>

          <template v-if="selected">
            <section v-if="selected.rework && !feedbackOnly && !resumedInspection" class="rework-detail" aria-label="返工任务信息">
              <div class="rework-detail-title">
                <h3>返工任务 <span>第{{ selected.rework.round }}轮</span></h3>
                <span class="rework-round">{{ reworkStatus(selected) }}</span>
              </div>
              <dl class="rework-facts">
                <div><dt>退回来源</dt><dd>{{ selected.rework.sourceName || '—' }}</dd></div>
                <div v-if="selected.rework.directReturn === false"><dt>返工起点</dt><dd>{{ selected.rework.targetName || '—' }}</dd></div>
                <div><dt>本次返工</dt><dd>{{ selected.rework.quantity ?? selected.quantity }} 件</dd></div>
                <div><dt>接收负责人</dt><dd>{{ selected.rework.receiverName || (selected.rework.directReturn === false ? '按本工序交接签收' : '上色接收人员') }}</dd></div>
              </dl>
              <p v-if="selected.rework.reason"><strong>异常原因</strong><span>{{ selected.rework.reason }}</span></p>
              <p v-if="selected.rework.workInstruction"><strong>主管要求</strong><span>{{ selected.rework.workInstruction }}</span></p>
              <p v-if="receiptAssignedElsewhere(selected)" class="rework-handoff-note" role="status">{{ reworkReceiverHint(selected) }}</p>
              <details v-if="selected.rework.history?.length" class="rework-history">
                <summary>查看此前作业记录（{{ selected.rework.history.length }}）</summary>
                <ul>
                  <li v-for="item in selected.rework.history" :key="item.jobId">
                    <div><strong>{{ item.round ? `第${item.round}轮` : '原有作业' }}</strong><small v-if="item.batchNo">{{ item.batchNo }}</small></div>
                    <span>{{ item.status === 'DONE' ? '已完成' : label(item.status) }}</span>
                    <a :href="'/coloring?job=' + encodeURIComponent(item.jobId)" @click="openReworkHistory">查看记录</a>
                  </li>
                </ul>
              </details>
            </section>
            <section v-if="!feedbackOnly && !resumedInspection" class="work-summary" aria-label="上色作业进度">
              <div class="work-summary-heading">
                <div>
                  <strong>{{ selected.status === 'DONE' ? '上色已完成' : currentStepInfo ? '当前 · ' + currentStepInfo.name : '工序进度' }}</strong>
                  <p>{{ currentStepHint }}</p>
                </div>
                <button v-if="currentStepInfo" type="button" class="summary-action" :disabled="saving" @click="goToStep(currentStepInfo.key)">{{ viewMode || receiptAssignedElsewhere(selected) ? '查看' : '继续' }}{{ currentStepInfo.name }}</button>
              </div>
              <div class="work-summary-counts">
                <div><span>{{selected.batchCode?'本批数量':'订单数量'}}</span><strong>{{ selected.orderQuantity ?? selected.platingOrderQuantity ?? selected.quantity ?? '—' }}</strong></div>
                <div><span>累计实收</span><strong>{{ selected.status === 'WAIT_RECEIVE' ? '—' : receivedOf(selected) ?? '—' }}</strong></div>
                <div><span>已分工</span><strong>{{ selected.status === 'WAIT_RECEIVE' ? '—' : assignmentSummary.assigned }}</strong></div>
                <div><span>{{ assignmentSummary.remain < 0 ? '超分' : '待分工' }}</span><strong>{{ selected.status === 'WAIT_RECEIVE' ? '—' : Math.abs(assignmentSummary.remain) }}</strong></div>
              </div>
              <nav class="work-steps" aria-label="上色步骤导航">
                <button v-for="(item, index) in detailSteps" :key="item.key" type="button" class="work-step"
                  :class="{ current: currentStepInfo?.key === item.key, complete: isStepComplete(item.key) && !(item.key === 'RECEIVE' && selected.platingPending), pendingReceipt: item.key === 'RECEIVE' && selected.platingPending }"
                  :aria-current="currentStepInfo?.key === item.key ? 'step' : undefined"
                  :disabled="saving" @click="goToStep(item.key)">
                  <span class="work-step-name"><span class="step-marker" aria-hidden="true">{{ isStepComplete(item.key) && !(item.key === 'RECEIVE' && selected.platingPending) ? '✓' : index + 1 }}</span>{{ item.name }}</span>
                  <small>{{ stepState(item.key) }}</small>
                </button>
              </nav>
              <small v-if="saving" class="action-reason" role="status">正在保存，请稍后切换步骤。</small>
              <div v-if="receiptSummary" id="plating-guidance" class="plating-guidance order-waiting" role="status">
                <div class="guidance-copy"><strong>{{ receiptSummary.title }} · {{ receiptSummary.status }}</strong>
                  <span>{{ receiptSummary.note }}</span>
                  <span v-if="receiptSummary.receiptQuantity">有 {{ receiptSummary.receiptQuantity }} 件待签收。</span>
                </div>
                <div class="guidance-actions">
                  <button v-if="canGoToReceipt" type="button" :disabled="saving || !!progressUploading" @click="showReceipt">去签收</button>
                  <button type="button" class="quiet" :disabled="saving || !!progressUploading" @click="refreshProgress">刷新收料状态</button>
                  <small v-if="saving || progressUploading" class="action-reason action-reason--row" role="status">
                    {{ saving ? '正在更新记录，请稍候。' : '正在上传照片，请等上传完成再操作。' }}
                  </small>
                </div>
                <details v-if="receiptSummary.hints.length">
                  <summary>交接明细与处理人</summary>
                  <div v-for="hint in receiptSummary.hints" :key="hint.kind">
                    <strong>{{ hint.title }}</strong>
                    <small class="action-reason">{{ hint.next }}</small>
                  </div>
                  <button v-if="canGoToPlating" type="button" :disabled="saving || !!progressUploading" @click="showPlating">查看电镀进度</button>
                </details>
              </div>
            </section>
            <section v-if="!feedbackOnly && !resumedInspection" class="step" data-step="RECEIVE">
              <div class="step-heading"><h3>收料</h3><button v-if="isStepComplete('RECEIVE')" class="step-toggle" type="button" :aria-expanded="!isStepCollapsed('RECEIVE')" @click="toggleStep('RECEIVE')">{{ isStepCollapsed('RECEIVE') ? '查看记录' : '收起' }}</button></div>
              <p>整体 {{ selected.platingOrderQuantity ?? selected.quantity }} 件<span v-if="selected.status !== 'WAIT_RECEIVE'"> · 已收 {{ receivedOf(selected) ?? selected.quantity }} 件</span></p>
              <form v-if="canReceive" class="entry" @submit.prevent="submitReceive">
                <label>实收数量<input v-model="receipt.receivedQty" type="number" min="1" step="1" required></label>
                <button type="submit" :disabled="saving">确认收料</button>
                <small v-if="saving" class="action-reason" role="status">正在保存，请稍候。</small>
              </form>
              <small v-else-if="selected.status === 'WAIT_RECEIVE'" class="action-reason" role="status">{{ receiptAssignedElsewhere(selected) ? reworkReceiverHint(selected) : '收料由上色管理员办理。' }}</small>
              <p v-else-if="!isStepCollapsed('RECEIVE')" class="step-hint">收料已登记，后续工序以实际签收数量为准。</p>
            </section>

            <section v-if="!feedbackOnly && !resumedInspection" class="step" data-step="ASSIGN">
              <div class="step-heading"><h3>具体分工</h3><button v-if="isStepComplete('ASSIGN')" class="step-toggle" type="button" :aria-expanded="!isStepCollapsed('ASSIGN')" @click="toggleStep('ASSIGN')">{{ isStepCollapsed('ASSIGN') ? '查看记录' : '收起' }}</button></div>
              <p v-if="selected.status !== 'WAIT_RECEIVE'" class="stat-line">
                <span>实收 <b>{{ assignmentSummary.total }}</b></span>
                <span>已分 <b>{{ assignmentSummary.assigned }}</b></span>
              </p>
              <small v-if="selected.status === 'WAIT_RECEIVE'" class="action-reason" role="status">请先确认收料，再分工。</small>
              <div v-else v-show="!isStepCollapsed('ASSIGN')">
                <div v-if="assignmentSummary.remain > 0" class="assignment-prompt" role="status">
                  <span>还差 {{ assignmentSummary.remain }} 件未分配。</span>
                  <small v-if="needsAssignment && saving" class="action-reason" role="status">正在保存，请稍候。</small>
                </div>
                <p v-else-if="assignmentSummary.remain < 0" class="feedback warn action-reason" role="status">
                  已超出实收 {{ Math.abs(assignmentSummary.remain) }} 个，请核对。
                </p>
                <ul v-if="visibleAssignments.length" class="history assign-list">
                  <li v-for="item in visibleAssignments" :key="item.id" :class="{ voided: item.voided }">
                    <template v-if="canEditAssign && editingAssignment === item.id">
                      <div class="edit-row">
                        <label>人员姓名<input v-model.trim="editForm.workerName" maxlength="128" :disabled="saving"></label>
                        <label>分配数量<input v-model="editForm.quantity" type="number" min="1" step="1" :disabled="saving"></label>
                        <button type="button" :disabled="saving" @click="submitEdit">保存修改</button>
                        <button type="button" class="quiet" :disabled="saving" @click="cancelEdit">取消</button>
                        <small v-if="saving" class="action-reason" role="status">正在保存，请稍候。</small>
                      </div>
                    </template>
                    <template v-else>
                      <span class="assign-name">{{ item.worker_name }}<em>{{ item.quantity }} 件</em></span>
                      <span v-if="item.voided" class="tag-void">已作废</span>
                      <span v-if="item.updated_at" class="tag-edited">已修改</span>
                      <span v-if="canEditAssign && !item.voided" class="row-tools">
                        <button type="button" class="link-button" :disabled="saving" @click="startEdit(item)">修改</button>
                        <button type="button" class="link-button danger" :disabled="saving" @click="voidAssignment(item)">作废</button>
                      </span>
                      <span class="assign-meta">{{ item.actor_name }} · {{ stamp(item.created_at) }}</span>
                    </template>
                  </li>
                </ul>
                <small v-if="saving && canEditAssign && !editingAssignment && visibleAssignments.some(item => !item.voided)" class="action-reason" role="status">正在保存，请稍后再修改或作废分工。</small>
                <button v-if="voidedAssignments.length" type="button" class="link-button" @click="showVoided = !showVoided">
                  {{ showVoided ? '隐藏已作废记录' : '显示已作废记录（' + voidedAssignments.length + '）' }}
                </button>
                <form v-if="canAssign" class="entry assignment-entry" @submit.prevent="submitAssignment">
                  <label>人员姓名<input v-model.trim="assignment.workerName" maxlength="128" required placeholder="例如 张三" :disabled="saving"></label>
                  <label>分配数量<input v-model="assignment.quantity" type="number" inputmode="numeric" min="1" :max="selected.platingPending ? assignmentSummary.remain : undefined" step="1" required :disabled="saving"></label>
                  <div class="assignment-actions">
                    <button v-if="assignmentSummary.remain > 0" type="button" class="quiet" :disabled="saving"
                      @click="assignment.quantity = assignmentSummary.remain">{{ assignmentSummary.assigned ? '剩下' : '全部' }} {{ assignmentSummary.remain }} 件</button>
                    <button type="submit" :disabled="saving || assignmentReview">添加分工</button>
                  </div>
                  <small v-if="assignmentReview" class="action-reason" role="status">
                    实收或分工已变化，提交前请核对最新件数和人员。
                    <button type="button" class="quiet" :disabled="saving" @click="assignmentReview=false">已核对当前分工</button>
                  </small>
                  <small v-if="saving" class="action-reason" role="status">正在保存，请稍候。</small>
                </form>
              </div>
            </section>

            <section v-if="!feedbackOnly && !resumedInspection" class="step" data-step="PROGRESS">
              <div class="step-heading"><h3>作业记录</h3><button v-if="isStepComplete('PROGRESS')" class="step-toggle" type="button" :aria-expanded="!isStepCollapsed('PROGRESS')" @click="toggleStep('PROGRESS')">{{ isStepCollapsed('PROGRESS') ? '查看记录' : '收起' }}</button></div>
              <p v-if="selected.sampleProcessReceiptQuantity != null">上色打样过程实收 {{ selected.sampleProcessReceiptQuantity }} 件。</p>
              <div v-show="!isStepCollapsed('PROGRESS')">
              <small v-if="selected.status === 'WAIT_RECEIVE'" class="action-reason" role="status">请先确认收料，再分工。</small>
              <p v-else-if="!progressNodes.length">当前工单没有需要记录的上色作业。</p>
              <template v-else>
                <small v-if="viewMode" class="action-reason" role="status">当前账号仅可查看作业记录。请上色经手人操作。</small>
                <div class="progress-records">
                <article v-for="node in progressNodes" :key="node.workshopCode" class="progress-node">
                  <h4>
                    {{ node.workshopName }}
                    <span v-if="node.completed" class="feedback ok">已完成</span>
                    <span v-else-if="node.available && node.uploadable && needsAssignment" class="feedback warn">待分工</span>
                    <span v-else-if="node.available && node.uploadable && canProgress" class="feedback">
                      {{ node.photos?.length ? '已上传照片' : '可拍照' }}
                    </span>
                  </h4>
                    <template v-if="node.available || node.photos?.length">
                      <ul v-if="node.photos?.length" class="photo-grid">
                        <li v-for="photo in node.photos" :key="photo.id" class="photo-item">
                          <button type="button" class="photo-frame" :aria-label="'放大照片 ' + (photo.originalName || '')" @click="openPhoto(photo, node.photos, node.workshopName)">
                            <img v-if="photoUrls[photo.id]" :src="photoUrls[photo.id]" alt="" loading="lazy">
                            <small v-else class="photo-placeholder action-reason" role="status">{{ photoPreviewReason(photo) }}</small>
                          </button>
                          <small>{{ photo.originalName }}</small>
                          <small class="photo-time">{{ stamp(photo.createdAt) }}</small>
                          <div v-if="canProgress && node.available && selected.status !== 'DONE'" class="photo-tools">
                            <label class="link-button replace-label">
                              替换
                              <input type="file" accept="image/png,image/jpeg" hidden :disabled="!!photoWaitReason"
                                @change="uploadProgressPhoto(node, $event, photo)">
                            </label>
                            <button type="button" class="link-button danger" :disabled="!!photoWaitReason" @click="deleteProgressPhoto(node, photo)">删除</button>
                          </div>
                        </li>
                      </ul>
                      <small v-if="photoWaitReason && canProgress && node.available && selected.status !== 'DONE' && node.photos?.length && !node.uploadable" class="action-reason" role="status">{{ photoWaitReason }}</small>
                      <div v-if="canProgress && node.uploadable && node.available" class="upload-panel">
                        <div class="upload-actions">
                          <label class="upload-option" :class="{ busy: !!photoWaitReason }">
                            <svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 16V4m0 0L8 8m4-4 4 4"/><path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3"/></svg>
                            上传图片
                            <input type="file" accept="image/png,image/jpeg" hidden :disabled="!!photoWaitReason"
                              @change="uploadProgressPhoto(node, $event)">
                          </label>
                          <label class="upload-option capture" :class="{ busy: !!photoWaitReason }">
                            <svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M4 8h2.5l1.5-2h8l1.5 2H20a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1Z"/><circle cx="12" cy="13.5" r="3.2"/></svg>
                            拍照上传
                            <input type="file" accept="image/*" capture="environment"
                              :disabled="!!photoWaitReason"
                              @change="uploadProgressPhoto(node, $event)">
                          </label>
                        </div>
                        <small v-if="photoWaitReason" class="action-reason upload-panel-status" role="status">{{ photoWaitReason }}</small>
                        <p v-if="!node.completed && flags.canCompleteProgress === false && receiptSummary" class="step-hint">可先上传照片，全部交接完成后确认整单作业完成。</p>
                        <button v-if="!node.completed" type="button" class="upload-complete"
                          :aria-describedby="receiptSummary ? 'plating-guidance' : undefined"
                          :disabled="flags.canCompleteProgress === false || !!photoWaitReason" @click="completeProgressNode(node)">
                          标记{{ node.workshopName }}完成
                        </button>
                        <small v-if="!node.completed && completeReason" class="action-reason" role="status">{{ completeReason }}</small>
                      </div>
                    </template>
                </article>
                </div>
                <p v-if="canInspect" class="step-hint">打样照片在下方质检时上传。</p>
              </template>
              </div>
            </section>

            <section v-if="!feedbackOnly" class="step" data-step="INSPECT">
              <div class="step-heading"><h3>质检</h3><button v-if="!resumedInspection && isStepComplete('INSPECT')" class="step-toggle" type="button" :aria-expanded="!isStepCollapsed('INSPECT')" @click="toggleStep('INSPECT')">{{ isStepCollapsed('INSPECT') ? '查看记录' : '收起' }}</button></div>
              <p class="step-hint">本环节为上色粗检，完成报工后由上色样品品检对全部产品进行细检。</p>
              <small v-if="selected.status === 'WAIT_RECEIVE'" class="action-reason" role="status">请先确认收料并完成上色，再质检。</small>
              <p v-else class="stat-line">
                <span v-if="selected.sampleReceiptQuantity != null">样品实收 <b>{{ selected.sampleReceiptQuantity }}</b></span>
                <span>待检 <b>{{ displayedPendingInspect }}</b></span>
                <span>合格 <b>{{ inspectedPassed }}</b></span>
              </p>
              <div v-show="resumedInspection || !isStepCollapsed('INSPECT')">
              <small v-if="selected.inspectionBlockedReason" class="action-reason" role="status">{{ selected.inspectionBlockedReason }}</small>
              <p v-else-if="!canInspect && !viewMode && selected.status !== 'WAIT_RECEIVE' && selected.status !== 'DONE' && !selected.inspections?.length" class="step-hint action-reason">
                请先完成上色作业记录。
              </p>
              <p v-if="hasLegacyInspection" class="inspection-legacy-note">含整批质检记录，请按实收和历史记录核对待检件数，避免重复计数。</p>
              <p v-if="resumedInspection" class="step-hint">
                仅续交{{ inspectionRows[0].workerName }}的 {{ resumedInspection.quantity }} 件。请核对原表和实物，件数不符请主管核实后撤销重办。
              </p>
              <p v-else-if="canInspect && inspectionRows.length" class="step-hint">
                {{ usesSampleReceipt ? '合计按本批实收件数核对。' : '' }}按人填写实际合格、不合格和待返工件数，没有请填 0，暂不质检的人员留空整行。
              </p>
              <form v-if="canInspect && !pending.inspection" class="entry inspection-entry" @submit.prevent="submitInspect">
                <table v-if="inspectionRows.length" class="inspect-table">
                  <colgroup>
                    <col class="c-person">
                    <col class="c-qty">
                    <col class="c-qty">
                    <col class="c-qty">
                    <col class="c-reason">
                  </colgroup>
                  <thead>
                    <tr>
                      <th scope="col">人员</th>
                      <th scope="col">合格</th>
                      <th scope="col">不合格</th>
                      <th scope="col">待返工</th>
                      <th scope="col">原因</th>
                    </tr>
                  </thead>
                  <tbody>
                    <template v-for="row in inspectionRows" :key="row.assignmentId">
                      <tr class="inspect-row">
                        <th scope="row">
                          <span class="inspect-name">{{ row.workerName }}</span>
                          <small class="inspect-meta">
                            <span>分得 {{ row.assigned }}</span>
                            <span>已检 {{ row.inspected }}</span>
                        <span v-if="!usesSampleReceipt && !hasLegacyInspection">待检 {{ row.remaining }}</span>
                          </small>
                        </th>
                        <td><input v-model="row.passedQty" :readonly="!!resumedInspection" type="number" min="0" step="1" inputmode="numeric" :aria-label="row.workerName + ' 合格数量'"></td>
                        <td><input v-model="row.rejectedQty" :readonly="!!resumedInspection" type="number" min="0" step="1" inputmode="numeric" :aria-label="row.workerName + ' 不合格数量'"></td>
                        <td><input v-model="row.reworkQty" :readonly="resumedInspection?.source?.reworkQty != null" type="number" min="0" step="1" inputmode="numeric" :aria-label="row.workerName + ' 待返工数量'"></td>
                        <td><input v-model.trim="row.reason" maxlength="1000" placeholder="可选" :aria-label="row.workerName + ' 质检原因'"></td>
                      </tr>
                      <tr class="inspect-photo-row">
                        <td colspan="5">
                          <div class="photo-rail">
                            <span class="rail-label">{{ row.workerName }} 的照片</span>
                            <ul class="rail-thumbs">
                              <li v-for="photo in row.photos" :key="'kept-' + photo.id">
                                <button type="button" class="rail-thumb" :aria-label="'查看 ' + row.workerName + ' 已上传的照片'" @click="openPhoto(photo, row.photos, row.workerName + ' · 质检照片')">
                                  <img v-if="photoUrls[photo.id]" :src="photoUrls[photo.id]" alt="" loading="lazy">
                                  <small v-else class="action-reason">{{ photoErrors[photo.id] ? '请重开任务' : '请稍候' }}</small>
                                </button>
                              </li>
                              <li v-for="(draft, index) in draftsOf(row)" :key="'new-' + index" class="rail-draft">
                                <img :src="draft.url" alt="" class="rail-thumb-image">
                                <button type="button" class="rail-remove" :aria-label="'删除 ' + row.workerName + ' 的第 ' + (index + 1) + ' 张照片'" @click="removeInspectionDraft(row, index)">×</button>
                              </li>
                            </ul>
                            <div class="rail-actions">
                              <label class="rail-option">
                                <svg aria-hidden="true" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M4 8h2.5l1.5-2h8l1.5 2H20a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V9a1 1 0 0 1 1-1Z"/><circle cx="12" cy="13.5" r="3.2"/></svg>
                                拍照
                                <input type="file" accept="image/*" capture="environment" hidden @change="addInspectionPhotos(row, $event)">
                              </label>
                              <label class="rail-option">
                                <svg aria-hidden="true" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 16V4m0 0L8 8m4-4 4 4"/><path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3"/></svg>
                                相册
                                <input type="file" accept="image/png,image/jpeg" multiple hidden @change="addInspectionPhotos(row, $event)">
                              </label>
                              <small class="rail-count">{{ draftsOf(row).length }}/{{ INSPECTION_PHOTO_LIMIT }}</small>
                            </div>
                          </div>
                          <small v-if="draftsOf(row).length >= INSPECTION_PHOTO_LIMIT || inspectionPhotoTotal() >= INSPECTION_PHOTO_TOTAL" class="action-reason" role="status">
                            {{ draftsOf(row).length >= INSPECTION_PHOTO_LIMIT ? '此人已选满 ' + INSPECTION_PHOTO_LIMIT + ' 张' : '本次已选满 ' + INSPECTION_PHOTO_TOTAL + ' 张' }}，请先移除多余照片。
                          </small>
                        </td>
                      </tr>
                    </template>
                  </tbody>
                </table>
                <small v-else class="action-reason" role="status">尚无有效分工，请先完成分工。</small>
                <p v-if="resumedInspection && resumedInspection.source?.reworkQty == null && inspectionRows[0]?.reworkQty === ''" class="feedback error action-reason">原表未留存待返工数，请核对实物后填写，确无返工请填 0。</p>
                <p v-if="missingResumePhoto" class="feedback error action-reason">原表照片尚未提交，请重新附上本分工的原质检照片。</p>
                <button type="submit" :disabled="!!photoWaitReason || !inspectionRows.length || missingResumePhoto || (!!resumedInspection && inspectionRows[0].reworkQty==='')">
                  {{ resumedInspection ? '确认续交原表 · ' + resumedInspection.quantity + ' 件' : '确认质检' }}
                </button>
                <small v-if="photoWaitReason" class="action-reason" role="status">{{ photoWaitReason }}</small>
              </form>
              <ul v-if="selected.inspections?.length" class="history inspect-log">
                <li v-for="item in selected.inspections" :key="item.inspection_id">
                  <div class="inspect-log-head">
                    <span v-if="item.worker_name" class="inspect-log-person">{{ item.worker_name }}</span>
                    <span class="inspect-log-qty ok">合格 {{ item.passed_qty }}</span>
                    <span v-if="item.rejected_qty" class="inspect-log-qty bad">不合格 {{ item.rejected_qty }}</span>
                    <span v-if="item.rework_qty" class="inspect-log-qty warn">待返工 {{ item.rework_qty }}</span>
                    <span class="inspect-log-when">{{ item.actor_name }} · {{ stamp(item.created_at) }}</span>
                  </div>
                  <p v-if="item.reason" class="inspect-log-reason">{{ item.reason }}</p>
                  <div v-if="item.photos?.length" class="inspect-log-photos">
                    <div v-for="photo in item.photos" :key="photo.id" class="inspect-log-photo">
                      <button type="button" class="photo-frame" :aria-label="'放大照片 ' + (photo.originalName || '')" @click="openPhoto(photo, item.photos, (item.worker_name ? item.worker_name + ' · ' : '') + '质检照片')">
                        <img v-if="photoUrls[photo.id]" :src="photoUrls[photo.id]" alt="" loading="lazy">
                        <small v-else class="photo-placeholder action-reason" role="status">{{ photoPreviewReason(photo) }}</small>
                      </button>
                      <div v-if="canEditInspectionPhoto" class="photo-tools">
                        <label class="link-button replace-label">
                          替换
                          <input type="file" accept="image/png,image/jpeg" hidden :disabled="!!photoWaitReason"
                            @change="replaceInspectionPhoto(photo, $event)">
                        </label>
                        <button type="button" class="link-button danger" :disabled="!!photoWaitReason" @click="deleteInspectionPhoto(photo)">删除</button>
                      </div>
                    </div>
                    <small v-if="canEditInspectionPhoto && photoWaitReason" class="action-reason" role="status">{{ photoWaitReason }}</small>
                    <span v-else-if="canEditInspectionPhoto" class="inspect-log-photo-hint">照片随记录保存，可在报工前替换</span>
                  </div>
                </li>
              </ul>
              </div>
            </section>

            <section v-if="!feedbackOnly && !resumedInspection" class="step" data-step="REPORT">
              <h3>报工</h3>
              <div v-if="selected.status === 'DONE'" class="report-result" role="status">
                <strong>上色报工完成<span v-if="completedReportQty != null"> · 合格 {{ completedReportQty }} 件</span></strong>
                <p v-if="completedHandoff">下一工序 {{ completedHandoff.workshopName }} · {{ label(completedHandoff.status) }}</p>
                <p v-else-if="reportResult?.flowStatus === 'WAIT_CLOSE'">已完成全部工序，待发货人员核对。</p>
                <p v-else>报工记录已保存，可在工单进度中核对后续工序。</p>
              </div>
              <p v-if="!pendingReports.length && !selected.reports?.length">暂无待报工质检记录。</p>
              <p v-else-if="pendingReports.length" class="report-total">累计合格 <strong>{{ reportableGood }}</strong> 件</p>
              <p v-else>全部质检记录已报工。</p>
              <p v-if="!canReport && !viewMode && pendingReports.length" class="step-hint action-reason" role="status">
                {{ selected.reportBlockedReason || '请先完成质检。' }}
              </p>
              <p v-if="hasLegacyInspection" class="report-legacy-note">含整批质检记录，整批结果按实际质检总数统计。</p>
              <ul v-if="inspectionProgress.length" class="report-people">
                <li v-for="row in inspectionProgress" :key="row.assignment_id">
                  <strong>{{ row.worker_name }}</strong>
                  <span v-if="hasLegacyInspection && !row.inspected && !row.passed && !row.rejected && !row.rework" class="report-person-note">暂无分人质检记录</span>
                  <template v-else>
                    <span class="inspect-log-qty ok">合格 {{ row.passed }} 件</span>
                    <span class="inspect-log-qty" :class="{ bad: row.rejected }">不合格 {{ row.rejected }} 件</span>
                    <span v-if="row.rework" class="inspect-log-qty warn">待返工 {{ row.rework }} 件</span>
                    <span v-if="!usesSampleReceipt && !hasLegacyInspection && row.remaining" class="inspect-log-qty warn">待检 {{ row.remaining }} 件</span>
                  </template>
                </li>
              </ul>
              <template v-if="canReport">
                <div v-if="reportPhotos.length" class="report-photos">
                  <h4>质检照片</h4>
                  <ul class="photo-grid">
                    <li v-for="photo in reportPhotos" :key="photo.id" class="photo-item">
                      <button type="button" class="photo-frame" :aria-label="'放大照片 ' + (photo.originalName || '')" @click="openPhoto(photo, reportPhotos, '报工质检照片')">
                        <img v-if="photoUrls[photo.id]" :src="photoUrls[photo.id]" alt="" loading="lazy">
                        <small v-else class="photo-placeholder action-reason" role="status">{{ photoPreviewReason(photo) }}</small>
                      </button>
                      <small>{{ photo.originalName }}</small>
                    </li>
                  </ul>
                </div>
                <form class="entry report-entry" @submit.prevent="submitReport(reportSelection?.inspection_id)">
                  <button type="submit" :disabled="!!photoWaitReason">确认报工</button>
                  <small v-if="photoWaitReason" class="action-reason" role="status">{{ photoWaitReason }}</small>
                </form>
              </template>
              <ul v-if="selected.reports?.length" class="report-history">
                <li v-for="item in selected.reports" :key="item.report_id">
                  <div class="report-history-head">
                    <strong>合格 {{ item.quantity }} 件</strong><span v-if="item.flow_advanced" class="inspect-log-qty ok">主工单已推进</span>
                    <span class="inspect-log-when">{{ item.actor_name }} · {{ stamp(item.created_at) }}</span>
                  </div>
                  <ul v-if="item.photos?.length" class="photo-grid">
                    <li v-for="photo in item.photos" :key="photo.id" class="photo-item">
                      <button type="button" class="photo-frame" :aria-label="'放大照片 ' + (photo.originalName || '')" @click="openPhoto(photo, item.photos, '报工记录照片')">
                        <img v-if="photoUrls[photo.id]" :src="photoUrls[photo.id]" alt="" loading="lazy">
                        <small v-else class="photo-placeholder action-reason" role="status">{{ photoPreviewReason(photo) }}</small>
                      </button>
                      <small>{{ photo.originalName }}</small>
                    </li>
                  </ul>
                </li>
              </ul>
            </section>

            <section v-if="!resumedInspection" class="step" :class="{ 'step-lead': feedbackOnly }">
              <div class="feedback-section-heading">
                <div><h3>反馈</h3><p class="step-hint">{{ selected.feedbacks?.length ? '已有 ' + selected.feedbacks.length + ' 条反馈' : '暂无反馈' }}</p></div>
                <div class="feedback-section-actions">
                  <button v-if="selected.feedbacks?.length" class="quiet" type="button" :aria-expanded="feedbackHistoryOpen" aria-controls="coloring-feedback-history" @click="feedbackHistoryOpen = !feedbackHistoryOpen">{{ feedbackHistoryOpen ? '收起反馈' : '查看反馈（' + selected.feedbacks.length + '）' }}</button>
                  <button v-if="!viewMode" type="button" class="feedback-open-button" :disabled="saving" :aria-expanded="feedbackFormOpen" aria-controls="coloring-feedback-form" @click="toggleFeedbackForm">{{ feedbackFormOpen ? '收起填写' : '我要反馈' }}</button>
                </div>
              </div>
              <small v-if="!viewMode && saving && !feedbackFormOpen" class="action-reason" role="status">正在保存，请稍候。</small>
              <ul v-if="selected.feedbacks?.length" v-show="feedbackHistoryOpen" id="coloring-feedback-history" class="history feedback-list">
                <li v-for="fb in selected.feedbacks" :key="fb.feedback_id" class="feedback-row">
                  <div class="feedback-head">
                    <span class="feedback-tag">{{ fb.direction === 'TO_NEXT' ? '发给后续' : '发给前方' }}</span>
                    <span v-if="fb.target_stage" class="feedback-target">{{ targetStageLabel(fb.target_stage) }}</span>
                    <span class="feedback-when">{{ fb.source_name }} · {{ stamp(fb.created_at) }}</span>
                  </div>
                  <p class="feedback-body">{{ fb.content }}</p>
                </li>
              </ul>
              <form v-if="!viewMode" v-show="feedbackFormOpen" id="coloring-feedback-form" class="entry feedback-form" @submit.prevent="submitFeedback">
                <label>反馈方向<select v-model="feedbackForm.direction">
                  <option value="TO_PREVIOUS">发给前方工序</option>
                  <option value="TO_NEXT">发给后续工序</option>
                </select></label>
                <label>目标工序<select v-model="feedbackForm.targetStage">
                  <option value="">不指定</option>
                  <option v-for="stage in feedbackTargetOptions" :key="stage.workshop_code" :value="stage.workshop_code">
                    {{ stage.workshop_name }}
                  </option>
                </select></label>
                <label class="feedback-input">反馈内容<textarea ref="feedbackContentInput" v-model.trim="feedbackForm.content" maxlength="2000" rows="3" placeholder="记录质量问题或改进建议" :disabled="saving"></textarea></label>
                <div class="feedback-form-actions">
                  <button type="button" class="quiet" :disabled="saving" @click="cancelFeedback">取消</button>
                  <button type="submit" :disabled="saving || !feedbackForm.content.trim()">提交反馈</button>
                </div>
                <small v-if="saving || !feedbackForm.content.trim()" class="action-reason" role="status">{{ saving ? '正在保存，请稍候。' : '请先填写反馈内容。' }}</small>
              </form>
            </section>

          </template>
        </article>
      </div>
    </dialog>

    <ImageGallery v-if="photoViewer" ref="photoViewerDialog" photo :title="photoViewer.title"
      :load-list="() => photoViewer.list" :load-image="loadViewedPhoto" @close="photoViewer = null" />
  </section>
</template>

<style scoped src="./artwork-board.css"></style>
<style scoped>
.list-heading,.header-actions{display:flex;align-items:center;justify-content:space-between;gap:12px}
.list-heading h2{margin:0}.page-heading p,.step p,.step-hint{color:#52675e;margin:5px 0}
.page-heading p{font-size:12px;margin:2px 0 0}
.header-actions .quiet{min-height:var(--control-height);padding:4px 8px;color:var(--green);font-size:14px;background:transparent}
.search-bar .coloring-query,.search-bar .search-wrap input{min-height:max(44px,var(--control-height))}
.search-bar .coloring-query{flex:none;padding-inline:12px}
.status-tabs{flex:none}
/* 「未完成」带二级细分：三角用伪元素画，按钮的可访问名称仍是「未完成」。 */
.status-tab-wrap{position:relative;display:inline-flex}
.status-tab.has-sub::after{content:"";width:0;height:0;margin-left:6px;
  border-left:4px solid transparent;border-right:4px solid transparent;
  border-top:5px solid currentColor;opacity:.7;
  transform:translateY(-1px);transition:transform .15s}
.status-tab.has-sub[aria-expanded='true']::after{transform:translateY(1px) rotate(180deg)}
.status-submenu{position:absolute;top:calc(100% + 6px);left:0;z-index:40;
  min-width:150px;margin:0;padding:5px;list-style:none;
  border:1px solid #cfdfd5;border-radius:10px;background:#fff;
  box-shadow:0 10px 26px rgba(16,42,33,.18)}
.status-submenu li{margin:0}
.submenu-item{display:flex;align-items:center;justify-content:space-between;gap:10px;
  width:100%;padding:9px 10px;border:0;border-radius:7px;background:transparent;
  color:#285747;font:inherit;font-size:13px;text-align:left;cursor:pointer}
.submenu-item:active{background:#eef4f1}
.submenu-item.current{background:#e3efe8;color:#145745;font-weight:650}
.submenu-item.current::after{content:"✓";font-size:12px;font-weight:700}
/* 分人质检表：每人一行，录入这次的合格、不合格与待返工数量。
   五列固定布局，保证手机窄屏不横向溢出；分得/已检/待检收进人员名下小字。 */
.inspect-table{width:100%;border-collapse:collapse;margin-bottom:10px;font-size:13px;table-layout:fixed}
.inspect-table th,.inspect-table td{border:1px solid #d4e0d6;padding:7px 6px;text-align:left;vertical-align:middle}
.inspect-table thead th{background:#edf4f0;color:#285747;font-weight:650;font-size:12px;white-space:nowrap;padding:6px 4px;text-align:center}
.inspect-table tbody th{font-weight:650;color:#285747;text-align:left}
.inspect-name{display:block;overflow-wrap:anywhere}
/* Each figure stays whole, so a narrow column wraps between the figures instead
   of breaking inside a word. */
.inspect-meta{display:flex;flex-wrap:wrap;gap:0 8px;margin-top:2px;font-size:11px;font-weight:400;line-height:1.5;color:#7a8d83;white-space:normal;font-variant-numeric:tabular-nums}
.inspect-meta span{white-space:nowrap}
/* The generic .entry input rules would force a 110px number box and a 250px text
   box into the table and push it past the screen, so the cells win here. */
.inspect-table td input,.inspect-table td input[type=number],.inspect-table td input:not([type=number]){width:100%;min-width:0}
.inspect-table input{width:100%;min-width:0}
/* Column widths: the person column is the widest, the three quantity inputs sit
   at a fixed narrow width, and the reason takes the rest. */
.inspect-table col.c-person{width:25%}
.inspect-table col.c-qty{width:16%}
.inspect-table col.c-reason{width:27%}
/* 每人的照片轨道：缩略图紧贴本人那一行，虚线的「拍照 / 相册」就是入口。
   .entry label 是 column 布局且带宽度规则，所以这里全部提权到 .photo-rail 下。 */
.inspect-photo-row td{padding:0;border-top:0}
.photo-rail{display:flex;align-items:center;gap:6px;flex-wrap:wrap;padding:6px 7px;background:#f5faf7}
.rail-label{font-size:11.5px;color:#6c8579;white-space:nowrap}
.rail-thumbs{display:flex;flex-wrap:wrap;gap:6px;padding:0;margin:0;list-style:none}
.rail-thumbs li{position:relative;margin:0}
.rail-thumb{display:block;width:42px;height:42px;padding:0;overflow:hidden;border:1px solid #d7e3da;border-radius:6px;background:#eef4f0;cursor:zoom-in}
.rail-thumb img,.rail-thumb-image{display:block;width:42px;height:42px;object-fit:cover;border-radius:5px}
.rail-remove{position:absolute;top:-5px;right:-5px;width:16px;height:16px;padding:0;border-radius:50%;background:#26554a;color:#fff;font-size:11px;line-height:14px;text-align:center}
.rail-actions{display:flex;align-items:center;gap:6px;margin-left:auto}
.photo-rail .rail-option{display:inline-flex;flex-direction:row;align-items:center;gap:4px;
  min-height:30px;padding:0 9px;border:1px dashed #b3cbbd;border-radius:7px;
  background:#fff;color:#145745;font-size:12px;font-weight:600;cursor:pointer}
.photo-rail .rail-option input{display:none}
.rail-count{font-size:11px;color:#8a9c92;font-variant-numeric:tabular-nums}
/* 手机窄屏：五列挤在 358px 里，数字框原先只剩一个字符宽。
   收窄内边距、让数量列各宽一点，并把数字居中，才读得清 24 / 16 这种两位数。 */
@media(max-width:520px){
  .inspect-table col.c-person{width:23%}
  .inspect-table col.c-qty{width:17%}
  .inspect-table col.c-reason{width:26%}
  .inspect-table th,.inspect-table td{padding:6px 3px}
  .inspect-table td input[type=number]{padding:0 4px;font-size:15px;text-align:center}
  .inspect-table td input:not([type=number]){padding:0 5px;font-size:12.5px}
  .inspect-meta{gap:0 5px;font-size:10.5px}
  .photo-rail{padding:6px}
  /* 手机上把「谁的照片」单独占一行，两条轨道的缩略图才会左对齐。 */
  .rail-label{flex:1 1 100%}
  .rail-actions{margin-left:0}
}
/* 质检记录里的照片：跟着记录走，不再在页面底部堆成一片。 */
.inspect-log-photos{display:flex;flex-wrap:wrap;align-items:flex-start;gap:8px;margin-top:7px}
.inspect-log-photo{display:flex;flex-direction:column;align-items:center;gap:3px}
.inspect-log-photo .photo-frame{width:88px;height:88px}
.inspect-log-photo .photo-tools{gap:4px}
.inspect-log-photo-hint{align-self:center;font-size:12px;color:#61766c}
.search-summary{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-top:10px}
.entry{display:flex;flex-wrap:wrap;align-items:end;gap:10px}
input,select{min-height:36px;padding:0 9px;border:1px solid #bfcec6;border-radius:6px;font:inherit;color:inherit}
button{border:0;border-radius:6px;padding:8px 13px;background:#17634f;color:white;font:inherit;cursor:pointer}
button:disabled{opacity:.55;cursor:not-allowed}.quiet{background:#edf4f0;color:#285747}
.intake{margin-top:7px}
.scan-panel{padding:10px;border:1px solid #c8ddd3;border-radius:8px;background:#f7faf8;display:grid;gap:8px}
.scan-panel-heading{display:flex;align-items:center;justify-content:space-between;gap:8px;font-size:14px}
.scan-panel-heading button,.scan-retry{min-height:34px;font-size:13px;padding:5px 10px}
.scan-retry{justify-self:start}
.scan-panel .scanner{margin:0}
.scan-panel .intake-hint{color:#52675e}
/* 留出一行提示的高度，填完工单号时下方的任务列表不会上移。 */
.intake-hint{font-size:12px;min-height:1.5em}
.intake-row{display:flex;gap:7px}
.intake-row input{flex:1;min-width:0;background:#fff;font-size:var(--field-size)}
.intake-row input,.intake-row button{min-height:var(--control-height);padding-block:4px}
.intake-row button{min-width:55px;white-space:nowrap}
.scanner{margin-top:12px;display:grid;gap:8px;justify-items:start}
.scanner{position:relative;width:min(420px,100%)}
.scanner::after{content:'';position:absolute;inset:14%;border:2px solid white;border-radius:8px}
.scanner video{width:100%;border-radius:8px;background:#000}
.task-board{margin-top:12px;scroll-margin-top:6px}
.list-heading{margin-bottom:7px;flex-wrap:wrap;gap:6px 10px}
.list-heading h2{font-size:17px;white-space:nowrap}
.list-title{display:flex;align-items:baseline;gap:6px;min-width:0;flex:1 1 auto;flex-wrap:wrap}
.list-title span{color:#52675e;font-size:12px;white-space:nowrap}
.quick-pagination{display:flex;align-items:center;flex:none;order:1;color:var(--green);justify-self:end}
.quick-pagination button{display:inline-flex;align-items:center;justify-content:center;gap:3px;min-height:44px;padding:4px 5px;border:0;border-radius:6px;background:transparent;color:inherit;font:inherit;cursor:pointer;white-space:nowrap}
.quick-pagination button:disabled{color:#98a39d;cursor:default}
.quick-pagination .page-arrow{width:40px}
.quick-pagination .page-arrow svg{width:19px;height:19px}
.quick-pagination .page-number{font-size:14px;font-weight:600;min-width:50px;font-variant-numeric:tabular-nums}
.quick-pagination .page-number svg{width:14px;height:14px}
.quick-page-hint{position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.page-jump-dialog{box-sizing:border-box;width:min(320px,calc(100% - 24px));max-width:none;border:1px solid #c8ddd3;border-radius:12px;padding:14px;color:#173c32;background:white}
.page-jump-dialog::backdrop{background:rgba(15,29,24,.48)}
.page-jump-dialog form{display:grid;gap:10px}
.page-jump-dialog h3{margin:0;font-size:18px}
.page-jump-dialog label{display:grid;gap:5px}
.page-jump-dialog input{min-height:44px;width:100%;box-sizing:border-box;padding:8px 10px;border:1px solid #c8ddd3;border-radius:6px;font:inherit}
.page-jump-actions{display:grid;grid-template-columns:1fr 1fr;gap:8px}
.page-jump-actions button{min-height:44px}
.page-jump-actions .scan-button{background:var(--green);color:white;border:0;border-radius:6px}
@media(max-width:900px){
  .list-heading{display:grid;grid-template-columns:minmax(0,1fr) auto;align-items:center}
  .list-heading>.status-tabs{grid-column:1/-1;grid-row:2;justify-self:start}
  .quick-pagination{grid-column:2;grid-row:1}
}
.card-reason{grid-column:1/-1;margin:0 5px 5px}
.task-card :deep(.art-tile){border-top-left-radius:6px;border-top-right-radius:6px}
.task-meta{display:flex;flex-direction:column;gap:4px;width:100%;min-height:50px;padding:5px 5px 6px;text-align:left;background:transparent;color:#183b31;border-radius:0 0 6px 6px}
button.task-meta:active{background:#e9f3ed}
/* 从详情返回时，原来那张卡片描一下边，手机上一眼能找到自己刚才停在哪。 */
.task-meta.just-returned,.task-action.just-returned{animation:returned-mark 1.3s ease-out}
@keyframes returned-mark{
  0%{box-shadow:inset 0 0 0 2px #17634f;background:#e3f1e9}
  60%{box-shadow:inset 0 0 0 2px rgba(23,99,79,.35);background:#eef6f1}
  100%{box-shadow:inset 0 0 0 2px rgba(23,99,79,0);background:transparent}
}
@media(prefers-reduced-motion:reduce){.task-meta.just-returned,.task-action.just-returned{animation:none;outline:2px solid #17634f;outline-offset:-2px}}
.task-serial{display:block;max-width:100%;color:#143f34;font-size:clamp(12px,3.6vw,15px);line-height:1.2;letter-spacing:.05px;font-weight:750;font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
.task-facts{display:flex;justify-content:space-between;align-items:baseline;gap:3px;flex-wrap:wrap;width:100%;color:#53675e;font-size:10px;line-height:1.28}
.task-state{display:inline-block;padding:2px 3px;border-radius:3px;background:#e8f4ec;color:#26554a;font-weight:650;overflow-wrap:anywhere}
.task-quantity{overflow-wrap:anywhere;font-variant-numeric:tabular-nums}
.task-counts{display:flex;flex-wrap:wrap;gap:3px 8px;width:100%;font-size:11px;line-height:1.45;color:#50685d;font-variant-numeric:tabular-nums}
.task-counts b{color:#173e32;font-weight:700}
.task-counts .count-pending,.task-counts .count-pending b,.task-waiting{color:#8d5015}
.task-waiting{font-size:11px;line-height:1.4}
.receipt-role-note{margin:8px 0;color:#52675e;font-size:12px;line-height:1.5}
.task-card[data-kind='DESIGN'] .task-state{background:#f0f2ef;color:#52665a}
.task-order{max-width:100%;font-size:11px;line-height:1.2;color:#4e685b;overflow-wrap:anywhere}
.rework-reminder{display:flex;align-items:center;justify-content:space-between;gap:12px;margin:12px 0;padding:12px 14px;background:#fff5e9;border:1px solid #ecd2ad;border-radius:8px;color:#74400d}
.rework-reminder div{display:grid;gap:4px;min-width:0}
.rework-reminder strong{font-size:15px}
.rework-reminder small{font-size:12px;line-height:1.5}
.rework-reminder button{flex-shrink:0;min-height:40px}
.rework-round{display:inline-block;padding:2px 6px;border-radius:4px;background:#fce9e5;color:#a23428;font-size:11px;font-weight:650;line-height:1.5;white-space:nowrap}
.task-rework-state{font-size:12px;color:#8d5015;overflow-wrap:anywhere;line-height:1.4}
.rework-detail{margin:12px 0;padding:14px 16px;background:#fffaf4;border:1px solid #e6cdb0;border-radius:10px;color:#553b25}
.rework-detail-title{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
.rework-detail h3{margin:0;font-size:16px;color:#74400d}
.rework-detail h3 span{font-size:13px;font-weight:500}
.rework-facts{display:grid;grid-template-columns:repeat(auto-fit,minmax(120px,1fr));gap:10px 16px;margin:12px 0}
.rework-facts dt{font-size:12px;color:#766553}
.rework-facts dd{margin:4px 0 0;font-weight:650;font-size:14px;overflow-wrap:anywhere}
.rework-detail p{display:grid;grid-template-columns:auto 1fr;gap:10px;margin:9px 0;font-size:14px;line-height:1.5;color:inherit}
.rework-detail p span{white-space:pre-wrap;overflow-wrap:anywhere}
.rework-detail p.rework-handoff-note{display:block;padding:9px;background:#ffeadc;border-radius:6px;color:#a23428;font-weight:600}
.rework-history{margin-top:12px;padding-top:10px;border-top:1px solid #e6d7c4;font-size:13px}
.rework-history summary{cursor:pointer;color:#17634f;font-weight:600;padding:6px 0}
.rework-history ul{padding:0;margin:4px 0 0;list-style:none}
.rework-history li{display:flex;align-items:center;gap:12px;padding:8px 0;border-top:1px solid #eee0d1;flex-wrap:wrap}
.rework-history li div{display:grid;gap:2px;min-width:0}
.rework-history li small{color:#766553;overflow-wrap:anywhere}
.rework-history li a{margin-left:auto;color:#17634f;min-height:36px;display:inline-flex;align-items:center;text-decoration:underline;text-underline-offset:3px}
.task-meta:focus-visible,.task-card :deep(button:focus-visible){outline:2px solid #17634f;outline-offset:-2px}
.empty{text-align:center;color:#52675e;padding:22px 6px;margin:0}
.pagination,.page-controls{display:flex;align-items:center;flex-wrap:wrap;gap:10px}
.pagination{justify-content:space-between;margin-top:14px;padding-top:12px;border-top:1px solid #e0eae4;color:#52675e}
.page-controls span{font-variant-numeric:tabular-nums}
.step,.requirements{margin-top:16px;padding-top:14px;border-top:1px solid #e0eae4}.step h3,.requirements h3{margin:0 0 5px}
/* 从「反馈」筛选进来的详情只显示反馈段，它前面没有别的段落，所以去掉分隔线。 */
.step-lead{margin-top:0;padding-top:0;border-top:0}
.entry,.upload{margin:10px 0}.entry label,.upload{display:flex;flex-direction:column;gap:5px;font-size:14px}
.entry input[type=number]{width:110px}.entry input:not([type=number]){width:min(250px,65vw)}
.history{padding-left:18px}.history li{margin-top:8px}
.history li.voided{color:#8b9a93;text-decoration:line-through}
/* 段落顶部只留两个关键量，其余交给警示块与空态表达。 */
.step p.stat-line{display:flex;flex-wrap:wrap;align-items:baseline;gap:2px 14px;margin:4px 0 6px;font-size:13px;color:#52675e}
.step p.stat-line b{margin-left:3px;font-size:15px;font-weight:650;color:#145745;font-variant-numeric:tabular-nums}
/* 空态不抢戏：一句短的灰字即可，不要和正文同字号。 */
.step p.blank{margin:6px 0 2px;font-size:13px;color:#8a9a92}
/* 质检历史改成卡片：结果用徽章分组，原因单独成行，避免一串「·」挤在一起。 */
.inspect-log{padding-left:0;margin:8px 0 0}
.inspect-log li{list-style:none;margin-top:6px;padding:9px 10px;border:1px solid #dbe6df;border-radius:8px;background:#fbfdfc}
.inspect-log-head{display:flex;flex-wrap:wrap;align-items:center;gap:4px 6px}
.inspect-log-person{margin-right:2px;font-size:13px;font-weight:600;color:#20302a}
.inspect-log-qty{padding:1px 7px;border-radius:999px;font-size:12px;font-weight:600;white-space:nowrap;font-variant-numeric:tabular-nums}
.inspect-log-qty.ok{background:#e3efe8;color:#1c5c46}
.inspect-log-qty.bad{background:#fde8e6;color:#a3342a}
.inspect-log-qty.warn{background:#fdf0db;color:#8a5a13}
.inspect-log-when{margin-left:auto;font-size:12px;color:#7a8d83;white-space:nowrap;font-variant-numeric:tabular-nums}
.step p.inspect-log-reason{margin:6px 0 0;font-size:13px;line-height:1.5;color:#20302a;white-space:pre-wrap;word-break:break-word}
.tag-void,.tag-edited{margin-left:6px;padding:1px 6px;border-radius:5px;background:#f1ecea;color:#8a5348;font-size:12px;text-decoration:none}
.tag-edited{background:#eef2f7;color:#3d5a75}
.row-tools{margin-left:10px;text-decoration:none;display:inline-flex;align-items:center;gap:6px}
/* The action buttons follow the printed look of the sample sheet: a light
   serif face with a thin coloured frame and a matching pale fill. */
.link-button{
  font-family:"FangSong","STFangsong","仿宋","SimSun","宋体",serif;
  font-size:14px;line-height:1.4;letter-spacing:1px;
  color:#145745;background:#eef4f1;border:1px solid #b6d0c5;border-radius:4px;
  padding:3px 11px;cursor:pointer;text-decoration:none;
  transition:background .15s,border-color .15s,color .15s;
}
.link-button:hover:not(:disabled){background:#e2ede7;border-color:#8fb5a6}
.link-button:active:not(:disabled){background:#d8e7e0}
.link-button:focus-visible{outline:2px solid #145745;outline-offset:1px}
.link-button:disabled{opacity:.45;cursor:not-allowed}
.link-button.danger{color:#9b3023;background:#f9eeec;border-color:#e0bcb5}
.link-button.danger:hover:not(:disabled){background:#f4e2de;border-color:#cf9d93}
.link-button.danger:active:not(:disabled){background:#efd8d3}
.replace-label{display:inline-flex!important;flex-direction:row!important;align-items:center;gap:4px}
/* The replace control is a label around a hidden file input, so it needs its
   own hover and keyboard treatment to behave like the sibling button. */
.replace-label:hover{background:#e2ede7;border-color:#8fb5a6}
.replace-label:focus-within{outline:2px solid #145745;outline-offset:1px}
.replace-label:has(input:disabled){opacity:.45;cursor:not-allowed}
.edit-row{display:flex;flex-wrap:wrap;align-items:end;gap:8px;margin:6px 0}
.edit-row label{display:flex;flex-direction:column;gap:4px;font-size:13px}
.edit-row input{width:120px}
.feedback{padding:9px 12px;background:#eaf5ee;border-radius:6px}.feedback.error{background:#faece8;color:#912e22}
.feedback.warn{background:#fff6e6;color:#8a5a12}.feedback.ok{background:#eaf5ee;color:#1f6b45}
.feedback-tag{display:inline-block;margin-right:4px;padding:1px 7px;border-radius:999px;background:#e3efe8;color:#285747;font-size:12px;font-weight:600}
/* 反馈是给人读的段落，不是流水号列表：每条独立成卡，头部放标签与署名，
   正文单独一段。原先内容与「·」分隔符挤在同一行，窄屏上几乎读不出主次。 */
.feedback-list{padding-left:0;margin:8px 0 0}
.feedback-list li.feedback-row{list-style:none;margin-top:8px;padding:10px 12px;
  border:1px solid #dce8e1;border-radius:10px;background:#f7fbf8}
.feedback-head{display:flex;flex-wrap:wrap;align-items:center;gap:4px 8px}
.feedback-head .feedback-tag{margin-right:0}
.feedback-target{font-size:12px;color:#285747}
.feedback-when{margin-left:auto;font-size:12px;color:#7a8d83;font-variant-numeric:tabular-nums;white-space:nowrap}
.feedback-body{margin:6px 0 0;font-size:14px;line-height:1.55;color:#20302a;
  white-space:pre-wrap;word-break:break-word}
/* 分工行放进卡片后，「修改」「作废」自然落到右侧，不再被文字挤到下一行。 */
.assign-list{padding-left:0;margin:6px 0 0}
.assign-list li{display:flex;flex-wrap:wrap;align-items:center;gap:4px 8px;
  list-style:none;margin-top:6px;padding:8px 10px;
  border:1px solid #e3ebe6;border-radius:8px;background:#fbfdfc}
.assign-list .row-tools{margin-left:auto}
.assign-list li.voided{background:#fafbfa}
.assign-list .assign-name{font-size:14px;font-weight:500;color:#20302a}
.assign-list .assign-name em{margin-left:8px;font-style:normal;font-weight:600;color:#145745;
  font-variant-numeric:tabular-nums}
.assign-list .assign-meta{flex-basis:100%;font-size:12px;color:#7a8d83;
  font-variant-numeric:tabular-nums}
.assign-list .link-button{padding:2px 10px;font-size:12px;line-height:1.6}
/* 反馈正文是长文本，输入框要独占一行，否则占位文案会被提交按钮压掉。 */
.entry label.feedback-input{flex:1 1 100%}
.entry label.feedback-input textarea{width:100%;min-height:76px}
.feedback-section-heading{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.feedback-section-heading h3{margin:0 0 4px}
.feedback-section-actions,.feedback-form-actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.feedback-section-actions button,.feedback-form-actions button{min-height:44px;padding:8px 13px;border-radius:7px;font-size:14px}
.feedback-open-button{background:#006b59;color:#fff;font-weight:650;border:0}
.feedback-form{margin:14px 0 0;padding-top:14px;border-top:1px solid #dfe9e3}
.feedback-form-actions{flex:1 1 100%;justify-content:flex-end}
.capture-label{color:#17634f}
/* 统一的上传面板：一块区域，下方并排「上传图片」「拍照上传」两个选项。
   照片的区域归属不变，只是把两个入口收进同一块，避免两列原生控件占满屏宽。 */
.upload-panel{margin:8px 0 0;padding:8px;border:1px solid #dce8e1;border-radius:8px;background:#f7fbf8}
.upload-panel-hint{font-size:12px;color:#6d8075}
.upload-actions{display:grid;grid-template-columns:repeat(2,minmax(0,140px));gap:6px}
/* The panel sits inside a .entry form, whose generic label rule stacks a label
   into a column. These rules are scoped one level deeper so the option keeps its
    single row shape and matches the compact action controls. */
.upload-actions .upload-option{display:flex;flex-direction:row;align-items:center;justify-content:center;gap:6px;min-height:36px;padding:5px 8px;border:1px solid #b6d0c5;border-radius:6px;background:#fff;color:#145745;font-size:13px;font-weight:500;line-height:1.2;white-space:nowrap;cursor:pointer;transition:background .15s,border-color .15s}
/* The file inputs stay in the DOM so the label opens the picker, but the generic
   .entry input rule gave them a 250px width that pushed the page sideways. */
.upload-actions input[type=file]{display:none}
.upload-actions .upload-option svg{flex:none}
.upload-actions .upload-option:hover{background:#eef4f1;border-color:#8fb5a6}
.upload-actions .upload-option:active{background:#e2ede7}
.upload-actions .upload-option:focus-within{outline:2px solid #145745;outline-offset:1px}
.upload-actions .upload-option.capture{background:#eef4f1;border-color:#a9c8ba}
.upload-actions .upload-option.capture:hover{background:#e2ede7}
.upload-actions .upload-option:has(input:disabled),.upload-actions .upload-option.busy{opacity:.5;cursor:not-allowed;pointer-events:none}
.upload-panel-status{margin:8px 0 0;font-size:12px;color:#52675e}
.upload-file-list{margin:8px 0 0;padding-left:18px;font-size:12px;color:#52675e}
.upload-file-list li{overflow-wrap:anywhere}
.upload-complete{margin-top:8px;min-height:36px;padding:5px 12px;font-size:14px;font-weight:600;border-radius:6px}
.plating-guidance{margin:10px 0 0;padding:8px 12px;border-radius:7px;background:#fff4df;color:#743b09;line-height:1.4;display:grid;grid-template-columns:minmax(0,1fr) auto;align-items:center;gap:4px 12px}
.guidance-copy{min-width:0}
.plating-guidance strong,.plating-guidance .guidance-copy span{display:block}
.plating-guidance strong{font-size:14px}
.plating-guidance .guidance-copy span{font-size:12px;margin-top:2px}
.plating-guidance details{grid-column:1/-1;border-top:1px solid #ead9ba}
.plating-guidance summary{cursor:pointer;min-height:28px;padding:5px 0 2px;font-size:12px;font-weight:600}
.plating-guidance details div{margin:4px 0 8px}
.plating-guidance details button{padding:5px 10px;font-size:13px;min-height:34px}
.guidance-actions{display:flex;align-items:center;gap:6px;flex-wrap:wrap;justify-content:flex-end}
.guidance-actions button{flex:none;min-height:34px;padding:5px 10px;font-size:12px;white-space:nowrap}
.guidance-actions .quiet{background:#fffaf0;color:#743b09;border:1px solid #e6d2af}
.assignment-prompt{display:flex;align-items:center;flex-wrap:wrap;gap:4px 10px;margin:6px 0;padding:5px 9px;border-left:3px solid #d9aa62;border-radius:4px;background:#fff4df;color:#743b09;font-size:13px;line-height:1.4}
.assignment-actions{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.assignment-actions button{min-height:36px;padding:5px 12px;border-radius:6px;font-size:14px;font-weight:600;line-height:1.4;white-space:nowrap}
.assignment-actions .quiet{border:1px solid #c5dbd0}
@media(max-width:520px){
  .plating-guidance{grid-template-columns:minmax(0,1fr)}
  .guidance-actions{justify-content:flex-start}
  .assignment-entry label:first-child{flex:1 1 100%}
  .assignment-entry label:first-child input{width:100%}
}
.progress-records{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:8px;margin-top:8px;align-items:start}
.progress-node{min-width:0;padding:10px;border:1px solid #e0eae4;border-radius:8px;background:#fbfdfc}
.progress-node h4{margin:0 0 6px;font-size:14px;font-weight:600;display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.progress-node h4 .feedback{padding:2px 8px;font-size:12px}
.photo-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(0,96px));justify-content:start;gap:8px;padding:0;margin:6px 0 0;list-style:none}
.photo-grid > li{margin:0}
.photo-item{display:flex;flex-direction:column;gap:3px;min-width:0}
.photo-frame{display:block;width:100%;aspect-ratio:1;padding:0;overflow:hidden;border:1px solid #dbe6df;border-radius:6px;background:#eef3ef;cursor:zoom-in}
.photo-frame img{width:100%;height:100%;object-fit:contain;display:block}
.photo-placeholder{display:flex;align-items:center;justify-content:center;width:100%;height:100%;padding:8px;color:#6c7f75;font-size:12px;text-align:center;box-sizing:border-box}
.photo-item small{font-size:11px;line-height:1.35;color:#52675e;overflow-wrap:anywhere}
.photo-time{color:#6b8075!important}
.photo-tools{display:flex;gap:4px;align-items:center}
.photo-tools .link-button{display:inline-flex;align-items:center;justify-content:center;flex:1;min-height:28px;padding:3px 5px;border-radius:5px;font-family:inherit;font-size:12px;font-weight:500;letter-spacing:0;white-space:nowrap}
.photo-tools .replace-label:has(input:disabled){opacity:.45}
.photo-tools .link-button:focus-visible,.photo-frame:focus-visible{outline:2px solid #145745;outline-offset:2px}
.step[data-step="INSPECT"] .step-hint,.step[data-step="REPORT"] .step-hint{font-size:13px;line-height:1.5}
.step p.inspection-legacy-note,.step p.report-legacy-note{margin:6px 0;padding:6px 9px;border-left:3px solid #d9aa62;border-radius:4px;background:#fff4df;color:#743b09;font-size:12px;line-height:1.5}
.step p.report-total{display:flex;align-items:baseline;gap:5px;margin:8px 0;padding:8px 10px;border-radius:6px;background:#e8f3ed;color:#145745;font-size:13px}
.report-total strong{font-size:21px;font-variant-numeric:tabular-nums}
.report-people,.report-history{list-style:none;padding:0;margin:8px 0}
.report-people > li,.report-history > li{display:flex;align-items:center;gap:5px 8px;flex-wrap:wrap;margin:0;padding:7px 9px;border-bottom:1px solid #dfe9e3;font-size:13px}
.report-people li>strong{min-width:80px;flex:1;color:#20302a;overflow-wrap:anywhere}
.report-person-note{font-size:12px;color:#52675e}
.report-history > li{display:block;border:1px solid #dbe6df;border-radius:8px;background:#fbfdfc;margin-top:6px}
.report-history-head{display:flex;flex-wrap:wrap;align-items:center;gap:5px 8px;color:#145745}
.report-photos{margin-top:8px}
.report-photos h4{margin:0;font-size:13px;font-weight:600;color:#52675e}
.inspection-entry button[type=submit],.report-entry button[type=submit]{min-height:36px;padding:5px 12px;border-radius:6px;font-size:14px;font-weight:600;line-height:1.4}

.entry .file-label{display:flex;flex-direction:column;gap:5px;font-size:14px}
.entry .file-label input[type=file]{width:min(320px,80vw)}
:global(body:has(dialog.coloring-detail[open])){overflow:hidden}
/* 详情打开时把列表藏起来；弹层（照片放大）本身不能被藏，它盖在详情上面。 */
.coloring-page:has(.coloring-detail[open]) > :not(.coloring-detail):not(dialog){visibility:hidden}
.coloring-detail{position:fixed;inset:0;width:100%;height:100%;max-width:none;max-height:none;margin:0;padding:0;border:0;background:#f4f8f6;color:#182f29;overflow:hidden}
.coloring-detail[open]{display:grid;grid-template-rows:auto minmax(0,1fr)}
.coloring-detail::backdrop{background:#f4f8f6}
.detail-bar{background:#fff;border-bottom:1px solid #dfe9e3}
.detail-bar-inner,.detail-body{width:min(100%,1120px);margin:0 auto;padding-inline:clamp(16px,4vw,36px)}
.detail-bar-inner{display:flex;align-items:center;gap:16px;padding-block:10px}
.detail-bar-label{color:#52675e;font-size:14px}
.back-button{min-height:44px;flex:none}
.detail-content{overflow:auto;overscroll-behavior:contain}
.detail-body{padding-block:22px 48px;overflow-wrap:anywhere}
.detail-message{position:sticky;top:0;z-index:3;padding:8px 10px;border-radius:6px;background:#e4f3eb;box-shadow:0 1px 4px #173d3220}
.detail-message.error{background:#fff0ed}
.detail-identity h2{font-size:clamp(22px,4vw,28px);margin:0 0 7px}
.detail-ident-row{display:flex;align-items:flex-start;gap:14px}
.detail-ident-row>div:first-child{min-width:0}
.detail-identity p,.detail-loading{margin:0;color:#52675e}
.detail-loading{margin-top:18px}
.detail-body .step,.detail-body .requirements{margin-top:16px;padding:clamp(14px,2vw,22px);border:1px solid #dfe9e3;border-radius:10px;background:#fff}
.detail-body .step{scroll-margin-top:52px}
.work-summary{margin-top:16px;padding:clamp(12px,2vw,20px);background:#fff;border:1px solid #c8ddd3;border-radius:12px}
.work-summary-heading{display:flex;align-items:center;justify-content:space-between;gap:12px}
.work-summary-heading strong{display:block;color:#124b3d;font-size:18px}
.work-summary-heading p{margin:4px 0 0;color:#52675e;font-size:13px;line-height:1.5}
.summary-action{flex:none;padding:8px 12px;min-height:44px;border:0;border-radius:7px;background:#006b59;color:white;font-weight:650;font-size:14px;white-space:nowrap}
.work-summary-counts{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:1px;margin:14px 0;background:#dfe9e3;border:1px solid #dfe9e3;border-radius:8px;overflow:hidden}
.work-summary-counts div{display:grid;gap:3px;padding:9px 5px;background:#f7faf8;text-align:center;min-width:0}
.work-summary-counts span{font-size:12px;color:#52675e}
.work-summary-counts strong{font-size:clamp(15px,3.6vw,21px);color:#184b3d;font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
.work-steps{display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:0;padding-block:2px}
.work-step{position:relative;display:grid;justify-items:center;align-content:center;gap:3px;padding:5px 2px 7px;min-height:40px;border:0;border-bottom:3px solid #dce5e0;border-radius:0;background:transparent;color:#64766b;text-align:center;font-size:13px;line-height:1.2}
.work-step-name{display:flex;align-items:center;justify-content:center;gap:4px;font-weight:600;white-space:nowrap}
.step-marker{display:inline-grid;place-items:center;width:17px;height:17px;border-radius:50%;background:#e8eeeb;color:#64766b;font-size:10px;flex:none}
.work-step small{font-size:10px;font-weight:400;white-space:nowrap}
.work-step.complete{color:#23634c;border-color:#9bcab4}
.work-step.complete .step-marker{background:#dceee3;color:#23634c}
.work-step.pendingReceipt{color:#8a5a13;border-color:#d9aa62}
.work-step.pendingReceipt .step-marker{background:#f6e6c9;color:#8a5a13}
.work-step.current{background:#e7f3ed;color:#006b59;border-color:#006b59;border-radius:6px 6px 0 0}
.work-step.current .step-marker{background:#006b59;color:#fff}
.work-step:hover:not(:disabled){background:#edf4f0}
.work-step:focus-visible{outline:2px solid #006b59;outline-offset:-2px}
@media(max-width:420px){.step-marker{display:none}.work-step-name{white-space:normal}}
.step-heading{display:flex;align-items:center;justify-content:space-between;gap:10px}
.step-heading h3{margin:0}
.step-toggle{min-height:32px;padding:4px 10px;border:0;border-radius:6px;background:#edf4f0;color:#23634c;font-size:13px;flex:none}
.report-result{padding:12px 14px;margin:9px 0;background:#e8f6ed;border:1px solid #badac8;border-radius:8px;color:#15533e;line-height:1.5}
.report-result strong{font-size:16px}
.report-result p{margin:4px 0 0;color:#245b46;font-size:14px}
@media(min-width:620px){.task-meta{padding:7px 8px 8px;min-height:54px}.task-serial{font-size:16px}.task-facts{font-size:12px}}
@media(min-width:901px){.intake-row{max-width:600px}}
@media(max-width:900px){
  .task-card-grid{grid-template-columns:minmax(0,1fr);gap:0;background:#fff;padding-inline:10px;border:1px solid var(--line);border-radius:8px}
  .task-card{display:grid;grid-template-columns:60px minmax(0,1fr) auto;align-items:center;gap:9px;padding:8px 0;min-height:64px;border:0;border-radius:0}
  .task-card + .task-card{border-top:1px solid var(--line)}
  .task-card :deep(.art-tile){box-sizing:border-box;width:60px;height:60px;border:1px solid var(--line);border-radius:7px;background:white}
  .task-card :deep(.art-tile > button){padding:1px;border-radius:7px}
  .task-meta{min-width:0;min-height:60px;justify-content:center;gap:2px;padding:0;line-height:1.4;color:#173b35}
  .task-identity,.task-facts{display:flex;align-items:center;flex-wrap:wrap;gap:2px 6px}
  .task-serial{font-size:18px;line-height:24px}
  .task-state{font-size:12px;padding:1px 5px;border-radius:4px;background:#dcf6ea;color:#006345}
  .task-card[data-status="REWORK"] .task-state{background:#ffebe9;color:#b42318}
  .task-card[data-status="DONE"] .task-state,.task-card[data-kind="DESIGN"] .task-state{background:#eceef0;color:#535c65}
  .task-facts,.task-order{font-size:13px;line-height:1.4;color:#4f6662;overflow-wrap:anywhere}
  .task-facts{justify-content:flex-start;column-gap:12px}
  .task-quantity{font-weight:600;color:#163d37}
  .task-counts,.task-waiting{font-size:12px}
  .task-action{min-width:60px;min-height:44px;padding:0 7px;background:var(--green);color:#fff;font-weight:600;font-size:14px;border-radius:6px}
  .task-action:active{background:#104d42}
}
/* 手机上把标题和筛选分成固定两行：细分后的条数文案变长，
   不给它把某一颗按钮挤到下一行的机会，也不会来回跳动。 */
@media(max-width:520px){
  .detail-bar-inner{gap:10px}
  .detail-body{padding-block:16px 32px}
  .list-heading{row-gap:8px}
  .work-summary-heading{gap:8px}
  .work-summary-heading strong{font-size:16px}
  .work-summary-counts span{font-size:11px}
  .work-step{font-size:12px}
  .work-step small{font-size:10px}
  .rework-reminder{padding:10px;gap:8px}
  .rework-reminder button{padding-inline:8px;font-size:13px}
  .rework-detail{padding:12px}
  .rework-facts{grid-template-columns:repeat(2,minmax(0,1fr))}
}
</style>
