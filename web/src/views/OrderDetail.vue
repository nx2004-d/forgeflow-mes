<script setup>
import { ZoomIn } from '@element-plus/icons-vue'
import { ref,computed,inject,watch,onBeforeUnmount } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { ElMessage,ElMessageBox } from 'element-plus'
import { api,label } from '../api'
import { downloadOriginalImage } from '../image-preview'
import ImageGallery from '../components/ImageGallery.vue'
import OrderEvidence from '../components/OrderEvidence.vue'
import ExecutionOrder from '../components/ExecutionOrder.vue'
import {orderGallerySource} from '../order-gallery'
import '../styles/core-pages.css'
import { useSession } from '../session'
import { useVisibleArrivals } from '../production-arrivals'
import { operationJournal } from '../operations'
import { sheetFields,infoFields,financeFields,changedFields,validateSheet } from '../order-model'
import { stageFileBatch,stagedFiles,markArtworkRejected,removeStaged } from '../artwork-store'
import ProductionSheet from '../components/ProductionSheet.vue'
import './detail-sheet-screen.css'
import './order-info-layout.css'
import OrderProgress from './OrderProgress.vue'
import { isExecutionOrder } from '../order-execution'
const route=useRoute(),router=useRouter(),session=useSession(),user=session.user.userId
const review=inject('executionReview',null)
const id=computed(()=>route.params.id),tab=computed({get:()=>['sheet','info','progress','evidence'].includes(route.query.tab)?route.query.tab:'sheet',set:value=>router.replace({query:{...route.query,tab:value}})})
const order=ref(null),sheet=ref({}),info=ref({}),finance=ref(null),financeDraft=ref({}),images=ref([]),uploads=ref([]),busy=ref(false),saving=ref(false),uploading=ref(false),error=ref(''),financeError=ref(''),uploadError=ref(''),imageLoadError=ref(''),reason=ref(''),reasonRequired=ref(false),conflict=ref(false),financeConflict=ref(false)
const sheetEditor=ref(null)
function openEditor(){
  sheetEditor.value?.scrollIntoView({block:'start'})
  sheetEditor.value?.focus({preventScroll:true})
}
const historyPending=ref(null)
const dataPending=ref(null),financePending=ref(null)
const downloadingImage=ref(false)
const infoDisplay=[['purchaseOrderNo','PO#',128],['remark','备注',500]]
const visibleSheetFields=sheetFields.filter(([key])=>!['clientName','deliveryNote'].includes(key))
const visibleFinance=financeFields.slice(0,8).map(([key,title])=>[key,key==='sampleAmount'?'打样':title])

const journal=kind=>operationJournal(sessionStorage,user,kind+':'+id.value)
const can=p=>(order.value?.permissions||[]).includes(p)
const edit=computed(()=>!!order.value&&(!order.value.legacy||!!order.value.historicalProgress)&&can('mes:pro:workorder:edit'))
const dedicated=computed(()=>isExecutionOrder(order.value))
const directSheetEdit=computed(()=>edit.value&&!dedicated.value)
const executionWait=computed(()=>busy.value?'正在读取本单，请稍候。':uploading.value?'正在上传原图，请等图稿上传完成。'
  :saving.value?'正在保存本单资料，请稍候。':uploads.value.some(row=>row.rejected)?'有图稿未通过检查，请替换或移除。'
  :uploads.value.length?'原图上传待确认，请先重试本单图稿上传。':'')
