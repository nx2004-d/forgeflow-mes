<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { alertInboxOnly } from '../router'
import { operationJournal } from '../operations'
import { formatMinute } from '../format-minute'
import { alertEndpoint,alertKinds,alertStates,alertRisks,alertLevels,alertQuery,alertLink,formatSeconds } from '../workshop-alerts'
import WorkshopAlertEditor from '../components/WorkshopAlertEditor.vue'

const router=useRouter(),route=useRoute(),session=useSession()
const journal=operationJournal(sessionStorage,session.user.userId,'alerts:workshop')
const pending=ref(journal.read()),editing=ref(null),saving=ref(false),loading=ref(false)
const error=ref(''),message=ref(''),editError=ref(''),data=ref(null)
const blank={search:'',code:'',kind:'',owner:'',minMinutes:'',risk:''}
const filters=reactive({...blank,search:String(route.query.search||'')})
const current=ref({scope:'OPEN',page:1,notice:['1','true'].includes(route.query.notice),search:filters.search})
const filtering=ref(!!filters.search)
const inboxOnly=computed(()=>alertInboxOnly(session)||data.value?.inboxOnly===true)
const history=computed(()=>current.value.scope==='HISTORY')
const pages=computed(()=>Math.ceil((data.value?.total||0)/(data.value?.pageSize||30)))
const links={lots:'核对批次',samples:'查看样品','shipping-customers':'查看售后',order:'查看原单',shipping:'核对出货'}
function canVisit(name){
  return router.hasRoute(name) && (name!=='order'||session.can('mes:pro:workorder:query','mes:pro:workorder:list'))
}
const items=computed(()=>(data.value?.rows||[]).map(row=>({...row,link:alertLink(row,canVisit)})))
const canEdit=computed(()=>!inboxOnly.value && !history.value && !loading.value && !pending.value)
async function load(changes={},keepMessage=false){
  if(loading.value || saving.value)return
  error.value=''
  if(!keepMessage)message.value=''
  let query
  try{query=alertQuery({...current.value,...changes,...(inboxOnly.value?{notice:true}:{})})}catch(e){error.value=e.message;return}
  loading.value=true
  try{
    const reply=await api(alertEndpoint,{query})
    if(reply.data.inboxOnly)query.notice=true
    current.value=query
    data.value=reply.data
  }catch(e){data.value=null;error.value=e.message}
  finally{loading.value=false}
}
function reset(){
  Object.assign(filters,blank)
  load({...filters,page:1})
}
function open(action,row){
  if(!canEdit.value)return
  message.value=error.value=editError.value=''
  editing.value={action,row}
}
function close(){
  if(!saving.value)editing.value=null
}
async function save(request){
  if(saving.value||loading.value||inboxOnly.value||history.value)return
  saving.value=true
  error.value=editError.value=message.value=''
  try{
    if(request&&!pending.value)journal.prepare(request.url,request.fields)
    const record=journal.read()
    const match=record?.url?.match(/^\/mes\/workshop\/alerts\/(policy|orders\/[1-9]\d*\/(deadline|pause|resume))$/)
    if(!match||record.method||!/^[a-f0-9-]{36}$/i.test(record.body?.operationId))
      throw new Error('原操作记录无效，请联系主管核对。')
    await journal.send(api,({data})=>{
      if(data?.operationId!==record.body.operationId || data?.action!==(match[2]||match[1]).toUpperCase()
          || data?.version!==record.body.expectedVersion+1)throw new Error('操作回执与提交内容不符，请核对原操作。')
    })
    editing.value=null
    message.value='调整已保存。'
  }catch(e){
    if(editing.value)editError.value=e.message
    else error.value=e.message
    return
  }finally{
    saving.value=false
    pending.value=journal.read()
  }
  await load({},true)
}
onMounted(()=>load())
</script>
<template>
  <section class="alerts" aria-label="生产预警">
    <header class="line">
      <div class="title">
        <h1>{{current.notice?'我的提醒':'生产预警'}}</h1>
        <p v-if="data">{{current.notice?'本人站内提醒':data.global?'全部可见工序':'本人及岗位事项'}} · {{data.total}} 项 · {{formatMinute(data.serverTime)}}</p>
      </div>
      <button type="button" @click="load()" :disabled="loading||saving">刷新</button>
      <button v-if="data?.canManage && canEdit" type="button" @click="open('policy')">设置工序时限</button>
      <small v-if="loading||saving" class="action-reason" role="status">{{saving?'正在保存本次调整…':'正在查询生产提醒…'}}</small>
    </header>
    <nav class="controls" aria-label="事项范围">
      <button type="button" :aria-pressed="!history" @click="load({scope:'OPEN',page:1})">当前事项</button>
      <button type="button" :aria-pressed="history" @click="load({scope:'HISTORY',page:1})">历史记录</button>
      <button v-if="!inboxOnly" type="button" :aria-pressed="!!current.notice" @click="load({notice:!current.notice,page:1})">我的提醒</button>
      <button type="button" :aria-expanded="filtering" @click="filtering=!filtering">筛选条件</button>
    </nav>
    <details v-if="!inboxOnly" class="explanation">
      <summary>计时说明</summary>
      <p>生产计时已扣除暂停时间。暂停期间，异常等待和交期继续计算。预计完成时间按主管填写的北京时间显示。</p>
    </details>
    <form v-if="filtering" class="filters" @submit.prevent="load({...filters,page:1})">
      <label>生产流水号<input aria-label="生产流水号" v-model.trim="filters.search" maxlength="18" inputmode="numeric"></label>
      <label v-if="!inboxOnly">工序<select aria-label="工序" v-model="filters.code"><option value="">全部工序</option>
        <option v-for="p in data?.policies" :key="p.code" :value="p.code">{{p.name}}</option>
      </select></label>
      <label>事项类型<select aria-label="事项类型" v-model="filters.kind"><option value="">全部类型</option>
        <option v-for="(label,kind) in alertKinds" :key="kind" :value="kind">{{label}}</option>
      </select></label>
      <label v-if="!inboxOnly">负责人<input aria-label="负责人" v-model.trim="filters.owner" maxlength="100" placeholder="输入姓名"></label>
      <label>至少等待分钟<input aria-label="至少等待分钟" v-model.trim="filters.minMinutes" inputmode="numeric"></label>
      <label>交期风险<select aria-label="交期风险" v-model="filters.risk"><option value="">全部交期</option>
        <option v-for="(label,risk) in alertRisks" :key="risk" :value="risk">{{label}}</option>
      </select></label>
      <button type="button" @click="reset">重置筛选</button>
      <button type="submit" class="primary">查询</button>
    </form>
    <p v-if="error" class="action-reason" role="alert">{{error}}</p>
    <p v-if="message" class="success" role="status">{{message}}</p>
    <div v-if="pending&&!editing&&!inboxOnly&&!history" class="line">
      <p class="action-reason">上次保存结果尚未确认，请核对原操作。</p>
      <button v-if="!saving&&!loading" type="button" @click="save()">重试原操作</button>
    </div>
    <p v-if="data&&!loading&&!items.length" class="empty">当前条件下没有{{history?'历史记录':current.notice?'站内提醒':'待办事项'}}。</p>
    <div class="items" :aria-busy="loading">
      <article v-for="row in items" :key="row.key">
        <div class="line">
          <strong><span v-if="row.serialNo">#{{row.serialNo}} · </span>{{row.name}}</strong>
          <span class="status" :class="{done:row.status==='RESOLVED'}">{{alertStates[row.status]}}</span>
        </div>
        <h2>{{alertKinds[row.kind]}}<span v-if="row.batchNo"> · {{row.batchNo}}</span><span v-if="row.quantity!=null"> · {{row.quantity}} 件</span></h2>
        <p v-if="row.owner">负责人 {{row.owner}}</p>
        <p v-if="row.reason" class="reason">{{row.reason}}</p>
        <div v-if="row.level||row.risk" class="tags">
          <span v-if="row.level">已提醒{{alertLevels[row.level]}}</span>
          <span v-if="row.risk" :class="{late:row.risk==='OVERDUE'}">{{alertRisks[row.risk]}}</span>
        </div>
        <dl v-if="row.elapsedSeconds!=null||row.waitSeconds!=null||row.pausedSeconds!=null">
          <div v-if="row.elapsedSeconds!=null"><dt>生产计时</dt><dd>{{formatSeconds(row.elapsedSeconds)}}</dd></div>
          <div v-if="row.pausedSeconds!=null"><dt>已暂停</dt><dd>{{formatSeconds(row.pausedSeconds)}}</dd></div>
          <div v-if="row.waitSeconds!=null"><dt>异常等待</dt><dd>{{formatSeconds(row.waitSeconds)}}</dd></div>
        </dl>
        <p v-if="row.dueAt||row.requestDate" class="dates">
          <span v-if="row.dueAt">预计完成 {{formatMinute(row.dueAt)}}</span>
          <span v-if="row.requestDate">交期 {{formatMinute(row.requestDate)}}</span>
        </p>
        <p class="dates"><span v-if="row.startedAt">开始 {{formatMinute(row.startedAt)}}</span>
          <span v-if="row.endedAt">结束 {{formatMinute(row.endedAt)}}</span></p>
        <div class="line actions">
          <router-link v-if="row.link" :to="row.link">{{links[row.link.name]}}</router-link>
          <template v-if="canEdit">
            <button v-if="row.canAdjust" type="button" @click="open('deadline',row)">调整预计完成</button>
            <button v-if="data.canManage&&row.canPause" type="button" @click="open('pause',row)">整单暂停</button>
            <button v-if="data.canManage&&row.canResume" type="button" @click="open('resume',row)">整单恢复</button>
          </template>
        </div>
      </article>
    </div>
    <div v-if="pages>1" class="pager line">
      <button v-if="current.page>1" @click="load({page:current.page-1})">上一页</button>
      <span>第 {{current.page}} / {{pages}} 页</span>
      <button v-if="current.page<pages" @click="load({page:current.page+1})">下一页</button>
    </div>
    <WorkshopAlertEditor v-if="editing" :action="editing.action" :row="editing.row" :policies="data.policies"
      :error="editError" :saving="saving" :pending="pending" @close="close" @save="save" @retry="save()"/>
  </section>
