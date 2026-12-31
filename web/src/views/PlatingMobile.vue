<script setup>
import {inject,ref,computed,onMounted,onBeforeUnmount,nextTick,watch,shallowReactive} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {ArrowDown,ArrowLeft,Right,Search,Close,Download,Van,Box,CircleCheck,Promotion,Warning} from '@element-plus/icons-vue'
import {ElMessage} from 'element-plus'
import {api} from '../api'
import {platingMobileEnabled,platingMobileHomeEnabled} from '../feature-flags'
import {useSession} from '../session'
import {operationJournal} from '../operations'
import {arrivalSerials,useArrivalRefresh,useVisibleArrivals} from '../production-arrivals'
import {readQrPayload} from '../mould-intake'
import {platingScanFromQr} from '../plating-scan'
import ImageGallery from '../components/ImageGallery.vue'
import {scopedGallerySource,focusGalleryRow} from '../order-gallery'
import {lanes,base,artworkPath,photoPath,sendOperation,returning,inspection,handoffIssue,loadPlatingResume} from '../plating-mobile'
import {outboundBatchMeta,outboundBatchText} from '../plating-sources'
import PlatingFocus from '../components/PlatingFocus.vue'
import PlatingArtwork from '../components/PlatingArtwork.vue'
import PlatingActionSheet from '../components/PlatingActionSheet.vue'
import PlatingExceptions from '../components/PlatingExceptions.vue'
import ScanSearchField from '../components/ScanSearchField.vue'
const route=useRoute(), router=useRouter(), session=useSession()
const journal=operationJournal(sessionStorage,session.user.userId,'plating-submission')
const pending=ref(journal.read()), busy=ref(false), error=ref(''), sheet=ref('')
const filter=ref(route.query.lane==='HANDOFF'?'HANDOFF':'RECEIVE'), term=ref(String(route.query.batch || ''))
const incoming=ref(term.value?[]:arrivalSerials(route.query.arrivals))
const replateFocus=ref(route.query.returnLines!==undefined||route.query.replateOrder!==undefined)
const relatedLines=new Set(typeof route.query.returnLines==='string'?route.query.returnLines.split(',').filter(id=>/^[1-9]\d{0,18}$/.test(id)):[])
const tasks=ref([]),page=ref(1),reminders=ref(0),loaded=ref(false),expanded=ref(false)
const suppliers=computed(()=>[...new Set(tasks.value.map(t=>t.supplierName).filter(name=>name&&name!=='厂内返镀'))])
const arrivals=inject('productionArrivals',ref([]))
const quick=ref(false)
const perPage=20
const canInspect=session.can('mes:plating:manage')
const resumeFlow=route.query.resumeCheck !== undefined, resume=ref(null)
const tabs=[
  {key:'RECEIVE',label:'接收',icon:Download},
  {key:'SEND',label:'外发',icon:Van},
  {key:'RETURN',label:'回货',icon:Box},
  ...(canInspect?[{key:'INSPECTION',label:'质检',icon:CircleCheck}]:[]),
  {key:'HANDOFF',label:'派单',icon:Promotion}
]
const actions={RECEIVE:'接收',SEND:'外发',RETURN:'回货',INSPECTION:'质检',HANDOFF:'派单',REPLATE:'送返镀',REPLATE_RETURN:'记回货',REINSPECTION:'复检'}
const issues={REPLATE:'质检不合格',REPLATE_RETURN:'返镀中',REINSPECTION:'返镀已回货',HOLD:'来货暂扣'}
const keyword=computed(()=>term.value.trim().toLowerCase())
const searching=computed(()=>replateFocus.value||!!keyword.value||incoming.value.length>0)
const counts=computed(()=>{
  const tally={}
  for(const item of tasks.value)tally[item.lane]=(tally[item.lane]||0)+1
  return tally
})
const arrivalRank=computed(()=>{
  const rank=new Map()
  for(const item of arrivals.value) {
    if(['FORGEFLOW-N008','FORGEFLOW-N009'].includes(item.stageCode))rank.set(String(item.workorderId),rank.size+1)
  }
  return rank
})
function inGroup(item) {
  return incoming.value.includes(String(item.serialNo||item.workorderId))
}
function arrived(item) {
  return item.lane==='RECEIVE' && (arrivalRank.value.get(String(item.workorderId)) || Number(inGroup(item)))
}
const alerts=computed(()=>tasks.value.filter(t=>issues[t.lane]).sort((a,b)=>
  Number(a.lane==='HOLD'&&!a.canRelease)-Number(b.lane==='HOLD'&&!b.canRelease)))