const legacyReadOnly=computed(()=>order.value?.legacy&&!order.value.historicalProgress)
const editReason=computed(()=>{
  if (legacyReadOnly.value) return '旧版订单只可查看，请在旧订单查询中核对原记录。'
  if (!edit.value) return '当前账号没有编辑权限，请联系管理员授权或请有权限的同事修改。'
  if (saving.value) return '正在保存资料，请等保存完成后再修改。'
  if (dataPending.value) return '保存结果待确认，请在生产单页点“重试原保存请求”。'
  return ''
})
const financeReason=computed(()=>{
  if (legacyReadOnly.value) return '旧版订单财务资料只可查看，如需更正请联系财务人员。'
  if (!can('mes:order:finance:edit')) return '当前账号只能查看财务资料。如需修改，请联系有编辑权限的财务人员。'
  if (saving.value) return '正在保存资料，请稍候。'
  if (financePending.value) return '财务保存结果待确认，请点“重试原财务请求”。'
  return ''
})
const canReorderOrder=computed(()=>!!order.value&&!order.value.partialChild&&session.can('mes:pro:workorder:add')&&['CLOSED','FINISHED','HISTORICAL_UNACTIVATED'].includes(order.value.flowStatus||order.value.status))
function goReorder(){router.push({path:'/orders/new',query:{from:id.value}})}
const needsReason=computed(()=>reasonRequired.value&&!!order.value&&Object.keys(changedFields(order.value.productionSheet,sheet.value,visibleSheetFields)).length>0)
const differences=computed(()=>visibleSheetFields.concat(infoFields).filter(([key])=>{const server={...order.value?.productionSheet,...order.value?.orderInfo},draft={...sheet.value,...info.value};return (server[key]??null)!==(draft[key]??null)}).map(([key,label])=>({key,label,server:({...order.value?.productionSheet,...order.value?.orderInfo})[key],draft:({...sheet.value,...info.value})[key]})))
let imageEpoch=0, detailEpoch=0
const artworkGallery=ref(null)
function gallerySource(){
 const source=orderGallerySource({orderId:id.value,serialNo:order.value?.serialNo||order.value?.orderNo},can('mes:order:artwork:download'))
 const list=order.value?.artworks || []
 return {...source,loadList:async()=>list}
}
function closePreview(){artworkGallery.value?.close()}
function showImage(image){
 const position=(order.value?.artworks||[]).findIndex(item=>item.artworkId===image.artworkId)
 artworkGallery.value?.open(Math.max(0,position))
}
function releaseImages(){++imageEpoch;closePreview();images.value.forEach(image=>URL.revokeObjectURL(image.url));images.value=[]}
async function loadImages(){imageLoadError.value='';releaseImages();const epoch=imageEpoch,target=id.value,list=order.value.artworks||[],slots=Array(list.length);let cursor=0
 async function worker(){while(epoch===imageEpoch&&cursor<list.length){const i=cursor++,image=list[i];try{const blob=await api('/mes/orders/'+target+'/artworks/'+image.artworkId+'/content',{query:{thumbnail:true},responseType:'blob'});if(epoch!==imageEpoch||target!==id.value)return;slots[i]={...image,url:URL.createObjectURL(blob)};images.value=slots.filter(Boolean)}catch(e){if(epoch===imageEpoch)imageLoadError.value='部分图稿预览未能加载。'}}}
 await Promise.all(Array.from({length:Math.min(3,list.length)},worker))}
