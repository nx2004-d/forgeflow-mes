<script setup>
import MobileOrderArt from './MobileOrderArt.vue'
import { useListDate } from '../use-mobile'
import {computed,ref,onMounted,onBeforeUnmount,watch,useId} from 'vue'
import { ArrowDown } from '@element-plus/icons-vue'
import {useRoute,useRouter} from 'vue-router'
import {api} from '../api'
import {useSession} from '../session'
import {operationJournal} from '../operations'
import {unassignedReceiptHint} from '../plating-records'
import {base, matchingReceipts, receiptOperation, validCount, sendOperation} from '../plating-mobile'

const listDate=useListDate()

const props=defineProps({search:{type:String,default:''},targetOrder:Object,assigned:Boolean})
const emit=defineEmits(['received'])
const route=useRoute(), router=useRouter()
const journal=operationJournal(sessionStorage,useSession().user.userId,props.assigned?'assigned-plating-confirm':'coloring-plating-confirm')
const rows=ref([]), current=ref(null), qty=ref(''), error=ref(''), busy=ref(false), pending=ref(journal.read())
const remark=ref('')
const short=computed(()=>current.value && validCount(qty.value,current.value.quantity,0) && +qty.value<current.value.quantity)
const valid=computed(()=>current.value && validCount(qty.value,current.value.quantity,0)
  && (!props.assigned || !short.value || !!remark.value.trim()))
const focused=computed(()=>route.query.receipt!==undefined)
const collapsible=computed(()=>!props.assigned && !focused.value)
const open=ref(false)
const expanded=computed(()=>!collapsible.value || open.value)
const inboxId=useId()
watch([()=>props.search,()=>props.targetOrder],([search,target])=>{
  open.value=!!(search.trim() || target)
},{immediate:true})
const received=ref('')
const idMatches=(value,id)=>typeof value==='string' && /^[1-9]\d{0,18}$/.test(value) && value===String(id)
const matches=computed(()=>{
  if(!focused.value)return matchingReceipts(rows.value,props.search)
    .filter(row=>!props.targetOrder || sameOrder(row,props.targetOrder))
  const {receipt,receiptOrder,receiptLine}=route.query
  return rows.value.filter(row=>!row.ownHandoff && !row.adminOverride && idMatches(receipt,row.handoffId)
    && (receiptOrder===undefined || idMatches(receiptOrder,row.workorderId))
    && (receiptLine===undefined || idMatches(receiptLine,row.handoffLineId)))
})
const receiptGalleryRows=computed(()=>matches.value.map(row=>({...row,galleryKey:`handoff:${row.handoffLineId}`,
  galleryLabel:[row.serialNo||row.orderNo,row.sourceBatch,`交接 H-${row.handoffLineId}`,`${row.quantity} 件`].filter(Boolean).join(' · ')})))
const canRetry=computed(()=>!focused.value || matches.value.some(row=>
  row.handoffLineId===pending.value?.body.lines[0].handoffLineId
    && pending.value?.url===base+'/handoffs/'+row.handoffId+'/confirm' && !pending.value?.body.adminOverride))
function showAll(){
  const query={...route.query}
  delete query.receipt
  delete query.receiptOrder
  delete query.receiptLine
  router.replace({path:route.path,query})
}
watch(()=>[route.query.receipt,route.query.receiptOrder,route.query.receiptLine],()=>{
  current.value=null
  received.value=error.value=''
})
const ready=ref(false),reading=ref(false),readError=ref(''),lastRead=ref('')
const verified=computed(()=>ready.value && !reading.value)
const receiptReason=computed(()=>busy.value?'正在提交签收，请稍候。':readError.value?'此处为上次读取结果，请先重新读取签收列表。'
  :!verified.value?'正在核对签收列表，请稍候。':pending.value&&!canRetry.value?'上一笔签收结果未确认，请返回待签收列表核对原记录。':'')
