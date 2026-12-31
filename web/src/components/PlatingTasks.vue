<script setup>
import { computed, onBeforeUnmount, onMounted, ref, shallowReactive } from 'vue'
import DateRangeFilter from './DateRangeFilter.vue'
import DateRangeSummary from './DateRangeSummary.vue'
import ScanSearchField from './ScanSearchField.vue'
import { api } from '../api'
import { stageHandoffBase, stageHandoffEnabled } from '../feature-flags'
import { readQrPayload } from '../mould-intake'
import { platingScanFromQr } from '../plating-scan'
import { outboundBatchMeta } from '../plating-sources'
import { unassignedReceiptHint } from '../plating-records'
import StageHandoffButtons from './StageHandoffButtons.vue'
import StageHandoffWorkbench from './StageHandoffWorkbench.vue'
import PlatingArtwork from './PlatingArtwork.vue'
import PlatingFocus from './PlatingFocus.vue'
import {focusGalleryRow} from '../order-gallery'

const props = defineProps({
  stages: { type:Array, default:() => [] },
  stage: { type:String, default:'ALL' },
  initialSearch: { type:String, default:'' },
  canReceive: Boolean,
  canManage: Boolean,
  canViewHandoffs: Boolean,
  canViewArtwork: Boolean,
  busy: Boolean,
  busyReason: String
})
const emit = defineEmits(['action', 'searched', 'scan', 'preview'])
const thumbnails = shallowReactive(new Map())
const singleMode = ref(false), focusKey=ref('')
const draft = ref(props.initialSearch), search = ref(props.initialSearch), category = ref('')
const page = ref(1), pageSize = ref(10), sections = ref([])
const handoffRows = ref([]), handoffTotal = ref(0), handoffError = ref('')
const loading = ref(false), error = ref(''), scanning = ref(false), scanError = ref('')
const scanColor = ref('')
const dateRange = ref(emptyDates())
const dateLabels = {
  RETURN: ['外发日期','外发'],
  INSPECTION: ['回厂日期','回厂'],
  HANDOFF: ['交接相关日期','交接']
}
const dateLabel = computed(() => dateLabels[category.value] || ['待办日期','待办'])
function emptyDates() { return { dateFrom:'', dateTo:'' } }
const stageNames = { BEFORE:'电镀前', AFTER:'电镀后' }
const platingCodes = { BEFORE:'FORGEFLOW-N008', AFTER:'FORGEFLOW-N009' }
const categories = [['RETURN','待回货'], ['INSPECTION','待质检'], ['HANDOFF','待交接']]
const visibleCategories = computed(() => categories.filter(([key]) => props.canManage || key !== 'INSPECTION'))
const format = new Intl.NumberFormat('zh-CN')
let requestId = 0, scanId = 0

const filteredSections = computed(() => sections.value.filter(({ lane }) => !category.value
  || lane === category.value || category.value === 'INSPECTION' && lane === 'REPLATE'))
const showHandoffs = computed(() => !category.value || category.value === 'HANDOFF')
const pages = computed(() => Math.max(1, showHandoffs.value ? Math.ceil(handoffTotal.value / pageSize.value) : 1,
  ...filteredSections.value.map(section => Math.ceil(section.total / pageSize.value))))
