<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import PrintingReturn from '../components/PrintingReturn.vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, label, actionSpecs } from '../api'
import { eventNames } from '../flow-event-names'
import { routeProgress } from '../flow-display-status'
import { formatMinute } from '../format-minute'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { progressImagesEnabled, stageHandoffTrial } from '../feature-flags'
import { progressImageJournal } from '../progress-image-journal'
import { isSupportedProgressImage } from '../progress-image-upload'
import StageHandoffButtons from '../components/StageHandoffButtons.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import StagePhotoGallery from '../components/StagePhotoGallery.vue'
import WorkshopTrace from '../components/WorkshopTrace.vue'
import OperationsInsights from '../components/OperationsInsights.vue'
import { isExecutionOrder } from '../order-execution'
import { workshopPersonalOnly } from '../router'
const tracing=ref(false)

const props=defineProps({orderId:[String,Number],serialNo:[String,Number],versioned:Boolean})
const emit=defineEmits(['progress-status'])
const route=useRoute(),router=useRouter(),session=useSession(),id=props.orderId || route.params.id
const order=ref(null),allowed=ref([]),printingMovementRequired=ref(false),sampleReportRequired=ref(false),movementQuantity=ref(''),events=ref([]),busy=ref(false),sending=ref(false),error=ref(''),historyError=ref(''),dialog=ref(false),selected=ref(''),remark=ref(''),target=ref(null),formError=ref(''),progressImageBusy=ref(false),progressImageError=ref(''),progressImageResult=ref(null),progressImageOperationId=ref('')
const dedicated=computed(()=>props.versioned || isExecutionOrder(order.value))
const workstation=computed(()=>{
  const current=order.value?.currentStage
  if (!dedicated.value || ['SHIPPED','CLOSED','CANCELED'].includes(order.value?.flowStatus)) return null
  if (current?.stageStatus==='SAMPLE_HOLD') return {name:'samples',label:'样品确认与放行'}
  if (['PENDING_REVIEW','ON_HOLD'].includes(order.value.flowStatus) || current?.workshopCodeSnapshot==='FORGEFLOW-N001') {
    return {name:'order',label:'生产单核对资料',params:{id},query:{tab:'sheet'}}
  }
  const code=current?.workshopCodeSnapshot
  if (router.hasRoute('lots') && code!=='FORGEFLOW-N002' && code!=='FORGEFLOW-N021') {
    return {name:'lots',label:'批次作业',query:{id}}
  }
  const name=({
    'FORGEFLOW-N002':'mould-intake','FORGEFLOW-N005':'stamping-inspection','FORGEFLOW-N025':'production-routes',
    'FORGEFLOW-N008':'plating','FORGEFLOW-N009':'plating','FORGEFLOW-N011':'coloring','FORGEFLOW-N026':'quality',
    'FORGEFLOW-N016':'printing','FORGEFLOW-N017':'printing','FORGEFLOW-N020':'packaging-qc','FORGEFLOW-N021':'shipping'
  })[code]
  if (!name) return null
  if (name==='mould-intake') return {name,label:'刻模报工',query:{qr:order.value.orderNo}}
  return {name,label:current.workshopNameSnapshot,query:name==='production-routes'?{id}:undefined}
})
const returnData=ref(null)
const toolbarActions=computed(()=>returnData.value ? allowed.value.filter(a=>a!=='COMPLETE') : allowed.value)
const printingMovementRemaining=ref(null), printingBlockReason=ref('')
const journal=operationJournal(sessionStorage,session.user.userId,'order:'+id),pending=ref(journal.read())
if (pending.value?.url === '/badge/flow/orders/'+id+'/close') {
  journal.clear()
  pending.value = null
}
const photoJournal=progressImageJournal(session.user.userId,'order:'+id),photoPending=ref(null)
const stagePhotos=ref([]),stagePhotosLoading=ref(false),stagePhotosError=ref(''),flowGallery=ref(route.query.gallery==='1')
const progressWait=computed(()=>sending.value ? '正在提交工序操作，请等结果返回。'
  : busy.value ? '正在读取进度，请等刷新完成。'
  : progressImageBusy.value ? '正在识别现场照片，请等待识别完成。' : '')
const progressReason=computed(()=>progressWait.value || (pending.value ? '上一笔操作结果待确认，请先点“重试原操作”。'
  : photoPending.value ? '上次照片识别结果待确认，请先点“重试原照片”。' : ''))
