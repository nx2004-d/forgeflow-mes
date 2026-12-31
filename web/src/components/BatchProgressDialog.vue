<script setup>
import { isExecutionOrder } from '../order-execution'
import {ref,computed,watch,onBeforeUnmount} from 'vue'
import {api} from '../api'
import RecognitionComparison from './RecognitionComparison.vue'
import {useSession} from '../session'
import {uuidV4} from '../uuid'
import {operationJournal} from '../operations'
import {progressImageFingerprint} from '../progress-image-upload'
import {batchProgressDraft} from '../batch-progress-store'

const props=defineProps({modelValue:Boolean,kind:{type:String,default:'BLACK_WHITE'}})
const emit=defineEmits(['update:modelValue','updated'])
const session=useSession(),user=session.user.userId,store=batchProgressDraft(user,props.kind)
const uploads=ref([]),sourceKind=ref(props.kind==='MOULD'?'MOULD_PHOTO':'BLACK_WHITE_FULL'),consent=ref(false),busy=ref(false),error=ref(''),ready=ref(false),bulkNext=ref('')
const candidateSerialInput=ref(''),knowledgeConsent=ref(false)
watch(consent,value=>{if(!value)knowledgeConsent.value=false})
const uploadUnresolved=computed(()=>uploads.value.some(upload=>['PENDING','PROCESSING','UNKNOWN'].includes(upload.status)))
const operationQuery=ref(''),queriedReceipt=ref(null)
const sourceImages=ref({}),imagePreview=ref(null),previewLoading=ref(false)
let referenceUrl='',previewEpoch=0
const title=computed(()=>props.kind==='MOULD'?'模具照片报工':'黑白稿批量报工')
const rows=computed(()=>uploads.value.flatMap(upload=>(upload.items||[]).map(item=>({upload,item}))))
const receiptNames=computed(()=>[...new Set(rows.value.filter(({item})=>canReceive(item)&&!item.nextReceipt).map(({item})=>item.receipt.nextStageName))])
const stateNames={AUTO_READY:'可自动处理',CONFIRM:'待确认',NOT_FOUND:'未找到',STATE_MISMATCH:'状态不符',SUCCESS:'成功',FAILED:'失败',UNKNOWN:'结果待确认'}
const journal=(item,action)=>operationJournal(localStorage,user,'batch-'+action+':'+item.itemId)
const receiptKey=(item,action)=>'forgeflow-batch-receipt:'+user+':'+item.itemId+':'+action
const methodNames={EXACT_ORIGINAL_FILENAME:'真实文件名匹配',VISIBLE_FILENAME_ONLY:'截图文件名匹配（未做图案比对）',FULL_ARTWORK_VISUAL:'完整图案比对',ASSOCIATED_BLACK_WHITE_VISUAL:'本单关联黑白稿比对',MANUAL_SELECTION_NO_AUTOMATCH:'人工选择（未自动确认图案）'}
let saveTimer
async function save(){await store.save(uploads.value)}
function saveSoon(){clearTimeout(saveTimer);saveTimer=setTimeout(()=>save().catch(()=>{error.value='批次草稿暂存失败，请保留此页和原文件后重试。'}),200)}
watch(uploads,saveSoon,{deep:true})
function chosen(item){
  const id=item.receipt?.workorderId ?? item.pendingComplete?.body.workorderId ?? item.choice
  return item.candidates?.find(candidate=>String(candidate.workorderId)===String(id))
}
const dedicatedReason='新版订单请在专用工作台办理。开单员在生产单核定图稿，刻模人员到刻模报工核对模具。'
function dedicated(item) {
  return isExecutionOrder(item.receipt) || isExecutionOrder(chosen(item)) ||
    (!item.choice && !item.receipt && item.candidates?.length && item.candidates.every(isExecutionOrder))
}
const canReceive = item => item.receipt?.nextEligible && !dedicated(item)
function selectComparison(item,id){if(item.receipt||item.working||item.pendingComplete)return;item.choice=id;item.scopeConfirmed=false}
function needsScope(item){return item.suggestion?.processingScopeNeedsConfirmation===true||item.suggestion?.attentionMarked===true}
function itemLock(item) {
  if (item.working) return '正在处理该项，请等待结果。'
  if (item.pendingComplete) return '上次报工结果待确认，请点“重试原报工请求”。'
  return ''
}
function completeReason(item) {
  if (dedicated(item)) return dedicatedReason
  if (itemLock(item)) return itemLock(item)
  if (item.needsReconfirm) return '订单状态已变化，请点“重新核对当前状态”后再确认。'
  const candidate=chosen(item)
  if (!candidate) return item.candidates?.length ? '请先选择候选订单流水号，再核对图稿。' : '未找到候选订单，请展开“人工查找流水号”核对订单。'
  if (!candidate.eligible) return (candidate.reason || '当前订单不符合报工条件。') + ' 请核对订单进度及本人的工序权限。'
  return needsScope(item) && !item.scopeConfirmed ? '请先核对圈选范围及本次处理的模具，确认无误后勾选。' : ''
}
function nextReason(item) {
  if (dedicated(item)) return dedicatedReason
  if (item.working) return '正在处理该项，请等待结果。'
  if (item.needsReconfirm) return '订单状态已变化，请重新核对当前状态。'
  if (!item.receipt.nextEligible) return (item.receipt.nextReason || '当前账号不能接收该工序。') + ' 请下一工序负责人核对订单进度和接收权限。'
  if (item.pendingNext) return '上次接收结果待确认，请点“重试原接收请求”。'
  return item.selectedNext ? '' : '请选择本单紧邻的下一工序，再确认接收。'
}
function serialScope(value){const parts=String(value||'').trim().split(/[,，\s]+/).filter(Boolean);if(!parts.length)return '';if(parts.some(item=>!/^\d+$/.test(item)||BigInt(item)<=0n||BigInt(item)>9223372036854775807n))throw new Error('候选流水号须为正整数，用逗号分隔；不支持编号范围。');const values=[...new Set(parts.map(item=>BigInt(item).toString()))];if(values.length>24)throw new Error('最多限定24个候选流水号，请缩小范围。');return values.sort((a,b)=>BigInt(a)<BigInt(b)?-1:1).join(',')}
function ensureSource(upload){if(upload.file&&!sourceImages.value[upload.localId])sourceImages.value[upload.localId]=URL.createObjectURL(upload.file)}
function releaseSources(){Object.values(sourceImages.value).forEach(url=>URL.revokeObjectURL(url));sourceImages.value={}}
function closeImage(){++previewEpoch;imagePreview.value=null;if(referenceUrl)URL.revokeObjectURL(referenceUrl);referenceUrl=''}
function showSource(upload,item){closeImage();ensureSource(upload);imagePreview.value={url:sourceImages.value[upload.localId],title:item?'核对本项在来源原图中的位置':'来源原图',regions:item?.suggestion?.regions||[],caption:upload.originalFilename}}
async function showReference(candidate){
 if(previewLoading.value)return
 closeImage();const epoch=previewEpoch
 const path=candidate.referenceContentUrl||('/mes/batch-progress/evidence/'+candidate.referenceEvidenceId+'/content')
 if(!/^\/mes\/batch-progress\/evidence\/[1-9]\d*\/content$/.test(path)){error.value='此候选暂未提供可查询的关联黑白稿，请人工核对后处理。';return}
 previewLoading.value=true
 try{const blob=await api(path,{responseType:'blob'});if(epoch!==previewEpoch)return;if(!(blob instanceof Blob)||!['image/png','image/jpeg'].includes(blob.type))throw new Error('关联黑白稿没有返回可预览图片，请核对原始证据。');referenceUrl=URL.createObjectURL(blob);imagePreview.value={url:referenceUrl,title:'本单已关联的黑白稿',caption:'流水号 '+candidate.serialNo+' · 证据 '+candidate.referenceEvidenceId,regions:[]}}
 catch(e){if(epoch===previewEpoch)error.value=e.message}finally{previewLoading.value=false}
}
function itemState(item){return item.userState||item.decision||'CONFIRM'}
function cached(item,action){try{return JSON.parse(localStorage.getItem(receiptKey(item,action))||'null')}catch{return null}}
function restoreItem(item){item.working=false;item.receipt=item.receipt||cached(item,'complete');item.nextReceipt=item.nextReceipt||cached(item,'next');if(item.receipt)item.userState='SUCCESS';item.pendingComplete=journal(item,'complete').read();item.pendingNext=journal(item,'next').read()}
function applyUpload(upload,data){
 upload.uploadId=data.uploadId||upload.uploadId;upload.analysisState=data.analysisState||'READY';upload.knowledgeReview=data.recognitionMetadata?.knowledgeReview||null;upload.confirmedAnnotations=data.recognitionMetadata?.confirmedAnnotations||[]
 if(upload.analysisState==='PROCESSING'){upload.status='PROCESSING';upload.reason=data.analysisReason||'原文件仍在识别处理中，尚未报工。可查询状态；重试将沿用原请求，不会新建识别任务。';return}
 upload.status='RECOGNIZED';upload.reason=data.analysisReason||''
 upload.items=(data.items||[]).map(item=>{const old=(upload.items||[]).find(row=>row.itemId===item.itemId);const value={...old,...item};restoreItem(value);return value})
}
async function loadUpload(upload){if(!upload.uploadId)return;const response=await api('/mes/batch-progress/uploads/'+upload.uploadId);applyUpload(upload,response.data)}
async function recover(item,action){const pending=journal(item,action).read();if(!pending)return;try{const response=await api('/mes/batch-progress/operations/'+pending.body.operationId);if(response.data?.status==='SUCCESS'){localStorage.setItem(receiptKey(item,action),JSON.stringify(response.data));if(action==='complete'){item.receipt=response.data;item.userState='SUCCESS'}else item.nextReceipt=response.data;await save();journal(item,action).clear();item[action==='complete'?'pendingComplete':'pendingNext']=null}}catch(e){if(e.code!==404)item.reason=e.message}}
async function loadTodos(){
 try{const response=await api('/mes/batch-progress/todos');for(const data of response.data||[]){if((props.kind==='MOULD')!==(data.sourceKind==='MOULD_PHOTO'))continue;let upload=uploads.value.find(row=>row.uploadId===data.uploadId);if(!upload){upload={localId:data.uploadId,uploadId:data.uploadId,sourceKind:data.sourceKind,originalFilename:data.originalFilename,items:[]};uploads.value.push(upload)}const pending=data.items||[],retained=(upload.items||[]).filter(item=>!pending.some(row=>row.itemId===item.itemId));applyUpload(upload,{...data,items:[...pending,...retained]})}await save()}catch(e){error.value='待办加载失败：'+e.message}
}
async function open(){if(ready.value){await loadTodos();return;}try{const saved=await store.read();uploads.value=saved?.uploads||[];const original=uploads.value.find(upload=>['PENDING','PROCESSING','UNKNOWN'].includes(upload.status))||uploads.value.at(-1);if(original){sourceKind.value=original.sourceKind||sourceKind.value;consent.value=original.externalProcessingConsent===true;if(props.kind==='MOULD')candidateSerialInput.value=original.candidateSerialNos||''}for(const upload of uploads.value){ensureSource(upload);try{await loadUpload(upload)}catch(e){upload.reason=e.message}for(const item of upload.items||[]){restoreItem(item);await recover(item,'complete');await recover(item,'next')}}ready.value=true;await loadTodos()}catch{error.value='无法恢复批次，请检查浏览器存储。'}}
watch(()=>props.modelValue,value=>{if(value)void open()},{immediate:true})