const approvals=computed(()=>Math.max(0,reminders.value-alerts.value.filter(item=>item.canRelease).length))
const filtered=computed(()=>{
  if(replateFocus.value)return tasks.value.filter(item=>['REPLATE','REPLATE_RETURN','REINSPECTION'].includes(item.lane)
    && String(item.workorderId)===route.query.replateOrder && relatedLines.has(String(item.returnLineId)))
  if(incoming.value.length)return tasks.value.filter(inGroup)
  const q=keyword.value
  if(q)return tasks.value.filter(item=>[item.serialNo,item.orderNo,item.designNo,item.sourceBatch,item.dispatchNo,item.supplierName,
    item.nextStageName,...(item.receivers||[]).map(person=>person.nickName)]
    .some(value=>String(value??'').toLowerCase().includes(q)) || (item.returnLineId && 'r-'+item.returnLineId===q))
  const items=tasks.value.filter(t=>t.lane===filter.value)
  if(filter.value==='RECEIVE') items.sort((a,b)=>arrived(b)-arrived(a))
  return items
})
const total=computed(()=>filtered.value.length)
const handoffList=computed(()=>filter.value==='HANDOFF'&&!searching.value)
const remaining=computed(()=>filtered.value.reduce((sum,item)=>sum+Number(item.quantity),0))
const pages=computed(()=>Math.max(1,Math.ceil(total.value/perPage)))
const visible=computed(()=>{
  const list=filtered.value.slice((page.value-1)*perPage,page.value*perPage)
  if(searching.value||page.value>1||handoffList.value)return list
  const urgent=expanded.value?alerts.value:alerts.value.slice(0,2)
  return [...urgent,...list]
})
// Share the list's authenticated thumbnails. Only explicit previews request originals.
const thumbnails=shallowReactive(new Map())
const singleMode=ref(false)
function focusIssue(item){
  if(item.lane==='HANDOFF')return handoffIssue(item)
  if(item.lane==='HOLD'&&!item.canRelease)return '本批已暂扣，请联系主管核对原因并放行。'
  return ''
}
function batchLabel(item,gallery=false){
  const parts=[]
  const batch=outboundBatchText(item.batchNo,item.isRemake)
  if(batch)parts.push(batch)
  if(gallery && item.dispatchLineId && !item.returnLineId)parts.push('外发明细 #'+item.dispatchLineId)
  if(!gallery && item.dispatchNo)parts.push('外发单 '+item.dispatchNo)
  if(item.returnLineId && (gallery || tasks.value.some(t=>t!==item&&t.lane===item.lane&&t.dispatchLineId===item.dispatchLineId)))parts.push('R-'+item.returnLineId)
  if(item.replateDispatchId)parts.push('返镀单 '+item.replateDispatchId)
  if(gallery && item.dispatchNo)parts.push('外发单 '+item.dispatchNo)
  return parts.join(' · ')
}
function recordBatchLabel(record){
  const meta=outboundBatchMeta(record.batchNo,record.dispatchNo,record.isRemake)
  return [meta,record.returnLineId?'R-'+record.returnLineId:''].filter(Boolean).join(' · ')
}
const row=ref(null),detail=ref(null)
const artworkGallery=ref(null),proofGallery=ref(null),galleryGroup=ref(null),proofSource=ref(null),focusKey=ref('')
const exceptions=['异常收货','补报审批','已签收更正','异常记录']

const blocked=computed(()=>row.value?.lane==='HOLD'&&!row.value.canRelease)
const taskLockReason=computed(()=>busy.value?'正在更新电镀记录，请稍候。'
  :!pending.value?'':replateFocus.value?'上次提交结果待确认，请回电镀工作台核对原提交。':'上次提交结果待确认，请先在页首重试原提交。')