async function load(preserve=false){
 const seq=++detailEpoch,target=id.value
 const current=()=>seq===detailEpoch && target===id.value
 busy.value=true
 error.value=''
 try{
  const result=(await api('/mes/orders/'+target)).data
  if(!current())return
  order.value=result
  if(!preserve){
   sheet.value=JSON.parse(JSON.stringify(result.productionSheet))
   info.value=JSON.parse(JSON.stringify(result.orderInfo))
   conflict.value=false
   reason.value=''
   reasonRequired.value=false
  }
  void loadImages()
  dataPending.value=journal('data').read()
  financePending.value=journal('finance').read()
  historyPending.value=journal('history-progress').read()
  const records=await stagedFiles(user,'order:'+target)
  if(current())uploads.value=records
 }catch(e){if(current())error.value=e.message}
 finally{if(current())busy.value=false}
}
async function loadFinance(preserve=false){if(!can('mes:order:finance:read'))return;financeError.value='';try{finance.value=(await api(`/mes/orders/${id.value}/finance`)).data;if(!preserve){financeDraft.value=JSON.parse(JSON.stringify(finance.value));financeConflict.value=false}}catch(e){financeError.value=e.message}}
const sheetMessage=ref(''),sheetNoChange=ref(false),businessNoChange=ref(false),financeNoChange=ref(false)
watch(sheet,()=>{sheetMessage.value='';sheetNoChange.value=false}, {deep:true})
watch(info,()=>{businessNoChange.value=false}, {deep:true})
async function save(keepDrafts=false,sheetAction=false){if(saving.value||!edit.value||(sheetAction&&dedicated.value))return;const target=id.value,log=journal('data');if(sheetAction){sheetMessage.value='';sheetNoChange.value=false}if(!log.read()){
 error.value=validateSheet(sheet.value);if(error.value)return
 const changedSheet=changedFields(order.value.productionSheet,sheet.value,visibleSheetFields),changedInfo=changedFields(order.value.orderInfo,info.value,infoFields)
 if(!Object.keys(changedSheet).length&&!Object.keys(changedInfo).length){if(sheetAction){error.value='';sheetNoChange.value=true}else error.value='没有需要保存的修改';return}
 if(reasonRequired.value&&Object.keys(changedSheet).length&&!reason.value.trim()){error.value='请填写修改生产单的原因';return}
 log.prepare('/mes/orders/'+id.value,{expectedDataVersion:order.value.dataVersion,productionSheet:changedSheet,orderInfo:changedInfo,reason:reason.value||null},false,'PATCH')
}dataPending.value=log.read();saving.value=true;error.value='';try{await log.send(api);dataPending.value=null;reason.value='';reasonRequired.value=false;await load(keepDrafts===true);if(sheetAction&&target===id.value)sheetMessage.value=error.value?'生产单已保存，但最新数据读取失败。':'生产单已保存';if(keepDrafts===true&&!error.value){sheet.value={...order.value.productionSheet};info.value={...order.value.orderInfo};conflict.value=false}return !error.value}catch(e){if(e.code===400&&e.message==='生产已开始，修改生产单必须填写原因'){dataPending.value=null;reasonRequired.value=true;error.value=e.message;return}dataPending.value=log.read();if(e.code===409){await load(true);conflict.value=true;error.value='资料版本已改变，服务器最新值已读取，当前草稿仍保留。请比较后重新确认保存。'}else error.value=e.message}finally{saving.value=false}}
const businessMessage=ref('')
async function saveBusiness(){
 if(saving.value||!edit.value)return
 const target=id.value
 const data=!!journal('data').read()||Object.keys(changedFields(order.value.productionSheet,sheet.value,visibleSheetFields)).length||Object.keys(changedFields(order.value.orderInfo,info.value,infoFields)).length
 businessMessage.value='';businessNoChange.value=false;error.value=''
 if(!data){businessNoChange.value=true;return}
 if(data&&!(await save(true)))return
 if(target!==id.value)return
 businessMessage.value='业务资料已保存'
}
const financeMessage=ref('')
watch(financeDraft,()=>{financeMessage.value='';financeNoChange.value=false}, {deep:true})
async function saveFinance(){
 if(saving.value||!finance.value)return
 const target=id.value,log=journal('finance'),fields=changedFields(finance.value,financeDraft.value,visibleFinance)
 financeMessage.value='';financeNoChange.value=false;financeError.value=''
 if(!log.read()&&!Object.keys(fields).length){financeNoChange.value=true;return}
 if(!log.read())log.prepare(`/mes/orders/${target}/finance`,{expectedFinanceVersion:finance.value.financeVersion,fields},false,'PATCH')
 financePending.value=log.read();saving.value=true
 try{await log.send(api);if(target!==id.value)return;financePending.value=null;await loadFinance();if(target===id.value)financeMessage.value=financeError.value?'财务资料已保存，但最新数据读取失败。':'财务资料已保存'}
 catch(e){if(target!==id.value)return;financePending.value=log.read();if(e.code===409){await loadFinance(true);financeConflict.value=true;financeError.value='财务版本已变化，草稿保留。请与服务器最新值比较后重新确认。'}else financeError.value=e.message}
 finally{saving.value=false}
}
let orderEpoch=0
const stagingCount=ref(0)
const rejected=computed(()=>uploads.value.filter(record=>record.rejected))
const retryable=computed(()=>uploads.value.some(record=>!record.rejected))
function selectFiles(event,replace){
 const files=Array.from(event.target.files)
 event.target.value=''
 if(files.length)return uploadPending(files,replace)
}
function preventReload(event){
 event.preventDefault()
 event.returnValue=''
}
function leaveOrder(){
 const remaining=uploads.value.length+stagingCount.value
 if(uploading.value && remaining && session.user?.userId===user){
  ElMessage.warning('订单 '+(order.value?.serialNo||order.value?.orderNo)+' 还有 '+remaining+' 张图稿待确认，返回原单可继续上传。')
 }
 ++orderEpoch
 ++detailEpoch
 window.removeEventListener('beforeunload',preventReload)
 uploading.value=false
 stagingCount.value=0
 uploads.value=[]
 uploadError.value=''
 releaseImages()
}
async function removeRejected(record){
 if(uploading.value||!record.rejected||record.user!==String(user)||record.scope!=='order:'+id.value)return
 const epoch=orderEpoch
 try{
  await removeStaged(record)
  if(epoch===orderEpoch)uploads.value=uploads.value.filter(row=>row.key!==record.key)
 }catch(e){if(epoch===orderEpoch)uploadError.value=e.message}
}
async function uploadPending(files=[],replace=null){
 const epoch=orderEpoch,target=id.value,scope='order:'+target
 const current=()=>epoch===orderEpoch && target===id.value && session.user?.userId===user
 const permitted=()=>current() && String(order.value?.workorderId)===String(target) && can('mes:order:artwork:upload')
 if(busy.value||uploading.value||!permitted())return
 uploading.value=true
 uploadError.value=''
 stagingCount.value=files.length
 window.addEventListener('beforeunload',preventReload)
 try{
  if(files.length){
   const offset=uploads.value.length-(replace?1:0)
   if((order.value.artworks?.length||0)+offset+files.length>20)throw new Error('每张订单最多20张图稿')
   if(files.some(file=>file.size>10*1024*1024||!['image/png','image/jpeg'].includes(file.type)))
    throw new Error('请选择10MB以内的 PNG/JPEG 图片')
   await stageFileBatch(user,scope,files.map((file,i)=>({file,caption:replace?.caption,metadata:{position:offset+i}})),replace)
  }
  const records=await stagedFiles(user,scope)
  if(!current())return
  stagingCount.value=0
  uploads.value=records
  let saved=false
  for(const record of records){
   if(!permitted())return
   if(record.user!==String(user)||record.scope!==scope)throw new Error('图稿与当前订单不符，请返回原订单核对。')
   if(record.rejected)continue
   const form=new FormData()
   form.append('operationId',record.operationId)
   form.append('file',record.file)
   if(record.caption)form.append('caption',record.caption)
   try{
    await api('/mes/orders/'+target+'/artworks',{method:'POST',body:form})
   }catch(e){
    if(!e.uncertain && [400,409,413,415,422].includes(e.code)){
     await markArtworkRejected(record,e.message||'该图稿未通过检查')
     continue
    }
    if(current())uploadError.value=e.message+'。原图和上传编号已保留，可重试。'
    break
   }
   await removeStaged(record)
   saved=true
   if(current())uploads.value=uploads.value.filter(row=>row.key!==record.key)
  }
  if(saved && current())await load(true)
 }catch(e){if(current())uploadError.value=e.message}
 finally{
  if(current()){
   try{
    const pending=await stagedFiles(user,scope)
    if(current())uploads.value=pending
   }catch(e){if(current())uploadError.value='读取暂存图稿失败，请刷新核对。'}
   if(current()){
    window.removeEventListener('beforeunload',preventReload)
    uploading.value=false
    stagingCount.value=0
   }
  }
 }
}
async function download(image) {
 if(downloadingImage.value||!can('mes:order:artwork:download'))return
 downloadingImage.value=true
 try {
  await downloadOriginalImage(`/mes/orders/${id.value}/artworks/${image.artworkId}/content`,{
   query:{download:true},filename:image.originalName||'订单图稿'
  })
 } catch(error) {
  uploadError.value=error.message
 } finally {
  downloadingImage.value=false
 }
}
async function removeImage(image){if(dedicated.value)return;try{await ElMessageBox.confirm('确认删除这张订单图稿？删除后普通访问将立即失效。','删除图稿',{type:'warning'});const log=journal('artwork-remove:'+image.artworkId);log.prepare(`/mes/orders/${id.value}/artworks/${image.artworkId}`,{},false,'DELETE');await log.send(api);await load(true)}catch(e){if(e!=='cancel'&&e!=='close')uploadError.value=e.message}}
if (review) watch(review.saved,receipt=>{
 if (receipt?.key===user+':'+id.value && session.user?.userId===user) void load()
})
watch(id,async()=>{
 leaveOrder()
 const epoch=orderEpoch
 order.value=null
 businessMessage.value=financeMessage.value=sheetMessage.value=''
 sheetNoChange.value=businessNoChange.value=financeNoChange.value=false
 reason.value=''
 reasonRequired.value=false
 finance.value=null
 await load()
 if(epoch!==orderEpoch)return
 if(order.value&&retryable.value)await uploadPending()
 if(epoch===orderEpoch && tab.value==='info')await loadFinance()
},{immediate:true})
watch(tab,async value=>{if(value==='info'){if(!finance.value)await loadFinance()}})
useVisibleArrivals(route,()=>!busy.value && !error.value && String(order.value?.workorderId)===String(id.value) ? [order.value] : [])
function updateFlowStatus(flowStatus,progressLabel){if(order.value&&flowStatus)order.value={...order.value,flowStatus,progressLabel}}
onBeforeUnmount(leaveOrder)
</script>
<template><div class="core-page detail-page order-detail-page"><Teleport defer to="#order-detail-header"><div class="detail-heading"><div class="detail-heading-title"><h1>{{ order?.serialNo ? '订单 '+order.serialNo : order?.orderNo || '订单详情' }}</h1><span class="detail-status"><span class="detail-status-label">状态</span><span class="detail-status-value">{{ order ? order.progressLabel || label(order.flowStatus||order.status) : '加载中' }}</span></span></div><router-link class="detail-back" :to="route.query.from==='board' && router.hasRoute('board')?'/progress/board':'/orders'">{{route.query.from==='board' && router.hasRoute('board')?'返回进度看板':'返回订单列表'}}</router-link></div></Teleport>
<el-alert v-if="error" :title="error" type="error" :closable="false" class="error" /><el-alert v-if="order?.legacy&&!order?.historicalProgress" title="旧订单保留原编号，当前页面只读。原业务资料和历史数据不变。" type="info" :closable="false" class="error" />
<el-alert v-if="order?.legacy&&order?.historicalProgress" title="历史导入订单尚未启用生产流转。" type="info" :closable="false" class="error" />
<el-alert v-if="order?.historicalProgress?.artworkMissing" title="原始来源没有生产图稿，请核对并补充。" type="warning" :closable="false" class="error" />
<el-alert v-if="order?.partialChild" type="info" :closable="false" class="error"><template #title>内部生产批次 {{ order.batchCode }}，续订及财务请通过<router-link :to="'/orders/'+order.rootOrderId">原订单 {{ order.rootSerialNo }}</router-link>办理。</template></el-alert>
<el-alert v-if="order?.reorderSource" type="info" :closable="false" class="error"><template #title>本订单续订自订单 <router-link :to="'/orders/'+order.reorderSource.workorderId">{{ order.reorderSource.serialNo||order.reorderSource.orderNo }}</router-link></template></el-alert>
<el-alert v-if="order?.reorders?.length" type="info" :closable="false" class="error"><template #title>续订订单：<span v-for="(item,index) in order.reorders" :key="item.workorderId"><router-link :to="'/orders/'+item.workorderId">{{ item.serialNo||item.orderNo }}</router-link><span v-if="index<order.reorders.length-1">、</span></span></template></el-alert>
<template v-if="order"><el-tabs v-model="tab"><el-tab-pane label="生产单" name="sheet"/><el-tab-pane label="订单资料" name="info"/><el-tab-pane label="生产进度" name="progress"/><el-tab-pane v-if="can('mes:order:artwork:read')" label="附件凭证" name="evidence"/></el-tabs>
<div v-if="tab==='evidence'" class="order-tab-content no-print">
  <OrderEvidence v-if="can('mes:order:artwork:read')" :key="id" :order-id="id"/>
  <el-alert v-else title="当前账号无权查看本单附件，请联系主管核对岗位。" type="warning" :closable="false"/>
