<script setup>
import { useListDate } from '../use-mobile'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useVisibleArrivals } from '../production-arrivals'
import { Filter, Finished, List, Document } from '@element-plus/icons-vue'
import { api } from '../api'
import { focusGalleryRow } from '../order-gallery'
import { operationJournal } from '../operations'
import { useSession } from '../session'
import { groupPrintingAssignments, printingApi, printingStatus, printingTypes, taskColor, taskLabel } from '../printing'
import PrintingTaskDetails from './PrintingTaskDetails.vue'
import PressFocus from './PressFocus.vue'

const listDate=useListDate()

const props = defineProps({
  personFilter:{type:Object,default:() => ({})},
  search:{type:String,default:''},
  unassignedOrders:{type:Array,default:() => []},
  arrivals:{type:Array,default:() => []},
  arrivalsOnly:Boolean,
  arrivalsLoading:Boolean,
  arrivalsError:Boolean,
  unassignedLoading:Boolean
})
const status = defineModel('status',{ type:String, default:'OPEN' })
const emit = defineEmits(['reported'])
const activityDate = defineModel('activityDate',{ type:String, default:'' })
const session = useSession()
const journal = operationJournal(sessionStorage, session.user?.userId || session.user?.userName, 'printing-report')
const pending = ref(journal.read())
const rows = ref([]), total = ref(0), page = ref(1), pageSize = ref(20)
const type = ref(''), sort = ref('desc')
const filterOpen = ref(false), draftDate = ref(''), draftSort = ref('desc'), draftType = ref('')
const listError = ref(''), notice = ref(''), listBusy = ref(false)
const archiveUnavailable = ref(false)
const queue = ref(null), batchMode = ref(false)
const focusOrder = ref(), singleMode = ref(false)
const selection = ref(new Map()), detail = ref(null)
const confirmation = ref(false), reportError = ref(''), sending = ref(false)
const reportWaitReason = computed(() => sending.value ? '正在提交报工，请稍候。'
  : pending.value ? '上次报工待确认，请点「重试原提交」。' : '')
const selectionWaitReason = computed(() => reportWaitReason.value || (listBusy.value ? '正在读取任务，请稍候。' : ''))
const targetStatus = ref('DONE'), quantity = ref(''), remark = ref('')
const groups = computed(() => groupPrintingAssignments(rows.value, task => String(task.workorderId)).map(order => ({
  ...order, personName:[...new Set(order.tasks.map(task => task.personName).filter(Boolean))].join('、')
})))
const dispatchOrders = computed(() => props.arrivals.filter(row => row.dispatch))
const includeArrivals = computed(() => !activityDate.value && (!type.value || type.value === 'SAMPLE') && !batchMode.value)
const showDispatchTab = computed(() => status.value === 'DISPATCH' || (dispatchOrders.value.length && includeArrivals.value))
const onlyDispatch = computed(() => !props.arrivalsOnly && status.value === 'DISPATCH')
const queueOnly = computed(() => props.arrivalsOnly || onlyDispatch.value)
watch([batchMode, queueOnly, () => props.search, () => props.personFilter], () => { singleMode.value = false })
const displayOrders = computed(() => {
  const orders = new Map()
  if (!listBusy.value) {
    for (const order of groups.value) orders.set(String(order.workorderId),order)
    if (status.value === 'ALL') {
      for (const order of props.unassignedOrders) {
        if (!orders.has(String(order.workorderId))) orders.set(String(order.workorderId),order)
      }
    }
  }
  if (!queueOnly.value && (batchMode.value || (type.value && type.value !== 'SAMPLE') || !['OPEN','ALL'].includes(status.value))) {
    return [...orders.values()]
  }

  // 到站单可能还没有报工记录。按工单合并，保留已查到的图稿、任务和本轮操作。
  const cards = []
  const includeNew = queueOnly.value || (page.value === 1 && includeArrivals.value)
  for (const row of onlyDispatch.value ? dispatchOrders.value : props.arrivals) {
    const key = String(row.workorderId)
    if (!includeNew && !orders.has(key)) continue
    cards.push({ ...orders.get(key), ...row, arrival:row })
    orders.delete(key)
  }
  if (!queueOnly.value) cards.push(...orders.values())
  return cards
})
useVisibleArrivals(useRoute(),()=>{
  if (!props.arrivalsOnly || props.arrivalsLoading || props.arrivalsError) return []
  return displayOrders.value.filter(order=>order.arrival &&
    (!singleMode.value || String(order.workorderId)===String(focusOrder.value))).map(order=>order.arrival)
})
const selected = computed(() => [...selection.value.values()])
const pages = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))
const statusTabs = computed(() => [
  ['OPEN','印刷待办'], ...(showDispatchTab.value ? [['DISPATCH','待派送']] : []),
  ['EXCEPTION','有异常'], ['ALL','全部状态'], ['DONE','已完成']
])
const actions = [['DONE','完成'], ['IN_PROGRESS','开始印刷'], ['PARTIAL','部分完成'], ['EXCEPTION','异常暂停']]
let sequence = 0, searchTimer