const actionLabel=computed(()=>{
  const r=row.value
  if(!r)return ''
  if(blocked.value)return '等待主管放行'
  const action=inspection(r)?(r.lane==='INSPECTION'?'质检':'复检')+(outboundBatchText(r.batchNo,r.isRemake)||'补做批次'):lanes[r.lane][1]
  return action+' · '+r.quantity+' 件'
})
let request=0,position=0,timer,opening=0
function picture(r,proof=false){
  if(proof){
    proofSource.value={key:r.photoId,title:'电镀回货照片',loadList:async()=>[{id:r.photoId}],loadImage:(_item,_thumb,signal)=>api(photoPath(r),{responseType:'blob',signal})}
    proofGallery.value?.open();return
  }
  const list=row.value || pending.value ? [r] : visible.value.filter(item=>!thumbnails.get(item.key)?.blocked)
  const sources=list.map(item=>scopedGallerySource(item.key,
    [item.serialNo||item.orderNo,batchLabel(item,true),item.sourceBatch && '批次 '+item.sourceBatch].filter(Boolean).join(' · '),
    artworkPath(item),session.can('mes:order:artwork:download')))
  galleryGroup.value={sources,index:Math.max(0,list.findIndex(item=>item.key===r.key))}
  artworkGallery.value?.open()
}
function selectArtworkOrder(source){if(source)focusKey.value=source.key}
function finishArtwork(source){
  if(!source || row.value)return
  if(!visible.value.some(item=>item.key===source.key)){
    singleMode.value=false;focusKey.value='';error.value='刚查看的批次状态已变化，请刷新后重新选择。';return
  }
  selectArtworkOrder(source)
  if(!singleMode.value)focusGalleryRow(document.querySelector('.plm-line'),source.key)
}
async function load(n=page.value,auto=false){
  const initial=keyword.value
  const id=++request
  busy.value=true;error.value=''
  try{
    // The server limits each page to 100. Share one complete, permission-scoped list
    // across tabs, batch badges, exceptions and instant search.
    const list=new Map()
    let number=1,data
    do{
      const response=await api(base+'/mobile/tasks',{query:{pageNum:number,pageSize:100,lane:'ALL'}})
      if(id!==request)return
      data=response.data
      for(const item of data.rows)list.set(item.key,item)
      if(number*data.pageSize>=data.total || !data.rows.length)break
      number++
    }while(list.size<data.total)
    if(list.size!==data.total)throw new Error('待办有变化，请刷新')
    tasks.value=[...list.values()]
    reminders.value=data.pendingCount||0
    if(!loaded.value&&!handoffList.value&&!searching.value&&!counts.value.RECEIVE&&!alerts.value.length)
      filter.value=tabs.find(t=>counts.value[t.key])?.key||'RECEIVE'
    loaded.value=true
    page.value=Math.min(n,pages.value)
    if(auto&&initial===keyword.value&&!sheet.value&&!replateFocus.value){
      if(route.query.inspectionId && handoffList.value){
        const target=filtered.value.find(item=>String(item.inspectionId)===route.query.inspectionId)
        if(target)await select(target,true)
        else ElMessage.info('该批次已派完或状态已变化，请核对待派列表')
      }else if(total.value===1){
        const item=filtered.value[0]
        const exact=[item.serialNo,item.orderNo,item.sourceBatch].some(value=>value && String(value).toLowerCase()===keyword.value)
        const quickReceive=item.lane==='RECEIVE'&&exact
        if(quickReceive || auto!=='receive')await select(item,quickReceive)
      }
    }
  }catch(e){if(id===request)error.value=e.message}
  finally{if(id===request)busy.value=false}
}
async function select(item,direct=false){
  if(!row.value)position=window.scrollY
  const id=++request
  opening=id
  busy.value=true;error.value=''
  try{
    const {data}=await api(base+'/mobile/orders/'+item.workorderId)
    if(id!==request)return
    const fresh=data.rows.find(r=>r.key===item.key)
    if(!fresh){await back();ElMessage.info('任务已变化，列表已更新');return}
    detail.value=data;row.value=fresh
    quick.value=direct&&!blocked.value&&!pending.value
    if(quick.value)sheet.value='action'
    else {await nextTick();window.scrollTo(0,0)}
  }catch(e){if(id===request)error.value=e.message}
  finally{if(id===request)busy.value=false;if(opening===id)opening=0}
}
async function resumeInspection(){
  if(busy.value)return
  const id=++request
  busy.value=true;error.value=''
  try{
    if(!canInspect)throw Error('此账号没有电镀质检权限，请主管核对岗位和交接记录。')
    if(pending.value)throw Error('上次提交尚未确认，请先返回电镀工作台核对原提交。')
    const match=await loadPlatingResume(api,route.query,platingMobileEnabled)
    if(id!==request)return
    row.value=match.row;detail.value=match.detail;resume.value=match.resume
    quick.value=true;sheet.value='action'
  }catch(e){if(id===request)error.value=e.message}
  finally{if(id===request)busy.value=false}
}
function cancelOpen(){
  if(opening===request&&opening){request++;busy.value=false}
}
function reload(){
  sheet.value=''
  if(resumeFlow)return resumeInspection()
  if(row.value)select(row.value)
  else load()
}
async function back(){
  sheet.value='';quick.value=false;detail.value=null;row.value=null
  if(resumeFlow)return router.replace({name:'plating',query:filter.value==='HANDOFF'?{lane:'HANDOFF'}:{}})
  await load()
  await nextTick();window.scrollTo(0,position)
}
function closeAction(){
  if(quick.value)back()
  else sheet.value=''
}
function search(){
  cancelOpen();incoming.value=[];replateFocus.value=false
  page.value=1;expanded.value=false
  if(row.value){row.value=null;detail.value=null;quick.value=false}
  sheet.value=''
}
function changeLane(value){
  filter.value=value;term.value='';search()
}
function goPage(n){
  cancelOpen()
  page.value=n;window.scrollTo(0,0)
}