</div>
<div v-if="tab==='sheet'" class="order-tab-content">
<ExecutionOrder v-if="order.execution || order.canAssign" :key="[id,order.execution?.version ?? order.version,order.artworks?.length].join(':')"
  :order="order" :wait="executionWait" @reload="load()"/>
<section v-if="order.productionSheet" class="order-overview" aria-label="生产单概览">
  <button v-if="images.length && can('mes:order:artwork:read')" class="order-cover" type="button" aria-label="放大首张图稿" @click="showImage(images[0])">
    <img :src="images[0].url" alt="">
    <ZoomIn width="19" height="19" aria-hidden="true" />
  </button>
  <div class="order-overview-info">
    <h2>{{ order.productionSheet.productName || order.productionSheet.designNo || '订单详情' }}</h2>
    <p>{{ order.serialNo ? '流水号 ' + order.serialNo : order.orderNo }}</p>
    <dl>
      <div><dt>图号</dt><dd>{{ order.productionSheet.designNo || '—' }}</dd></div>
      <div><dt>状态</dt><dd>{{ order.progressLabel || label(order.flowStatus || order.status) }}</dd></div>
      <div><dt>数量</dt><dd>{{ order.productionSheet.quantity != null && order.productionSheet.quantity !== '' ? order.productionSheet.quantity + ' 件' : '—' }}</dd></div>
      <div><dt>交期</dt><dd>{{ order.productionSheet.requestDate || '—' }}</dd></div>
      <div v-for="[key,title] in [['materialDescription','材料'],['platingRequirements','电镀'],['sizeDescription','尺寸'],['packagingRequirements','包装']].filter(([key])=>order.productionSheet[key])" :key="key">
        <dt>{{ title }}</dt><dd>{{ order.productionSheet[key] }}</dd>
      </div>
    </dl>
    <div class="order-jumps">
      <el-button v-if="!order.legacy" type="primary" @click="tab='progress'">查看生产进度</el-button>
      <el-button @click="openEditor">{{ directSheetEdit ? '编辑生产单' : '查看完整生产单' }}</el-button>
    </div>
  </div>