async function loadTasks(nextPage = 1) {
  clearTimeout(searchTimer)
  const request = ++sequence
  listBusy.value = true
  listError.value = ''
  try {
    const result = await api(printingApi + '/tasks', {
      query:{ groupByOrder:1, ...props.personFilter, search:props.search, activityDate:activityDate.value,
        type:type.value, status:status.value === 'DISPATCH' ? 'OPEN' : status.value, sort:sort.value, page:nextPage }
    })
    if (request !== sequence) return
    rows.value = result.data.rows || []
    archiveUnavailable.value = result.data.archiveUnavailable === true
    total.value = Number(result.data.total) || 0
    pageSize.value = Number(result.data.pageSize) || 20
    page.value = Number(result.data.page) || nextPage
    if (!rows.value.length && nextPage > pages.value) return loadTasks(pages.value)
  } catch (failure) {
    if (request === sequence) {
      rows.value = []
      total.value = 0
      listError.value = failure.message
    }
  } finally {
    if (request === sequence) listBusy.value = false
  }
}

watch([() => props.personFilter, () => props.search, activityDate, type, status, sort], () => {
  clearTimeout(searchTimer)
  sequence++
  listBusy.value = true
  searchTimer = setTimeout(loadTasks, 240)
})
onMounted(() => loadTasks())
onBeforeUnmount(() => { clearTimeout(searchTimer); sequence++ })
function showArrivals(dispatch) {
  singleMode.value = false
  status.value = dispatch ? 'DISPATCH' : 'OPEN'
  activityDate.value = ''
  type.value = ''
  batchMode.value = false
  if (page.value !== 1) void loadTasks()
}
function selectGalleryOrder(key) { focusOrder.value = key }
function finishGalleryOrder(key) {
  if(!displayOrders.value.some(order=>String(order.workorderId)===String(key))){
    singleMode.value=false;focusOrder.value=undefined;listError.value='刚查看的订单状态已变化，请刷新后重新选择。';return
  }
  selectGalleryOrder(key)
  if (!singleMode.value) focusGalleryRow(queue.value,key)
}
defineExpose({ refresh:() => loadTasks(page.value), focus:() => queue.value?.focus(), showArrivals, displayOrders, selectGalleryOrder, finishGalleryOrder })

function openFilters() {
  draftDate.value = activityDate.value
  draftSort.value = sort.value
  draftType.value = type.value
  filterOpen.value = true
}

function applyFilters(day) {
  activityDate.value = day
  sort.value = draftSort.value
  type.value = draftType.value
  filterOpen.value = false
}

function toggleBatchMode() {
  batchMode.value = !batchMode.value
  if (!batchMode.value) selection.value.clear()
}

const editable = task => ['READY','IN_PROGRESS','PARTIAL','EXCEPTION'].includes(task.status)
  && (!type.value || type.value===task.type)
  && (['OPEN','ALL'].includes(status.value) || status.value===task.status)
function showScreens(color) {
  const tasks = [...color.sample,...color.bulk,...color.other].filter(task => Number(task.screenCount)>0)
  if (tasks.length) detail.value = { task:tasks[0], relatedTasks:tasks, mode:'screens' }
}
function toggleTasks(tasks, checked) {
  for (const task of tasks.filter(editable)) {
    if (checked) selection.value.set(task.id, task)
    else selection.value.delete(task.id)
  }
}
function orderSelected(order) {
  const tasks = order.tasks.filter(editable)
  return tasks.length > 0 && tasks.every(task => selection.value.has(task.id))
}