function selectBatch(batch){
  const options=detail.value.rows.filter(r=>batch.key?r.key===batch.key:r.dispatchLineId===batch.dispatchLineId)
  if(!options.length){sheet.value='查看订单记录';return}
  if(options.length===1)row.value=options[0]
  else {choices.value=options;sheet.value='选择本批任务'}
}
const choices=ref([])
function choose(r){row.value=r;sheet.value=''}
async function scan(file){
  try{
    const result=platingScanFromQr(await readQrPayload(file),'HANDOFF')
    if(!result)throw new Error('未读到批次，请重新扫码或输入单号。')
    term.value=result.batch;search();await load(1,true)
  }catch(e){ElMessage.warning(e.message)}
}
async function done(result,hold,qualified){
  const previous=row.value
  pending.value=null
  const next={RECEIVE:'SEND',HOLD:'SEND',SEND:'RETURN',RETURN:'INSPECTION',REPLATE:'RETURN',REPLATE_RETURN:'INSPECTION'}
  const combined=previous.lane==='RECEIVE' && result.sentQuantity>0
  const target=combined?result.lane:next[previous.lane]
  if(!hold && tabs.some(t=>t.key===target))filter.value=target
  term.value='';incoming.value=[];replateFocus.value=false;position=0;page.value=1;expanded.value=false
  if(inspection(previous)){
    if(result.automaticHandoffs?.length)ElMessage.success('合格件已发起交接，等下道工序签收')
    else if(qualified>0){filter.value='HANDOFF';ElMessage.success(qualified+' 件合格，请选择签收人派单')}
    else ElMessage.success('质检已保存，不合格件待返镀')
  }
  else if(combined)ElMessage.success('已接收 '+result.acceptedQuantity+' 件，外发 '+result.sentQuantity+' 件'+
    (result.remainingQuantity?'，余 '+result.remainingQuantity+' 件待外发':'，等待回货'))
  else if(previous.lane==='HANDOFF'){filter.value='HANDOFF';ElMessage.success('已派单，等待指定人员签收')}
  else if(returning(previous))ElMessage.success(previous.lane==='RETURN'?'已回货，等待质检':'已回货，等待复检')
  else ElMessage.success(hold?'已暂扣，等主管处理':({RECEIVE:'已接收，等待外发',HOLD:'已放行，可以外发',SEND:'已外发，等待回货',REPLATE:'已送返镀'})[previous.lane])
  await back()
}

async function retry(){
  if(!pending.value||busy.value)return
  busy.value=true
  try{await sendOperation(api,journal);ElMessage.success('原提交已确认');await back()}
  catch(e){error.value=e.message}
  finally{pending.value=journal.read();busy.value=false}
}

