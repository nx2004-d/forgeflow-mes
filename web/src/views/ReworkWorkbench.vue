<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { formatMinute } from '../format-minute'
import { reworkStates, reworkLabel, reworkNext } from '../rework-workbench'
import OrderArtworkCell from '../components/OrderArtworkCell.vue'
import { productionRouteAccess } from '../router'

const session = useSession(), route = useRoute(), router = useRouter()
const endpoint = '/mes/routes/rework-workbench'
const journal = operationJournal(sessionStorage, session.user.userId, 'rework-workbench')
const retry = ref(journal.read()), rows = ref([]), selected = ref(null), editMode = ref('')
const loading = ref(false), saving = ref(false), error = ref(''), notice = ref('')
const groups = [
  {key:'PENDING', label:'待审批', states:['PENDING']},
  {key:'TRANSFER', label:'待交接', states:['WAIT_RETURN','WAIT_RECEIVE']},
  {key:'WORK', label:'返工处理中', states:['IN_PROGRESS','WAIT_REINSPECT']},
  {key:'HISTORY', label:'历史记录', states:['DONE','REJECTED','CANCELED']}
]
const groupFor = status => groups.find(group => group.states.includes(status))?.key || 'ALL'
const initialStatus = route.query.status === 'ALL' || reworkStates.some(([key]) => key === route.query.status) ? route.query.status : 'PENDING'
const filter = ref(groupFor(initialStatus))
const exactStatus = ref(initialStatus === 'ALL' || initialStatus === 'PENDING' ? '' : initialStatus)
const mineOnly = ref(false)
const search = ref(typeof route.query.search === 'string' ? route.query.search : '')
const page = ref(1), pageSize = 25, total = ref(0), counts = ref({}), myPendingCount = ref(0)
const pageCount = computed(() => Math.max(1,Math.ceil(total.value/pageSize)))
const focusedRequestId = /^[1-9]\d*$/.test(String(route.query.requestId || '')) ? String(route.query.requestId) : ''
const reason = ref(''), receiverId = ref(''), workInstruction = ref('')
const reworkMode = ref('WHOLE')
const groupCounts = computed(() => Object.fromEntries(groups.map(group => [group.key,group.states.reduce((sum,state) => sum+Number(counts.value[state]||0),0)])))
const statusOptions = computed(() => reworkStates.filter(([key]) => filter.value === 'ALL' || groupFor(key) === filter.value))
const visibleRows = computed(() => rows.value.map(row => ({...row, galleryKey:`rework:${row.requestId}`,
  galleryLabel:[row.rootSerialNo||row.serialNo||row.orderNo,row.batchCode,row.rootSerialNo&&row.serialNo!=null&&String(row.rootSerialNo)!==String(row.serialNo)?`操作流水 ${row.serialNo}`:'',`返工申请 #${row.requestId}`].filter(Boolean).join(' · ')})))