const orders = computed(() => {
  const groups = new Map()
  for (const { stageKey, lane, rows } of filteredSections.value) {
    for (const row of rows) {
      const lines = lane === 'SEND' ? [row] : row.lines || []
      for (const line of lines) {
        if (scanColor.value && line.platingColor !== scanColor.value) continue
        const task = describeTask(lane, row, line)
        if (task) addTask(groups, stageKey, row, line, task)
      }
      if (lane !== 'RETURN') continue
      for (const replate of row.replateDispatches || []) {
        if (!(replate.pendingQuantity > 0) || scanColor.value && replate.platingColor !== scanColor.value) continue
        const line = lines.find(line => line.dispatchLineId === replate.dispatchLineId)
        addTask(groups, stageKey, row, { ...line, ...replate }, {
          key:'replate-' + replate.replateDispatchId,
          status:quantityText(replate.pendingQuantity) + '返镀待回',
          action:'replateReturn', label:'登记返镀回货', target:{ ...row, ...replate }
        })
      }
    }
  }
  for (const handoff of showHandoffs.value ? handoffRows.value : []) {
    const serial = handoff.serialNo == null ? '' : String(handoff.serialNo)
    const key = serial || 'order-' + handoff.workorderId
    if (!groups.has(key)) groups.set(key, { key, title:serial || handoff.orderNo || String(handoff.workorderId),
      order:handoff.orderNo !== serial ? handoff.orderNo : '', tasks:[] })
    groups.get(key).handoff = handoff
  }
  return Array.from(groups.values())
})
const focusOrders = computed(() => props.canViewArtwork ? orders.value.filter(order => order.serialNo && order.tasks.length) : [])
const showFocus = computed(() => singleMode.value && focusOrders.value.length > 0)
// Keep every task selectable, but don't prefetch inaccessible artwork in the gallery.
const galleryOrders = computed(() => focusOrders.value.filter(order => !thumbnails.get(order.key)?.blocked))

function quantityText(value) { return format.format(Number(value) || 0) + ' 件' }

function describeTask(lane, row, line) {
  const target = { ...row, lines:[line] }
  if (lane === 'SEND') return {
    key:'send-' + line.stageId, status:quantityText(line.quantity) + '待外发',
    action:'dispatch', label:'登记外发', target:line
  }
  if (lane === 'RETURN' && line.pendingReturnQuantity > 0) return {
    key:'return-' + line.dispatchLineId, status:quantityText(line.pendingReturnQuantity) + '待回货',
    action:'return', label:'登记回货', target
  }
  if (lane === 'INSPECTION' && line.pendingInspectionQuantity > 0) return {
    key:'inspect-' + line.returnLineId, status:quantityText(line.pendingInspectionQuantity) + '待质检',
    context:line.quantity != null ? '回货 ' + quantityText(line.quantity) : '',
    action:props.canManage ? 'inspect' : '', label:'登记质检', target
  }
  if (lane === 'REPLATE' && line.replateToDispatchQuantity > 0) return {
    key:'replate-ready-' + line.returnLineId, status:quantityText(line.replateToDispatchQuantity) + '不合格待返镀',
    action:props.canManage ? 'replateDispatch' : '', label:'安排返镀', target:{ ...row, ...line }
  }
  if (lane !== 'HANDOFF') return null
  const nextStage = line.nextStageName || row.nextStageName
  if (row.rowType === 'READY' && line.qualifiedUnhandedQuantity > 0) {
    const eligible = nextStage && !line.routeIssue
    return {
      key:'ready-' + line.inspectionId,
      status:quantityText(line.qualifiedUnhandedQuantity) + (eligible ? '待交接' : '待确认路线'),
      context:eligible ? nextStage : line.routeIssue,
      action:eligible ? 'handoff' : props.canManage && line.routeCandidates?.length ? 'routeConfirmation' : '',
      label:eligible ? '发起交接' : '确认下一工序', target:eligible ? target : line
    }
  }
  if (row.rowType === 'READY' || line.receivedQuantity != null || line.receivedAt) return null
  const destination = nextStage === '上色过程' ? '上色' : nextStage
  return {
    key:'handoff-' + line.handoffLineId,
    status:quantityText(line.quantity) + (destination ? '待' + destination + '签收' : '待接收方签收'),
    context:row.nextReceiverName ? '指定签收人 ' + row.nextReceiverName : row.nextReceiverId || row.adminOverride ? '' : unassignedReceiptHint,
    action:props.canReceive && row.canReceive ? 'confirm' : '', label:'确认接收实数', target
  }
}