function refresh(){if(!resumeFlow&&!document.hidden&&!busy.value&&!row.value&&!sheet.value)load(page.value)}
onMounted(()=>{
  if(resumeFlow)return resumeInspection()
  const entry={EXCEPTION_RECEIPT:'异常收货',MAKEUP_REVIEW:'补报审批',CORRECTION:'已签收更正'}[route.query.lane]
  if(entry)sheet.value=entry
  load(1,!!(route.query.batch||route.query.inspectionId)&&!entry);timer=setInterval(refresh,45000);window.addEventListener('focus',refresh)})
onBeforeUnmount(()=>{request++;clearInterval(timer);window.removeEventListener('focus',refresh)})
watch(()=>route.query.arrivals,newVal=>{
  if(sheet.value)return
  term.value='';search();incoming.value=arrivalSerials(newVal)
  load(1)
})
useArrivalRefresh(['FORGEFLOW-N008','FORGEFLOW-N009'],refresh)
useVisibleArrivals(route,()=>{
  if(!incoming.value.length||!loaded.value||busy.value||error.value||row.value||sheet.value)return []
  const stage=route.query.stage==='FORGEFLOW-N009'?'AFTER':'BEFORE'
  return visible.value.filter(item=>(!singleMode.value || item.key===focusKey.value) && (!item.stageKey || item.stageKey===stage))
})
</script>
<template>
  <div class="plm" :class="{focused:row&&!quick}">
    <div class="plm-head">
      <div class="plm-bar">
        <button v-if="row&&!quick" class="plm-back" aria-label="返回待办" @click="back"><ArrowLeft/></button>
        <h1>{{row&&!quick?'订单详情':'电镀工作台'}}</h1>
        <select v-if="!resumeFlow&&(!row||quick)" class="plm-step" aria-label="选择电镀步骤"
          :value="searching?'':filter" @change="changeLane($event.target.value)">
          <option v-if="searching" value="" disabled>筛选结果</option>
          <option v-for="tab in tabs" :key="tab.key" :value="tab.key">{{lanes[tab.key][0]}} {{counts[tab.key]||0}}</option>
        </select>
        <button v-if="!resumeFlow&&(!row||quick)&&(singleMode||visible.length)" class="plm-toggle"
          @click="cancelOpen();singleMode=!singleMode">{{singleMode?'返回列表':'单笔查看'}}</button>
        <button class="plm-menu" @click="cancelOpen();sheet='更多'">更多 <ArrowDown/><i v-if="approvals" aria-label="有待处理事项"/></button>
      </div>
      <form v-if="!resumeFlow&&(!row||quick)" class="plm-search" @submit.prevent="search();load(1,term.trim()?'receive':false)">
        <button aria-label="查找"><Search/></button>
        <ScanSearchField class="plm-scan-field" :class="{ 'has-search-term': term }"
          camera-label="拍摄二维码" album-label="选择二维码" @open="cancelOpen" @select="scan">
          <input v-model="term" aria-label="流水号或订单号" maxlength="120" enterkeyhint="search" placeholder="搜索流水号或订单号" @input="search">
          <button v-if="term" type="button" class="plm-search-clear" aria-label="清空搜索" @click="term='';search()"><Close/></button>
        </ScanSearchField>
      </form>
      <router-link v-if="!platingMobileHomeEnabled && !resumeFlow && (!row || quick)" to="/plating" class="plm-standard-link">返回标准待办</router-link>
    </div>
    <div v-if="error" class="plm-error" role="alert">{{error}} <button @click="reload">重试</button></div>
    <div v-if="pending && !sheet && !resumeFlow" class="plm-error">
      上次提交结果待确认。
      <button v-if="!replateFocus" :disabled="busy" @click="retry">重试原提交</button>
      <router-link v-else to="/plating" replace>回电镀工作台核对原提交</router-link>
      <small v-if="busy" class="action-reason" role="status">{{taskLockReason}}</small>
    </div>
    <div v-if="resumeFlow" class="plm-summary">
      <span v-if="busy" role="status">正在核对原质检单和回货批次…</span>
      <router-link v-else to="/quality" replace>返回质量中心</router-link>
      <router-link to="/plating" replace>返回电镀工作台</router-link>
    </div>
    <template v-else-if="!row||quick">
      <nav class="plm-tabs" aria-label="电镀任务">
        <button v-for="tab in tabs" :key="tab.key" :aria-pressed="!searching&&filter===tab.key" @click="changeLane(tab.key)">
          <component :is="tab.icon" aria-hidden="true"/>
          <span>{{tab.label}}<i v-if="loaded">{{counts[tab.key]||0}}</i></span>
        </button>
      </nav>
      <div v-if="searching" class="plm-summary">
        <strong v-if="loaded">{{replateFocus?'关联返镀':incoming.length?'新到订单':'找到'}} {{total}} 批</strong>
        <button @click="changeLane(filter)">{{incoming.length?'查看全部':'清除搜索'}}</button>
      </div>
      <p v-if="loaded&&replateFocus&&!total" class="plm-error" role="alert">返镀批次已变化、已处理或不在本岗位，请返回车间任务重新核对。</p>
      <div v-else-if="handoffList && total" class="plm-summary">
        <strong>{{total}} 批待派 · {{remaining}} 件</strong><button :disabled="busy" @click="reload">刷新</button>
        <small v-if="busy" class="action-reason" role="status">{{taskLockReason}}</small>
      </div>
      <button v-if="approvals&&!searching" class="plm-review" @click="cancelOpen();sheet='更多'">
        {{approvals}} 条交接需要处理 <Right/>
      </button>
      <div v-if="!loaded&&busy" class="plm-empty" role="status">正在读取订单…</div>
      <PlatingFocus v-model:current-key="focusKey" v-if="singleMode && visible.length" :visible="visible" :pages="pages" :thumbnails="thumbnails"
        :issues="issues" @change="cancelOpen" @preview="picture" v-slot="{current}">
        <div aria-live="polite" class="plm-title">
          <strong>{{current.serialNo||current.orderNo}}</strong>
          <b>{{current.platingColor||'电镀色待核对'}}</b>
        </div>
        <p v-if="issues[current.lane]" class="plm-attention">{{issues[current.lane]}} {{current.holdReason}}</p>
        <dl>
          <template v-if="current.sourceBatch"><dt>来源批次</dt><dd>{{current.sourceBatch}}</dd></template>
          <template v-if="batchLabel(current)"><dt>批次信息</dt><dd>{{batchLabel(current)}}</dd></template>
          <template v-if="current.supplierName"><dt>电镀厂</dt><dd>{{current.supplierName}}</dd></template>
          <template v-if="current.lane==='HANDOFF'&&current.nextStageName"><dt>送往</dt><dd>{{current.nextStageName}}</dd></template>
          <dt>{{lanes[current.lane][0]}}数量</dt><dd>{{current.quantity}} 件</dd>
        </dl>
        <button class="plm-start" :aria-label="'本批'+(focusIssue(current)?'查看原因':lanes[current.lane][1])"
          :disabled="busy||!!pending" @click="select(current,true)">
          {{focusIssue(current)?'查看原因':lanes[current.lane][1]}}
        </button>
        <small v-if="taskLockReason||focusIssue(current)" class="action-reason" role="status">{{taskLockReason||focusIssue(current)}}</small>
        <button class="plm-open" @click="select(current)">查看订单详情</button>
      </PlatingFocus>
      <div v-if="visible.length" v-show="!singleMode" class="plm-columns" aria-hidden="true">
        <span>图稿</span><span>流水号 / 单号</span><span>电镀色 / 数量</span><span>批次信息</span><span>操作</span>
      </div>
      <template v-for="(item,index) in visible" :key="item.key">
        <article v-show="!singleMode" class="plm-line" :data-gallery-order="item.key" :class="{issue:issues[item.lane],incoming:arrived(item)}">
          <div v-if="issues[item.lane]" class="plm-flag">
            <Warning/>{{issues[item.lane]}}
            <small v-if="item.lane==='HOLD'&&!item.canRelease">等主管放行</small>
          </div>
          <PlatingArtwork :row="item" compact @preview="picture"
            @thumbnail="art=>art===null?thumbnails.delete(item.key):thumbnails.set(item.key,art)"/>
          <button class="plm-info" :aria-label="'查看 '+item.serialNo+' 订单详情'" @click="select(item)">
            <strong>{{item.serialNo||item.orderNo}} <em v-if="arrived(item)">新到</em>
              <small v-if="item.serialNo && item.orderNo" class="plm-order-no">{{item.orderNo}}</small>
            </strong>
            <span>{{item.platingColor}} <i v-if="item.platingColor" aria-hidden="true"/> <b>{{item.lane==='HANDOFF'?'待派 ':''}}{{item.quantity}} 件</b></span>
            <span class="plm-batch">
              <small v-if="item.lane==='HANDOFF'">{{item.nextStageName?'送往 '+item.nextStageName:'下一工序待确认'}}</small>
              <small v-if="item.supplierName">{{item.supplierName}}</small>
              <small v-if="batchLabel(item)">{{batchLabel(item)}}</small>
            </span>
          </button>
          <button class="plm-act" :disabled="busy||!!pending" @click="select(item,true)">
            {{item.lane==='HOLD'?(item.canRelease?'去放行':'看原因'):item.lane==='HANDOFF'&&handoffIssue(item)?'看原因':actions[item.lane]}}
          </button>
          <p v-if="item.lane==='HANDOFF'&&handoffIssue(item)" class="handoff-block action-reason">{{handoffIssue(item)}}</p>
          <small v-if="thumbnails.get(item.key)?.reason" class="action-reason action-reason--row" role="status">{{thumbnails.get(item.key).reason}}</small>
          <small v-if="taskLockReason" class="action-reason action-reason--row" role="status">{{taskLockReason}}</small>
        </article>
        <button v-if="!singleMode&&!searching&&!handoffList&&page===1&&alerts.length>2&&index===(expanded?alerts.length:2)-1"
          class="plm-more" @click="expanded=!expanded">
          {{expanded?'收起更多异常':'另有 '+(alerts.length-2)+' 批异常，点此查看'}}
        </button>
      </template>
      <div v-if="loaded&&!total&&!error&&!replateFocus" class="plm-empty" role="status">
        {{incoming.length?'这组订单没有待办了':keyword?'没找到这张单，请核对单号':handoffList?'暂无待派批次。质检合格后，按工单路线派给下一工序。':'暂无'+lanes[filter][0]+'的订单'}}
      </div>
      <div v-if="pages>1" class="plm-pages">
        <button :disabled="page===1" @click="goPage(page-1)">上一页</button>{{page}} / {{pages}}
        <button :disabled="page>=pages" @click="goPage(page+1)">下一页</button>
        <small v-if="page===1||page>=pages" class="action-reason action-reason--row" role="status">{{page===1?'已是第一页，可点下一页。':'已是最后一页，可点上一页。'}}</small>
      </div>
    </template>

    <article v-else class="plm-detail">
      <div class="plm-num"><div><h2>{{row.serialNo}}</h2><small>{{row.orderNo}}</small></div><span>{{lanes[row.lane][0]}}</span></div>
      <div class="plm-product">
        <PlatingArtwork :row="row" @preview="picture"/>
        <div><strong>{{row.platingColor}}</strong><p v-if="row.supplierName">{{row.supplierName}}</p><p>订单 {{row.orderQuantity}} 件</p></div>
      </div>
      <p v-if="row.replateDispatchId">返镀单 {{row.replateDispatchId}}</p>
      <p v-if="row.lane==='HANDOFF'">本批合格 {{row.qualifiedQuantity}} 件 · 待派 {{row.quantity}} 件<br>{{handoffIssue(row)||'下一工序　'+row.nextStageName}}</p>
      <h3>分批进度</h3>
      <div class="plm-timeline">
        <button v-for="batch in detail.batches" :key="batch.key||batch.dispatchLineId" @click="selectBatch(batch)"
          :class="{current:batch.key?batch.key===row.key:batch.dispatchLineId===row.dispatchLineId}">
          <b>{{ outboundBatchText(batch.batchNo,batch.isRemake)||'补做批次' }}</b><span>{{batch.quantity}} 件</span>
          <small>{{batch.status}}<template v-if="batch.dispatchNo"> · 外发单 {{batch.dispatchNo}}</template></small>
        </button>
      </div>
      <p v-if="row.holdReason&&row.lane==='HOLD'">暂扣原因　{{row.holdReason}}</p>
      <button class="plm-main" @click="sheet='action'" :disabled="blocked||busy||!!pending">{{actionLabel}}<Right v-if="!blocked"/></button>
      <small v-if="blocked||taskLockReason" class="action-reason" role="status">{{blocked?'本批已暂扣，请联系主管核对原因并放行。':taskLockReason}}</small>
      <button class="plm-history" @click="sheet='查看订单记录'">查看订单记录 <Right/></button>
    </article>
    <PlatingActionSheet v-if="row && sheet==='action'" :key="row.key" :row="row" :journal="journal" :records="detail.records" :suppliers="suppliers" :resume="resume"
      @preview="picture" @pending="pending=$event" @close="closeAction" @done="done"/>
    <el-drawer v-if="sheet&&sheet!=='action'" :model-value="true" :title="sheet" class="plate-sheet" direction="btt" size="auto"
      append-to-body @close="sheet=''">
      <div class="plm-options" v-if="sheet==='更多'">
        <button @click="reload">刷新订单<Right/></button>
        <button v-if="router.hasRoute('coordination')" @click="router.push({name:'coordination'})">督办核对<Right/></button>
        <button v-if="router.hasRoute('workshop')" @click="router.push({name:'workshop'})">车间任务<Right/></button>
        <button v-if="router.hasRoute('quality')" @click="router.push({name:'quality'})">质量中心<Right/></button>
        <button v-if="!resumeFlow && session.can('mes:plating:manage','mes:coating:review')"
          @click="router.push({path:'/plating',query:{lane:'COAT_PROOF',workbench:'mobile'}})">镀层凭证<Right/></button>
        <button v-if="router.hasRoute('production-routes')" @click="router.push({name:'production-routes'})">生产路线<Right/></button>
        <button v-for="name in exceptions" :key="name" @click="sheet=name">{{name}}<Right/></button>
      </div>
      <PlatingExceptions v-else-if="exceptions.includes(sheet)" :mode="sheet" :serial="row?String(row.serialNo):term" @changed="back"/>
      <div v-else-if="sheet==='选择本批任务'" class="plm-options">
        <button v-for="r in choices" :key="r.key" @click="choose(r)">{{lanes[r.lane][0]}} {{r.returnLineId?'R-'+r.returnLineId:''}} {{r.replateDispatchId?'返镀单 '+r.replateDispatchId:''}} · {{r.quantity}} 件<Right/></button>
      </div>
      <div v-else-if="sheet==='查看订单记录'" class="plm-options">
        <p v-if="!detail.records.length">暂无操作记录</p>
        <div class="plm-event" v-for="(record,i) in detail.records" :key="i">
          <b>{{record.title}} {{record.quantity!=null?record.quantity+' 件':''}}</b> {{record.remark}}
          <button v-if="record.photoId" @click="picture(record,true)">查看原图</button>
          <small>{{String(record.createdAt||'').replace('T',' ').slice(0,16)}}　{{record.actorName||''}}<template v-if="recordBatchLabel(record)"><br>{{recordBatchLabel(record)}}</template></small>
        </div>
      </div>
    </el-drawer>
    <ImageGallery ref="artworkGallery" :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>galleryGroup" @order-change="selectArtworkOrder" @close="finishArtwork" />
    <ImageGallery ref="proofGallery" photo :load-list="()=>[]" :load-image="()=>null" :order-sources="()=>({sources:[proofSource],index:0})" />
  </div>
</template>
<style src="./plating-mobile.css"></style>
<style scoped>
.handoff-block{grid-column:1/-1;color:#943d10;margin:10px 0 0;overflow-wrap:anywhere}
@media(max-width:440px){
  .plm-tabs button{min-width:0;font-size:16px}
  .plm-tabs span{gap:3px}
  .plm-tabs i{min-width:19px;padding:0 3px;font-size:14px}
}
@media(max-width:365px){
  .plm-tabs button{font-size:15px}
  .plm-tabs i{font-size:12px}
}
.plm-pages { flex-wrap:wrap; text-align:center; }
.plm-scan-field { flex:1; height:100%; }
.plm-scan-field input { display:block; width:100%; }
.plm-scan-field.has-search-term { --scan-search-extra-space:40px; }
.plm-search-clear {
  position:absolute; inset-block:0; inset-inline-end:var(--scan-search-target,44px);
  width:40px; height:100%;
}
</style>
