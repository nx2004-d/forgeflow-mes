<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import { useListDate } from '../use-mobile'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSession } from '../session'
import { api } from '../api'
import { formatMinute } from '../format-minute'
import { operationJournal } from '../operations'
import {
  actionNames, caseStatus, caseTitle, compareTasks, isWorker, ownTask, positiveId, sideNames, taskStatuses
} from '../coordination'
import CoordinationActions from '../components/CoordinationActions.vue'
import DepartmentRework from '../components/DepartmentRework.vue'
import '../styles/coordination.css'

const listDate=useListDate()

const route=useRoute(), router=useRouter(), session=useSession()
const base='/mes/coordination'
const root=ref(null)
const journal=operationJournal(sessionStorage,session.user.userId,'coordination')
const retry=ref(journal.read())
const filters = { ALL:'全部', PENDING:'待我办理', ESCALATED:'已上报', DONE:'已反馈' }
const status=ref('ALL'), page=ref(1), search=ref(''), term=ref('')
const create=computed(()=>route.query.workorderId!==undefined)
const inDetail=computed(()=>create.value||route.query.id!==undefined)
const record=ref(null), list=ref(null), loading=ref(false), saving=ref(false)
const editing=ref(false), error=ref(''), failure=ref(''), message=ref('')
const pages=computed(()=> Math.max(1,Math.ceil((list.value?.total || 0)/20)))
const busyReason=computed(()=>saving.value?'正在提交督办操作，请等待结果。':loading.value?'正在读取督办记录，请稍候。':'')
const disabledReason=computed(()=>saving.value ? busyReason.value
  : retry.value ? '上次提交结果未确认，请先在页面上方重试原操作。'
  : error.value ? '督办记录读取失败，请先刷新页面。' : '')
const isStaff=computed(()=>isWorker(record.value?.role))
const mine=computed(()=>record.value && ownTask(record.value))
const compare=computed(()=>record.value && compareTasks(record.value))
const headline=computed(()=>create.value?'发起催办':inDetail.value?(isStaff.value?'我的核对任务':'督办详情'):
  list.value?.admin?'督办记录':list.value?.supervisor?'主管工作台':'我的督办与核对')