function addTask(groups, stageKey, row, line, task) {
  const serial = line.serialNo == null ? '' : String(line.serialNo)
  const order = line.orderNo || line.designNo || ''
  const key = serial || (line.workorderId && 'order-' + line.workorderId) || order || stageKey + '-' + row.dispatchId
  if (!groups.has(key)) groups.set(key, { key, serialNo:serial, orderNo:order, title:serial || order || row.dispatchNo || '电镀批次', order:order !== serial ? order : '', tasks:[] })
  const batch = line.handoffLineId ? 'H-' + line.handoffLineId
    : line.replateDispatchId ? 'RPD-' + line.replateDispatchId
      : line.returnLineId ? 'R-' + line.returnLineId : line.sourceBatch || row.dispatchNo
  const outbound = outboundBatchMeta(
    line.outboundBatchNo ?? row.outboundBatchNo ?? line.batchNo ?? row.batchNo,
    line.dispatchNo || row.dispatchNo,
    line.isRemake ?? row.isRemake
  )
  const meta = [stageNames[stageKey], outbound, batch, line.platingColor, line.supplierName || row.supplierName].filter(Boolean)
  groups.get(key).tasks.push({ ...task, stageKey, meta:meta.join(' · '), batch, outbound,
    color:line.platingColor || line.platingRequirements, supplier:line.supplierName || row.supplierName })
}

async function loadHandoffs(query) {
  if (!stageHandoffEnabled || !props.canViewHandoffs) return { rows:[], total:0, error:'' }
  const keys = props.stages.map(([key]) => key).filter(key => key in platingCodes && (props.stage === 'ALL' || key === props.stage))
  const results = await Promise.allSettled(keys.map(stageKey => api(`${stageHandoffBase}/plating-orders`, { query:{ ...query, stageKey } })))
  const orders = new Map()
  let total = 0, error = ''
  for (const [index,result] of results.entries()) {
    if (result.status === 'rejected') {
      if (result.reason.code !== 403) error = result.reason.message
      continue
    }
    const data = result.value?.data
    if (!Array.isArray(data?.rows)) continue
    total = Math.max(total, Number(data.total) || 0)
    for (const row of data.rows) {
      const id = String(row.workorderId)
      if (!row.enabled || !/^[1-9]\d*$/.test(id)) continue
      if (!orders.has(id)) orders.set(id, { ...row, workshopCodes:[], hasSignedDeliveries:false })
      const entry = orders.get(id)
      entry.workshopCodes.push(platingCodes[keys[index]])
      entry.hasSignedDeliveries ||= row.hasSignedDeliveries === true || Number(row.correctionPendingCount) > 0
    }
  }
  return { rows:[...orders.values()], total, error }
}

async function load(nextPage = 1) {
  const id = ++requestId
  loading.value = true
  error.value = ''
  handoffError.value = ''
  try {
    const query = { search:search.value, stageKey:props.stage, pageNum:nextPage, pageSize:pageSize.value, ...dateRange.value }
    const [tasks,handoffs] = await Promise.allSettled([
      api('/mes/plating/tasks', { query }),
      loadHandoffs(query)
    ])
    if (id !== requestId) return
    const scoped = handoffs.status === 'fulfilled' ? handoffs.value : null
    handoffRows.value = scoped?.rows || []
    handoffTotal.value = scoped?.total || 0
    handoffError.value = scoped?.error || (handoffs.status === 'rejected' ? handoffs.reason.message : '')
    if (tasks.status === 'rejected') throw tasks.reason
    const { data } = tasks.value
    if (!Array.isArray(data?.sections)) throw new Error('待办数据读取失败，请重试。')
    sections.value = data.sections
    page.value = Number(data.pageNum) || nextPage
    pageSize.value = Number(data.pageSize) || pageSize.value
    if (page.value > pages.value) await load(pages.value)
  } catch (failure) {
    if (id === requestId) {
      sections.value = []
      page.value = nextPage
      error.value = failure.message || '待办读取失败，请重试。'
    }
  } finally {
    if (id === requestId) loading.value = false
  }
}

function find(color = '') {
  search.value = draft.value.trim()
  scanColor.value = color
  sections.value = []
  handoffRows.value = []
  emit('searched', search.value)
  return load()
}

function setDates(range) {
  dateRange.value = range
  submitSearch()
}

