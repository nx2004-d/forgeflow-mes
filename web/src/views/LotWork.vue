<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { inspectionRetryKey, pendingArrivalKey, visibleArrivalsKey, visibleLotArrival } from '../production-arrivals'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { useImagePreview } from '../image-preview'
import { operationJournal } from '../operations'
import { actionChoices, actionLabels, correctionReceiptText, lotClosedNotice, lotPhotoHint, lotReason, lotStates, issueNames, receiptMatches } from '../lot-actions'
import LotActionButtons from '../components/LotActionButtons.vue'
import LotActionForm from '../components/LotActionForm.vue'
import { lookupLot, scanError, scanTarget } from '../scan-order'
import OrderScanCard from '../components/OrderScanCard.vue'
import OrderScanInput from '../components/OrderScanInput.vue'
import LotInstructions from '../components/LotInstructions.vue'

const route=useRoute(),router=useRouter(),session=useSession()
const markViewed=inject(visibleArrivalsKey,null)
const arrivals=inject('productionArrivals',ref([]))
const staleLotKeys=ref(new Set())
const staleLotNotices=computed(()=>arrivals.value.filter(item=>staleLotKeys.value.has(pendingArrivalKey(item))))
let disposed=false
onBeforeUnmount(()=>{disposed=true})
const search=ref(String(route.query.search||'')), id=String(route.query.id||'')
const scanned=ref(null),scanner=ref(null),retryTarget=ref(null)
const list=ref([]), order=ref(null), error=ref(''), busy=ref(false), active=ref(null), receipt=ref(null)
const correctionText=computed(()=>correctionReceiptText(receipt.value))
const path='/mes/routes/orders/'+id+'/lots'
const journal=operationJournal(sessionStorage,session.user.userId,'lots:'+id)
const pending=ref(id?journal.read():null)
const closedNotice=computed(()=>lotClosedNotice(order.value))
const canAct=computed(()=>!closedNotice.value && !busy.value && !pending.value)
const {open,close,url,loading,error:imageError}=useImagePreview()
const readable=computed(()=>order.value?.lots?.filter(row=>row.canRead!==false) || [])
const totals={planned:'计划',produced:'已产出',qualified:'合格',loss:'损耗',spare:'备用',open:'未结事项'}
const packaging=computed(()=>router.hasRoute('packaging-qc') && readable.value.some(row=>row.code==='FORGEFLOW-N020'))
const allowedArtwork=computed(()=>order.value?.artworkUrl===path+'/artwork')
function summary(item) {
  const rows=(item.lots||[]).filter(row=>row.canRead!==false && actionChoices(row,item).length)
  return [...new Set(rows.map(row=>row.name))].join('、') || item.name || '核对工序'
}
let scannedTarget
function resetScan(clearInput=false) {
  if(clearInput){search.value='';list.value=[]}
  scannedTarget=null
  error.value=''
  scanned.value=retryTarget.value=null
}
async function scan(target) {
  if (busy.value) return
  resetScan()
  busy.value=true
  list.value=[]
  search.value=target.serialNo || ''
  try {
    const row=await lookupLot((path,query)=>api(path,{query}),target)
    if (disposed) return
    scanned.value=row
    if (row) scannedTarget=target
    if (!scanned.value) error.value='订单不存在或当前无权限查看批次。请核对编号、岗位及是否启用批次。'
  } catch(e) {
    error.value=scanError(e)
    if (e.code===0 || e.code>=500) retryTarget.value=target
  } finally {busy.value=false}
}
function locate() {
  if (busy.value) return
  scanner.value.reset()
  const value=search.value.trim()
  if (value && !/^\d{1,18}$/.test(value)) {error.value='请填写生产流水号。';return}
  if (!id && (route.query.search||'')===value) return load()
  router.push({name:'lots',query:value?{search:value}:{}})
}
function select(target,action) {
  if(canAct.value && !active.value) active.value={target,action}
}
function clearOrder() {
  close()
  active.value=null
  order.value=null
  receipt.value=null
}
async function readOrder() {
  if (!/^[1-9]\d*$/.test(id)) throw new Error('工单编号无效，请按流水号查找。')
  const previous=arrivals.value.filter(item=>item.kind==='LOT_RECEIVE' && item.workorderId===id)
  const {data}=await api(path)
  if (disposed) return
  if (String(data?.workorderId)!==id) throw new Error('返回的工单与当前编号不一致，请刷新。')
  order.value=data
  staleLotKeys.value=new Set(previous.filter(item=>!visibleLotArrival(item,data)).map(pendingArrivalKey))
  markViewed?.(item=>visibleLotArrival(item,data))
  if (route.query.arrivalLot && !visibleLotArrival({kind:'LOT_RECEIVE',workorderId:id,lotId:route.query.arrivalLot,
    stageId:route.query.arrivalStage,attemptNo:route.query.arrivalAttempt},data)) {
    error.value='提醒中的批次已变更或不再待您接收。请按当前实物和工序核对。'
  }
}
function dismissStaleLots() {
  if (!busy.value && order.value) markViewed?.(item=>staleLotKeys.value.has(pendingArrivalKey(item)))
}
watch(inject(inspectionRetryKey,ref(0)),()=>{ if(route.query.arrivalLot && !active.value) void load() })
async function load() {
  if(busy.value)return
  if(scannedTarget || retryTarget.value)return scan(retryTarget.value || scannedTarget)
  busy.value=true
  error.value=''
  try {
    if(id)await readOrder()
    else {
      list.value=[]
      const {data}=await api('/mes/routes/lots',{query:{search:search.value.trim()}})
      list.value=data||[]
    }
  } catch(e) {clearOrder();error.value=e.message}
  finally {busy.value=false}
}
async function commit(fields, clearDraft) {
  if(busy.value || !order.value || (fields && closedNotice.value))return
  busy.value=true
  error.value=''
  receipt.value=null
  try {
    if(fields && !pending.value)journal.prepare(path,fields)
    const saved=journal.read()
    if(!saved || saved.url!==path || saved.method || !/^[a-f0-9-]{36}$/i.test(saved.body?.operationId))
      throw new Error('无法确认本机待处理记录，请联系主管核对。')
    function verify({data}) {
      if (!receiptMatches(order.value,saved.body,data)) throw new Error('回执与本次操作不符，请重新核对原操作。')
      receipt.value=data
    }
    if (!fields) {
      // The first submission may have completed even after the network disconnected.
      try {
        verify(await api(path+'/receipts/'+saved.body.operationId))
        journal.clear()
      } catch(e) { if(e.code!==404) throw e }
    }
    if(!receipt.value && closedNotice.value) throw new Error('已关单，未查到上次回执，请联系主管核对。')
    if(!receipt.value) await journal.send(api,verify)
    clearDraft?.()
    await readOrder()
  } catch(e) {
    error.value=e.message
    if(e.code===409) {
      try { await readOrder() } catch(e) {error.value+=' '+e.message;clearOrder()}
    } else if([401,403].includes(e.code)) clearOrder()
    else if(receipt.value) order.value=null
  } finally {
    active.value=null
    pending.value=journal.read()
    busy.value=false
  }
}
function openPhoto(photoId) {
  if (Number.isSafeInteger(photoId) && photoId>0) open(path+'/photos/'+photoId,{originalOnly:true})
}
onMounted(()=>{
  const {scanIssue,serialNo,orderNo}=route.query
  const issues={
    invalid:'编号无效或不唯一，请只扫描一张标签或手动查单。',
    conflict:'查询结果有多个或编号不一致，请核对标签后重查。',
    denied:'无权限查看本单，请联系主管核对岗位。',
    missing:'订单不存在或批次查询不可用，请核对编号。',
    network:'网络中断，未提交任何操作。请恢复连接后重新查询。'
  }
  if (!id && Object.hasOwn(issues,scanIssue)) {
    error.value=issues[scanIssue]
    if (scanIssue==='network') {
      const key=orderNo===undefined ? 'serialNo' : 'orderNo'
      const code=serialNo ?? orderNo
      if (typeof code==='string' && (orderNo===undefined || serialNo===undefined))
        retryTarget.value=scanTarget('/scan/upload?'+key+'='+encodeURIComponent(code))
    }
    return
  }
  load()
})
</script>