const rowKey=item=>item.id+'-'+item.version+'-'+item.role
const statusName=item=>item.timedOut&&!isWorker(item.role) ? '进展超时' : caseStatus(item)
const history=computed(()=>{
  const events=record.value?.events||[]
  return isStaff.value?events.filter(e=>['accept','count'].includes(e.action)):events
})
let request, disposed=false
let returnStatus, scrollY=0
function back() {
  const query = status.value==='ALL'?{}:{status:status.value}
  router.replace({path:'/coordination',query})
}
function open(item) {
  scrollY=window.scrollY
  returnStatus=status.value
  router.push({path:'/coordination',query:{id:item.id,status:status.value}})
}
function select(lane) {
  status.value=lane;page.value=1
  load()
}
function find() {
  term.value=search.value.trim()
  page.value=1
  load()
}
async function move(to) {
  page.value=to
  await load()
  root.value?.scrollIntoView({block:'start'})
}
async function load(silent=false) {
  if(silent && (editing.value || saving.value || loading.value || document.hidden || create.value || retry.value))return
  request?.abort()
  const current=request=new AbortController()
  const signal=current.signal
  if(!silent) {
    loading.value=true; error.value=failure.value=''
    record.value=list.value=null
    editing.value=false
  }
  try {
    if(inDetail.value) {
      const id=create.value?route.query.workorderId:route.query.id
      if(!positiveId(id)||create.value && route.query.id!==undefined)throw Error('请从工单或督办列表选择记录。')
      const path=(create.value?'/orders/':'/cases/')+id
      const {data}=await api(base+path,{signal})
      if(signal.aborted||silent&&editing.value)return
      if(String(create.value?data?.orderId:data?.id)!==id)throw Error('未读取到对应记录，请返回列表核对。')
      record.value=data
    } else {
      const query={ search:term.value,status:status.value,page:page.value }
      const {data}=await api(base+'/cases',{query,signal})
      if(signal.aborted)return
      if(!Array.isArray(data?.rows))throw Error('未读取到督办列表，请重试。')
      list.value=data
      if(page.value>pages.value){page.value=pages.value;return load()}
    }
    error.value=''
  }catch(e) {
    if(signal.aborted)return
    error.value=e.message||'督办读取失败，请重试。'
    if(!editing.value)record.value=list.value=null
  }finally{
    if(request===current)loading.value=false
  }
}
function refresh() { load(true) }
async function manual() {
  if(editing.value && !window.confirm('重新读取会清除尚未提交的内容。确认刷新吗？'))return
  message.value=''
  await load()
}
async function post(action,body) {
  if(saving.value || loading.value || Boolean(retry.value)!==(action==='retry'))return
  request?.abort()
  const origin=route.fullPath
  saving.value=true;failure.value=message.value=''
  let saved
  try {
    if(action!=='retry') {
      if(retry.value || journal.read())return
      const path=action==='create'?'/cases':'/cases/'+record.value.id+'/'+action
      journal.prepare(base+path,body)
    }
    const response=await journal.send((url,{method,body:{operationId,...fields}})=>{
      if(method!=='POST'||!/^\/mes\/coordination\/cases(?:\/[1-9]\d*\/(take|assign|reassign|accept|count|progress|done|escalate|intervene))?$/.test(url)) {
        throw new Error('无法识别原操作，请重新读取。')
      }
      return api(url,{method,body:{...fields,requestId:operationId}})
    })
    saved=response?.data
  }catch(e){
    failure.value=e.message||'提交未完成，请重试。'
  }finally{
    retry.value=journal.read()
    saving.value=false
  }
  if(disposed || route.fullPath!==origin)return
  if(!saved){
    if(!failure.value)failure.value='请刷新督办记录，核实操作结果。'
    return
  }
  if(!positiveId(String(saved.id))){failure.value='请刷新并在督办记录中核实提交结果。';return}
  editing.value=false
  if(String(route.query.id)!==String(saved.id)){
    await router.replace({path:'/coordination',query:{id:saved.id}})
  }else{
    await load()
  }
  message.value=action==='retry'?'已确认原操作。':actionNames[action]+'成功。'
  window.dispatchEvent(new Event('forgeflow-coordination-changed'))
  root.value?.scrollIntoView({block:'start'})
}
watch(()=>route.fullPath,async()=>{
  if(route.path!=='/coordination')return
  message.value=''
  if(!inDetail.value || route.query.status)status.value=Object.hasOwn(filters,route.query.status)?route.query.status:'ALL'
  await load()
  await nextTick()
  if(inDetail.value)root.value?.scrollIntoView({block:'start'})
  else{
    if(returnStatus===status.value)window.scrollTo(0,scrollY)
    returnStatus=undefined
  }
},{immediate:true})
onMounted(()=>window.addEventListener('forgeflow-coordination-refresh',refresh))
onBeforeUnmount(()=>{
  disposed=true;request?.abort()
  window.removeEventListener('forgeflow-coordination-refresh',refresh)
})
</script>