async function scanPhoto(file) {
  const id = ++scanId
  scanning.value = true
  scanError.value = ''
  try {
    const fields = platingScanFromQr(await readQrPayload(file), 'HANDOFF')
    if (id !== scanId) return
    if (!fields) throw new Error('未读到批次二维码，请重新拍摄或手输批次号。')
    if ((fields.stageKey && fields.stageKey !== props.stage) || (fields.lane && fields.lane !== 'HANDOFF')) {
      emit('scan', fields)
      return
    }
    draft.value = fields.batch
    dateRange.value = emptyDates()
    await find(fields.color)
  } catch (failure) {
    if (id === scanId) scanError.value = failure.message || '无法读取二维码图片。'
  } finally {
    if (id === scanId) scanning.value = false
  }
}

function submitSearch() {
  scanId++
  scanning.value = false
  scanError.value = ''
  void find()
}

function changeCategory(value) {
  category.value = category.value === value ? '' : value
  if (page.value !== 1) void load()
}

function findSerial(serial) {
  dateRange.value = emptyDates()
  draft.value = serial
  submitSearch()
}

function selectGalleryOrder(source){focusKey.value=source.key}
function finishGalleryOrder(source){
  if(!focusOrders.value.some(order=>order.key===source.key)){
    singleMode.value=false;focusKey.value='';error.value='刚查看的批次状态已变化，请刷新后重新选择。';return
  }
  selectGalleryOrder(source)
  if(!showFocus.value)focusGalleryRow(document.querySelector('.task-order'),source.key)
}
defineExpose({ refresh:() => load(page.value), findSerial, focusOrders:galleryOrders, selectGalleryOrder, finishGalleryOrder })
onMounted(() => { void load() })
onBeforeUnmount(() => { requestId++; scanId++ })
</script>