const busyReason = computed(() => saving.value ? '正在提交，请等待结果。' : loading.value ? '正在读取异常订单，请稍候。' : retry.value ? '操作结果未确认，请先重试原操作。' : '')
const selectedRow = computed(() => rows.value.find(row => row.requestId === selected.value))
const canOpenOrder = computed(() => router.hasRoute('order') && session.can('mes:pro:workorder:list','mes:pro:workorder:query','badge:progress:board'))
const canSeeArtwork = computed(() => canOpenOrder.value && session.can('mes:order:artwork:read'))
const canOpenRoute = computed(() => router.hasRoute('production-routes') && !!productionRouteAccess(session) && productionRouteAccess(session)!=='receipts')
const progressSteps = [
  ['PENDING','主管审批'], ['WAIT_RETURN','实物退回'], ['WAIT_RECEIVE','返工签收'],
  ['IN_PROGRESS','返工作业'], ['WAIT_REINSPECT','复检放行'], ['DONE','完成']
]
function progressState(row, index) {
  if (row.status === 'REJECTED') return index === 0 ? 'stopped' : 'waiting'
  if (row.status === 'CANCELED') {
    if (index === 0 && row.reviewedAt || index === 1 && row.returnedAt || index === 2 && row.receivedAt) return 'complete'
    return 'waiting'
  }
  if (row.superseded && row.status === 'DONE' && !row.completedAt) return index < 4 ? 'complete' : index === 4 ? 'stopped' : 'waiting'
  const step = progressSteps.findIndex(([key]) => key === row.status)
  if (row.status === 'DONE' || index < step) return 'complete'
  return index === step ? 'current' : 'waiting'
}
function progressCaption(row, index) {
  const state = progressState(row,index)
  if (state === 'current') return '当前'
  if (state === 'stopped') return row.status === 'REJECTED' ? '已驳回' : '已转下一轮'
  const time = [row.reviewedAt,row.returnedAt,row.receivedAt,null,null,row.completedAt][index]
  if (state === 'complete') return time ? formatMinute(time).slice(5) : '已完成'
  return '待办理'
}
function roundLabel(row) {
  if (row.status === 'PENDING' || row.status === 'WAIT_RETURN') {
    const current = Number(row.targetAttempt || row.attemptNo)
    return current > 0 ? `计划第 ${current + 1} 轮` : ''
  }
  return row.attemptNo ? `第 ${row.attemptNo} 轮` : ''
}
function affectedStageStatus(row,stage) {
  if (row.status==='PENDING' || row.status==='WAIT_RETURN') return '待重新作业'
  if (row.status==='REJECTED' || row.status==='CANCELED') return ''
  if (row.superseded && !row.completedAt) return '已结束本轮'
  if (row.status==='DONE') return '本轮已完成'
  return {WAIT_RECEIVE:'待接收',IN_PROGRESS:'处理中',BLOCKED:'待前序完成',DONE:'已完成',ROUTE_HOLD:'待核对'}[stage.status] || '待核对'
}
const approveIssue = computed(() => {
  if (!reason.value.trim()) return '请填写审批意见。'
  if (selectedRow.value?.reworkIssue) return selectedRow.value.reworkIssue
  if (selectedRow.value?.inspectionIssue) return selectedRow.value.inspectionIssue
  if (reworkMode.value==='PARTIAL' && selectedRow.value?.partialIssue) return selectedRow.value.partialIssue
  if (selectedRow.value?.receiverRequired) {
    if (!selectedRow.value.candidates?.length) return '目标部门暂无可用签收人员，请核对岗位授权。'
    if (!receiverId.value) return '请选择返工接收人员。'
  }
  if (!workInstruction.value.trim()) return '请填写返工要求。'
  return ''
})
const receiverIssue = computed(() => {
  if (!selectedRow.value?.candidates?.length) return '目标部门暂无可用签收人员，请核对岗位授权。'
  if (!receiverId.value) return '请选择新的接收人员。'
  if (String(receiverId.value) === String(selectedRow.value?.receiverId)) return '请选择其他接收人员。'
  if (!reason.value.trim()) return '请填写人员调整原因。'
  return ''
})
function closeEditor() {
  selected.value = null
  editMode.value = ''
}
let request, timer, searchTimer
async function load(silent = false) {
  if (saving.value || silent && (loading.value || document.hidden || selected.value || retry.value)) return
  request?.abort()
  const current = request = new AbortController()
  loading.value = true
  error.value = ''
  try {
    const query = focusedRequestId ? {requestId:focusedRequestId} :
      {status:exactStatus.value || filter.value,search:search.value.trim(),mine:mineOnly.value,pageNum:page.value,pageSize}
    const {data} = await api(endpoint,{signal:current.signal,query})
    if (current.signal.aborted) return
    if (!Array.isArray(data?.rows)) throw Error('未读取到异常任务清单，请重试。')
    rows.value = data.rows
    total.value = Number(data.total ?? data.rows.length)
    counts.value = data.counts || {}
    myPendingCount.value = Number(data.pending || 0)
    if (!focusedRequestId && page.value>pageCount.value) { page.value=pageCount.value; return }
    if (selected.value && !(editMode.value === 'reassign' ? selectedRow.value?.canReassign : selectedRow.value?.canReview)) {
      closeEditor()
      notice.value = '当前任务或岗位范围已变化，请核对最新进度。'
    }
  } catch (e) { if (!current.signal.aborted) error.value = e.message }
  finally { if (request === current) loading.value = false }
}
function openEditor(row, mode) {
  selected.value = row.requestId
  editMode.value = mode
  reason.value = ''
  workInstruction.value = row.reason || ''
  receiverId.value = mode === 'reassign' ? '' : row.receiverId || ''
  reworkMode.value = row.reworkMode || 'WHOLE'
  notice.value = ''
}
function changeFilter(key, exact = '') {
  filter.value = key
  exactStatus.value = exact
  mineOnly.value = false
  closeEditor()
}
function changePage(next) {
  closeEditor()
  page.value=next
}
watch([filter,exactStatus,mineOnly,search], () => {
  if (focusedRequestId) return
  closeEditor()
  page.value=1
  clearTimeout(searchTimer)
  searchTimer=setTimeout(()=>load(),200)
})
watch(page, () => {
  if (focusedRequestId) return
  clearTimeout(searchTimer)
  searchTimer=setTimeout(()=>load(),0)
})
function refresh() { load(true) }
onMounted(() => {
  load()
  timer = setInterval(refresh,45000)
  window.addEventListener('focus',refresh)
  document.addEventListener('visibilitychange',refresh)
  window.addEventListener('forgeflow-rework-changed',refresh)
})
onBeforeUnmount(() => {
  clearInterval(timer)
  clearTimeout(searchTimer)
  request?.abort()
  window.removeEventListener('focus',refresh)
  document.removeEventListener('visibilitychange',refresh)
  window.removeEventListener('forgeflow-rework-changed',refresh)
})
async function decide(row, action) {
  if (saving.value || loading.value) return
  const reassign = action === 'REASSIGN_RECEIVER'
  if (row && (retry.value || row.requestId !== selected.value || !reason.value.trim() ||
    (reassign ? !row.canReassign || receiverIssue.value : !row.canReview || action === 'APPROVE' && approveIssue.value))) return
  saving.value = true
  notice.value = error.value = ''
  try {
    const record = retry.value || journal.prepare(`${endpoint}/${row.workorderId}`, {
      action, requestId:row.requestId, stageId:reassign ? row.currentStageId : row.stageId,
      expectedVersion:row.expectedVersion, reason:reason.value.trim(),
      ...(reassign ? {receiverId:receiverId.value} : action === 'APPROVE' ?
        {receiverId:receiverId.value || undefined,workInstruction:workInstruction.value.trim(),...(row.partialEligible || row.reworkMode==='PARTIAL' ? {reworkMode:reworkMode.value} : {})} : {})
    })
    if (!/^\/mes\/routes\/rework-workbench\/[1-9]\d*$/.test(record.url) || (record.method && record.method !== 'POST')) throw Error('原操作记录有误，请重新登录核对。')
    await journal.send(api)
    closeEditor()
    if (record.body.action === 'APPROVE') {
      notice.value = '已批准并安排返工，请原工序核对实物并确认退回。'
      changeFilter('TRANSFER')
    } else if (record.body.action === 'REASSIGN_RECEIVER') {
      notice.value = '已更新返工接收人员，请通知新的接收人。'
      changeFilter('TRANSFER')
    } else {
      notice.value = '已驳回，原工序可继续办理。'
      changeFilter('HISTORY','REJECTED')
    }
    window.dispatchEvent(new Event('forgeflow-rework-changed'))
  } catch (e) { error.value = e.message }
  finally { saving.value = false; retry.value = journal.read() }
  if (!retry.value) {
    const savedError = error.value
    // Let filter watchers reset the page, then replace their delayed fetch with this refresh.
    await nextTick()
    clearTimeout(searchTimer)
    await load()
    if (savedError) error.value = savedError
  }
}
</script>

