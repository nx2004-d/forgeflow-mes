<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import { workshopGalleryRow } from '../order-gallery'
import { useListDate } from '../use-mobile'
import { computed, inject, onMounted, onBeforeUnmount, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, label } from '../api'
import { formatMinute } from '../format-minute'
import { workshopPersonalOnly } from '../router'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { workerLanes, supervisorLanes, issueTypes, elapsed, countText, rate, threshold, destination, taskTitle, instruction } from '../workshop'
import { reworkStates } from '../rework-workbench'
import WorkshopTrace from '../components/WorkshopTrace.vue'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import { dateRange } from '../filter-dates'
import '../styles/workshop.css'

const listDate=useListDate()

const session=useSession(),router=useRouter(),route=useRoute()
const canManage=!workshopPersonalOnly(session)&&session.can('mes:route:manage')
const manage=ref(canManage && route.query.view!=='mine')
const rangeKey='forgeflow-workshop-date-range-'+session.user.userId
function restoreRanges(){
  try{return JSON.parse(sessionStorage.getItem(rangeKey))||{}}catch{return {}}
}
const savedRanges=restoreRanges()
const ranges=ref({mine:dateRange(savedRanges.mine),manager:dateRange(savedRanges.manager)})
const rangeMode=computed(()=>manage.value?'manager':'mine')
const range=computed(()=>ranges.value[rangeMode.value])
const lanes=computed(()=>manage.value?supervisorLanes:workerLanes)
const inbox=inject('coordinationInbox',null)
const lane=ref(lanes.value.some(([key])=>key===route.query.lane)?route.query.lane:manage.value?(route.query.search?'TRACK':'ISSUE'):'WAIT')
const data=ref(null),loading=ref(false),error=ref(''),message=ref(''),page=ref(1)
const search=ref(String(route.query.search||'').slice(0,80)),term=ref(search.value),filterDept=ref(manage.value && lane.value==='TRACK' ? String(route.query.department||'').slice(0,80) : '')
const issueType=ref(''),issueStage=ref(''),reworkStatus=ref(''),issueStages=ref([])
const activeReworkStates=reworkStates.filter(([key])=>['PENDING','WAIT_RETURN','WAIT_RECEIVE','IN_PROGRESS','WAIT_REINSPECT'].includes(key))
const issueLane=computed(()=>manage.value&&lane.value==='ISSUE')
const hasIssueFilters=computed(()=>issueLane.value&&!!(issueType.value||issueStage.value||reworkStatus.value))
const day=ref(''),hourKey='forgeflow-workshop-hours-'+session.user.userId
function savedHours(){try{return threshold(localStorage.getItem(hourKey)) || 24}catch{return 24}}
const hours=ref(savedHours()),draftHours=ref(hours.value)
const traceId=ref(null),shift=ref(null),selected=ref(''),reason=ref(''),saving=ref(false),shiftError=ref(''),conflict=ref('')
const journal=operationJournal(sessionStorage,session.user.userId,'workshop-shifts')
const retry=ref(journal.read())
const pending=computed(()=>loading.value||saving.value)
const pendingReason=computed(()=>loading.value?'正在核对当前任务，请稍候。':saving.value?'正在处理交接，请等待结果。':'')
const traceAllowed=computed(()=>!workshopPersonalOnly(session)&&(manage.value||data.value?.trace))
const pager=computed(()=>Math.max(1, Math.ceil((data.value?.total || 0)/(data.value?.pageSize || 25))))
const rows=computed(()=>(data.value?.rows||[]).map(row=>({...workshopGalleryRow(row),
  link:destination(row,name=>router.hasRoute(name) && (name!=='plating'||session.can('mes:plating:manage','mes:plating:work'))
    && (name==='rework'||!['RETURN_HOLD','PAUSED','ROUTE'].includes(row.kind)||session.can('badge:flow:rework:approve'))),
  title:taskTitle(row,lane.value)})))