<template>
  <section class="task-workspace" aria-labelledby="plating-task-heading">
    <div class="plating-task-controls">
      <h2 id="plating-task-heading">我的待办</h2>
      <div v-if="stage !== 'ALL'" class="task-tools" role="group" aria-label="待办类型">
        <button v-for="[value,label] in visibleCategories" :key="value"
          type="button" :aria-pressed="category === value" @click="changeCategory(value)">{{ label }}</button>
      </div>
      <button v-if="singleMode || focusOrders.length" type="button" class="plm-toggle" @click="singleMode=!singleMode">
        {{ singleMode ? '返回列表' : '单笔查看' }}
      </button>
    </div>
    <form class="task-search" @submit.prevent="submitSearch">
      <ScanSearchField :disabled="scanning" camera-label="待办批次二维码相机" album-label="待办批次二维码" @select="scanPhoto">
        <input v-model="draft" type="search" aria-label="搜索电镀待办" placeholder="搜索流水号、订单号或批次"
          maxlength="120" autocomplete="off">
      </ScanSearchField>
      <DateRangeFilter :model-value="dateRange" :label="dateLabel[0]" @update:model-value="setDates" />
      <button class="task-primary" type="submit">查找</button>
      <small v-if="scanning" class="action-reason action-reason--row" role="status">正在读取二维码，请稍候再选图。</small>
    </form>
    <div v-if="dateRange.dateFrom" class="task-date-summary">
      <DateRangeSummary :model-value="dateRange" :label="dateLabel[1]" @clear="setDates(emptyDates())" />
    </div>
    <p v-if="scanError" class="task-error" role="alert">{{ scanError }}</p>
    <p v-if="handoffError" class="task-error" role="alert">{{ handoffError }} <button type="button" @click="load(page)">重试读取交接记录</button></p>
    <p v-if="error" class="task-error" role="alert">{{ error }} <button type="button" @click="load(page)">重试</button></p>
    <p v-else-if="loading && !orders.length" class="task-empty" role="status">正在读取电镀待办…</p>
    <p v-else-if="!scanning && !orders.length" class="task-empty" role="status">
      {{ scanColor ? '没有找到该批次与颜色的待办。' : search || dateRange.dateFrom ? '没有符合当前查询条件的待办。' : '当前没有待办。' }}
    </p>
    <PlatingFocus v-if="showFocus" v-model:current-key="focusKey" :visible="focusOrders" :pages="pages" :thumbnails="thumbnails"
      @preview="emit('preview',$event)" v-slot="{current}">
      <div class="plm-title" aria-live="polite"><strong>{{ current.title }}</strong></div>
      <div v-for="task in current.tasks" :key="task.stageKey + task.key" class="plm-batch-task">
        <div class="plm-title"><b>{{ task.color || '电镀色待核对' }}</b></div>
        <dl>
          <template v-if="task.batch"><dt>批次</dt><dd>{{ task.batch }}</dd></template>
          <template v-if="task.outbound"><dt>外发</dt><dd>{{ task.outbound }}</dd></template>
          <template v-if="task.supplier"><dt>电镀厂</dt><dd>{{ task.supplier }}</dd></template>
          <dt>{{ stageNames[task.stageKey] }}</dt><dd>本批 {{ task.status }}</dd>
        </dl>
        <p v-if="task.context" :class="{'plm-attention':!task.action}">{{ task.context }}</p>
        <button v-if="task.action" class="plm-start" :aria-label="'本批'+task.label" :disabled="busy || loading"
          @click="emit('action',task)">{{ task.label }}</button>
        <small v-if="task.action && (busy || loading)" class="action-reason" role="status">{{ busyReason || '正在读取电镀待办，请稍候。' }}</small>
      </div>
    </PlatingFocus>
    <ol v-if="orders.length" v-show="!showFocus" class="task-orders" :aria-busy="loading">
      <li v-for="order in orders" :key="order.key" class="task-order" :data-gallery-order="order.key">
        <header>
          <PlatingArtwork v-if="canViewArtwork && order.serialNo" :row="order" standard compact
            @preview="emit('preview',order)" @thumbnail="art=>art===null?thumbnails.delete(order.key):thumbnails.set(order.key,art)"/>
          <h3>{{ order.title }}</h3><span v-if="order.order">{{ order.order }}</span>
        </header>
        <StageHandoffWorkbench v-if="order.handoff" :key="order.handoff.workorderId" :order-id="order.handoff.workorderId"
          :workshop-codes="order.handoff.workshopCodes" :summary="order.handoff" @changed="load(page)"
          v-slot="{enabled,canShow,actionCount,visibleStages,open,revealSigned}">
          <div v-for="phase in enabled ? visibleStages : []" v-show="canShow(phase,'receive') || canShow(phase,'makeup')"
            :key="phase.stageId" class="task-stage-heading">
            <strong>{{ phase.workshopName }}</strong>
            <StageHandoffButtons :stage-name="phase.workshopName" :can-receive="canShow(phase, 'receive')"
              :can-makeup="canShow(phase, 'makeup')" :count="actionCount(phase)" :disabled="busy || loading"
              :disabled-reason="busyReason"
              @receive="open('receive',phase.stageId)" @makeup="open('makeup',phase.stageId)" />
            <p v-if="phase.exceptionPendingCount > 0" class="task-stage-notice">异常收货待上游审批。</p>
          </div>
          <button v-if="enabled && order.handoff.hasSignedDeliveries" type="button" class="task-signed" @click="revealSigned">查看已签收交接记录</button>
        </StageHandoffWorkbench>
        <ul v-if="order.tasks.length">
          <li v-for="task in order.tasks" :key="task.stageKey + task.key" class="task-row">
            <div class="task-description">
              <strong>{{ task.status }}</strong>
              <p v-if="task.context">{{ task.context }}</p>
              <small>{{ task.meta }}</small>
              <small v-if="task.action && (busy || loading)" class="action-reason" role="status">{{ busyReason || '正在读取电镀待办，请稍候。' }}</small>
            </div>
            <button v-if="task.action" type="button" class="task-primary" :disabled="busy || loading"
              @click="emit('action',task)">{{ task.label }}</button>
          </li>
        </ul>
        <small v-if="!canViewArtwork" class="art-note action-reason">无图稿查看权限，请联系主管核对授权。</small>
        <small v-else-if="order.tasks.length&&!order.serialNo" class="art-note action-reason">缺少流水号，请开单员核对后再查图稿。</small>
        <small v-else-if="thumbnails.get(order.key)?.reason" class="art-note action-reason" role="status">{{thumbnails.get(order.key).reason}}</small>
      </li>
    </ol>
    <nav v-if="pages > 1" class="task-pagination" aria-label="我的待办分页">
      <button type="button" :disabled="loading || page <= 1" @click="load(page - 1)">上一页</button>
      <span>{{ page }} / {{ pages }}</span>
      <button type="button" :disabled="loading || page >= pages" @click="load(page + 1)">下一页</button>
      <small v-if="loading || page <= 1 || page >= pages" class="action-reason action-reason--row" role="status">
        {{ loading ? '正在读取待办，请稍候再翻页。' : page <= 1 ? '已是第一页，可点下一页。' : '已是最后一页，可点上一页。' }}
      </small>
    </nav>
  </section>