function sameOrder(row, job) {
  return String(row.serialNo) === String(job.serialNo)
    && (job.workorderId == null || String(row.workorderId) === String(job.workorderId))
}
// Use the server-scoped inbox. A receipt may be assigned to another worker.
function canReceiveOrder(job) {
  return verified.value && !pending.value && (focused.value?matches.value:rows.value).some(row => sameOrder(row, job)
    && (!row.ownHandoff || row.adminOverride === true))
}
defineExpose({refresh,ready,canReceiveOrder,matchCount:computed(()=>matches.value.length),totalCount:computed(()=>rows.value.length)})
let seq=0,timer
async function refresh() {
  if(document.hidden || reading.value || busy.value || current.value) return
  const request=++seq
  reading.value=true
  try {
    const {data}=await api(base+(props.assigned?'/assigned-receipts':'/coloring-receipts'))
    if(request===seq) {
      if(!Array.isArray(data?.rows))throw Error('签收列表不完整，请重新读取。')
      const receipts=data.rows
      rows.value=props.assigned ? receipts.filter(row=>!row.ownHandoff && !row.adminOverride) : receipts
      readError.value='';ready.value=true
      lastRead.value=new Date().toLocaleString('zh-CN',{hour12:false})
    }
  } catch(e) {
    if(request!==seq)return
    if(e.code===403)rows.value=[]
    ready.value=false
    readError.value=e.code===403 ? '当前账号没有签收权限，请联系主管核对岗位。'
      : e.code===0 ? '网络中断或超时，请检查网络后重新读取。' : e.message || '签收列表读取失败，请重新读取。'
  } finally {if(request===seq)reading.value=false}
}
function openReceipt(row) {
  if(!verified.value || busy.value || pending.value || (row.ownHandoff && row.adminOverride!==true))return
  const actual=matches.value.find(item=>item.handoffLineId===row.handoffLineId && item.handoffId===row.handoffId)
  if(!actual)return
  current.value=actual;qty.value='';remark.value='';error.value=''
}
async function confirm() {
  if(!verified.value||busy.value||(pending.value?!canRetry.value:!valid.value||!matches.value.includes(current.value)))return
  const row=current.value || rows.value.find(item=>item.handoffLineId===pending.value?.body.lines[0].handoffLineId)
  busy.value=true;error.value=''
  try {
    if(!pending.value)pending.value=journal.prepare(...receiptOperation(row,qty.value,remark.value))
    const {adminOverride,lines}=pending.value.body
    await sendOperation(api,journal)
    rows.value=rows.value.filter(item=>item.handoffLineId!==lines[0].handoffLineId)
    if(focused.value)received.value='交接明细 H-'+lines[0].handoffLineId+' 已签收，实收 '+lines[0].receivedQuantity+' 件。'
    current.value=null
    emit('received',row,lines[0].receivedQuantity,adminOverride)
  }catch(e){
    error.value=e.message
    if([403,409].includes(e.code)){
      current.value=null
      ready.value=false
    }
  }
  finally{pending.value=journal.read();busy.value=false}
  if(!error.value || !ready.value)await refresh()
}
onMounted(()=>{
  refresh();timer=setInterval(refresh,20000)
  window.addEventListener('focus',refresh)
  window.addEventListener('online',refresh)
  document.addEventListener('visibilitychange',refresh)
})
onBeforeUnmount(()=>{
  ++seq;clearInterval(timer)
  window.removeEventListener('focus',refresh)
  window.removeEventListener('online',refresh)
  document.removeEventListener('visibilitychange',refresh)
})
</script>
<template>
  <section v-if="assigned || focused || matches.length || pending || error || readError || current" class="incoming" :class="{compact:!assigned}" aria-label="电镀待签收">
    <div v-if="assigned || focused || matches.length" class="line">
      <h2 v-if="collapsible" class="receipt-heading">
        <button type="button" class="receipt-toggle" :aria-expanded="expanded" :aria-controls="inboxId" @click="open=!open">
          <span>新到待签收 <span v-if="ready && matches.length" class="receipt-count">{{ matches.length }}</span></span>
          <span class="receipt-toggle-actions">
            <small v-if="expanded && matches.length">最新交接在前</small>
            <span class="receipt-toggle-label">{{expanded?'收起':'展开'}} <ArrowDown aria-hidden="true" /></span>
          </span>
        </button>
      </h2>
      <h2 v-else>{{assigned?'派给我的电镀批次':'新到待签收'}} <span v-if="ready && matches.length" class="receipt-count">{{ matches.length }}</span></h2>
      <small v-if="assigned && lastRead">上次成功读取 {{ lastRead }}</small>
      <small v-else-if="!collapsible && matches.length">最新交接在前</small>
    </div>
    <div v-if="focused" class="line receipt-focus">
      <strong v-if="matches.length">交接单 {{ matches[0].handoffId }}</strong>
      <button type="button" :disabled="busy" @click="showAll">返回待签收列表</button>
      <small v-if="busy" class="action-reason" role="status">{{receiptReason}}</small>
    </div>
    <p v-if="received" role="status">{{received}}</p>
    <div v-if="readError" class="read-failure">
      <p role="alert">签收列表读取失败。{{readError}} 核实前无法签收。</p>
      <button type="button" :disabled="reading" @click="refresh">{{reading?'正在读取…':'重新读取'}}</button>
      <small v-if="reading" class="action-reason" role="status">正在重新读取签收列表，请稍候。</small>
    </div>
    <p v-else-if="(assigned || focused) && !ready" role="status">正在读取派给我的电镀批次…</p>
    <p v-else-if="focused && !matches.length && !received" role="alert">指定交接明细已签收、已改派或不在当前岗位范围，请返回车间任务核对。</p>
    <p v-else-if="!focused && assigned && !matches.length && !pending" role="status">暂无派给我的电镀批次。</p>
    <small v-else-if="expanded && reading && matches.length" role="status" class="verifying">正在核对最新批次，读取完成后可签收。</small>
    <div v-if="pending && !current">
      <p>交接编号 H-{{ pending.body.lines[0].handoffLineId }} · 实收 {{ pending.body.lines[0].receivedQuantity }} 件</p>
      <button v-if="canRetry" :disabled="busy || !verified" @click="confirm">{{pending.body.adminOverride?'重试管理员代签收':'重试原签收'}}</button>
      <small v-if="receiptReason" class="action-reason" role="status">{{receiptReason}}</small>
    </div>
    <p v-if="error && !current" role="alert">{{error}}</p>
    <div v-show="expanded" :id="inboxId" class="inbox">
      <article v-for="row in expanded ? receiptGalleryRows : []" :key="row.handoffLineId" class="incoming-row">
        <MobileOrderArt v-if="!assigned" :order-id="row.workorderId" :serial-no="row.serialNo || row.orderNo" :gallery-key="row.galleryKey" :gallery-label="row.galleryLabel" :orders="current || busy || pending ? [] : receiptGalleryRows" />
        <div class="line"><b class="tag">电镀已交出</b><small>{{ listDate(String(row.handoffAt || '').replace('T',' ').slice(0,16)) }}</small></div>
        <div class="line hero"><strong>{{row.serialNo}}</strong><b>{{row.quantity}} <small>件</small></b></div>
        <div class="batch-info">
          <small>交接编号 H-{{row.handoffLineId}}<template v-if="row.platingColor"> · {{row.platingColor}}</template></small>
          <small>批次 {{row.sourceBatch || '—'}}</small>
        </div>
        <small v-if="assigned">{{row.senderName || '电镀'}} → {{row.nextStageName}} · {{row.nextReceiverName}} 本人签收</small>
        <button :disabled="busy || !verified || !!pending || (row.ownHandoff && row.adminOverride!==true)" @click="openReceipt(row)">
          {{row.adminOverride===true?'管理员代签收':'核对签收'}}
        </button>
        <small v-if="row.ownHandoff && row.adminOverride!==true" class="action-reason" role="status">本人不能签收自己交出的批次，请交由其他有权限的收货人签收。</small>
        <small v-else-if="receiptReason || pending" class="verifying action-reason" role="status">{{pending && !canRetry ? '这条明细不能代替上一笔签收，请按页首提示核对原记录。' : receiptReason || '上笔签收尚未确认，请先重试原签收。'}}</small>
      </article>
    </div>
    <el-dialog v-if="current" :model-value="true" append-to-body :title="current.adminOverride===true?'管理员代签收':'核对电镀交接'" width="min(400px,94vw)"
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" @close="current=null">
      <p>{{current.serialNo}} · {{current.platingColor}} · 交出 {{current.quantity}} 件</p>
      <p class="batch">交接编号 H-{{current.handoffLineId}} · 批次 {{current.sourceBatch || '—'}}</p>
      <p v-if="assigned">{{current.senderName || '电镀'}} → {{current.nextStageName}} · {{current.nextReceiverName}}</p>
      <p v-if="current.adminOverride===true" class="override">
        <strong v-if="current.ownHandoff">这笔交接由您本人交出。</strong>代签收会记录交出人、代签人和实收数量。
      </p>
      <p v-else-if="!assigned && !current.nextReceiverId && !current.nextReceiverName">{{unassignedReceiptHint}}</p>
      <label>实收件数 <input v-model="qty" type="number" inputmode="numeric" :disabled="busy||!!pending" min="0" :max="current.quantity"></label>
      <p v-if="short">少 {{current.quantity-qty}} 件，差额将进入交接待核对，请联系电镀主管核实。</p>
      <label v-if="assigned && short">差异说明 <input v-model="remark" maxlength="500" :disabled="busy||!!pending" placeholder="请填写实收情况"></label>
      <small v-if="pending && !receiptReason" class="action-reason" role="status">签收结果待确认，件数已锁定，请重试原签收。</small>
      <p v-if="error" role="alert">{{error}}</p>
      <template #footer>
        <el-button :disabled="busy" @click="current=null">取消</el-button>
        <el-button type="primary" :disabled="busy||!verified||(pending?!canRetry:!valid)" @click="confirm">
          {{pending?(pending.body.adminOverride?'重试管理员代签收':'重试原签收'):current.adminOverride===true?'确认代签收':'确认实收'}}
        </el-button>
        <small v-if="receiptReason || (!pending && !valid)" class="action-reason" role="status">
          {{ receiptReason || (assigned && short ? '请填写差异说明，核对后再签收。' : '请填 0 到 '+current.quantity+' 之间的整数') }}
        </small>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