const queueTotal=computed(()=>(data.value?.backlog||[]).reduce((s,d)=>s+Number(d.orders),0))
const peak=computed(()=>Math.max(1,...(data.value?.backlog||[]).map(d=>Number(d.orders))))
const deptName=computed(()=>data.value?.backlog?.find(item=>item.code===filterDept.value)?.name || filterDept.value)
let timer,request
async function load(silent=false){
  if (silent && (pending.value||document.hidden||traceId.value||shift.value))return
  request?.abort()
  const current=request=new AbortController()
  if(!silent){loading.value=true;data.value=null}
  error.value=''
  const query={lane:lane.value,search:term.value,page:page.value,...range.value}
  if(manage.value)Object.assign(query,{hours:hours.value,day:day.value,department:filterDept.value})
  if(issueLane.value)Object.assign(query,{issueType:issueType.value,issueStage:issueStage.value,reworkStatus:reworkStatus.value})
  try{
    const reply=await api('/mes/workshop/'+(manage.value?'overview':'tasks'),{query,signal:current.signal})
    if(request!==current)return
    if(!Array.isArray(reply.data?.rows)||!reply.data?.counts)throw Error('未读取到任务清单，请重试。')
    data.value=reply.data
    if(issueLane.value)issueStages.value=reply.data.issueStages||reply.data.backlog||[]
    if(page.value>pager.value){page.value=pager.value;await load()}
  }catch(e){
    if(!current.signal.aborted){error.value=e.message || '读取车间任务失败，请重试。';data.value=null}
  }finally{if(request===current)loading.value=false}
}
function changeLane(key,dept=''){
  lane.value=key;page.value=1;filterDept.value=dept;message.value=conflict.value=''
  if(!issueLane.value)issueType.value=issueStage.value=reworkStatus.value=''
  load()
}
function switchMode(isManager){
  if(isManager===manage.value||pending.value)return
  manage.value=isManager;search.value=term.value=''
  router.replace({query:{...route.query,view:isManager?undefined:'mine',lane:undefined,search:undefined,department:undefined}})
  changeLane(isManager?'ISSUE':'WAIT')
}
function submit(){
  term.value=search.value.trim();page.value=1;load()
}
function applyRange(value){
  ranges.value[rangeMode.value]=dateRange(value)
  try{sessionStorage.setItem(rangeKey,JSON.stringify(ranges.value))}catch{/* Keep the value for the current visit. */}
  submit()
}
function filterIssues(changed){
  if(changed==='type'&&issueType.value!=='ROUTE')reworkStatus.value=''
  if(changed==='status'&&reworkStatus.value)issueType.value='ROUTE'
  page.value=1;load()
}
function clearSearch(){
  filterDept.value=search.value=term.value=issueType.value=issueStage.value=reworkStatus.value=''
  submit()
}
function applyHours(){
  const value=threshold(draftHours.value)
  if(value==null)return
  hours.value=value
  try{localStorage.setItem(hourKey,String(value))}catch{/* Keep the value for the current visit. */}
  page.value=1;load()
}
function inspectDept(dept){
  search.value=term.value=''
  changeLane('TRACK',dept)
  document.getElementById('workshop-list')?.scrollIntoView({block:'start'})
}
function openTrace(row){traceId.value=row.orderId}
function refresh(){load(true)}
function move(n){page.value=n;load();document.getElementById('workshop-list')?.scrollIntoView({block:'start'})}
async function handover(row) {
  const url='/mes/workshop/shift/'+row.kind+'/'+row.refId
  saving.value=true;message.value=shiftError.value=conflict.value=''
  try{
    const result=(await api(url)).data
    if(String(result.orderId)!==String(row.orderId)||String(result.ownerId)!==String(row.ownerId)
       || (row.kind==='RECEIPT'&&Number(result.remaining)!==Number(row.quantity))
       || Number(result.attemptNo)!==Number(row.attemptNo))throw Error('任务已变化，请刷新任务列表。')
    shift.value={...row,...result,url};selected.value=reason.value=''
  }catch(e){
    conflict.value=e.message
    await load()
  }
  finally{saving.value=false}
}
async function assign(){
  if(saving.value)return
  const item=shift.value
  saving.value=true;message.value=shiftError.value=error.value=''
  try{
    if(!retry.value)journal.prepare(item.url,{toUser:selected.value,reason:reason.value.trim(),ownerId:item.ownerId,
      revision:item.revision,attemptNo:item.attemptNo,lineHash:item.lineHash})
    await journal.send(api)
    message.value='交接已记录，请提醒接手人在「我的任务」核对。'
    shift.value=null
    await load()
  }catch(e){
    if(e.code===409&&!e.uncertain){
      shift.value=null
      conflict.value=e.message
      await load()
    }else if(shift.value)shiftError.value=e.message
    else error.value=e.message
  }finally{retry.value=journal.read();saving.value=false}
}
onMounted(()=>{
  load();timer=setInterval(refresh,60000);window.addEventListener('focus',refresh)
  window.addEventListener('forgeflow-rework-changed',refresh)
  document.addEventListener('visibilitychange',refresh)
})
onBeforeUnmount(()=>{
  request?.abort();clearInterval(timer);window.removeEventListener('focus',refresh)
  window.removeEventListener('forgeflow-rework-changed',refresh)
  document.removeEventListener('visibilitychange',refresh)
})
</script>