</template>

<style scoped>
.task-workspace { display:grid; gap:10px; color:#173c32; }
.task-workspace h2 { margin:2px 0 0; font-size:19px; line-height:1.3; }
.task-search { display:grid; grid-template-columns:minmax(0,1fr) auto auto; align-items:center; gap:8px; }
.task-search > .action-reason { grid-column:1/-1; }
.task-date-summary { grid-column:1/-1; }
.task-search input {
  width:100%; min-width:0; min-height:44px; padding-block:8px; padding-inline-start:11px; border:1px solid #c7d7ce;
  border-radius:8px; background:#fff; color:inherit; font:inherit; font-size:16px;
}
@media(max-width:540px) {
  .task-search { gap:6px; }
  .task-search input { padding-inline-start:8px; }
  .task-workspace .task-search .task-primary { padding-inline:8px; }
}
.task-workspace button {
  min-height:44px; padding:6px 11px; border:1px solid #c7d7ce; border-radius:8px;
  background:#fff; color:#16543c; font:inherit; font-size:14px; font-weight:650; cursor:pointer;
}
.task-workspace button.task-primary { border-color:#16543c; background:#16543c; color:#fff; }
.task-workspace button:disabled { opacity:.6; cursor:default; }
.task-workspace :is(button,input):focus-visible { outline:2px solid #16543c; outline-offset:2px; }
.task-tools { display:flex; flex-wrap:wrap; align-items:center; gap:6px; margin-bottom:2px; }
.task-tools button { padding-inline:9px; font-size:13px; }
.task-tools button svg { display:none; width:22px; height:22px }
.task-tools button[aria-pressed=true] { border-color:#16543c; background:#e4f0e8; }
.task-orders,.task-order ul { margin:0; padding:0; list-style:none; }
.task-orders { display:grid; gap:8px; }
.task-order { min-width:0; overflow:hidden; border:1px solid #d7e3da; border-radius:10px; background:#fff; }
.task-order header { display:flex; flex-wrap:wrap; align-items:baseline; gap:3px 9px; padding:8px 12px; background:#eaf2ec; }
.task-orders .task-order > .art-note { grid-column:1/-1; padding:0 8px 6px; }
.task-order h3 { margin:0; font-size:17px; font-variant-numeric:tabular-nums; overflow-wrap:anywhere; }
.task-order header span { color:#3d5b4e; font-size:13px; overflow-wrap:anywhere; }
.task-stage-heading { display:flex; flex-wrap:wrap; align-items:center; gap:7px; padding:8px 12px; }
.task-stage-heading strong { font-size:14px; }
.task-stage-notice { flex-basis:100%; margin:0; color:#795512; font-size:12px; }
.task-workspace button.task-signed { margin:0 12px 8px; min-height:36px; }
.task-row { display:flex; align-items:center; justify-content:space-between; gap:6px 10px; padding:9px 12px; }
.task-row + .task-row { border-top:1px solid #e4ece6; }
.task-description { display:grid; min-width:0; gap:3px; overflow-wrap:anywhere; }
.task-description strong { font-size:15px; line-height:1.4; }
.task-description p,.task-description small { margin:0; color:#496356; font-size:12px; line-height:1.35; }
.task-row button { flex:none; max-width:45%; font-size:13px; }
.task-empty,.task-error { margin:0; padding:10px 12px; border-radius:8px; font-size:14px; }
.task-empty { border:1px dashed #c7d7ce; color:#496356; }
.task-error { background:#fff0e9; color:#8b3c28; }
.task-pagination { display:flex; flex-wrap:wrap; justify-content:center; align-items:center; gap:12px; font-size:13px; text-align:center; }
@media (max-width:350px) {
  .task-row { padding-inline:8px; }
}
</style>