</template>
<style scoped>
.alerts { max-width:1180px; margin:auto; padding:10px 11px 54px; color:#163f34; overflow-wrap:anywhere; font-size:15px }
h1,h2,p,dl,dd { margin:0 }
h1 { font-size:22px }
h2 { font-size:16px }
.title { margin-right:auto }
p { line-height:1.55; font-size:14px; color:#4f665d }
.title p,.dates,dt { font-size:13px }
.explanation { color:#42675a; font-size:14px }
.explanation summary { cursor:pointer; padding:4px 0 }
.line,.tags,.dates { display:flex; flex-wrap:wrap; align-items:center; gap:8px }
.line strong { margin-right:auto; font-size:16px }
input,button,select { font:inherit; background:#fff; border:1px solid #b7cec3; border-radius:7px; color:#154633;
  padding:8px 10px; min-height:42px; min-width:0; box-sizing:border-box }
button { cursor:pointer }
button:disabled { opacity:.55; cursor:default }
button[aria-pressed=true],.primary { background:#135d47; color:#fff; border-color:#135d47 }
button[aria-expanded=true] { background:#e6f4ec; border-color:#6ea38f }
.controls { display:grid; gap:6px; grid-template-columns:repeat(4,minmax(0,auto)); justify-content:start; margin:14px 0 }
.items,.filters { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(340px,100%),1fr)); gap:12px; margin:12px 0 }
.items { align-items:start }
article,.filters { background:white; border:1px solid #d4e2db; border-radius:12px; padding:14px }
article { display:grid; gap:8px; min-width:0 }
.filters { grid-template-columns:repeat(4,minmax(0,1fr)); align-items:end }
label { display:grid; gap:5px; min-width:0; font-size:14px }
input,select { width:100% }
.status,.tags span { background:#fdf0d9; color:#834615; padding:4px 8px; border-radius:6px; font-size:13px }
.done,.tags span { background:#e9f5ee; color:#13543d }
.tags .late { color:#942b21; background:#fff0ec }
.reason { color:#493a26; font-size:15px }
dl { display:flex; gap:10px; flex-wrap:wrap; border-block:1px solid #dfebe5; padding:10px 0 }
dl div { flex:1 0 auto }
dt { color:#52685f }
dd { font-size:15px; font-weight:600; margin-top:3px }
.dates { column-gap:14px; row-gap:1px }
.dates:empty,.actions:empty { display:none }
a { color:#0d634b; padding:10px 3px; font-weight:600 }
.pager { justify-content:center }
.success,.action-reason { margin:7px 0; color:#146244 }
.action-reason { color:#a03320; font-size:13px }
.empty { padding:24px 3px }
@media(max-width:700px) {
  .filters { grid-template-columns:repeat(2,minmax(0,1fr)) }
  .controls { grid-template-columns:repeat(4,minmax(0,1fr)); gap:4px; font-size:14px }
  .controls button { padding:7px 0 }
  .actions { font-size:14px; gap:6px }
  .actions button { padding:7px }
}
@media(max-width:330px) { .controls { font-size:13px } }
</style>