<template>
<div class="workshop-view">
  <div class="ws-head">
    <div v-if="canManage" class="ws-mode" aria-label="车间视图">
      <button type="button" :aria-pressed="!manage" @click="switchMode(false)">我的任务</button>
      <button type="button" :aria-pressed="manage" @click="switchMode(true)">主管看板</button>
    </div>
    <h1 v-else>我的任务</h1>
    <router-link v-if="router.hasRoute('lots')" class="ws-notice" :to="{ name:'lots' }">查看批次作业</router-link>
    <router-link v-if="router.hasRoute('workshop-alerts')" class="ws-notice" :to="{name:'workshop-alerts',query:manage?{}:{notice:1}}">{{manage?'查看生产预警':'我的提醒'}}</router-link>
    <router-link v-if="inbox" class="ws-notice" to="/coordination">督办核对{{inbox.pending?' · '+inbox.pending:''}}</router-link>
    <button type="button" :disabled="pending" @click="load()">刷新</button>
    <small v-if="pending" class="action-reason action-reason--row" role="status">{{pendingReason}}</small>
  </div>
  <details v-if="manage" class="ws-summary">
    <summary>生产日报与积压
      <span v-if="data">完工 {{ countText(data.packed.pieces) }} 件 · 在途 {{ queueTotal }} 单</span>
    </summary>
    <div class="ws-dashboard">
    <section class="ws-daily" aria-label="生产日报">
      <div class="ws-line">
        <h2>生产日报</h2>
        <label><input aria-label="选择日报日期" type="date" :value="day||data?.today" :max="data?.today" min="1000-01-01"
          @change="day=$event.target.value;load()"></label>
        <button v-if="day" type="button" @click="day='';load()">今天</button>
      </div>
      <template v-if="data">
        <dl class="ws-metrics">
          <div v-for="[key,title] of [['packed','生产完工'],['shipped','实际出货']]" :key="key">
            <dt>{{ title }}</dt>
            <dd>{{ countText(data[key].pieces) }} <small>件</small></dd>
            <dd>{{ data[key].orders }} 单<span v-if="data[key].unknown">，其中 {{ data[key].unknown }} 单件数待核对</span></dd>
          </div>
          <div><dt>初检不良率</dt><dd>{{ rate(data.quality) }}</dd>
            <dd>{{ countText(data.quality.rejected) }} 不良 / {{ countText(data.quality.inspected) }} 检查件次</dd>
          </div>
        </dl>
        <p v-if="Number(data.quality.unverified)>0" class="ws-warning">旧包装或上色混批有 {{ data.quality.unverified }} 件来源待核对。请先核实原批次，暂不用于绩效评价。</p>
        <details class="ws-facts"><summary>查看统计口径</summary>
          <p>完工按当日完成包装品检的工单计，实际出货按出货单加减签收差异。数量不明时只计订单。初检不良率用当日各工序初检不良件次除以初检件次，同一件产品经过不同工序可分别计入。</p>
          <p>下方积压与预警显示当前情况，可按开单日期筛选。日报日期只影响本节的完工、出货与不良率。停留从交到该工序时起算，缺少交接时间时从签收时起算。交期已过指要求交付日早于今天且尚未发货。</p>
        </details>
      </template>
    </section>
    <section class="ws-backlog" aria-label="当前部门积压">
      <div class="ws-line"><h2>当前积压 <small v-if="data">{{ queueTotal }} 单</small></h2>
        <small v-if="data">{{ formatMinute(data.asOf) }} 更新</small>
      </div>
      <small v-if="range.dateFrom">已按所选开单日期筛选</small>
      <div v-if="data?.backlog?.length" class="ws-bars">
        <button type="button" v-for="dept in data.backlog" :key="dept.code" @click="inspectDept(dept.code)" :title="'查看'+dept.name+'在途订单'">
          <span>{{ dept.name }}</span><span class="ws-track"><i :style="{width:(dept.orders/peak*100)+'%'}"></i></span>
          <strong>{{ dept.orders }} 单</strong><span :class="{danger:dept.stalled>0}">{{ dept.stalled }} 超时</span>
        </button>
      </div>
      <p v-else-if="data">暂无在途工单</p>
    </section>
    </div>
  </details>
  <section id="workshop-list" class="ws-list" aria-label="车间清单">
    <nav class="ws-tabs" :class="{'ws-manage':manage}" aria-label="任务分类">
      <button v-for="[key,title] in lanes" :key="key" type="button" :aria-pressed="lane===key"
        @click="changeLane(key)"><span>{{title}}</span><b>{{ data?.counts[key] ?? '—' }}</b></button>
    </nav>
    <form class="ws-search ws-date-search" @submit.prevent="submit">
      <input type="search" aria-label="按流水号或工单号查询" v-model="search" maxlength="80" placeholder="流水号或工单号">
      <DateRangeFilter :model-value="range" :label="manage?'开单日期':'到岗日期'" :disabled="pending" @update:model-value="applyRange" />
      <button class="ws-primary" :disabled="pending" :aria-describedby="pending?'ws-pending':undefined">查询</button>
    </form>
    <div v-if="range.dateFrom||term||filterDept||hasIssueFilters" class="ws-date-filters">
      <DateRangeSummary :model-value="range" :label="manage?'开单':'到岗'" :disabled="pending" @clear="applyRange()" />
      <small v-if="range.dateFrom&&data" class="ws-date-count">{{data.total}} 条</small>
      <button v-if="term||filterDept||hasIssueFilters" type="button" @click="clearSearch">清空</button>
    </div>
    <div v-if="issueLane" class="ws-issue-filters" aria-label="生产异常筛选" role="group">
      <label>异常类型<select v-model="issueType" @change="filterIssues('type')">
        <option value="">全部类型</option><option v-for="[key,title] in issueTypes" :key="key" :value="key">{{title}}</option>
      </select></label>
      <label>当前工序<select v-model="issueStage" @change="filterIssues('stage')">
        <option value="">全部工序</option><option v-for="dept in issueStages" :key="dept.code" :value="dept.code">{{dept.name}}</option>
      </select></label>
      <label>返工状态<select v-model="reworkStatus" @change="filterIssues('status')">
        <option value="">全部状态</option><option v-for="[key,title] in activeReworkStates" :key="key" :value="key">{{title}}</option>
      </select></label>
    </div>
    <form v-if="manage && lane==='LATE'" class="ws-limit" @submit.prevent="applyHours">
      <label>停留满 <input v-model="draftHours" type="number" min="1" max="720" step="1" aria-label="预警小时数"> 小时预警</label>
      <button :disabled="!threshold(draftHours)||pending" :aria-describedby="pending?'ws-pending':undefined">应用</button>
      <small>保存在本机当前账号</small>
      <span v-if="!threshold(draftHours)" class="action-reason">请填写 1 到 720 的整数。</span>
    </form>
    <small v-if="pending" id="ws-pending" class="action-reason">{{pendingReason}}</small>
    <p v-if="filterDept" class="ws-note">正在查看{{ deptName }}的在途订单</p>
    <p v-if="lane==='SHIFT'" class="ws-note">工序交接只调整值班负责人。电镀派单仅更换未签收部分的签收人。质检续办和复检请在<router-link to="/quality">质量中心</router-link>指定接手人。</p>
    <p v-if="lane==='TRACK'" class="ws-note">默认列出在途工单。按流水号或工单号可查询历史记录。</p>
    <div v-if="retry&&!shift" class="ws-warning" role="alert">上次交接结果尚未确认，请先重试原操作。
      <button type="button" @click="assign" :disabled="saving">重试交接</button>
      <small v-if="saving" class="action-reason">{{pendingReason}}</small>
    </div>
    <p v-if="message" role="status" class="ws-success">{{message}}</p>
    <p v-if="conflict" class="ws-warning" role="alert">{{conflict}}</p>
    <div v-if="error" class="ws-warning" role="alert">{{ error }}
      <button type="button" :disabled="pending" @click="load()">重新读取</button>
      <small v-if="pending" class="action-reason">{{pendingReason}}</small>
    </div>
    <p v-if="data&&!rows.length" class="ws-empty">{{ term||hasIssueFilters||range.dateFrom?'没有匹配的记录，请核对编号或调整筛选条件。':'当前分类暂无任务。' }}</p>
    <article v-for="row of rows" :key="row.galleryKey" class="ws-item">
      <MobileOrderArt :order-id="row.orderId" :serial-no="row.rootSerialNo || row.serialNo || row.orderNo" :gallery-key="row.galleryKey" :gallery-label="row.galleryLabel" :orders="rows" />
      <div class="ws-ident">
        <button v-if="traceAllowed" class="ws-serial" type="button" @click="openTrace(row)" :aria-label="'追溯工单'+(row.serialNo||row.orderNo)">{{row.rootSerialNo||row.serialNo||row.orderNo}}</button>
        <strong v-else class="ws-serial">{{row.rootSerialNo||row.serialNo||row.orderNo}}</strong>
        <small v-if="row.batchCode">批次 {{row.batchCode}}</small>
        <small v-if="row.serialNo">{{row.orderNo}}</small>
        <small v-if="row.sourceBatch||row.batchKey">批次 {{row.sourceBatch||row.batchKey}}</small>
        <small v-if="row.kind==='RECEIPT'">交接单 {{row.refId}}<template v-if="row.handoffLineId"> · 明细 {{row.handoffLineId}}</template></small>
        <small v-if="['PLATING','DEFECT'].includes(row.kind)">质检记录 {{row.refId}}</small>
      </div>
      <div class="ws-task">
        <div class="ws-row"><strong>{{row.stageName||label(row.flowStatus)}}</strong>
          <span :class="['ws-state',{urgent:['ISSUE','LATE','DUE'].includes(lane)}]">{{row.kind==='TRACK'?label(row.stageStatus||row.flowStatus):row.title}}</span>
        </div>
        <p v-if="row.lotStatus">{{row.lotStatus}}</p>
        <p v-if="row.note">{{row.note}}</p>
        <p v-if="row.reviewCount>0">已有 {{row.reviewCount}} 次核对记录，仍有差额待处理。</p>
        <p v-if="instruction(row)" class="ws-help">{{instruction(row)}}</p>
        <p v-if="row.owner" class="ws-owner">{{String(row.ownerId)===String(session.user.userId)?'由我负责 · ':''}}{{row.owner}}</p>
        <p v-else-if="row.stageName" class="ws-owner">待{{row.stageName}}岗位确认</p>
      </div>
      <div class="ws-time">
        <strong v-if="row.quantity!=null"><small v-if="['STAGE','LATE','DUE','TRACK','PRINT','ROUTE'].includes(row.kind)">订单总量</small>{{countText(row.quantity)}} 件</strong>
        <small v-else>件数待核对</small>
        <small v-if="row.inspected!=null">检查 {{row.inspected}} 件</small>
        <small v-if="row.dueDate" :class="{danger:row.dueDate<data?.today && row.kind!=='TRACK'}">交期 {{listDate(row.dueDate)}}</small>
        <small v-if="row.waitingMinutes!=null && !['SHIPPED','CLOSED','CANCELED'].includes(row.flowStatus)" :class="{danger:row.waitingMinutes>=hours*60}">{{lane==='ISSUE'?'等待':'停留'}} {{elapsed(row.waitingMinutes)}}</small>
        <small v-if="row.sinceAt">{{listDate(formatMinute(row.sinceAt))}}</small>
      </div>
      <div class="ws-actions">
        <button v-if="lane==='SHIFT'" class="ws-primary" :disabled="pending||!!retry" @click="handover(row)">指定接手人</button>
        <router-link v-else-if="row.link && lane!=='TRACK'" :to="row.link" class="ws-primary">{{row.link.name==='rework'?'查看返工':row.kind==='RECEIPT'?'去签收':row.kind==='PLATING'?'去派单':'打开工作台'}}</router-link>
        <small v-else-if="!traceAllowed" class="danger">此账号不能进入对应工作台，请主管核对岗位权限。</small>
        <small v-if="lane==='SHIFT' && (pending||retry)" class="action-reason action-reason--row">
          {{pendingReason || '上次交接结果未确认，请先重试原交接。'}}
        </small>
        <router-link v-if="manage && inbox?.admin && row.orderId && !['SHIPPED','CLOSED','CANCELED'].includes(row.flowStatus)"
          :to="{name:'coordination',query:{workorderId:row.orderId,stageId:row.stageId||undefined,type:row.kind==='DIFFERENCE'?'CHECK':undefined}}">
          {{row.kind==='DIFFERENCE'?'发起收发核对':'发起催办'}}
        </router-link>
        <button v-if="traceAllowed" @click="openTrace(row)">查看全程</button>
      </div>
    </article>
    <nav v-if="data&&pager>1" class="ws-pages" aria-label="任务翻页">
      <button :disabled="page===1||pending" @click="move(page-1)">上一页</button>
      <span>{{page}} / {{pager}}</span>
      <button :disabled="page>=pager||pending" @click="move(page+1)">下一页</button>
      <small v-if="pending||page===1||page>=pager" class="action-reason action-reason--row page-boundary">
        {{pendingReason || (page===1?'已是第一页，请点下一页。':'已是最后一页，请点上一页。')}}
      </small>
    </nav>
  </section>
  <WorkshopTrace v-if="traceId" :order-id="traceId" @close="traceId=null"/>
  <el-dialog v-if="shift" :model-value="true" title="指定接手人" width="min(95vw,470px)" append-to-body
    :close-on-click-modal="false" :show-close="!saving" :close-on-press-escape="!saving" @close="shift=null">
    <form class="ws-shift" @submit.prevent="assign">
      <strong>{{shift.serialNo||shift.orderNo}}　{{shift.stageName}}　{{shift.owner}}</strong>
      <p>{{shift.kind==='RECEIPT'?'只转交本次尚未签收的 '+countText(shift.quantity)+' 件。签收后由接手人负责实收数量。':'调整本轮工序的值班负责人，保留原签收人和派工明细，不改变工序权限。'}}</p>
      <label>接手人
        <select v-model="selected" required :disabled="saving||!!retry">
          <option disabled value="">选择同一岗位在岗人员</option>
          <option v-for="person in shift.candidates" :key="person.userId" :value="person.userId">{{person.nickName}} · {{person.userId}}</option>
        </select>
      </label>
      <p v-if="!shift.candidates.length" class="action-reason">暂无可接手的同岗人员，请主管核实部门、在岗状态与业务权限。</p>
      <label>交接原因<textarea v-model="reason" required maxlength="300" rows="3" placeholder="填写交接原因和剩余工作" :disabled="saving||!!retry"></textarea></label>
      <p v-if="shiftError" class="danger" role="alert">{{shiftError}}</p>
      <small v-if="saving" class="action-reason">{{pendingReason}}</small>
      <small v-else-if="retry" class="action-reason">上次交接结果未确认，接手人和原因暂不能修改。请重试原交接。</small>
      <small v-else-if="shift.candidates.length && (!selected||!reason.trim())" class="action-reason">
        {{!selected?'请选择接手人。':'请填写交接原因。'}}
      </small>
      <button class="ws-primary" :disabled="saving||!selected||!reason.trim()">{{retry?'重试原交接':'确认交接'}}</button>
    </form>
  </el-dialog>
</div>
</template>

<style scoped>
.ws-date-search>input,.ws-date-search>.ws-primary {height:44px}
.ws-date-filters {display:flex;align-items:center;flex-wrap:wrap;gap:8px;padding-bottom:10px}
.ws-date-count {margin-left:auto}
</style>