<template>
  <section class="lots" aria-label="生产批次">
    <header>
      <div>
        <h1>{{id?'批次详情':'批次作业'}}</h1>
        <p v-if="!id">显示本人待办，可按生产流水号查单。</p>
      </div>
      <router-link v-if="id" :to="{name:'lots',query:route.query.search?{search:route.query.search}:{}}">返回批次列表</router-link>
      <router-link v-else-if="router.hasRoute('workshop-alerts')" :to="{name:'workshop-alerts',query:{notice:1}}">我的提醒</router-link>
      <button type="button" :disabled="busy" @click="load">刷新</button>
      <small v-if="busy" class="action-reason" role="status">{{active?'正在提交本次记录…':'正在核对批次…'}}</small>
    </header>
    <form v-if="!id" class="search" @submit.prevent="locate">
      <OrderScanInput ref="scanner" :disabled="busy" @reset="resetScan" @lookup="scan">
        <input aria-label="生产流水号" v-model="search" inputmode="numeric" autocomplete="off" maxlength="18" placeholder="输入生产流水号" :disabled="busy" @input="scanner.reset()">
      </OrderScanInput>
      <button type="submit" class="filled">查找</button>
      <button v-if="search" type="button" @click="search='';locate()">全部待办</button>
    </form>
    <p v-if="error || imageError" class="action-reason" role="alert">{{error || imageError}}</p>
    <section v-if="order && staleLotNotices.length" class="card" role="status">
      <p class="action-reason">本单有 {{staleLotNotices.length}} 条到站提醒的批次或轮次已变化，或已不再待您接收。请按当前批次核对。</p>
      <button type="button" :disabled="busy" @click="dismissStaleLots">清除本单失效提醒</button>
    </section>
    <div v-if="receipt" class="confirmed" role="status">
      <strong>#{{receipt.serialNo}} · {{correctionText || actionLabels[receipt.action]+'已记录'}}</strong>
      <p v-if="receipt.receivedSets">实收模具 {{receipt.receivedSets}} 套</p>
      <p>{{receipt.time?.replace('T',' ')}} <span v-if="receipt.lotId"> · 批次 B{{receipt.lotId}}</span><span v-if="!correctionText"> · {{receipt.quantity}} 件</span></p>
      <button v-if="receipt.photoId && receipt.action==='CHECK'" type="button" @click="openPhoto(receipt.photoId)">查看本次专检原图</button>
    </div>
    <section v-if="pending && order" class="card unresolved">
      <p class="action-reason">上次{{ actionLabels[pending.body?.action] }}的结果未确认。{{closedNotice?'已关单，仅查询历史回执。':'先查回执，查不到时重试原请求。'}}</p>
      <button type="button" :disabled="busy" @click="commit()">{{closedNotice?'查询历史回执':'核对原操作'}}</button>
    </section>
    <template v-if="!id">
      <button v-if="retryTarget" type="button" @click="scan(retryTarget)">重新查询</button>
      <OrderScanCard v-if="scanned" :order="scanned">
        <button type="button" class="filled" @click="router.push({name:'lots',query:{id:scanned.workorderId}})">核对批次</button>
      </OrderScanCard>
      <p v-if="!scanned&&!busy&&!error&&!list.length" class="empty">{{search?'未找到可查看的批次，请核对生产流水号及岗位。':'目前没有待办批次。'}}</p>
      <article v-for="item in list" :key="item.workorderId" class="card">
        <div class="line"><strong>#{{item.serialNo}}</strong><span>{{item.designNo}}</span>
          <span class="tag">{{item.phase==='SAMPLE'?'样品 · 第 '+item.sampleRound+' 轮':'大货'}}</span></div>
        <p>{{summary(item)}} · 本阶段 {{item.required}} 件 <span v-if="item.requestDate"> · 交期 {{item.requestDate}}</span></p>
        <p v-if="item.issues?.length" class="action-reason">{{item.issues.length}} 项待核实</p>
        <button type="button" class="filled" @click="router.push({name:'lots',query:{...route.query,id:item.workorderId}})">{{lotClosedNotice(item)?'已关单 · 查看批次':'核对批次'}}</button>
      </article>
    </template>
    <template v-else-if="order">
      <OrderScanCard v-if="!active && !receipt && !pending" :order="order"/>
      <article class="card overview">
        <div class="line"><strong>#{{order.serialNo}} · {{order.designNo}}</strong>
          <span class="tag">{{order.phase==='SAMPLE'?'样品 · 第 '+order.sampleRound+' 轮':'大货'}}</span>
        </div>
        <p v-if="closedNotice" role="status" class="action-reason">{{closedNotice}}</p>
        <p>第 {{order.revision}} 版 · {{order.material}} · 订购 {{order.quantity}} 件 · 本阶段 {{order.required}} 件</p>
        <p v-if="order.requestDate">交期 {{order.requestDate}}</p>
        <LotInstructions :order="order"/>
        <div class="buttons">
          <button v-if="allowedArtwork" type="button" :disabled="loading" @click="open(path+'/artwork',{originalOnly:true})">查看核定原图</button>
          <small v-if="loading" class="action-reason">正在读取原图…</small>
          <router-link v-if="packaging && !closedNotice" :to="{name:'packaging-qc',query:{search:order.serialNo}}">成品终照与装箱</router-link>
        </div>
        <details>
          <summary>全单数量与路线</summary>
          <dl><template v-for="(label,key) in totals" :key="key"><div v-if="order.totals?.[key]!=null">
            <dt>{{label}}</dt><dd>{{order.totals[key]}}</dd>
          </div></template></dl>
          <p>{{order.steps?.map(s=>s.name).join(' → ')}}</p>
        </details>
        <template v-if="!closedNotice">
          <p v-if="order.totals?.shortage>0" class="action-reason">尚缺 {{order.totals.shortage}} 件，请主管核对补产或备用品。</p>
          <p v-if="order.samplePauseReason" class="action-reason">{{order.samplePauseReason}}</p>
          <p v-if="order.restartReason" class="action-reason">{{order.restartReason}}</p>
          <p v-if="order.makeupReason" class="action-reason">{{order.makeupReason}}</p>
          <LotActionButtons v-if="canAct" :row="order" @open="select"/>
          <p v-if="!readable.length && !actionChoices(order).length" class="action-reason">{{order.reason || '请等待上道交接或由指定岗位核对。'}}</p>
        </template>
      </article>
      <section v-if="order.issues?.length" aria-label="待处理事项">
        <h2>待处理事项 · {{order.issues.length}}</h2>
        <article v-for="issue in order.issues" :key="issue.issueId" class="card unresolved">
          <div class="line"><strong>{{issue.kind==='CORRECT' && issue.firstReceipt ? '首站实收更正申请 · 申请实收' : (issueNames[issue.kind] || '待核对')+' ·'}} {{issue.quantity}} 件</strong>
            <span>{{order.lots?.find(l=>l.lotId===issue.lotId)?.batchNo || 'B'+issue.lotId}}</span></div>
          <p v-if="issue.reason">{{issue.reason}}</p>
          <p v-if="issue.correctionReason" class="action-reason">{{issue.correctionReason}}</p>
          <LotActionButtons v-if="canAct" :row="issue" @open="select"/>
        </article>
      </section>
      <section v-if="readable.length" aria-label="实物批次">
        <h2>实物批次 · {{readable.length}}</h2>
        <article v-for="lot in readable" :key="lot.lotId" class="card">
          <div class="line"><strong>{{lot.batchNo}} · {{lot.name}}</strong>
            <span class="tag">{{lot.pausedAt?'已暂停':lotStates[lot.state] || '待核对'}}</span></div>
          <p><b>{{lot.quantity}}</b> 件 · 第 {{lot.attemptNo}} 轮
            <span v-if="lot.roundNo>1"> · 第 {{lot.roundNo}} 次加工</span>
            <span v-if="lot.ownerName"> · {{lot.ownerName}}</span></p>
          <p v-if="lot.pauseReason" class="action-reason">暂停原因　{{lot.pauseReason}}</p>
          <p v-if="lot.correctionReason" class="action-reason">{{lot.correctionReason}}</p>
          <p v-if="lot.parentId">来源批次 B{{lot.parentId}}</p>
          <p v-if="lot.supplier">加工方　{{lot.supplier}}</p>
          <p v-if="lot.actorName">本厂登记人　{{lot.actorName}}</p>
          <p v-if="lot.destination">本次外发至　{{lot.destination}}</p>
          <p v-if="lotPhotoHint(order,lot)" class="photo-hint">{{lotPhotoHint(order,lot)}}</p>
          <button v-if="lot.photoId" type="button" @click="openPhoto(lot.photoId)">本批专检原图</button>
          <p v-if="lotReason(lot,order)" :class="{'action-reason':!actionChoices(lot,order).length || lot.pausedAt || (lot.code==='FORGEFLOW-N005' && lot.state==='WAIT_CHECK' && !lot.actions?.includes('CHECK'))}">{{lot.reason}}</p>
          <LotActionButtons v-if="canAct" :row="lot" @open="select"/>
        </article>
      </section>
      <LotActionForm v-if="active" :order="order" :target="active.target" :action="active.action" :busy="busy"
        @submit="commit" @close="active=null"/>
      <el-dialog :model-value="!!url" title="原图核对" width="min(94vw,1050px)" append-to-body @close="close">
        <img v-if="url" class="original" :src="url" alt="当前工单核对原图">
      </el-dialog>
    </template>
  </section>