.incoming{margin:18px 0;color:#182f29}
.line{display:flex;align-items:center;justify-content:space-between;gap:8px;flex-wrap:wrap}
h2{margin:0;font-size:19px}
.receipt-count{display:inline-block;padding:0 8px;background:#bf4516;color:white;border-radius:8px;font-size:17px;line-height:25px}
.receipt-heading{flex:1;min-width:0}
.incoming .receipt-toggle{display:flex;align-items:center;justify-content:space-between;gap:8px;margin:0;padding:4px 0;min-height:44px;background:transparent;color:inherit;font:inherit;font-weight:650;text-align:left}
.receipt-toggle-actions{display:inline-flex;align-items:center;gap:8px;flex:none;white-space:nowrap}
.receipt-toggle-actions small{font-weight:400}
.receipt-toggle-label{display:inline-flex;align-items:center;gap:4px;color:#52675e;font-size:14px;font-weight:500;white-space:nowrap}
.receipt-toggle-label svg{width:15px;height:15px}
.receipt-toggle[aria-expanded=true] svg{transform:rotate(180deg)}
.inbox{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,300px),1fr));gap:10px;margin-top:10px}
.incoming-row{display:flex;flex-direction:column;gap:5px;padding:14px;background:#fff;border:1px solid #efba83;border-left:5px solid #d65d15;border-radius:13px}
.incoming-row,.batch{overflow-wrap:anywhere}
.incoming small{color:#52675e;font-size:14px}
.tag{font-size:15px;color:#a53d09}
.hero{margin-top:3px;font-size:26px;line-height:1.25}
.hero strong{font-size:32px}
.incoming button{width:100%;min-height:48px;margin-top:6px;border:none;background:#0e5c40;color:white;font-size:17px;font-weight:650;border-radius:9px;cursor:pointer}
.incoming button:disabled{opacity:.55;cursor:not-allowed}
.incoming .receipt-focus button{width:auto;padding:8px 12px;font-size:15px}
.override{padding:10px;background:#fff4e5;color:#8d360a;border-radius:8px}
input{min-height:46px;width:110px;border:1px solid #a2b9b0;border-radius:6px;padding:8px;font-size:18px}
.incoming [role=alert],[role=alert],.incoming .verifying{color:#9e3123}
.read-failure{display:flex;align-items:center;gap:10px;margin-top:8px;background:#fff2ef;border-radius:8px;padding:10px}
.read-failure p{font-size:14px;line-height:1.5;margin:0;flex:1}
.incoming .read-failure button{width:auto;flex:none;min-height:44px;margin:0;padding:8px 12px;font-size:15px}
.batch-info{display:flex;flex-direction:column;gap:5px}
@media(max-width:900px){
  .compact{margin:8px 0}
  .compact h2{font-size:15px}
  .compact .receipt-count{font-size:13px;line-height:20px;padding:0 6px;border-radius:6px}
  .compact .inbox{margin-top:5px;gap:6px;grid-template-columns:minmax(0,1fr)}
  .compact .incoming-row:has(>.art-cell){grid-template-columns:60px minmax(0,1fr) auto}
  .compact .incoming-row>.art-cell{grid-area:1/1/4/2;align-self:center}
  .compact .incoming-row{
    display:grid;grid-template-columns:minmax(0,1fr) auto;gap:2px 8px;
    padding:7px 8px;border-left-width:3px;border-radius:8px;line-height:1.35
  }
  .compact .incoming-row>.line{justify-content:flex-start;gap:2px 10px}
  .compact .tag,.compact small{font-size:12px}
  .compact .hero{margin:0;font-size:16px}
  .compact .hero strong{font-size:19px}
  .compact .batch-info{flex-flow:row wrap;gap:1px 8px}
  .compact .incoming-row>button{
    grid-area:1/-2/4/-1;align-self:center;min-height:44px;width:auto;
    padding:0 10px;margin:0;border-radius:6px;font-size:14px
  }
  .compact .verifying{grid-column:1/-1}
}
</style>