function openConfirmation() {
  targetStatus.value = 'DONE'
  quantity.value = ''
  remark.value = ''
  reportError.value = ''
  notice.value = ''
  confirmation.value = true
}
async function confirmReport() {
  if (sending.value || !selected.value.length || pending.value) return
  const amount = quantity.value === '' ? null : Number(quantity.value)
  if (amount !== null && (!Number.isSafeInteger(amount) || amount < 1)) {
    reportError.value = '请输入正整数数量'
    return
  }
  if (targetStatus.value === 'PARTIAL' && !amount) {
    reportError.value = '请输入完成数量'
    return
  }
  if (targetStatus.value === 'EXCEPTION' && !remark.value.trim()) {
    reportError.value = '请输入异常原因'
    return
  }

  try {
    pending.value = journal.prepare(printingApi + '/report', {
      items:selected.value.map(({ id,version }) => ({ id,version })), status:targetStatus.value,
      ...(['DONE','PARTIAL'].includes(targetStatus.value) && amount !== null ? { quantity:amount } : {}),
      remark:remark.value.trim()
    })
  } catch (failure) {
    reportError.value = failure.message
    return
  }
  await send()
}

async function send() {
  if (sending.value || !pending.value) return
  sending.value = true
  reportError.value = ''
  try {
    const count = pending.value.body.items.length
    await journal.send(api)
    selection.value.clear()
    notice.value = `已提交 ${count} 项报工`
    emit('reported')
    confirmation.value = false
    await loadTasks(page.value)
  } catch (failure) {
    reportError.value = failure.message
    if (failure.code === 409) {
      selection.value.clear()
      confirmation.value = false
      await loadTasks(page.value)
    }
  } finally {
    pending.value = journal.read()
    sending.value = false
  }
}
</script>