</section>
<div ref="sheetEditor" class="order-editor" tabindex="-1">
<div class="toolbar"><el-button v-if="directSheetEdit" type="primary" :loading="saving" @click="save(false,true)">{{ dataPending?'重试原保存请求':'保存生产单' }}</el-button><router-link v-if="can('mes:order:print')" :to="'/orders/'+id+'/print'"><el-button>打印生产单</el-button></router-link><el-button v-if="canReorderOrder" @click="goReorder">按此单续订</el-button><span v-if="sheetMessage" role="status" class="muted">{{ sheetMessage }}</span><span v-if="sheetNoChange" class="save-notice" role="status"><span>没有需要保存的修改</span><button type="button" class="save-notice-close" aria-label="关闭提示" @click="sheetNoChange=false">×</button></span></div>
<small v-if="editReason" class="action-reason" role="status">{{ editReason }}</small>
<el-alert v-if="dataPending" title="保存结果未确认，重试会使用相同内容和操作编号。" type="warning" :closable="false" class="error" />
<div v-if="conflict" class="panel"><h3>服务器资料与当前草稿</h3><p v-for="change in differences" :key="change.key">{{ change.label }}：服务器「{{ change.server||'空' }}」／草稿「{{ change.draft||'空' }}」</p><el-button @click="load()">放弃草稿，采用服务器最新资料</el-button></div>
<div class="sheet-scroll"><ProductionSheet :model="sheet" :order="order" :readonly="!directSheetEdit||!!dataPending||saving" :images="images" @preview="showImage"><template #artwork-controls>
  <small v-if="uploading" class="action-reason" role="status">正在上传图稿，请等本次上传完成。</small><div class="artwork-upload no-print" v-if="(!order.legacy||order.historicalProgress)&&can('mes:order:artwork:upload')"><label class="upload-label">插入图稿<input type="file" multiple accept="image/png,image/jpeg" :disabled="uploading||busy" @change="selectFiles"></label></div><div v-if="imageLoadError" class="image-load-error"><el-alert :title="imageLoadError" type="error" :closable="false" /><el-button @click="loadImages">重试加载图稿</el-button></div><el-alert v-if="uploadError" :title="uploadError" type="error" :closable="false" />
  <div v-if="uploads.length" class="toolbar">
    <span>{{ uploads.length }} 张图稿待确认</span>
    <el-button v-if="retryable" :loading="uploading" :disabled="busy" @click="uploadPending()">重试原图稿上传</el-button>
  </div>
  <div v-for="record in rejected" :key="record.key" class="toolbar no-print">
    <small class="action-reason">{{ record.file.name }} 未上传。{{ record.rejected }}</small>
    <label class="upload-label">替换此图<input type="file" accept="image/png,image/jpeg" :disabled="uploading||busy" @change="selectFiles($event,record)"></label>
    <el-button type="danger" link :disabled="uploading||busy" @click="removeRejected(record)">移除此图</el-button>
  </div>