</template>
<style scoped>
.lots { max-width:820px; margin:auto; padding-bottom:52px; font-size:15px; color:#173c33; overflow-wrap:anywhere }
h1,h2,p { margin:0 }
h1 { font-size:22px }
h2 { font-size:16px; margin-top:20px }
header,.line,.search,.buttons { display:flex; flex-wrap:wrap; gap:10px; align-items:center }
header { margin-bottom:15px }
header>div { margin-right:auto }
p { font-size:14px; line-height:1.6; color:#46665e; margin:5px 0 8px }
input,button { border:1px solid #b9cfc4; background:#fff; color:#154633; font:inherit; border-radius:7px; min-width:0; min-height:44px; box-sizing:border-box; padding:9px 12px }
input { flex:1; width:0 }
button,summary { cursor:pointer }
button.filled { background:#146349; color:white; border-color:#146349; font-weight:600 }
.card { margin:11px 0; padding:15px; border-radius:12px; background:white; border:1px solid #d8e6df }
.overview { border-top:4px solid #17634a }
.photo-hint { color:#8d4516; font-size:13px }
.line { justify-content:space-between; gap:5px }
strong { font-size:16px }
b { font-weight:700; color:#153d31; font-size:19px }
.tag,.confirmed { color:#13533c; border-radius:7px; background:#e9f5ee; padding:5px 9px; font-size:13px }
.confirmed { padding:10px; font-size:14px }
.unresolved { border-left:4px solid #bb6825 }
.action-reason { color:#a03320; margin:6px 0; font-size:13px }
summary { padding:10px 0; font-size:14px }
dl { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:10px; margin:4px 0 }
dd { margin:2px 0; font-size:18px; font-weight:600 }
dt { font-size:13px }
.empty { padding:32px 4px; text-align:center }
a { font-size:14px; color:#105e4a; text-decoration:underline; text-underline-offset:3px }
.original { display:block; margin:auto; max-width:100%; max-height:75dvh; object-fit:contain }
@media(max-width:680px) { .lots { padding:10px 11px 52px } }
</style>