async function selectFiles(event){
 const files=Array.from(event.target.files||[]);event.target.value='';if(!files.length||busy.value)return
 if(!consent.value)knowledgeConsent.value=false
 if(files.length>20){error.value='每次最多选择20个文件。';return}
 if(sourceKind.value!=='BLACK_WHITE_FULL'&&!consent.value){error.value='请先勾选下方的图片识别授权，再重新选择照片；未授权时不会上传或报工。';return}
 let candidateSerialNos='';try{if(sourceKind.value==='MOULD_PHOTO')candidateSerialNos=serialScope(candidateSerialInput.value)}catch(e){error.value=e.message;return}
 busy.value=true;error.value=''
 try{for(const file of files){
  if(file.size>10*1024*1024||!['image/png','image/jpeg'].includes(file.type)){uploads.value.push({localId:uuidV4(),file,originalFilename:file.name,status:'FAILED',reason:'仅支持10MB以内的PNG/JPEG，请单独处理此文件。',items:[]});continue}
  const sourceFingerprint=await progressImageFingerprint(file),fingerprint=JSON.stringify([sourceKind.value,sourceFingerprint,consent.value,candidateSerialNos,...(sourceKind.value==='MOULD_PHOTO'&&knowledgeConsent.value?[true]:[])]),legacyFingerprint=JSON.stringify([sourceKind.value,sourceFingerprint,consent.value]);let upload=uploads.value.find(row=>row.fingerprint===fingerprint||(!knowledgeConsent.value&&!candidateSerialNos&&!row.candidateSerialNos&&row.fingerprint===legacyFingerprint))
  if(upload?.uploadId){if(upload.status==='PROCESSING')await loadUpload(upload);else upload.reason='此文件已有识别记录，已保留原回执。';continue}
  if(!upload){upload={localId:uuidV4(),operationId:uuidV4(),fingerprint,file,originalFilename:file.name,sourceKind:sourceKind.value,externalProcessingConsent:consent.value,knowledgeConsent:sourceKind.value==='MOULD_PHOTO'&&knowledgeConsent.value,candidateSerialNos,status:'PENDING',items:[]};uploads.value.push(upload)}
  ensureSource(upload);await save();await sendUpload(upload,true)
 }}catch(e){error.value=e.message}finally{busy.value=false;await save().catch(()=>{})}
}
async function sendUpload(upload,automatic=false){
 try{
  const form=new FormData();form.append('file',upload.file,upload.file.name);form.append('sourceKind',upload.sourceKind);form.append('operationId',upload.operationId);form.append('externalProcessingConsent',String(upload.externalProcessingConsent))
  if(upload.candidateSerialNos)form.append('candidateSerialNos',upload.candidateSerialNos)
  if(upload.knowledgeConsent)form.append('knowledgeConsent','true')
  const response=await api('/mes/batch-progress/uploads',{method:'POST',body:form,timeoutMs:300000});applyUpload(upload,response.data);await save()
  if(upload.status==='PROCESSING')return
  for(const item of upload.items){restoreItem(item);const eligible=(item.candidates||[]).filter(row=>row.eligible);if(automatic&&!upload.candidateSerialNos&&!item.candidates?.some(isExecutionOrder)&&item.decision==='AUTO_READY'&&!needsScope(item)&&eligible.length===1&&!item.receipt){item.choice=eligible[0].workorderId;await complete(item,false)}}
 }catch(e){upload.status=e.uncertain?'UNKNOWN':'FAILED';upload.reason=e.message}
}
async function retryUpload(upload){if(busy.value)return;busy.value=true;try{await sendUpload(upload,true)}finally{busy.value=false;await save().catch(()=>{})}}
async function refreshUpload(upload){if(busy.value)return;busy.value=true;try{await loadUpload(upload);for(const item of upload.items||[]){await recover(item,'complete');await recover(item,'next')}}catch(e){upload.reason=e.message}finally{busy.value=false;await save().catch(()=>{})}}
async function complete(item,manual=true){
 const log=journal(item,'complete'),candidate=chosen(item)
 if(item.working||item.receipt||dedicated(item))return
 if(needsScope(item)&&!item.scopeConfirmed&&log.read()?.body.processingScopeConfirmed!==true){item.reason='请先核对圈选范围及本次处理的模具，不能将背景匹配当作圈内归属。';return}
 if(!log.read()&&(!candidate||!candidate.eligible)){item.reason=candidate?.reason||'请先选择状态及权限符合的流水号。';return}
 item.working=true;item.reason=''
 try{
  if(!log.read())log.prepare('/mes/batch-progress/items/'+item.itemId+'/complete',{workorderId:candidate.workorderId,stageId:candidate.currentStageId||candidate.stageId,attemptNo:candidate.attemptNo,expectedVersion:candidate.version,manualConfirmed:manual,processingScopeConfirmed:needsScope(item)&&item.scopeConfirmed===true})
  item.pendingComplete=log.read();await save()
  const response=await log.send(api,value=>{if(value.data?.status!=='SUCCESS'||value.data?.progressApplied!==true)throw new Error('服务器尚未确认此项报工成功，请查询回执并重试原请求。');localStorage.setItem(receiptKey(item,'complete'),JSON.stringify(value.data))})
  item.receipt=response.data;item.userState='SUCCESS';item.pendingComplete=null;item.needsReconfirm=false;await save();emit('updated')
 }catch(e){item.pendingComplete=log.read();item.userState=e.uncertain?'UNKNOWN':e.code===409?'STATE_MISMATCH':'FAILED';item.needsReconfirm=e.code===409;item.reason=e.code===409?'订单状态或版本已变化，请重新核对并人工确认；没有自动重试。':e.message}
 finally{item.working=false;saveSoon()}
}
async function refreshItem(upload,item){
 if(item.working)return;item.working=true
 try{await loadUpload(upload);const refreshed=upload.items.find(row=>row.itemId===item.itemId);if(refreshed&&!refreshed.receipt){refreshed.decision='CONFIRM';refreshed.userState='CONFIRM';refreshed.choice='';refreshed.reason='已重新核对，请再次选择流水号并确认。';refreshed.needsReconfirm=false}
  if(refreshed?.receipt&&!refreshed.nextReceipt){const response=await api('/badge/flow/orders/'+refreshed.receipt.workorderId+'/allowed-actions');const order=response.data.order,stage=order.currentStage;if(isExecutionOrder(order)){refreshed.receipt.templateVersion=order.templateVersion;refreshed.reason=dedicatedReason;return}if(stage?.stageId===refreshed.receipt.nextStageId&&stage.stageStatus==='WAIT_RECEIVE'){refreshed.nextSnapshot={stageId:stage.stageId,attemptNo:stage.attemptNo,version:order.version,eligible:response.data.allowedActions.includes('RECEIVE_START')};refreshed.needsReconfirm=false;refreshed.reason='已读取最新状态，请再次选择并确认下一工序。'}else refreshed.reason='原下一工序已被处理或发生变化，请使用正常生产进度页面核对。'}
 }catch(e){item.reason=e.message}finally{item.working=false;const refreshed=upload.items.find(row=>row.itemId===item.itemId);if(refreshed)refreshed.working=false;saveSoon()}
}
async function identify(item){
 if(item.working||item.receipt||item.pendingComplete||!item.correctedDesignNo?.trim())return
 item.working=true;item.reason=''
 try{const response=await api('/mes/batch-progress/items/'+item.itemId+'/identify',{method:'PATCH',body:{designNo:item.correctedDesignNo.trim()}});Object.assign(item,response.data,{decision:'CONFIRM',userState:'CONFIRM',choice:'',needsReconfirm:false,reason:'图号已人工校正，请选择流水号并确认报工；未自动推进。'})}catch(e){item.reason=e.message}finally{item.working=false;saveSoon()}
}
async function identifySerial(item){
 if(item.working||item.receipt||item.pendingComplete||!/^\d+$/.test(String(item.correctedSerialNo||'').trim()))return
 item.working=true;item.reason=''
 try{const response=await api('/mes/batch-progress/items/'+item.itemId+'/identify',{method:'PATCH',body:{serialNo:String(item.correctedSerialNo).trim()}});Object.assign(item,response.data,{decision:'CONFIRM',userState:'CONFIRM',choice:'',needsReconfirm:false,reason:'流水号已定位，请核对图稿后确认；未自动推进。'})}catch(e){item.reason=e.message}finally{item.working=false;saveSoon()}
}
function applyBulk(){for(const {item} of rows.value)if(canReceive(item)&&item.receipt.nextStageName===bulkNext.value&&!item.nextReceipt)item.selectedNext=item.receipt.nextStageId}
async function next(item){
 if(item.working||item.nextReceipt||!item.receipt||dedicated(item))return
 const log=journal(item,'next'),receipt=item.receipt,snapshot=item.nextSnapshot
 if(!log.read()&&(!item.selectedNext||!receipt.nextEligible||item.needsReconfirm)){item.reason=receipt.nextReason||'请选择并确认该订单快照中紧邻的下一工序。';return}
 item.working=true;item.reason=''
 try{
  if(!log.read())log.prepare('/mes/batch-progress/items/'+item.itemId+'/next',{workorderId:receipt.workorderId,nextStageId:receipt.nextStageId,attemptNo:snapshot?.attemptNo||receipt.nextAttemptNo,expectedVersion:snapshot?.version??receipt.version})
  item.pendingNext=log.read();await save();const response=await log.send(api,value=>{if(value.data?.status!=='SUCCESS'||value.data?.stageStatus!=='IN_PROGRESS')throw new Error('服务器尚未确认下一工序接收成功，请查询回执。');localStorage.setItem(receiptKey(item,'next'),JSON.stringify(value.data))});item.nextReceipt=response.data;item.pendingNext=null;await save();emit('updated')
 }catch(e){item.pendingNext=log.read();item.needsReconfirm=e.code===409;item.reason=e.code===409?'下一工序状态或版本已变化，请重新核对后再次确认。':e.message}
 finally{item.working=false;saveSoon()}
}
async function bulkReceive(){if(busy.value)return;busy.value=true;try{for(const {item} of rows.value)if(item.selectedNext&&!item.nextReceipt&&!item.needsReconfirm)await next(item)}finally{busy.value=false}}
async function clear(){if(busy.value||rows.value.some(({item})=>item.pendingComplete||item.pendingNext)||uploads.value.some(row=>['PENDING','PROCESSING','UNKNOWN'].includes(row.status))){error.value='仍有结果待确认的请求，请先查询回执或重试原操作。';return}uploads.value=[];await store.clear();bulkNext.value='';closeImage();releaseSources()}
async function lookup(){if(!operationQuery.value.trim())return;error.value='';queriedReceipt.value=null;try{queriedReceipt.value=(await api('/mes/batch-progress/operations/'+encodeURIComponent(operationQuery.value.trim()))).data}catch(e){error.value=e.message}}
onBeforeUnmount(()=>{clearTimeout(saveTimer);void save().catch(()=>{});closeImage();releaseSources()})
</script>