</template><template #artwork-actions="{image}"><div class="no-print"><el-button link @click="showImage(image)">放大</el-button><el-button v-if="can('mes:order:artwork:download')" link @click="download(image)">下载原图</el-button><el-button v-if="!dedicated&&(!order.legacy||order.historicalProgress)&&can('mes:order:artwork:remove')" link type="danger" @click="removeImage(image)">删除</el-button></div></template></ProductionSheet></div>
<section v-if="edit&&needsReason" class="core-card reason-panel"><label for="production-change-reason">修改生产单的原因（必填）</label><p class="core-caption">生产已开始，后端要求填写修改原因并验证权限。</p><el-input id="production-change-reason" v-model="reason" aria-label="修改原因" aria-required="true" :disabled="!!dataPending||saving" maxlength="1000" /></section>
</div>
</div>
<div v-if="tab==='info'" class="order-info-layout order-tab-content"><section v-if="edit&&needsReason" class="core-card reason-panel"><label for="info-change-reason">修改生产单的原因（必填）</label><p class="core-caption">生产已开始，后端要求填写修改原因并验证权限。</p><el-input id="info-change-reason" v-model="reason" aria-label="修改原因" aria-required="true" :disabled="!!dataPending||saving" maxlength="1000" /></section><section class="core-card"><h2>业务资料</h2><small v-if="editReason" class="action-reason" role="status">{{ editReason }}</small><el-form label-position="top" class="core-form-grid business-grid"><el-form-item v-for="[key,title,max] in infoDisplay" :key="key" :label="title" :class="{'long-remark':key==='remark'}"><el-input v-model="info[key]" :aria-label="title" :maxlength="max" :type="key==='remark'?'textarea':'text'" :disabled="!edit||!!dataPending||saving" /></el-form-item></el-form><el-alert v-if="historyPending" title="历史进度字段已移除；此前未确认的保存请求不会再提交。" type="warning" :closable="false" /><el-button v-if="edit" type="primary" :loading="saving" @click="saveBusiness">保存业务资料</el-button><span v-if="businessMessage" role="status" class="muted" style="margin-left:10px">{{ businessMessage }}</span><span v-if="businessNoChange" class="save-notice" role="status"><span>没有需要保存的修改</span><button type="button" class="save-notice-close" aria-label="关闭提示" @click="businessNoChange=false">×</button></span></section>
<section v-if="can('mes:order:finance:read')" class="core-card"><h2>财务资料</h2><p class="muted">各项按录入值独立保存。金额计算规则及“打样”业务含义尚未确定，不自动计算金额、含样运金额或欠款。</p><el-alert v-if="financeError" :title="financeError" type="error" :closable="false" class="error" /><el-alert v-if="financePending" title="财务保存结果尚未确认，请重试原请求。" type="warning" :closable="false" />
<small v-if="finance && financeReason" class="action-reason" role="status">{{ financeReason }}</small>
<el-form v-if="finance" label-position="top" class="core-form-grid"><el-form-item v-for="[key,title] in visibleFinance" :key="key" :label="title"><el-input v-model="financeDraft[key]" :aria-label="title" :disabled="(order.legacy&&!order.historicalProgress)||!can('mes:order:finance:edit')||!!financePending" :maxlength="key==='currencyCode'?3: key==='financeNote'?2000:512" :placeholder="key==='currencyCode'?'如 USD；未确定可留空':''" /><small v-if="financeConflict" class="muted">服务器：{{ finance[key]??'空' }}</small></el-form-item></el-form><div class="toolbar"><el-button v-if="finance&&(!order.legacy||order.historicalProgress)&&can('mes:order:finance:edit')" type="primary" :loading="saving" @click="saveFinance">{{ financePending?'重试原财务请求':'保存财务资料' }}</el-button><el-button v-if="financeConflict" @click="loadFinance()">采用服务器财务值</el-button><span v-if="financeMessage" role="status" class="muted">{{ financeMessage }}</span><span v-if="financeNoChange" class="save-notice" role="status"><span>没有需要保存的修改</span><button type="button" class="save-notice-close" aria-label="关闭提示" @click="financeNoChange=false">×</button></span></div></section><el-alert v-else title="当前账号没有订单财务查看权限。" type="info" :closable="false" /></div>
<div v-if="tab==='progress'" class="order-tab-content"><OrderProgress v-if="!order.legacy" :versioned="dedicated" :key="id" :order-id="id" :serial-no="order.serialNo" @progress-status="updateFlowStatus"/><el-alert v-else-if="order.historicalProgress" title="此历史导入订单尚未启用生产流转。" type="info" :closable="false" /><el-alert v-else title="此订单未使用新版部门流转，原记录可从旧订单查询查看。" type="info" :closable="false" /></div></template>
<ImageGallery ref="artworkGallery" :load-list="gallerySource().loadList" :load-image="gallerySource().loadImage" :order-sources="()=>({sources:[gallerySource()],index:0})" /></div></template>
<style scoped>
.save-notice{display:inline-flex;align-items:center;gap:7px;max-width:100%;margin-left:12px;color:#647b71;font-size:13px;line-height:1.5;vertical-align:middle}.toolbar .save-notice{margin-left:0}.save-notice::before{content:'i';display:inline-flex;align-items:center;justify-content:center;flex:none;width:15px;height:15px;border:1px solid #a4b9ad;border-radius:50%;color:#718b7d;font-size:11px;font-weight:600;line-height:1}.save-notice-close{display:inline-flex;align-items:center;justify-content:center;flex:none;width:24px;height:24px;margin-left:1px;padding:0;border:0;border-radius:5px;background:transparent;color:#81958b;font:inherit;font-size:18px;line-height:1;cursor:pointer}.save-notice-close:hover{background:#edf4f0;color:#285d49}.save-notice-close:focus-visible{outline:2px solid #50836c;outline-offset:1px}@media(max-width:600px){.save-notice{margin-left:8px}}
.detail-heading{display:flex;align-items:center;justify-content:space-between;gap:20px;min-width:0;min-height:44px}.detail-heading-title{display:flex;align-items:center;gap:18px;min-width:0;flex-wrap:wrap}.detail-heading h1{margin:0;color:#173c32;font-size:22px;font-weight:700;line-height:1.3;letter-spacing:.01em;overflow-wrap:anywhere}.detail-status{display:inline-flex;align-items:center;gap:7px;white-space:nowrap;font-size:13px}.detail-status-label{color:#71847d}.detail-status-value{display:inline-flex;align-items:center;min-height:27px;padding:3px 10px;border-radius:14px;background:#eaf4ef;color:#236a52;font-weight:600}.detail-back{flex:none;display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:38px;padding:0 14px;border:1px solid #d6e3de;border-radius:8px;background:#fff;color:#365a50;font-size:13px;font-weight:500;transition:background .15s,border-color .15s}.detail-back::before{content:'←';font-size:16px;line-height:1}.detail-back:hover{background:#f2f8f5;border-color:#a8c8ba}.detail-back:focus-visible{outline:3px solid #8bcbb8;outline-offset:2px}.image-load-error{display:flex;align-items:center;gap:8px;flex-wrap:wrap}@media(max-width:600px){.detail-heading{gap:10px;flex-wrap:wrap}.detail-heading-title{gap:8px 12px}.detail-heading h1{font-size:19px}.detail-back{margin-left:auto;min-height:36px}}
.detail-page{min-height:calc(100dvh - 70px)}
.detail-page :deep(.sheet-scroll){max-width:100%;min-width:0;overflow-x:auto}.reason-panel{margin-top:16px}.reason-panel label{font-size:14px;font-weight:600;color:#36534c}.reason-panel .el-input{max-width:600px}.detail-page :deep(.el-tabs__header){margin-bottom:18px}.detail-page :deep(.progress-content .panel){background:#fff;border:1px solid #e1eae6;border-radius:12px;box-shadow:0 3px 14px rgba(20,60,48,.035)}.detail-page :deep(.progress-content h2){color:#183c34}</style>