<template>
<section class="rework-page">
  <header class="rework-header">
    <div><h1>异常处理工作台</h1><p>{{ focusedRequestId ? '返工任务详情' : '返工审批、材料交接和复检' }}</p></div>
    <div class="rw-header-actions">
      <router-link v-if="focusedRequestId" class="rw-all" :to="{name:'rework',query:{status:'ALL'}}">查看全部返工任务 ›</router-link>
      <button type="button" class="rw-secondary" :disabled="loading || saving" @click="load()">刷新</button>
    </div>
    <small v-if="busyReason" class="action-reason" role="status">{{busyReason}}</small>
  </header>
  <template v-if="!focusedRequestId">
    <nav class="rw-filters" aria-label="返工状态">
      <button v-for="group in groups" :key="group.key" type="button" :aria-pressed="filter===group.key" @click="changeFilter(group.key)">
        <span>{{group.label}}</span><b>{{groupCounts[group.key]}}</b>
      </button>
    </nav>
    <div class="rw-query">
      <label class="rw-search">查找异常工单<input v-model="search" maxlength="100" placeholder="流水号、工序、接收人或原因"></label>
      <label v-if="statusOptions.length>1" class="rw-status-filter">具体状态<select v-model="exactStatus" @change="closeEditor"><option value="">全部状态</option><option v-for="[key,label] in statusOptions" :key="key" :value="key">{{label}}</option></select></label>
      <label v-if="filter==='PENDING'" class="rw-mine"><input v-model="mineOnly" type="checkbox" @change="closeEditor"> 待我审批（{{myPendingCount}}）</label>
      <button v-if="filter!=='ALL'" type="button" class="rw-plain" @click="changeFilter('ALL')">查看全部</button>
    </div>
  </template>
  <p v-if="error" class="rw-error" role="alert">{{error}}</p>
  <p v-if="notice" class="rw-notice" role="status">{{notice}}</p>
  <div v-if="retry" class="rw-error" role="alert">上次操作结果尚未确认。<button type="button" :disabled="saving || loading" @click="decide()">重试原操作</button><small v-if="saving || loading" class="action-reason">{{busyReason}}</small></div>
  <article v-for="row in visibleRows" :key="row.requestId" class="rw-card" :data-status="row.status">
    <div class="rw-card-head">
      <div class="rw-order-head">
        <OrderArtworkCell v-if="canSeeArtwork && row.workorderId" :order-id="Number(row.workorderId)" :serial-no="row.rootSerialNo || row.serialNo || row.orderNo" :gallery-key="row.galleryKey" :gallery-label="row.galleryLabel" :orders="selected || busyReason ? [] : visibleRows" discover compact />
        <div><h2>{{row.rootSerialNo || row.serialNo || row.orderNo}}</h2><p v-if="row.batchCode">{{row.batchCode}} · 操作流水号 {{row.serialNo}}</p><p v-else-if="row.orderNo && row.serialNo">{{row.orderNo}}</p></div>
      </div>
      <span class="rw-status" :data-status="row.status">{{row.status==='DONE' && row.superseded && !row.completedAt?'已进入下一轮':reworkLabel(row.status)}}</span>
    </div>
    <div class="rw-route">
      <div><small>{{row.reworkMode==='PARTIAL'?'部分返工':row.batchCode?'整批返工':'整单返工'}}</small><p>{{row.sourceName}} <span aria-hidden="true">→</span> {{row.targetName}}</p></div>
      <div class="rw-quantity"><strong>{{row.status==='PENDING' && row.reworkMode==='PARTIAL' ? row.defectQuantity : row.quantity ?? '—'}}<small>件</small></strong><span v-if="roundLabel(row)">{{roundLabel(row)}}</span></div>
    </div>
    <div class="rw-reason"><span>异常原因</span><p>{{row.reason || '—'}}</p><small v-if="row.inspectedQuantity!=null || row.defectQuantity!=null">实检 {{row.inspectedQuantity ?? '—'}} 件 · 不合格 {{row.defectQuantity ?? '—'}} 件</small></div>
    <dl class="rw-fields">
      <div v-if="row.currentStageName"><dt>当前工序</dt><dd>{{row.currentStageName}}</dd></div>
      <div v-if="row.receiverName || row.receiverRequired"><dt>返工接收人</dt><dd>{{row.receiverName || '待指定'}}</dd></div>
      <div v-if="row.workInstruction" class="rw-wide"><dt>返工要求</dt><dd>{{row.workInstruction}}</dd></div>
    </dl>
    <div class="rw-progress" aria-label="本轮返工进度">
      <ol>
        <li v-for="([key,label],index) in progressSteps" :key="key" :data-step="progressState(row,index)" :aria-current="progressState(row,index)==='current' ? 'step' : undefined">
          <span class="rw-dot" aria-hidden="true">{{progressState(row,index)==='complete' ? '✓' : progressState(row,index)==='stopped' ? '!' : ''}}</span>
          <strong>{{label}}</strong><small>{{progressCaption(row,index)}}</small>
        </li>
      </ol>
      <p class="rw-next" role="status">{{reworkNext(row)}}</p>
    </div>
    <details v-if="row.affectedStages?.length" class="rw-scope" :open="row.status==='PENDING'">
      <summary>本次返工涉及工序（{{row.affectedStages.length}}）</summary>
      <ol><li v-for="stage in row.affectedStages" :key="stage.stageId"><span>{{stage.name}}</span><small>{{affectedStageStatus(row,stage)}}</small></li></ol>
    </details>
    <p v-if="row.reworkIssue" class="action-reason rw-error">{{row.reworkIssue}}</p>
    <p v-if="row.inspectionIssue || (row.reworkMode==='PARTIAL' && row.partialIssue)" class="action-reason rw-error">{{row.inspectionIssue || row.partialIssue}}</p>
    <div class="rw-actions">
      <button v-if="row.status==='PENDING' && row.canReview && selected!==row.requestId" type="button" class="rw-primary" :disabled="!!busyReason" @click="openEditor(row,'review')">处理申请</button>
      <button v-if="row.canReassign && selected!==row.requestId" type="button" class="rw-secondary" :disabled="!!busyReason" @click="openEditor(row,'reassign')">重新指定接收人</button>
      <small v-if="(row.canReview || row.canReassign) && busyReason" class="action-reason">{{busyReason}}</small>
      <router-link v-if="row.status==='WAIT_RETURN' && canOpenRoute" :to="{name:'production-routes',query:{id:row.workorderId}}">{{row.canReturn?'确认实际退回 ›':'查看退回办理页 ›'}}</router-link>
      <router-link v-if="row.status==='WAIT_REINSPECT' && canOpenRoute" :to="{name:'production-routes',query:{id:row.workorderId}}">查看复检办理页 ›</router-link>
      <router-link v-if="['WAIT_RECEIVE','IN_PROGRESS'].includes(row.status) && row.targetCode==='FORGEFLOW-N011' && router.hasRoute('coloring')" :to="{name:'coloring',query:{serialNo:row.serialNo}}">查看上色任务 ›</router-link>
      <router-link v-if="canOpenOrder" :to="{name:'order',params:{id:row.workorderId},query:{tab:'progress'}}">查看订单进度 ›</router-link>
      <router-link v-if="canOpenOrder && row.rootOrderId && String(row.rootOrderId)!==String(row.workorderId)" :to="{name:'order',params:{id:row.rootOrderId},query:{tab:'progress'}}">查看主订单与批次汇总 ›</router-link>
      <router-link v-if="canOpenOrder" :to="{name:'order',params:{id:row.workorderId},query:{tab:'sheet'}}">图稿与生产单 ›</router-link>
    </div>
    <fieldset v-if="selected===row.requestId && editMode==='review'" class="rw-approval" :disabled="!!busyReason">
      <legend>审批与返工安排</legend>
      <label v-if="row.partialEligible">返工方式<select v-model="reworkMode"><option value="WHOLE">{{row.batchCode?'整批':'整单'}}返工 · {{row.quantity}} 件</option><option value="PARTIAL">部分返工 · {{row.defectQuantity}} 件</option></select></label>
      <div v-if="row.partialEligible && reworkMode==='PARTIAL'" class="rw-form-note"><strong>合格 {{Number(row.quantity)-Number(row.defectQuantity)}} 件进入印刷</strong> · 不合格 {{row.defectQuantity}} 件独立退回上色，最终汇总至原订单。</div>
      <label>审批意见<textarea v-model="reason" maxlength="300" rows="2" placeholder="填写核实结果"></textarea></label>
      <label v-if="row.receiverRequired">返工接收人员<select v-model="receiverId"><option value="">请选择签收人</option><option v-for="person in row.candidates || []" :key="person.userId" :value="person.userId">{{person.nickName}}</option></select></label>
      <label>返工要求<textarea v-model="workInstruction" maxlength="300" rows="2" placeholder="填写材料处理和制作要求"></textarea></label>
      <p class="rw-form-note">批准后，{{row.sourceName}}需核对 {{reworkMode==='PARTIAL'?row.defectQuantity:row.quantity ?? '—'}} 件返工实物并确认退回，接收人签收后开始新一轮作业。</p>
      <p v-if="busyReason || approveIssue" class="action-reason" role="status">{{busyReason || approveIssue}}</p>
      <div class="rw-actions rw-submit"><button type="button" class="rw-primary" :disabled="!!approveIssue" @click="decide(row,'APPROVE')">批准并安排返工</button><button type="button" class="rw-danger" :disabled="!reason.trim()" @click="decide(row,'REJECT')">驳回申请</button><button type="button" class="rw-plain" @click="closeEditor">取消</button></div>
    </fieldset>
    <fieldset v-if="selected===row.requestId && editMode==='reassign'" class="rw-approval" :disabled="!!busyReason">
      <legend>重新指定返工接收人员</legend>
      <p class="rw-form-note">当前接收人 {{row.receiverName || '未指定'}}。请核实现场材料的交接情况，签收前可更新接收人。</p>
      <label>新的接收人员<select v-model="receiverId"><option value="">请选择签收人</option><option v-for="person in row.candidates || []" :key="person.userId" :value="person.userId">{{person.nickName}}</option></select></label>
      <label>调整原因<textarea v-model="reason" maxlength="300" rows="2" placeholder="填写人员调整原因"></textarea></label>
      <p v-if="busyReason || receiverIssue" class="action-reason" role="status">{{busyReason || receiverIssue}}</p>
      <div class="rw-actions rw-submit"><button type="button" class="rw-primary" :disabled="!!receiverIssue" @click="decide(row,'REASSIGN_RECEIVER')">确认更换接收人</button><button type="button" class="rw-plain" @click="closeEditor">取消</button></div>
    </fieldset>
    <details class="rw-history">
      <summary>申请、审批与交接记录</summary>
      <dl class="rw-fields rw-records">
        <div><dt>申请人</dt><dd>{{row.applicantName || '—'}} · {{formatMinute(row.createdAt)}}</dd></div>
        <div v-if="row.reviewedAt"><dt>审批人</dt><dd>{{row.reviewedByName || '—'}} · {{formatMinute(row.reviewedAt)}}</dd></div>
        <div v-if="row.reviewNote" class="rw-wide"><dt>审批意见</dt><dd>{{row.reviewNote}}</dd></div>
        <div v-if="row.returnedAt"><dt>实物退回</dt><dd>{{row.returnedByName || '—'}} · {{formatMinute(row.returnedAt)}}</dd></div>
        <div v-if="row.returnQuantity!=null"><dt>实退数量</dt><dd>{{row.returnQuantity}} 件</dd></div>
        <div v-if="row.returnNote" class="rw-wide"><dt>退回备注</dt><dd>{{row.returnNote}}</dd></div>
        <div v-if="row.receivedAt"><dt>返工签收</dt><dd>{{row.receivedByName || '—'}} · {{formatMinute(row.receivedAt)}}</dd></div>
        <div v-if="row.completedAt"><dt>本轮完成时间</dt><dd>{{formatMinute(row.completedAt)}}</dd></div>
        <div v-if="row.updatedAt"><dt>最近更新</dt><dd>{{formatMinute(row.updatedAt)}}</dd></div>
      </dl>
      <div v-if="row.receiverChanges?.length" class="rw-changes">
        <h3>接收人调整记录</h3>
        <ul><li v-for="(change,index) in row.receiverChanges" :key="index"><strong>{{change.beforeName || '未指定'}} → {{change.afterName}}</strong><p>{{change.reason}}</p><small>{{change.operatorName || '—'}} · {{formatMinute(change.changedAt)}}</small></li></ul>
      </div>
    </details>
  </article>
  <p v-if="!visibleRows.length && !loading && !error" class="rw-empty">{{focusedRequestId?'当前返工记录不可查看，请核对订单或岗位权限。':'当前筛选下没有异常订单。'}}</p>
  <nav v-if="!focusedRequestId && total>0" class="rw-pagination" aria-label="返工列表分页">
    <span>共 {{total}} 条 · 第 {{page}} / {{pageCount}} 页</span>
    <button class="rw-secondary" type="button" :disabled="page<=1 || loading || saving || !!retry" @click="changePage(page-1)">上一页</button>
    <button class="rw-secondary" type="button" :disabled="page>=pageCount || loading || saving || !!retry" @click="changePage(page+1)">下一页</button>
  </nav>