<template><el-dialog :model-value="modelValue" :title="title" width="min(1120px,96%)" :close-on-click-modal="false" @close="emit('update:modelValue',false)">
 <p v-if="kind==='BLACK_WHITE'">仅处理第一道黑白稿。上传确认后，唯一匹配且状态、权限符合的项目会自动接收并完成；截图没有图案时不会声称做过图案比对。</p><p v-else>只完成当前已接收、正在生产中的模具照片工序。匹配不明确或状态不符时，保留人工处理。</p>
 <div class="batch-tools"><label v-if="kind==='BLACK_WHITE'">来源类型 <select v-model="sourceKind" :disabled="busy||uploadUnresolved"><option value="BLACK_WHITE_FULL">完整黑白稿文件（读取真实文件名）</option><option value="FILENAME_SCREENSHOT">文件名截图（可含多个文件名）</option></select></label><label class="batch-upload">{{ busy?'正在上传并识别，请稍候（可能需要数分钟）…':kind==='MOULD'&&!consent?'先勾选下方授权，再选择模具照片':'选择文件并识别报工' }}<input type="file" aria-label="批量工序文件" accept="image/png,image/jpeg" multiple :disabled="busy" @change="selectFiles"></label><button type="button" :disabled="busy" @click="clear">新建本地批次</button></div>
 <small v-if="busy || uploadUnresolved" class="action-reason" role="status">
  {{ busy ? '本批次正在处理，请等待结果。' : '上次识别结果待确认，暂不能修改来源、范围或授权。请查询识别状态或重试原文件。' }}
 </small>
 <div v-if="kind==='MOULD'" class="batch-candidate-scope"><label>限定候选流水号（可选）<input v-model="candidateSerialInput" aria-label="限定候选流水号" :disabled="busy||uploadUnresolved" placeholder="如100001,100002"></label><p class="batch-hint">不限定时最多读取最近300条关联黑白稿；超过24条无法完整比较，请先限定最多24个流水号，用逗号分隔。指定后只比较该范围，范围外订单未比较，每项都需员工确认。原请求结果未明确前不能修改范围。</p></div>
 <label class="batch-consent"><input v-model="consent" type="checkbox" :disabled="busy||uploadUnresolved">我确认已获授权，可在需要文字或图案核对时将本批图片发送至识别服务。不勾选时仅做本地文件名匹配。</label>
 <label v-if="kind==='MOULD'" class="batch-consent"><input v-model="knowledgeConsent" type="checkbox" :disabled="busy||uploadUnresolved||!consent">我同意识别不确定时将相关工艺资料片段随图片发送至识别服务进行复核。</label>
 <small v-if="sourceKind!=='BLACK_WHITE_FULL' && !consent && !busy && !uploadUnresolved" class="action-reason">图片识别需要外发授权。获得授权后，请先勾选图片识别确认框，再选文件。</small>
 <el-alert v-if="error" :title="error" type="error" :closable="false"/>
 <div class="batch-actions"><el-button :disabled="busy" @click="loadTodos">刷新我的识别待办</el-button><span class="batch-hint">显示本账号最近100个未完成上传；待办保存在服务器，可继续核对。</span></div><details class="batch-lookup"><summary>查询已保存回执</summary><div class="batch-actions"><input v-model="operationQuery" aria-label="回执请求编号" placeholder="输入回执中的请求编号"><el-button @click="lookup">查询回执</el-button></div><p v-if="queriedReceipt">流水号 {{ queriedReceipt.serialNo||queriedReceipt.workorderId }} · 工序 {{ queriedReceipt.stageName||queriedReceipt.stageId }} · 第 {{ queriedReceipt.attemptNo }} 轮 · 订单版本 {{ queriedReceipt.version }} · {{ queriedReceipt.stageStatus||queriedReceipt.flowStatus||queriedReceipt.status }}<br>接收 {{ queriedReceipt.receivedAt||'—' }} · 完成 {{ queriedReceipt.completedAt||'—' }}<span v-if="queriedReceipt.actorUserId"> · 操作人 {{ queriedReceipt.actorUserId }}</span></p></details>
 <section v-for="upload in uploads" :key="upload.localId" class="batch-source"><header><strong>{{ upload.originalFilename }}</strong><span>来源：{{ upload.sourceKind==='FILENAME_SCREENSHOT'?'文件名截图':upload.sourceKind==='MOULD_PHOTO'?'模具照片':'完整黑白稿' }}</span><span v-if="upload.uploadId">记录 {{ upload.uploadId }}</span><span v-if="upload.status==='PROCESSING'">识别处理中，尚未报工</span></header><p v-if="upload.status==='PENDING'" class="batch-warning">正在上传并识别，请稍候；收到成功回执前不会显示为已报工。</p><p v-if="upload.reason" class="batch-warning">{{ upload.reason }}</p><el-button v-if="upload.uploadId&&upload.status==='PROCESSING'" size="small" :disabled="busy" @click="refreshUpload(upload)">查询识别状态</el-button><el-button v-if="upload.file&&(!upload.uploadId||['PROCESSING','UNKNOWN','FAILED'].includes(upload.status))" size="small" :disabled="busy" @click="retryUpload(upload)">重试原文件</el-button>
  <small v-if="busy && (upload.status==='PROCESSING' || (upload.file && (!upload.uploadId || ['UNKNOWN','FAILED'].includes(upload.status))))" class="action-reason">正在处理本批次，请稍候再查询或重试。</small>
  <section v-if="upload.confirmedAnnotations?.length" class="batch-item"><strong>此原图的人工确认记录</strong><p class="batch-hint">以下记录按原图校验值查询，只辅助核对，不代表当前工序已完成。</p><p v-for="(label,index) in upload.confirmedAnnotations" :key="index" class="batch-hint">流水号 {{ label.serialNo }} · {{ label.labelScope==='IMAGE_IDENTITY'?'图案相同':'订单候选已确认' }}<span v-if="label.rationale"> · 判断依据：{{ label.rationale }}</span></p></section>
  <section v-if="upload.knowledgeReview" class="batch-item"><strong>知识辅助复核（需人工确认）</strong><p class="batch-hint">{{ upload.knowledgeReview.status==='REVIEWED'?'已参考历史工艺资料重新比较图片；结果只供核对，不自动报工。':upload.knowledgeReview.reason||'复核未完成，请人工审核。' }}</p><p v-if="upload.knowledgeReview.partialReferenceScope" class="batch-warning">仅复核部分参考图，不能认为已比较全部候选。</p><div class="batch-reference-links"><el-button v-for="candidate in upload.knowledgeReview.suggestion?.candidates||[]" :key="candidate.evidenceId" size="small" :loading="previewLoading" @click="showReference({referenceEvidenceId:candidate.evidenceId,serialNo:candidate.serialNo})">复核候选 {{ candidate.serialNo }} · 查看黑白稿</el-button>
    <small v-if="previewLoading && upload.knowledgeReview.suggestion?.candidates?.length" class="action-reason">正在读取关联黑白稿，请稍候。</small></div><details><summary>查看引用资料</summary><p v-for="(citation,index) in upload.knowledgeReview.citations||[]" :key="index" class="batch-hint">{{ citation.source }} · {{ citation.location }}：{{ citation.excerpt }}</p></details></section>
  <p v-if="upload.candidateSerialNos" class="batch-warning">仅比较指定流水号：{{ upload.candidateSerialNos }}。范围外订单未比较，不代表全库唯一匹配；请逐项确认。</p>
  <el-button v-if="upload.file" size="small" @click="showSource(upload)">查看来源原图</el-button>
  <article v-for="item in upload.items||[]" :key="item.itemId" class="batch-item"><div class="batch-item-heading"><strong>图号：{{ item.designNo||'待核对' }}</strong><span class="batch-state">{{ stateNames[itemState(item)]||itemState(item) }}</span><span>{{ item.originalFilename }}</span></div><p v-if="upload.sourceKind==='FILENAME_SCREENSHOT'" class="batch-hint">仅有文件名截图，未进行图案比对。</p><p v-if="item.reason" class="batch-warning">{{ item.reason }}</p>
   <RecognitionComparison :upload="upload" :item="item" :source-url="sourceImages[upload.localId]" :active="modelValue" @select="id=>selectComparison(item,id)"/>
   <p v-if="item.matchingMethod" class="batch-hint">匹配依据：{{ methodNames[item.matchingMethod]||item.matchingMethod }}</p><p v-if="item.suggestion?.reason&&item.suggestion.reason!==item.reason" class="batch-warning">{{ item.suggestion.reason }}</p>
   <button v-if="upload.sourceKind==='MOULD_PHOTO'&&item.suggestion?.regions?.length&&sourceImages[upload.localId]" type="button" class="batch-region-button" @click="showSource(upload,item)"><span class="batch-region-image"><img :src="sourceImages[upload.localId]" alt="本项模具在来源原图中的位置"><svg viewBox="0 0 1000 1000" preserveAspectRatio="none" aria-hidden="true"><rect v-for="(region,index) in item.suggestion.regions" :key="index" :x="region.x" :y="region.y" :width="region.width" :height="region.height"/></svg></span><span>放大核对本项模具位置</span></button>
   <div v-if="kind==='MOULD'" class="batch-reference-links"><el-button v-for="candidate in (item.candidates||[]).filter(value=>value.referenceEvidenceId)" :key="candidate.workorderId" size="small" :loading="previewLoading" @click="showReference(candidate)">查看流水号 {{ candidate.serialNo }} 的关联黑白稿</el-button>
    <small v-if="previewLoading && item.candidates?.some(row=>row.referenceEvidenceId)" class="action-reason">正在读取关联黑白稿，请稍候。</small>
   </div>
   <label v-if="!item.receipt&&needsScope(item)" class="batch-scope"><input v-model="item.scopeConfirmed" type="checkbox" :disabled="item.working||!!item.pendingComplete">我已核对圈选范围及本次处理的模具；背景匹配不能代表圈内归属。</label>
   <div v-if="!item.receipt" class="batch-actions"><select v-model="item.choice" :disabled="item.working||!!item.pendingComplete" aria-label="候选订单流水号" @change="item.scopeConfirmed=false"><option value="">请选择流水号</option><option v-for="candidate in item.candidates||[]" :key="candidate.workorderId" :value="candidate.workorderId">{{ candidate.serialNo }} · {{ candidate.designNo }}{{ isExecutionOrder(candidate)?' · 专用工作台':candidate.eligible?'':' · '+candidate.reason }}</option></select><el-button v-if="item.pendingComplete && !dedicated(item)" :loading="item.working" @click="complete(item,true)">重试原报工请求</el-button><el-button v-else :loading="item.working" :disabled="!!completeReason(item)" @click="complete(item,true)">确认此流水号并报工</el-button><el-button v-if="item.needsReconfirm||itemState(item)==='FAILED'" size="small" @click="refreshItem(upload,item)">重新核对当前状态</el-button></div>
   <small v-if="!item.receipt && completeReason(item)" class="action-reason">{{ completeReason(item) }}</small>
   <details v-if="!item.receipt" class="batch-identify"><summary>人工查找流水号</summary><p>输入已知流水号，查看对应图稿；确认前不会报工。</p><div class="batch-actions"><input v-model="item.correctedSerialNo" aria-label="人工核对流水号" :disabled="item.working||!!item.pendingComplete" placeholder="输入流水号"><el-button :disabled="item.working||!!item.pendingComplete||!/^\d+$/.test(String(item.correctedSerialNo||'').trim())" @click="identifySerial(item)">查找订单并核对</el-button></div>
    <small v-if="itemLock(item) || !/^\d+$/.test(String(item.correctedSerialNo||'').trim())" class="action-reason">{{ itemLock(item) || '请填写完整流水号，只能输入数字。' }}</small>
   </details><details v-if="!item.receipt" class="batch-identify"><summary>单独校正此项图号</summary><p>保留原始文件名。请按生产单核实完整图号；校正后仍需明确选择流水号并确认。</p><div class="batch-actions"><input v-model="item.correctedDesignNo" aria-label="人工核对图号" :disabled="item.working||!!item.pendingComplete" placeholder="输入已核实的完整图号"><el-button :disabled="item.working||!!item.pendingComplete||!item.correctedDesignNo?.trim()" @click="identify(item)">保存校正并重新匹配</el-button></div>
    <small v-if="itemLock(item) || !item.correctedDesignNo?.trim()" class="action-reason">{{ itemLock(item) || '请先按生产单填写已核实的完整图号。' }}</small>
   </details>
   <div v-if="item.receipt" class="batch-receipt"><strong>流水号 {{ item.receipt.serialNo }} · 已完成本工序</strong><span>第 {{ item.receipt.attemptNo }} 轮 · 接收 {{ item.receipt.receivedAt||'原已接收' }} · 完成 {{ item.receipt.completedAt }}</span><details><summary>查看处理回执</summary><p>请求编号 {{ item.receipt.operationId }} · 工序 {{ item.receipt.stageId }} · 订单版本 {{ item.receipt.version }}</p></details></div>
   <div v-if="item.receipt&&!item.nextReceipt" class="batch-actions"><template v-if="item.receipt.nextStageId"><select v-model="item.selectedNext" :disabled="!canReceive(item)||item.working||!!item.pendingNext" aria-label="下一工序"><option value="">选择紧邻下一工序</option><option :value="item.receipt.nextStageId">{{ item.receipt.nextStageName }}</option></select><el-button :loading="item.working" :disabled="!canReceive(item)||item.needsReconfirm" @click="next(item)">{{ item.pendingNext?'重试原接收请求':'确认接收下一工序' }}</el-button><small v-if="nextReason(item)" class="action-reason action-reason--row">{{ nextReason(item) }}</small></template><span v-else>已无下一工序，请发货人员核对包装和发货记录。</span><el-button v-if="item.needsReconfirm" size="small" @click="refreshItem(upload,item)">重新核对当前状态</el-button></div>
   <p v-if="item.nextReceipt" class="batch-success">{{ item.receipt.nextStageName }} 已接收并进入生产中，接收时间 {{ item.nextReceipt.receivedAt }}。未自动完工。</p>
  </article>
 </section>
 <div v-if="receiptNames.length" class="batch-bulk"><label>批量选择下一工序 <select v-model="bulkNext" @change="applyBulk"><option value="">逐单选择</option><option v-for="name in receiptNames" :key="name" :value="name">{{ name }}</option></select></label><el-button :loading="busy" @click="bulkReceive">确认接收各单已选下一工序</el-button>
  <small v-if="busy" class="action-reason">正在处理本批次，请等待结果，勿重复接收。</small><p>仅可选择各订单工序快照中紧邻的下一工序，逐单选项和权限可能不同。接收后进入生产中，不会自动完工。</p></div>
 <el-dialog :model-value="!!imagePreview" :title="imagePreview?.title||'原图核对'" width="min(1100px,96%)" append-to-body @close="closeImage"><p v-if="imagePreview" class="batch-preview-caption">{{ imagePreview.caption }}</p><div v-if="imagePreview" class="batch-preview-image"><img :src="imagePreview.url" :alt="imagePreview.caption"><svg v-if="imagePreview.regions.length" viewBox="0 0 1000 1000" preserveAspectRatio="none" aria-hidden="true"><rect v-for="(region,index) in imagePreview.regions" :key="index" :x="region.x" :y="region.y" :width="region.width" :height="region.height"/></svg></div></el-dialog>
 <template #footer><el-button @click="emit('update:modelValue',false)">关闭并保留本批记录</el-button></template>