<template>
  <section id="printing-tasks" ref="queue" class="printing-workspace" :class="{ 'has-selection':selected.length }"
    tabindex="-1" aria-label="报工任务">
    <div>
      <div v-if="!arrivalsOnly" class="filters">
        <div class="tabs" role="group" aria-label="印刷状态">
          <button v-for="[value,label] in statusTabs" :key="value" type="button" class="tab"
            :aria-pressed="status===value" @click="status=value">
            {{ label }} <span v-if="value==='DISPATCH'" class="dispatch-count">{{ dispatchOrders.length }}</span>
          </button>
        </div>
        <button v-if="!onlyDispatch" type="button" class="button ghost date-sort" aria-label="筛选" aria-haspopup="dialog"
          @click="openFilters">
          <el-icon aria-hidden="true"><Filter /></el-icon>筛选<template v-if="activityDate || type"> · {{ [activityDate && listDate(activityDate).slice(-5), printingTypes[type]].filter(Boolean).join(' / ') }}</template>
        </button>
        <button v-if="!onlyDispatch && (groups.length || batchMode)" type="button" class="button ghost date-sort" :aria-pressed="batchMode"
          :disabled="sending || confirmation" @click="toggleBatchMode">
          <el-icon aria-hidden="true"><Finished /></el-icon>{{ batchMode ? '退出批量报工' : '批量报工' }}
        </button>
        <small v-if="!onlyDispatch && (groups.length || batchMode) && (sending || confirmation)" class="action-reason" role="status">
          {{ sending ? reportWaitReason : '请先确认或取消本次报工。' }}
        </small>
        <slot v-if="!onlyDispatch" name="filter" />
        <button v-if="!onlyDispatch && !batchMode && (singleMode || displayOrders.length)" type="button"
          class="button ghost date-sort view-toggle" @click="singleMode = !singleMode">
          <el-icon aria-hidden="true"><List v-if="singleMode" /><Document v-else /></el-icon>
          {{ singleMode ? '返回列表' : '单笔查看' }}
        </button>
      </div>

      <slot name="notices" />
      <div v-if="pending" class="notice" role="status">
        {{ pending.body.items.length }} 项报工结果待确认。<button type="button" class="button ghost" :disabled="sending" @click="send">重试原提交</button>
        <small v-if="sending" class="action-reason" role="status">{{ reportWaitReason }}</small>
      </div>
      <p v-if="notice" class="notice success" role="status">{{ notice }}</p>
      <p v-if="archiveUnavailable && !listBusy && !listError" class="muted" role="status">
        网版档案暂时查不到。下方订单可继续办理，缺图稿请印刷负责人核对网版后刷新。
      </p>
      <p v-if="reportError && !confirmation" class="notice error" role="alert">{{ reportError }}</p>
      <p v-if="listError && !queueOnly" class="notice error" role="alert">{{ listError }} <button type="button" class="text-button" @click="loadTasks(page)">重试列表</button></p>
      <p v-if="!displayOrders.length && (arrivalsLoading || (!queueOnly && (listBusy || (status === 'ALL' && unassignedLoading))))"
        class="empty" role="status">正在读取订单…</p>
      <div v-else-if="!displayOrders.length && !arrivalsError && (queueOnly || !listError)" class="empty">
        <slot v-if="arrivalsOnly" name="empty-arrivals" />
        <p v-else-if="onlyDispatch">暂无待派送订单</p>
        <template v-else>
          <p>暂无符合条件的印刷任务</p>
          <button v-if="status === 'OPEN'" type="button" class="button ghost show-all" @click="status='ALL'">查看全部状态</button>
        </template>
      </div>

      <PressFocus v-if="singleMode" v-model="focusOrder" :orders="displayOrders" id-field="workorderId">
        <template #thumbnail="{order}"><slot name="thumbnail" :order="order" /></template>
        <template #default="{order}"><slot name="order-card" :order="order" :focused="true" /></template>
      </PressFocus>
      <div v-else-if="displayOrders.length" class="order-table">
        <div class="order-columns" aria-hidden="true">
          <span>图稿</span><span>流水号 / 图号</span><span>人员 · 日期</span>
          <span>当前状态</span><span>剩余件数</span><span>操作</span>
        </div>
      <ol id="printing-orders" tabindex="-1" class="printing-list" aria-label="印刷订单">
        <li v-for="order in displayOrders" :key="String(order.workorderId)" class="printing-order" :data-serial="order.serialNo" :data-gallery-order="order.workorderId">
          <slot name="order-card" :order="order" />
          <details v-if="batchMode && !queueOnly && order.tasks?.length" class="order-details">
            <summary>报工明细</summary>
            <time v-if="order.sourceDate" class="order-date" :datetime="order.sourceDate">{{ listDate(order.sourceDate) }}</time>
            <label class="order-select">
              <input type="checkbox" :checked="orderSelected(order)"
                :indeterminate="!orderSelected(order) && order.tasks.some(task => selection.has(task.id))"
                :disabled="Boolean(pending) || listBusy || !order.tasks.some(editable)"
                :aria-label="(order.designNo || order.orderNo) + ' 全选当前显示任务'"
                @change="toggleTasks(order.tasks,$event.target.checked)">
              全选
            </label>
            <small v-if="selectionWaitReason || !order.tasks.some(editable)" class="action-reason" role="status">
              {{ selectionWaitReason || '本单暂无可报任务，请点状态查看记录。' }}
            </small>
            <p v-if="order.assignmentNotes.size" class="order-notes">{{ [...order.assignmentNotes].join(' · ') }}</p>
            <p v-if="order.relatedWorkorderId" class="order-notes">续订关联订单 ID {{ order.relatedWorkorderId }}</p>

            <div v-for="color in order.colorGroups.values()" :key="color.key" class="color-row">
              <div class="color-label">
                <strong>{{ taskColor(color) }}</strong>
                <small v-if="color.productVersion || color.part || color.position || color.batch">
                  {{ [color.productVersion,color.part,color.position,color.batch].filter(Boolean).join(' · ') }}
                </small>
                <button v-if="[...color.sample,...color.bulk,...color.other].some(task => Number(task.screenCount)>0)"
                  type="button" class="text-button" @click="showScreens(color)">查看网版</button>
                <small v-else class="missing-screen action-reason">缺少网版，请印刷负责人核对。</small>
              </div>
              <div v-for="task in [...color.sample,...color.bulk,...color.other]" :key="task.id" class="task-state">
                  <label v-if="editable(task)" class="task-check">
                    <input type="checkbox" :checked="selection.has(task.id)" :disabled="Boolean(pending) || listBusy"
                      :aria-label="taskLabel(task)" @change="toggleTasks([task],$event.target.checked)">
                  </label>
                  <button type="button" class="text-button state-button" :data-status="task.status"
                    :aria-label="taskLabel(task) + ' ' + printingStatus(task.status) + '，查看报工历史'"
                    @click="detail={task, mode:'history'}">
                    <strong>{{ printingTypes[task.type] }}</strong>
                    <span>{{ printingStatus(task.status) }}</span>
                    <small v-if="task.completedQty">{{ task.completedQty }}<template v-if="task.targetQty">/{{ task.targetQty }}</template></small>
                  </button>
              </div>
            </div>
          </details>
        </li>
      </ol>
      </div>

      <nav v-if="!queueOnly && pages>1" class="queue-pagination" aria-label="报工订单分页">
        <button type="button" class="button ghost" :disabled="listBusy || page<=1" @click="loadTasks(page-1)">上一页</button>
        <span class="muted">报工订单 {{ page }} / {{ pages }} · {{ total }} 单</span>
        <button type="button" class="button ghost" :disabled="listBusy || page>=pages" @click="loadTasks(page+1)">下一页</button>
        <small v-if="listBusy || page<=1 || page>=pages" class="action-reason action-reason--row" role="status">
          {{ listBusy ? '正在读取任务，请稍候。' : page<=1 ? '已是首页，请点下一页。' : '已是末页，请点上一页。' }}
        </small>
      </nav>
      <slot v-if="!queueOnly" name="archive-pagination" />
    </div>

    <footer v-if="!queueOnly && batchMode && (groups.length || selected.length)" class="printing-footer">
      <strong aria-live="polite">已选 {{ selected.length }} 项</strong>
      <button v-if="selected.length" type="button" class="text-button" :disabled="Boolean(pending)" @click="selection.clear()">清空</button>
      <button type="button" class="button primary" :disabled="!selected.length || Boolean(pending) || listBusy" @click="openConfirmation">提交报工</button>
      <small v-if="selectionWaitReason || !selected.length" class="action-reason action-reason--row" role="status">
        {{ selectionWaitReason || (groups.some(order => order.tasks.some(editable))
          ? '请展开「报工明细」，勾选本次任务。' : '当前列表没有可报任务，请切到「印刷待办」或调整筛选。') }}
      </small>
    </footer>

    <el-dialog v-model="filterOpen" title="印刷筛选" width="min(360px, calc(100vw - 24px))">
      <form class="report-form" @submit.prevent="applyFilters(draftDate)">
        <label>上传或修改日期<input v-model="draftDate" type="date"></label>
        <label>印刷类型<select v-model="draftType">
          <option value="">全部类型</option>
          <option v-for="(label,value) in printingTypes" :key="value" :value="value">{{ label }}</option>
        </select></label>
        <label>日期排序<select v-model="draftSort">
          <option value="desc">最新在前</option>
          <option value="asc">最早在前</option>
        </select></label>
        <div class="report-actions">
          <button type="button" class="button ghost" @click="applyFilters('')">全部日期</button>
          <button type="submit" class="button primary">查看</button>
        </div>
      </form>
    </el-dialog>

    <el-dialog v-model="confirmation" title="确认印刷报工" width="440px" top="8vh"
      :close-on-click-modal="!sending && !pending" :close-on-press-escape="!sending && !pending">
      <ul class="selected-list"><li v-for="task in selected" :key="task.id">{{ taskLabel(task) }}</li></ul>
      <form class="report-form" @submit.prevent="confirmReport">
        <label>状态<select v-model="targetStatus" :disabled="sending || Boolean(pending)">
          <option v-for="[value,label] in actions" :key="value" :value="value">{{ label }}</option>
        </select></label>
        <label v-if="targetStatus==='PARTIAL' || targetStatus==='DONE'">
          本次每项完成数量{{ targetStatus==='DONE' ? '（可选）' : '' }}
          <input v-model="quantity" type="number" inputmode="numeric" min="1" step="1" :disabled="sending || Boolean(pending)">
        </label>
        <label>{{ targetStatus==='EXCEPTION' ? '异常原因' : '备注（可选）' }}
          <textarea v-model="remark" rows="2" maxlength="500" :disabled="sending || Boolean(pending)"></textarea>
        </label>
        <p v-if="reportError" role="alert" class="notice error">{{ reportError }}</p>
        <small v-if="reportWaitReason" class="action-reason" role="status">{{ reportWaitReason }}</small>
        <div class="report-actions">
          <button type="button" class="button ghost" :disabled="sending" @click="confirmation=false">{{ pending ? '关闭' : '取消' }}</button>
          <button v-if="pending" type="button" class="button primary" :disabled="sending" @click="send">重试原提交</button>
          <button v-else type="submit" class="button primary" :disabled="sending">确认提交</button>
        </div>
      </form>
    </el-dialog>

    <PrintingTaskDetails :task="detail?.task" :related-tasks="detail?.relatedTasks" :mode="detail?.mode" @close="detail=null" />
  </section>
</template>

<style scoped src="./mould-workspace.css"></style>
<style scoped src="./artwork-board.css"></style>
<style scoped src="./printing-tasks.css"></style>
<style scoped>
.queue-pagination,.printing-footer { flex-wrap:wrap; }
.printing-workspace.has-selection:has(.printing-footer .action-reason) { padding-bottom:calc(112px + env(safe-area-inset-bottom,0px)); }
</style>