</section>
</template>

<style scoped>
.rework-page{--rw-green:#066553;--rw-ink:#183c33;--rw-muted:#576d65;--rw-line:#d8e5df;max-width:1100px;margin:0 auto;color:var(--rw-ink);padding:16px;overflow-wrap:anywhere;text-align:left;line-height:1.5;font-variant-numeric:tabular-nums}
.rework-page *{box-sizing:border-box;min-width:0}
.rework-header,.rw-header-actions,.rw-card-head,.rw-order-head,.rw-route,.rw-actions{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.rework-header{margin-bottom:18px}.rework-header h1{margin:0;font-size:24px}.rework-header p{margin:4px 0 0;color:var(--rw-muted);font-size:14px}.rw-header-actions{justify-content:flex-end}
.rw-filters{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin-bottom:14px}
.rw-filters button{display:flex;justify-content:space-between;align-items:center;gap:4px;text-align:left;background:#fff;border:1px solid var(--rw-line);border-radius:10px;padding:12px 14px;color:var(--rw-muted);font:inherit;min-height:56px}
.rw-filters b{font-size:24px;font-weight:650;color:var(--rw-ink)}.rw-filters [aria-pressed=true]{color:var(--rw-green);border-color:#16866d;background:#e9f5ef;box-shadow:inset 0 0 0 1px #16866d}.rw-filters [aria-pressed=true] b{color:var(--rw-green)}
.rw-query{display:flex;align-items:end;gap:12px;flex-wrap:wrap;margin-bottom:14px}.rw-search{flex:1 1 260px}.rw-status-filter{flex:0 1 160px}.rw-search,.rw-status-filter,.rw-approval label{display:grid;gap:5px;font-size:14px;font-weight:550}
.rw-query input:not([type=checkbox]),.rw-query select,.rw-approval :is(textarea,select){font:inherit;box-sizing:border-box;width:100%;min-height:44px;padding:10px;border:1px solid #bdccc7;border-radius:8px;background:white;color:var(--rw-ink);font-weight:400}
.rw-mine{display:flex;align-items:center;gap:4px;font-size:14px;min-height:44px;white-space:nowrap}.rw-mine input{accent-color:var(--rw-green)}
.rw-card{background:white;border:1px solid var(--rw-line);border-radius:12px;padding:20px;margin:14px 0;box-shadow:0 2px 8px #224c3b08}
.rw-card[data-status=PENDING]{border-top:3px solid #c9863e}.rw-card-head{align-items:flex-start}.rw-order-head{justify-content:flex-start;flex:1}.rw-order-head h2{font-size:24px;margin:0;font-weight:700;line-height:1.2}.rw-order-head p{font-size:13px;color:var(--rw-muted);margin:4px 0 0}
.rw-status{font-size:13px;font-weight:650;padding:5px 10px;background:#e7f0eb;color:#265548;border-radius:999px;white-space:nowrap}.rw-status[data-status=PENDING]{background:#fce8db;color:#9b4415}.rw-status[data-status=WAIT_RETURN],.rw-status[data-status=WAIT_RECEIVE]{background:#fff0d7;color:#925412}.rw-status[data-status=IN_PROGRESS],.rw-status[data-status=WAIT_REINSPECT]{background:#e2edf8;color:#265f90}.rw-status:is([data-status=REJECTED],[data-status=CANCELED]){background:#f0e7e4;color:#6e4439}
.rw-route{padding:12px 0;border-bottom:1px solid #edf1ee;align-items:flex-end}.rw-route small{font-size:12px;color:var(--rw-muted);font-weight:400}.rw-route p{font-weight:650;font-size:16px;margin:4px 0 0}.rw-route p span{color:var(--rw-muted);margin:0 3px}.rw-quantity{display:grid;gap:0;text-align:right;margin-left:auto}.rw-quantity strong{font-size:23px;line-height:1.25}.rw-quantity strong small{margin-left:3px}.rw-quantity>span{font-size:12px;color:var(--rw-muted)}
.rw-reason{margin:14px 0 12px;background:#f9f5ef;border-left:3px solid #c39c65;padding:10px 12px;border-radius:0 6px 6px 0}.rw-reason span,.rw-reason small{font-size:12px;color:#88643b}.rw-reason p{margin:4px 0;font-size:15px;font-weight:550;white-space:pre-wrap}
.rw-fields{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:10px 16px;margin:0 0 12px}.rw-fields dt{font-size:12px;color:var(--rw-muted);margin-bottom:3px}.rw-fields dd{margin:0;font-size:14px;white-space:pre-wrap}.rw-wide{grid-column:1/-1}
.rw-progress{margin:14px 0;border:1px solid var(--rw-line);border-radius:9px;background:#f8faf9;padding:12px}.rw-progress ol{display:grid;grid-template-columns:repeat(6,minmax(0,1fr));list-style:none;margin:0;padding:0;gap:4px}.rw-progress li{position:relative;display:flex;flex-direction:column;align-items:center;gap:3px;text-align:center;color:var(--rw-muted);padding:0 3px}.rw-progress li:not(:last-child)::after{content:'';position:absolute;left:calc(50% + 12px);right:calc(-50% + 8px);height:2px;top:10px;background:#d5e1db}.rw-progress li[data-step=complete]::after{background:#8ab8a7}.rw-dot{display:grid;place-items:center;height:22px;width:22px;border:2px solid #b7c8c0;border-radius:50%;background:white;color:white;font-size:13px;font-weight:700;position:relative;z-index:1}.rw-progress [data-step=complete] .rw-dot{background:#16866d;border-color:#16866d}.rw-progress [data-step=current] .rw-dot{background:var(--rw-green);border:4px solid #c0e6d9;box-shadow:0 0 0 1px #16866d}.rw-progress [data-step=stopped] .rw-dot{background:#b76437;border-color:#b76437}.rw-progress [data-step=current]{color:var(--rw-green)}.rw-progress strong{font-size:13px;font-weight:600}.rw-progress small{font-size:11px;line-height:1.2}.rw-progress [data-step=current] small{font-weight:700}.rw-next{border-top:1px solid var(--rw-line);margin:10px 0 0;padding-top:10px;font-size:14px;color:var(--rw-green);font-weight:550}
.rw-scope,.rw-history{margin:12px 0;border:1px solid var(--rw-line);padding:10px 12px;border-radius:8px;background:#fff}.rw-scope summary,.rw-history summary{font-size:14px;font-weight:600;cursor:pointer;color:var(--rw-green)}.rw-scope ol{margin:8px 0 0;padding:0 0 0 20px;font-size:13px}.rw-scope li{padding:5px 0}.rw-scope li small{margin-left:10px;color:var(--rw-muted)}.rw-history{border:0;border-top:1px solid var(--rw-line);border-radius:0;margin:16px 0 0;padding:12px 0 0}.rw-records{margin-top:12px}.rw-changes h3{margin:14px 0 8px;font-size:14px}.rw-changes ul{list-style:none;padding:0;margin:0}.rw-changes li{padding:8px 10px;border-left:2px solid var(--rw-line);font-size:13px}.rw-changes p{margin:3px 0}.rw-changes small{color:var(--rw-muted)}
.rw-actions{justify-content:flex-start;gap:12px;margin:12px 0 0}.rw-actions a,.rw-all{color:var(--rw-green);font-size:14px;text-decoration:none;padding:7px 0}.rw-primary,.rw-secondary,.rw-danger,.rw-plain,.rw-error button{font:inherit;font-size:14px;font-weight:600;border:1px solid #96b7ad;background:#fff;color:var(--rw-green);min-height:44px;padding:8px 14px;border-radius:8px}.rw-primary{background:var(--rw-green);border-color:var(--rw-green);color:white}.rw-danger{color:#a34328;border-color:#ddbcb0}.rw-plain{border-color:transparent;background:none;padding:8px 3px}.rework-page button{cursor:pointer}.rework-page button:disabled{opacity:.55;cursor:not-allowed}.rework-page :is(button,summary,a,input,select,textarea):focus-visible{outline:2px solid #b17938;outline-offset:3px}
.rw-approval{border:1px solid #bfd6ca;background:#f7faf8;border-radius:9px;padding:14px;margin:16px 0 0;min-width:0;display:grid;gap:12px}.rw-approval legend{font-size:16px;font-weight:650;padding:0 6px}.rw-form-note{font-size:13px;color:var(--rw-muted);margin:0}.rw-submit{margin-top:0}.rw-submit .rw-primary{flex:0 1 auto}
.rw-error,.rw-notice,.rw-empty{padding:10px 12px;background:#f6ece7;color:#8d341f;border-radius:8px;font-size:14px}.rw-notice{background:#e5f4e9;color:#16643e}.rw-empty{background:#f3f7f5;color:#52695f;text-align:center;padding:38px 12px}.action-reason{font-size:13px;color:#8a4a17;margin:0}.rw-error button{margin-left:8px}
.rw-pagination{display:flex;align-items:center;justify-content:flex-end;gap:10px;flex-wrap:wrap;font-size:14px;color:var(--rw-muted);padding:10px 0}
@media(max-width:640px){.rework-page{padding:10px}.rework-header h1{font-size:21px}.rw-filters{gap:7px}.rw-filters button{flex-direction:column;align-items:flex-start;padding:9px;font-size:13px}.rw-filters b{font-size:21px}.rw-card{padding:12px}.rw-card-head,.rw-order-head{gap:8px}.rw-route{gap:8px}.rw-route p{font-size:15px}.rw-quantity strong{font-size:20px}.rw-status-filter{flex:1}.rw-progress{padding:10px 6px}.rw-progress ol{grid-template-columns:repeat(3,minmax(0,1fr));row-gap:12px}.rw-progress li:nth-child(3)::after{display:none}.rw-fields{gap:8px}.rw-actions{gap:8px}.rw-approval{padding:10px}.rw-submit .rw-primary{flex:1 1 100%}.rw-submit .rw-danger,.rw-submit .rw-plain{flex:1}}
</style>