const handoffTrial=ref(null)
const routeState=computed(()=>{
  if (!order.value) return null
  const state=routeProgress(order.value)
  if (dedicated.value && !state && order.value.flowStatus==='ON_HOLD') return {status:'待审批'}
  if (order.value.currentStage?.stageStatus==='SAMPLE_HOLD') return {status:label('SAMPLE_HOLD')}
  return state
})
const partialSummary=ref(null), partialError=ref('')
const partialLeaves=computed(()=>partialSummary.value?.batches?.filter(b=>b.state!=='SPLIT')||[])
const parkedRoot=computed(()=>partialSummary.value?.state==='SPLIT' && String(partialSummary.value.rootOrderId)===String(id))
let photosRequest=0,progressRequest=0,refreshing=false
async function loadStagePhotos(){
  const request=++photosRequest;stagePhotosLoading.value=true;stagePhotosError.value=''
  try{const result=(await api('/mes/orders/'+id+'/stage-photos')).data;if(!Array.isArray(result))throw new Error('工序照片列表格式无法识别，请重试。');if(request===photosRequest)stagePhotos.value=result}
  catch(e){if(request===photosRequest){stagePhotos.value=[];stagePhotosError.value=e.code===403?'没有查看本订单工序照片的权限。':e.code===404?'当前服务尚未提供本订单工序照片。':e.message}}
  finally{if(request===photosRequest)stagePhotosLoading.value=false}
}
watch(()=>route.query.gallery,value=>{if(value==='1')flowGallery.value=true})
const qualityConfirmation=ref(false)
function actionSpec(action){
  const base=actionSpecs[action]||{}
  if(action==='COMPLETE'&&qualityConfirmation.value)return {...base,label:'质检并完成本部门'}
  if(action!=='COMPLETE'||!printingMovementRequired.value)return base
  if(printingMovementRemaining.value===0)return {...base,label:'确认回厂放行'}
  return {...base,label:order.value?.currentStage?.workshopCodeSnapshot==='FORGEFLOW-N016'?'登记实际送出':'登记实际回厂'}
}
const movementRequired=computed(()=>selected.value==='COMPLETE'&&printingMovementRequired.value&&printingMovementRemaining.value!==0)
const spec=computed(()=>actionSpec(selected.value)),targets=computed(()=>order.value?.stages.filter(s=>s.seqNo<=order.value.currentStage?.seqNo)||[]),canUploadProgressImage=computed(()=>!dedicated.value&&progressImagesEnabled&&session.can('mes:order:artwork:upload')&&!pending.value)
async function load(silent=false){
  const request=++progressRequest
  refreshing=true
  if(!silent){busy.value=true;error.value=''}
  try{
    const {data}=await api('/badge/flow/orders/'+id+'/allowed-actions')
    if(request!==progressRequest)return
    if(dialog.value && order.value?.version!==data.order.version) dialog.value=false
    order.value=data.order
    if(dedicated.value){pending.value=null;dialog.value=false;photoPending.value=null}
    allowed.value=dedicated.value?[]:data.allowedActions.filter(a=>actionSpecs[a])
    printingMovementRequired.value=!dedicated.value&&data.printingMovementRequired===true
    returnData.value=printingMovementRequired.value && data.order.currentStage?.workshopCodeSnapshot==='FORGEFLOW-N017'
      && data.printingReview && allowed.value.includes('COMPLETE') && !data.printingBlockReason ? data : null
    qualityConfirmation.value=data.qualityConfirmation===true && !printingMovementRequired.value
    printingBlockReason.value=data.printingBlockReason || ''
    printingMovementRemaining.value=Number.isSafeInteger(data.printingMovementRemaining)&&data.printingMovementRemaining>=0
      ? data.printingMovementRemaining : null
    sampleReportRequired.value=!dedicated.value&&data.sampleReportRequired===true
    emit('progress-status',data.order.flowStatus,routeState.value?.status)
    handoffTrial.value?.refresh()
    const photos=loadStagePhotos()
    const batchLoad=api('/mes/routes/partial-summary/'+id).then(({data})=>{
      if(request===progressRequest){partialSummary.value=data?.rootOrderId?data:null;partialError.value=''}
    }).catch(e=>{if(request===progressRequest && e.code!==404){partialError.value=e.message}})
    try{
      const timeline=(await api('/badge/flow/orders/'+id+'/timeline')).data
      if(request===progressRequest){events.value=timeline;historyError.value=''}
    }catch(e){if(request===progressRequest)historyError.value=e.message}
    await Promise.all([photos,batchLoad])
  }catch(e){if(request===progressRequest&&!silent)error.value=e.message}
  finally{if(request===progressRequest){refreshing=false;busy.value=false}}
}
function refreshOnReturn(){
  if(document.visibilityState==='visible'&&!refreshing&&!sending.value&&!progressImageBusy.value&&!dialog.value)void load(true)
}
function choose(action){if(dedicated.value)return;selected.value=action;remark.value='';target.value=order.value.currentStageId;movementQuantity.value='';formError.value=''
  if(action==='COMPLETE' && qualityConfirmation.value && !pending.value) return confirm()
  dialog.value=true
}
async function submitReturn(body, clear) {
  if(progressReason.value || body.reviewVersion!==returnData.value?.printingReview.version)return
  try {
    pending.value=journal.prepare('/badge/flow/stages/'+order.value.currentStageId+'/complete',body)
    if(await confirm())clear()
  } catch {error.value='无法保留本次操作，请检查浏览器存储后重试。'}
}
async function confirm(){
  if(sending.value||!order.value||dedicated.value)return
  if(!pending.value){
    if(spec.value.reason&&!remark.value.trim()){formError.value='请填写原因';return}
    if(spec.value.target&&!target.value){formError.value='请选择返工目标部门';return}
    if(!allowed.value.includes(selected.value)){formError.value='该操作已不可用，请刷新';return}
    if(movementRequired.value){
      const quantity=Number(movementQuantity.value)
      if(!Number.isSafeInteger(quantity)||quantity<1){formError.value='请填写实际数量';return}
      if(printingMovementRemaining.value!==null&&quantity>printingMovementRemaining.value){formError.value='回厂件数超过剩余待回数量';return}
    }
    const body={expectedVersion:order.value.version}
    if(movementRequired.value)body.handoffQuantity=Number(movementQuantity.value)
    if(remark.value.trim())body.remark=remark.value.trim()
    if(spec.value.target)body.targetStageId=target.value
    journal.prepare('/badge/flow/'+(spec.value.stage?'stages/'+order.value.currentStageId:'orders/'+id)+'/'+spec.value.path,body)
  }
  pending.value=journal.read();sending.value=true;error.value=''
  try{
    const original=pending.value
    await journal.send(api,({data})=>{
      if(original.body.reviewVersion && (String(data?.workorderId)!==String(id) || data.operationId!==original.body.operationId))
        throw new Error('回执与本批不符，已保留原操作，请先核对后重试。')
    })
    pending.value=null
    dialog.value=false
    ElMessage({type:'success',message:'操作已确认',grouping:true})
    await load()
    return true
  }
  catch(e){
    pending.value=journal.read()
    if(e.code===409){dialog.value=false;await load();error.value=/质量中心|图稿/.test(e.message) ? e.message : '订单状态已更新或请求发生冲突，请查看最新状态后重新选择操作。';ElMessage.warning('已刷新最新状态，请重新确认')}
    else{dialog.value=false;if(!pending.value)await load();error.value=e.message}
  }finally{sending.value=false}
}
async function selectProgressImage(event){
  const file=event.target.files?.[0];event.target.value='';if(file)await sendProgressImage(file)
}
async function sendProgressImage(file){
  if(progressImageBusy.value||!canUploadProgressImage.value)return
  progressImageError.value='';progressImageResult.value=null
  if(!isSupportedProgressImage(file)){progressImageError.value='请选择10MB以内的 PNG/JPEG 图片';return}
  progressImageBusy.value=true
  try{
    const record=await photoJournal.prepare(file);photoPending.value=record;progressImageOperationId.value=record.operationId
    const form=new FormData();form.append('operationId',record.operationId);form.append('file',record.file,record.file.name)
    const response=await api(`/mes/orders/${id}/progress-image`,{method:'POST',body:form,timeoutMs:150000})
    progressImageResult.value=response.data;await photoJournal.clear(record);photoPending.value=null;progressImageOperationId.value='';await load();ElMessage({type:'success',message:response.data?.progressApplied?'图片识别完成，生产进度已更新':'图片已上传，识别结果需要人工确认',grouping:true})
  }catch(e){
    if(!e.uncertain&&e.code&&e.code!==401){await photoJournal.clear(photoPending.value);photoPending.value=null}
    progressImageError.value=e.message+'；原照片和请求编号已保留时，请重试原照片。'
  }finally{progressImageBusy.value=false}
}
onMounted(async()=>{
  window.addEventListener('focus',refreshOnReturn)
  document.addEventListener('visibilitychange',refreshOnReturn)
  await load()
  if(progressImagesEnabled&&!dedicated.value)try{photoPending.value=await photoJournal.read()}catch{progressImageError.value='无法恢复待确认照片，请检查浏览器存储。'}
})
onBeforeUnmount(()=>{
  window.removeEventListener('focus',refreshOnReturn)
  document.removeEventListener('visibilitychange',refreshOnReturn)
  ++progressRequest
  ++photosRequest
})
</script>
<style scoped>
.progress-content .panel > .toolbar{margin-top:16px}.progress-content .page-head{margin-bottom:10px;align-items:center}.progress-content .page-head h2{margin:0}
.progress-image-upload{position:relative;display:inline-flex;align-items:center;justify-content:center;min-height:32px;padding:0 13px;border:1px solid #9dcab5;border-radius:7px;background:#f2faf5;color:#21694f;font-size:13px;font-weight:600;cursor:pointer;overflow:hidden}.progress-image-upload:hover{background:#e6f5ec;border-color:#71ae91}.progress-image-upload input{position:absolute;inset:0;width:100%;height:100%;opacity:0;cursor:pointer}.progress-image-upload.disabled{opacity:.6;cursor:wait}.progress-image-message{margin-top:12px}
.flow-heading,.flow-name,.flow-meta{display:flex;align-items:center;gap:8px}
.flow-heading{margin:15px 0 10px;border-top:1px solid #e5ebe8;padding-top:12px}.flow-heading h3{margin:0;color:#243e35;font-size:15px}.flow-heading span,.flow-meta,.flow-times{font-size:12px;color:#566b61}
.flow-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,212px),1fr));gap:10px;list-style:none;margin:0;padding:0}
.flow-grid li{min-width:0;border:1px solid #dfe8e3;border-radius:10px;padding:14px;background:#fafcfb}
.flow-grid li[aria-current="step"]{border-color:#318366;background:#fff;box-shadow:0 0 0 1px #318366,0 5px 16px rgba(23,92,65,.09)}
.flow-name{flex-wrap:wrap;gap:8px}.flow-name strong{font-size:15px;line-height:1.45;overflow-wrap:anywhere;color:#213c32}.flow-seq{display:inline-flex;align-items:center;justify-content:center;width:27px;height:27px;border-radius:7px;background:#edf3ef;color:#657d70;font:600 12px/1 ui-monospace,monospace;font-variant-numeric:tabular-nums}.flow-grid li[aria-current="step"] .flow-seq{background:#165f4b;color:#fff}
.flow-now{display:inline-flex;align-items:center;margin-left:auto;padding:4px 8px;border-radius:6px;background:#e9f5ee;color:#176044;white-space:nowrap;font-size:12px;line-height:1.3;font-weight:700}.flow-grid li[aria-current="step"] .flow-name strong{color:#124f3b}.flow-grid li[aria-current="step"] .flow-status{color:#176044;font-weight:700}
.flow-meta{margin:6px 0 9px}.flow-status{display:inline-flex;align-items:center;gap:5px;color:#42594d}.flow-status::before{content:'';width:7px;height:7px;border-radius:50%;background:#99a69e}.flow-meta span+span{border-left:1px solid #d6dfd9;padding-left:8px}
[aria-current="step"] .flow-status::before,[data-state="DONE"] .flow-status::before{background:#218562}[data-state="REWORK_HOLD"] .flow-status::before{background:#aa6c19}
.flow-times{margin:0;border-top:1px solid #e2e9e4;padding-top:6px;line-height:1.65}.flow-times div{display:flex;align-items:baseline;justify-content:space-between;gap:8px}.flow-times dt{flex:none}.flow-times dd{margin:0;text-align:right;white-space:nowrap;font-variant-numeric:tabular-nums;color:#344c41}.flow-times dd.empty{color:#63756b}
.timeline-panel h2{margin-bottom:18px}.timeline-panel :deep(.el-timeline){padding-left:5px;margin:0}.timeline-panel :deep(.el-timeline-item){padding-bottom:18px}.timeline-panel :deep(.el-timeline-item:last-child){padding-bottom:0}.timeline-panel :deep(.el-timeline-item__tail){border-left:2px solid #dce9e1;left:5px}.timeline-panel :deep(.el-timeline-item__node){width:12px;height:12px;left:0;background:#fff;border:2px solid #79a991;box-sizing:border-box}.timeline-panel :deep(.el-timeline-item__wrapper){padding-left:24px;top:-4px}.timeline-panel :deep(.el-timeline-item__timestamp){margin:0 0 6px;color:#71877c;font-size:12px;line-height:1.4;font-variant-numeric:tabular-nums}.timeline-entry{border:1px solid #e2ebe5;border-radius:9px;background:#fafcfb;padding:11px 14px}.timeline-entry-head{display:flex;align-items:baseline;gap:6px 14px;flex-wrap:wrap}.timeline-entry-head strong{color:#214a3b;font-size:14px}.timeline-stage{color:#5d7669;font-size:13px}.timeline-change{margin-top:5px;color:#536c60;font-size:12px}.timeline-entry .event-meta{margin-top:5px;color:#7a8e83;font-size:12px}.timeline-entry .break{margin:7px 0 0;font-size:13px;line-height:1.6}.timeline-empty{margin:0;color:#71877c;font-size:13px}@media(max-width:600px){.flow-grid{gap:8px}.timeline-entry{padding:10px 12px}.timeline-panel :deep(.el-timeline-item__wrapper){padding-left:20px}}
.flow-grid.handoff-enabled { grid-template-columns:repeat(auto-fit,minmax(min(100%,365px),1fr)); }
.flow-name:has(.stage-handoff-buttons) .flow-now { margin-left:0; }
.flow-handoff-notice { margin:0 0 8px; color:#795512; font-size:12px; line-height:1.45; }

</style>
<template><div class="page-head" v-if="!orderId"><div><h1>{{ order?.orderNo || '订单详情' }}</h1><p class="muted">订单专属部门流程 · 发货后由业务员核实客户收货情况</p></div><div class="row"><router-link to="/orders">返回订单</router-link><el-button :loading="busy" :disabled="sending" @click="load()">刷新</el-button></div>
<small v-if="busy || sending" class="action-reason action-reason--row" role="status">{{ progressWait }}</small></div>
<el-alert v-if="error" :title="error" type="error" :closable="false" class="error" />
<small v-if="orderId && (sending || (!pending && busy))" class="action-reason" role="status">{{ progressWait }}</small>
<el-alert v-if="pending && !sending" title="上一笔操作结果尚未确认。请重试原操作，确认结果后才能提交新操作。" type="warning" :closable="false" class="error" />
<div v-if="pending && !sending" class="toolbar"><el-button type="warning" :disabled="busy" @click="confirm">重试原操作</el-button>
<small class="action-reason" role="status">{{ progressReason }}</small></div>
<div v-if="order" class="progress-content" v-loading="busy"><div><section class="panel"><div class="page-head"><h2>生产状态</h2>
<el-button v-if="!workshopPersonalOnly(session)&&session.can('mes:route:manage','badge:progress:board','mes:pro:workorder:list')" @click="tracing=true">查看订单全程</el-button>
<router-link v-if="serialNo && ['SHIPPED','CLOSED'].includes(order.flowStatus) && router.hasRoute('shipping-customers')"
  :to="{name:'shipping-customers',query:{search:serialNo}}">客户确认与售后</router-link>
<el-tag>{{ parkedRoot?'分批生产中':routeState?.status || label(order.flowStatus) }}</el-tag></div>
<WorkshopTrace v-if="tracing" :order-id="id" @close="tracing=false"/>
<OperationsInsights v-if="!workshopPersonalOnly(session) && session.can('mes:route:manage') && !parkedRoot"
  :key="id" :order-id="id" :refresh-key="order" compact/>
<el-progress :percentage="order.progressPercent||0" />
<div v-if="partialSummary" class="partial-summary">
  <div class="page-head"><h3>部分返工 · 批次进度</h3><router-link v-if="String(partialSummary.rootOrderId)!==String(id)" :to="{name:'order',params:{id:partialSummary.rootOrderId},query:{tab:'progress'}}">主订单 {{partialSummary.rootSerialNo}}</router-link></div>
  <div class="partial-counts"><div>订单总量<strong>{{partialSummary.orderQuantity}} 件</strong></div><div>在途批次<strong>{{partialSummary.activeQuantity}} 件</strong></div><div>已印刷汇总<strong>{{partialSummary.mergedQuantity}} 件</strong></div></div>
  <el-progress :percentage="Math.round(100*Number(partialSummary.mergedQuantity)/Number(partialSummary.orderQuantity))" />
  <p class="muted">各批次独立流转，所有批次印刷回厂齐套后，原订单统一进入包装。</p>
  <div class="partial-batches"><div v-for="batch in partialLeaves" :key="batch.workorderId"><strong>{{batch.batchCode}}</strong><span>{{batch.quantity}} 件 · {{batch.state==='MERGED'?'印刷回厂已完成':batch.currentStageName || label(batch.flowStatus)}}</span><router-link :to="{name:'order',params:{id:batch.workorderId},query:{tab:'progress'}}">查看批次 ›</router-link></div></div>
  <details v-if="partialSummary.batches.some(b=>b.state==='SPLIT')"><summary>历史拆分批次</summary><p v-for="batch in partialSummary.batches.filter(b=>b.state==='SPLIT')" :key="batch.workorderId">{{batch.batchCode}} · {{batch.quantity}} 件 · 已拆分</p></details>
</div>
<p v-if="partialError && partialSummary" class="action-reason">{{partialError}}</p>
<PrintingReturn v-if="returnData && !pending" :data="returnData" :busy="!!progressReason" @submit="submitReturn" />
<div class="toolbar no-print"><el-button v-for="action in toolbarActions" :key="action" :type="action==='CANCEL'?'danger':'primary'" :disabled="!!pending||busy||sending||!!photoPending" @click="choose(action)">{{ actionSpec(action).label }}</el-button><label v-if="canUploadProgressImage" class="progress-image-upload" :class="{disabled:progressImageBusy}"><span>{{ progressImageBusy?'正在识别…':'上传现场照片并识别进度' }}</span><input type="file" accept="image/png,image/jpeg" :disabled="progressImageBusy||!!photoPending" @change="selectProgressImage"></label>
<small v-if="!busy && progressReason && (allowed.length || canUploadProgressImage)" class="action-reason action-reason--row" role="status">{{ progressReason }}</small></div>
<div class="toolbar no-print"><router-link v-if="!dedicated && router.hasRoute('production-routes')" :to="{name:'production-routes',query:{id,from:route.query.from==='board'?'board':'order'}}">生产路线与变更申请</router-link><router-link v-else-if="dedicated && router.hasRoute('order') && session.can('mes:pro:workorder:add','mes:order:approve')" :to="{name:'order',params:{id},query:{tab:'sheet',from:route.query.from}}">生产路线与版本核对</router-link><el-button @click="flowGallery=true">查看全流程图</el-button><el-button :loading="busy || stagePhotosLoading" :disabled="sending || progressImageBusy" @click="load()">刷新进度与照片</el-button><small v-if="stagePhotosLoading || progressWait" class="action-reason">{{ progressWait || '正在加载工序照片，请等待完成再刷新。' }}</small><span v-else class="muted">工序照片只作记录，上传不会推进生产状态。</span></div>
<el-alert v-if="stagePhotosError" :title="stagePhotosError" type="warning" :closable="false" />
<div v-if="!dedicated&&progressImagesEnabled&&photoPending" class="toolbar"><span>照片 {{ photoPending.file.name }} 的结果尚未确认。</span><el-button :loading="progressImageBusy" @click="sendProgressImage(photoPending.file)">重试原照片</el-button><small v-if="progressImageBusy" class="action-reason">{{ progressWait }}</small></div>
<el-alert v-if="progressImageError" :title="progressImageError" type="error" :closable="false" class="progress-image-message" />
<el-alert v-if="progressImageResult" :title="`识别节点：${progressImageResult.stageName||'未确定'} · 置信度 ${(Number(progressImageResult.confidence||0)*100).toFixed(0)}%`" :description="progressImageResult.progressApplied?'已自动推进当前节点。':(progressImageResult.progressApplyReason||progressImageResult.reason||'请人工确认后更新进度。')" type="info" :closable="false" class="progress-image-message" />
<p v-if="parkedRoot" class="flow-handoff-notice">请在各子批次办理返工和印刷，主订单将在全部批次齐套后继续生产。</p>
<p v-else-if="routeState?.note" class="flow-handoff-notice">{{ routeState.note }}，确认整单退回前仍在{{ order.currentStage?.workshopNameSnapshot || '原工序' }}。</p>
<p v-if="workstation" class="action-reason">新版订单请在专用工作台办理。
  <router-link v-if="router.hasRoute(workstation.name)" :to="{name:workstation.name,query:workstation.query,params:workstation.params}">前往{{ workstation.label }}</router-link>
  <span v-else>请联系{{ workstation.label }}负责人处理。</span>
</p>
<p v-else-if="printingBlockReason" class="flow-handoff-notice action-reason">{{ printingBlockReason }}</p>
<p v-else-if="sampleReportRequired" class="action-reason">在印刷订单中完成样品报工，工单会自动转到去印刷。</p>
<p v-else-if="printingMovementRemaining!==null" :class="printingMovementRemaining ? 'action-reason' : 'muted'">{{ printingMovementRemaining ? '还差 '+printingMovementRemaining+' 件回厂。请按本次实收件数登记。' : '已回齐，请核对后放行。' }}</p>
<p v-else-if="!routeState?.note&&!allowed.length&&!pending" class="action-reason">{{ order.flowStatus==='SHIPPED' ? '已发货，请由业务员核实客户收货及质量情况。' : order.flowStatus==='WAIT_CLOSE' ? '生产已完成，请发货人员核对包装和发货记录。' : order.flowStatus==='CLOSED' ? '订单已关单，请查看下方生产记录。' : order.flowStatus==='CANCELED' ? '订单已取消，请核对订单编号。' : '当前没有可用操作。请检查订单状态、角色权限及生产部门分配。' }}</p>
<router-link v-if="(sampleReportRequired || printingMovementRequired) && (session.can('mes:printing:work') || session.can('mes:printing:manage'))"
  :to="{name:'printing',query:{qr:order.orderNo}}">打开印刷订单</router-link>
<div class="flow-heading"><h3>工序概览</h3><span>共 {{ order.stages.length }} 道</span></div>
<StageHandoffWorkbench ref="handoffTrial" :key="id" :order-id="dedicated ? undefined : id" :stages="order.stages" show-unavailable @changed="load(true)"
  v-slot="{enabled,isActual,isFirst,canShow,actionCount,stagesById,open}">
<ol class="flow-grid" :class="{'handoff-enabled':enabled}" aria-label="生产工序"><li v-for="s in order.stages" :key="s.stageId" :data-state="s.stageStatus" :aria-current="s.stageId===order.currentStageId?'step':undefined">
<div class="flow-name"><span class="flow-seq">{{ String(s.seqNo).padStart(2,'0') }}</span><strong>{{ s.workshopNameSnapshot }}</strong><span v-if="s.stageId===order.currentStageId" class="flow-now">当前工序</span>
  <StageHandoffButtons v-if="enabled && isActual(s.stageId)" :stage-name="s.workshopNameSnapshot"
    :can-receive="stageHandoffTrial ? !isFirst(s.stageId) : canShow(stagesById.get(String(s.stageId)), 'receive')"
    :can-makeup="stageHandoffTrial || canShow(stagesById.get(String(s.stageId)), 'makeup')"
    :count="actionCount(stagesById.get(String(s.stageId)))" @receive="open('receive',s.stageId)" @makeup="open('makeup',s.stageId)" />
</div>
<div class="flow-meta"><span class="flow-status">{{ label(s.stageStatus) }}</span><span>第 {{ s.attemptNo }} 轮</span></div>
<p v-if="enabled && s.stageId===order.currentStageId && stagesById.get(String(s.stageId))?.exceptionPendingCount"
  class="flow-handoff-notice">异常收货待上游审批，当前可开工，审批通过后可交接。</p>
<dl class="flow-times"><div><dt>接收时间</dt><dd :class="{empty:!s.receivedAt}">{{ formatMinute(s.receivedAt) }}</dd></div><div><dt>完成时间</dt><dd :class="{empty:!s.completedAt}">{{ formatMinute(s.completedAt) }}</dd></div></dl>
<StagePhotoGallery :readonly="dedicated" :order-id="id" :stages="[s]" :photos="stagePhotos" :version="order.version" :loading="stagePhotosLoading" :error="stagePhotosError" compact @uploaded="loadStagePhotos" @refresh="loadStagePhotos"/>
</li></ol></StageHandoffWorkbench></section>
<section class="panel timeline-panel"><h2>完整操作时间线</h2><el-alert v-if="historyError" :title="historyError" type="info" :closable="false" /><p v-else-if="!events.length" class="timeline-empty">暂无操作记录</p><el-timeline v-else><el-timeline-item v-for="event in events" :key="event.eventId" :timestamp="formatMinute(event.createdAt)" placement="top"><div class="timeline-entry"><div class="timeline-entry-head"><strong>{{ eventNames[event.eventType]||event.eventType }}</strong><span class="timeline-stage">{{ event.stageName || order.stages.find(s=>s.stageId===event.stageId)?.workshopNameSnapshot || '订单' }}<span v-if="event.attemptNo"> · 第 {{ event.attemptNo }} 轮</span></span></div><div class="timeline-change">{{ label(event.fromStatus) }} → {{ label(event.toStatus) }}</div><p v-if="event.remark" class="break">{{ event.remark }}</p><div class="event-meta">操作人 ID {{ event.actorUserId??'系统' }} · {{ event.source }}</div></div></el-timeline-item></el-timeline></section></div>
</div>
<el-dialog v-model="flowGallery" title="全流程进度图与工序照片" append-to-body width="min(1180px,96%)"><p>流水号 {{ serialNo||order?.serialNo||'待核对' }} · 展示各工序当前轮次的照片，冲压品检显示本轮全部照片。</p>
<p v-if="routeState?.note" class="flow-handoff-notice">{{ routeState.status }} · {{ routeState.note }}，当前工序未变。</p>
<StagePhotoGallery :readonly="dedicated" v-if="order" :order-id="id" :current-stage-id="order.currentStageId" :stages="order.stages" :photos="stagePhotos" :version="order.version" :active="flowGallery" :loading="stagePhotosLoading" :error="stagePhotosError" @uploaded="loadStagePhotos" @refresh="loadStagePhotos"/></el-dialog>
<el-dialog v-model="dialog" :title="spec.label" width="460px" :close-on-click-modal="false"><p>确认对{{ serialNo ? '流水号 '+serialNo : '订单 '+(order?.orderNo || '—') }}执行“{{ spec.label }}”？</p>
<el-form label-position="top"><el-form-item v-if="movementRequired" label="本次数量（件）"><el-input v-model="movementQuantity" type="number" min="1" :max="printingMovementRemaining ?? undefined" step="1" placeholder="填写实际数量" /></el-form-item><el-form-item v-if="spec.target" label="返工目标部门"><el-select v-model="target" class="wide-select" aria-label="返工目标部门" data-testid="rework-target"><el-option v-for="s in targets" :key="s.stageId" :value="s.stageId" :label="s.workshopNameSnapshot" /></el-select></el-form-item><el-form-item v-if="spec.reason" label="原因"><el-input v-model="remark" aria-label="原因" type="textarea" :rows="3" maxlength="1000" show-word-limit /></el-form-item></el-form>
<el-alert v-if="formError" :title="formError" type="error" :closable="false" /><template #footer><small v-if="sending" class="action-reason" role="status">{{ progressWait }}</small><el-button @click="dialog=false">返回</el-button><el-button type="primary" :loading="sending" @click="confirm">确认操作</el-button></template></el-dialog></template>

<style scoped>
.partial-summary{margin:16px 0;padding:14px;border:1px solid #cfddd6;border-radius:10px;background:#f7faf8}.partial-summary h3{margin:0;color:#174c40}.partial-summary .page-head{gap:10px;flex-wrap:wrap}.partial-counts{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:10px;margin:12px 0;font-size:13px;color:#506960}.partial-counts>div{padding:10px;border:1px solid #e0e8e3;border-radius:7px;background:#fff}.partial-counts strong{display:block;margin-top:5px;font-size:19px;color:#155b4e}.partial-batches>div{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px;padding:10px 0;border-top:1px solid #e0e8e3;font-size:14px}.partial-batches a{color:#176653}.partial-summary details{margin-top:10px;font-size:13px;color:#506960}
</style>