<template>
<div ref="root" class="coord coordination-view">
  <div class="co-bar">
    <h1>{{ headline }}</h1>
    <div class="co-flex">
      <button v-if="inDetail" :disabled="saving" :aria-describedby="saving?'co-busy':undefined" @click="back">返回列表</button>
      <button :disabled="saving||loading" :aria-describedby="busyReason?'co-busy':undefined" @click="manual">刷新</button>
      <router-link v-if="!inDetail&&list?.admin" class="co-primary" to="/workshop?lane=TRACK">选择工单催办</router-link>
    </div>
  </div>

  <small v-if="busyReason" id="co-busy" class="action-reason" role="status">{{ busyReason }}</small>
  <DepartmentRework v-if="!inDetail && session.roles.includes('route_department_review')" />
  <section v-if="retry" class="co-notice" role="alert">
    <b>上次提交结果待确认</b>
    <p>{{ retry.body?.orderId ? '工单编号 '+retry.body.orderId : '督办编号 '+retry.url?.split('/').at(-2) }} ·
      {{ actionNames[retry.url?.split('/').at(-1)] || '发起催办' }}</p>
    <p>请先确认原操作。系统将使用相同的请求编号核实，避免重复登记。</p>
    <p v-if="failure" class="co-warning">{{ failure }}</p>
    <button :disabled="saving||loading" :aria-describedby="busyReason?'co-busy':undefined" @click="post('retry')">重试原操作</button>
  </section>
  <p v-if="error" role="alert" class="co-warning">{{ error }} 请刷新页面重新读取。</p>
  <p v-if="failure && !retry && (!record || !record.actions?.length && !create)" class="co-warning" role="alert">{{failure}}</p>
  <p v-if="message" role="status" class="co-success">{{message}}</p>
  <section v-if="!inDetail" class="co-panel">
    <form class="co-search" @submit.prevent="find">
      <input v-model="search" type="search" aria-label="流水号或工单号" placeholder="搜索流水号、工单号" maxlength="80">
      <button :disabled="loading" :aria-describedby="loading?'co-busy':undefined" type="submit">查询</button>
      <button v-if="term" type="button" @click="search='';find()">清除</button>
    </form>
    <div class="co-tabs" aria-label="督办状态">
      <button v-for="(title,key) in filters" :key="key" :aria-pressed="status===key" @click="select(key)">
        {{title}} <b v-if="key==='PENDING'&&list">{{list.pending}}</b>
      </button>
    </div>
    <template v-if="list">
      <p v-if="list.rows.length===0" class="co-empty">
        {{term?'没有匹配的督办。':status==='PENDING'?'当前没有待你办理的事项。':'当前分类暂无督办。'}}
      </p>
      <div v-for="item in list.rows" :key="item.id" class="case-line">
        <MobileOrderArt :order-id="item.orderId" :serial-no="item.serialNo || item.orderNo" :orders="list.rows" />
        <button class="co-row" @click="open(item)">
        <span class="co-main">
          <small>{{item.serialNo||item.workorderCode}} · 督办 #{{item.id}}</small>
          <strong>{{item.productName||item.workorderCode}}</strong>
        </span>
        <span class="co-source">{{item.department}} · {{caseTitle(item)}}<small>{{listDate(formatMinute(item.updatedAt))}}</small></span>
        <span class="co-tag" :class="{urgent:item.status==='ESCALATED',waiting:['待接手','待接收','待核对'].includes(caseStatus(item))}">{{statusName(item)}}</span>
        <span class="co-open">{{ item.actions?.length ? '去办理' : '查看' }} ›</span>
        </button>
      </div>
      <div class="co-pager">
        <small>共 {{list.total}} 条</small>
        <button :disabled="page<=1" @click="move(page-1)">上一页</button>
        <span>{{page}} / {{pages}}</span>
        <button :disabled="page>=pages" @click="move(page+1)">下一页</button>
        <small v-if="page<=1||page>=pages" class="action-reason action-reason--row page-boundary">
          {{ !list.total ? '暂无记录，请调整查询条件。' : pages===1 ? '只有一页，全部记录已显示。'
            : page<=1 ? '已是第一页，请点下一页。' : '已是最后一页，请点上一页。' }}
        </small>
      </div>
    </template>
  </section>

  <template v-else-if="record">
    <section class="co-panel co-summary">
      <div>
        <small>流水号 {{record.serialNo||'—'}} · {{record.workorderCode}}</small>
        <h2>{{record.productName || '生产工单'}}</h2>
      </div>
      <div v-if="!create">
        <small>督办 #{{record.id}} · {{caseTitle(record)}} · {{record.department}}</small>
        <div class="co-flex"><b>主管 {{ record.supervisorName }}</b>
          <span class="co-tag" :class="{urgent:record.status==='ESCALATED'}">{{statusName(record)}}</span>
        </div>
      </div>
    </section>
    <div class="co-columns">
      <section class="co-panel co-work">
        <template v-if="!create">
          <div class="co-slab">
            <h2>{{isStaff?'主管核对要求':'催办要求'}}</h2>
            <p>{{isStaff ? mine?.instruction || record.note : record.note}}</p>
          </div>
          <div v-if="isStaff && mine" class="co-proof">
            <b>第 {{record.round}} 轮 · {{sideNames[record.role]}}</b>
            <template v-if="mine.status==='SUBMITTED'">
              <strong>本人实点 {{mine.qty}} 件</strong>
              <p>{{mine.note}}</p>
              <small>回执已交给主管，后续需要复点时请查看新一轮待办。</small>
            </template>
          </div>
          <section v-if="compare" class="co-compare">
            <h2>收发核对{{record.round>0?' · 第 '+record.round+' 轮':''}}</h2>
            <p v-if="compare.rows[0]?.instruction" class="co-sub">{{compare.rows[0].instruction}}</p>
            <div v-if="compare.rows.length" class="co-pair">
              <div v-for="task in compare.rows" :key="task.side">
                <small>{{sideNames[task.side]}} · {{task.name}}</small>
                <strong>{{task.status==='SUBMITTED' ? task.qty+' 件' : taskStatuses[task.status]}}</strong>
                <p v-if="task.unavailable" class="co-warning">该账号当前无法办理，请主管改派或核对岗位权限。</p>
                <p>{{task.note}}</p>
              </div>
            </div>
            <p :class="compare.matched?'co-ok':'co-warning'">{{ compare.rows.length||record.role==='SUPERVISOR'?compare.message:'等待主管派发双方核对。' }}</p>
          </section>
          <p v-if="isStaff && mine?.status!=='SUBMITTED' && !record.actions?.length" class="co-warning">当前督办未开放核对，请等待主管安排后再接收或提交。</p>
          <p v-if="record.timedOut" class="co-warning">已超过 24 小时无进展，需管理员关注。</p>
          <p v-if="record.status==='ESCALATED'&&!record.timedOut&&record.role==='SUPERVISOR'" class="co-sub">已上报，等待管理员协调安排。</p>
          <p v-if="record.role==='ADMIN' && record.status==='NEW'" class="co-sub">等待指定主管接手。</p>
          <p v-if="record.role==='ADMIN' && record.status==='ACTIVE'" class="co-sub">主管正在跟进，请查看督办记录。</p>
          <p v-if="record.status==='DONE' && !isStaff" class="co-ok">已提交核实结果。原业务记录仍由相应岗位办理。</p>
        </template>
        <h2 v-else>选择工序和主管</h2>
        <CoordinationActions :key="create ? 'create' : rowKey(record)"
          :item="record" :create="create" :disabled-reason="disabledReason" :error="retry?'':failure"
          :requested-stage="String(route.query.stageId||'')" :requested-type="String(route.query.type||'')"
          @editing="editing=true" @post="post"/>
      </section>
      <section v-if="!create" class="co-panel co-events">
        <h2>{{isStaff?'本人记录':'督办记录'}}</h2>
        <p v-if="!history.length" class="co-sub">暂无记录</p>
        <article v-for="(entry,index) in history" :key="index">
          <strong>{{actionNames[entry.action]||'记录'}}{{entry.round>0?' · 第 '+entry.round+' 轮':''}}</strong>
          <small>{{formatMinute(entry.at)}} · {{entry.name}}</small>
          <p>{{entry.note}}</p>
        </article>
      </section>
      <section v-else class="co-panel co-events">
        <h2>办理流程</h2>
        <article><strong>指定主管</strong><p>主管收到催办后接手，反馈进展或上报协调。</p></article>
        <article><strong>交接核对</strong><p>收发双方独立清点，主管比对两份回执。数量不一致时可以重新派发复点。</p></article>
        <article><strong>回看记录</strong><p>督办记录保留办理时间和经办人，不替代原岗位的签收和质检操作。</p></article>
      </section>
    </div>
  </template>
</div>
</template>

<style scoped>
.case-line { display:contents }
@media(max-width:900px) {
  .case-line { display:flex; gap:9px; align-items:center; padding:9px; border-bottom:1px solid var(--mes-line) }
  .case-line .co-row { flex:1; min-width:0; grid-template-columns:minmax(0,1fr) auto; padding:0; gap:4px; border:0 }
  .case-line .co-main small { font-size:15px; color:#173b35; font-weight:700 }
  .case-line .co-main strong { font-size:13px; font-weight:400 }
  .case-line .co-tag { grid-area:1/2 }
  .case-line .co-open { display:grid; place-items:center; min-height:44px; border-radius:6px; color:white; background:#006b59; padding:0 6px }
}
</style>