</el-dialog></template>

<style scoped>
.batch-tools,.batch-actions,.batch-item-heading,.batch-source header,.batch-bulk{display:flex;gap:10px;align-items:center;flex-wrap:wrap}.batch-tools{margin:16px 0}.batch-tools label,.batch-bulk label{display:flex;gap:8px;align-items:center}.batch-tools select,.batch-actions select,.batch-bulk select{max-width:100%;padding:8px;border:1px solid #ccdcd2;border-radius:6px;color:#28503e}.batch-upload{position:relative;overflow:hidden;background:#20694f;color:white;border-radius:6px;padding:10px 14px;cursor:pointer}.batch-upload input{position:absolute;inset:0;opacity:0;width:100%;cursor:pointer}.batch-consent{display:flex;gap:8px;align-items:flex-start;font-size:13px;line-height:1.6}.batch-source{border:1px solid #d8e4dc;border-radius:8px;padding:14px;margin-top:16px}.batch-source header{font-size:12px;overflow-wrap:anywhere}.batch-source header strong{font-size:14px}.batch-item{border-top:1px solid #e1e9e4;margin-top:12px;padding-top:12px}.batch-item-heading{font-size:13px}.batch-state{border-radius:5px;background:#edf5ef;padding:3px 7px}.batch-hint{font-size:12px;color:#69796c}.batch-warning{color:#96621a;font-size:13px}.batch-receipt{display:grid;gap:8px;margin:12px 0;font-size:13px}.batch-receipt details{color:#60786a;overflow-wrap:anywhere}.batch-success{color:#1a7550;font-size:13px}.batch-actions{margin:12px 0}.batch-actions select{min-width:160px;flex:1;max-width:420px}.batch-bulk{border-top:1px solid #dbe6df;margin-top:20px;padding-top:15px}.batch-bulk p{font-size:12px;color:#657969;width:100%}@media(max-width:540px){.batch-source{padding:10px}.batch-actions{align-items:stretch}.batch-actions select{width:100%;max-width:100%}.batch-tools label{flex-wrap:wrap}.batch-tools select{width:100%}}
.batch-region-button{display:grid;gap:6px;max-width:240px;margin:12px 0;border:1px solid #ccdcd2;border-radius:6px;padding:8px;background:white;color:#28503e;font-size:12px;cursor:zoom-in}.batch-region-image,.batch-preview-image{position:relative;display:block;line-height:0}.batch-region-image img{width:100%;height:auto;display:block}.batch-region-image svg,.batch-preview-image svg{position:absolute;inset:0;width:100%;height:100%}.batch-region-image rect,.batch-preview-image rect{fill:#ff9f001a;stroke:#e98000;stroke-width:3;vector-effect:non-scaling-stroke}.batch-preview-image{max-width:100%;width:fit-content;margin:auto}.batch-preview-image img{display:block;max-width:100%;max-height:75vh;object-fit:contain}.batch-preview-caption{font-size:13px;line-height:1.6;overflow-wrap:anywhere}.batch-reference-links{display:flex;gap:8px;flex-wrap:wrap;margin:10px 0}.batch-scope{display:flex;gap:8px;align-items:flex-start;font-size:13px;line-height:1.6;color:#83571c;margin:12px 0}
.batch-candidate-scope label{display:grid;gap:8px;font-size:13px}.batch-candidate-scope input{width:min(100%,420px);padding:8px;border:1px solid #ccdcd2;border-radius:6px;box-sizing:border-box}
</style>
