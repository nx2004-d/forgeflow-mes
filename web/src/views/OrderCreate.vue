<script setup>
import OrderIntakeReceipts from '../components/OrderIntakeReceipts.vue'
import ExecutionFields from '../components/ExecutionFields.vue'
import OrderPhotoSearch from '../components/OrderPhotoSearch.vue'
import { crafts, materials, syncExecutionField, digestArtwork, executionValues, serialError } from '../order-execution'
import { uuidV4 } from '../uuid'
import { ref,watch,onMounted,onBeforeUnmount,computed } from 'vue'
import { useRouter, useRoute, isNavigationFailure } from 'vue-router'
import { api } from '../api'
import { useSession } from '../session'
import { operationJournal } from '../operations'
import { emptySheet,validateSheet } from '../order-model'
import { creationFields,creationSheet,legacyDraftExtras } from '../create-sheet-fields'
import { stageFile,stagedFiles,removeStaged,assignStaged,reorderStaged } from '../artwork-store'
import OrderImageRecognition from '../components/OrderImageRecognition.vue'
import OrderDictPicker from '../components/OrderDictPicker.vue'
import { loadOrderDict } from '../order-dict'
import {recognitionPatch} from '../order-image-recognition'
const session=useSession(),router=useRouter(),route=useRoute(),user=session.user.userId
const reorderFrom=/^\d+$/.test(String(route.query.from||''))?Number(route.query.from):null
const searchId=reorderFrom && /^[a-f0-9-]{36}$/i.test(route.query.searchId) ? route.query.searchId : undefined
const reorderScope=reorderFrom?':reorder:'+reorderFrom:''
const today=()=>new Intl.DateTimeFormat('sv-SE',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit'}).format(new Date())
const key='forgeflow-order-draft:'+user+reorderScope,receiptKey='forgeflow-order-created:'+user+reorderScope
let saved,receipt;try{saved=JSON.parse(sessionStorage.getItem(key)||'null');receipt=JSON.parse(sessionStorage.getItem(receiptKey)||'null')}catch{}
const draftId=receipt?.draftId||saved?.draftId||uuidV4(),sheet=ref(saved?.sheet||{...emptySheet(),orderDate:today()}),files=ref([]),error=ref(''),busy=ref(false),preview=ref(''),draftError=ref(''),validation=ref(false),staging=ref(false),dragDepth=ref(0),created=ref(receipt||null),recoveryError=ref('')
const reorderSource=ref(null),reorderLoading=ref(!!reorderFrom),reorderError=ref(''),reorderLegacy=ref(false),reorderPrefilled=ref(!reorderFrom||(saved?saved.reorderPrefilled!==false:false))
const sourceArtworks=ref([]),sourceThumbs=ref({}),sourceThumbErrors=ref({}),copySourceArtworks=ref(false),copyingArtworks=ref(false)
const journal=operationJournal(sessionStorage,user,'create-v1'+(reorderFrom?':reorder:'+reorderFrom:'')),pending=ref(journal.read()),locked=computed(()=>!!created.value||!!pending.value||busy.value||reorderLoading.value)
const matched=ref(null),conflictSerial=ref('')
const serialNo=ref(saved?.serialNo||''),remark=ref(saved?.remark||''),primary=ref(saved?.primary||'')
const execution=ref({mouldCount:1,...(saved?.execution || {craft:saved?.routeDraft?.craft||'',material:saved?.routeDraft?.material||''})})
const primaryFile=computed(()=>files.value.length===1 ? files.value[0] : files.value.find(f=>f.key===primary.value))
const createBody=computed(()=>({
  serialNo:serialNo.value.trim(),source:'WEB',productionSheet:creationSheet(sheet.value),
  orderInfo:remark.value.trim()?{remark:remark.value.trim()}:{},
  execution:executionValues(execution.value,!!reorderFrom),
  ...(reorderFrom?{reorderSourceId:reorderFrom}:{})
}))
const orderDict=ref(null)
const DICT_FIELDS={clientCode:['customer'],productName:['usage'],businessOrderType:['order_type'],processRequirements:['process'],backRequirements:['back'],polishingRequirements:['polishing'],platingRequirements:['plating'],accessoryRequirements:['accessory','packaging_accessory'],packagingRequirements:['packaging'],sizeDescription:['size'],materialDescription:['material'],thicknessDescription:['thickness'],productionInstructions:['instructions']}
const DICT_MODES={processRequirements:'toggle',platingRequirements:'toggle',accessoryRequirements:'toggle',sizeDescription:'size',productionInstructions:'append'}
const dictCategories=name=>{const codes=DICT_FIELDS[name],dict=orderDict.value;if(!codes||!dict)return null;const cats=codes.map(code=>dict.byCode[code]).filter(Boolean);return cats.length?cats:null}
const dictMode=name=>DICT_MODES[name]||'replace'
const dictMultiple=name=>['toggle','append'].includes(dictMode(name))
async function loadOrderDictData(){const data=await loadOrderDict(()=>api('/mes/order-dict/options'));if(data)orderDict.value=data}
const canCopySourceArtworks=computed(()=>sourceArtworks.value.length>0&&session.can('mes:order:artwork:read')&&session.can('mes:order:artwork:upload'))
async function loadSourceThumbs(){
 const failed={}
 await Promise.all(sourceArtworks.value.map(async art=>{
  try{
   const blob=await api(`/mes/orders/${reorderFrom}/artworks/${art.artworkId}/content`,{query:{thumbnail:true},responseType:'blob'})
   if(!(blob instanceof Blob))throw new Error('图稿预览格式无效')
   sourceThumbs.value[art.artworkId]=URL.createObjectURL(blob)
  }catch{failed[art.artworkId]=true}
 }))
 sourceThumbErrors.value={...sourceThumbErrors.value,...failed}
}
async function loadReorderDraft(){
 if(!reorderFrom)return
 reorderLoading.value=true;reorderError.value=''
 try{
  let data
  try{data=(await api(`/mes/orders/${reorderFrom}/reorder-draft`)).data||{}}
  catch(e){
   if(e.code!==404)throw e
   const detail=(await api(`/mes/orders/${reorderFrom}`)).data||{}
   const status=detail.flowStatus||detail.status||''
   if(!['CLOSED','FINISHED','HISTORICAL_UNACTIVATED'].includes(status))throw new Error('只能对已完成订单办理续订')
   reorderLegacy.value=true
   const sourceSheet={...(detail.productionSheet||{})}
   data={
    source:{workorderId:detail.workorderId,serialNo:detail.serialNo,orderNo:detail.orderNo,designNo:sourceSheet.designNo,productName:sourceSheet.productName},
    sheet:sourceSheet,
    routeSpec:null,
    artworks:Array.isArray(detail.artworks)?detail.artworks:[],
    canCopyArtworks:session.can('mes:order:artwork:read')&&session.can('mes:order:artwork:upload')
   }
  }
  reorderSource.value=data.source||null
  sourceArtworks.value=Array.isArray(data.artworks)?data.artworks.filter(art=>!String(art?.caption||'').startsWith('进度识别照片')):[]
  syncCopyFlag()
  if(!saved||saved.reorderPrefilled===false){
   const incoming=data.sheet||{},next={...sheet.value}
   for(const [name] of creationFields)next[name]=incoming[name]===undefined?null:incoming[name]
   next.quantity=null;next.requestDate=null;next.orderDate=today();next.businessOrderType='续订'
   sheet.value=next
   dateOrigins.value={orderDate:'default',requestDate:'empty'}
   const from=data.execution || data.routeSpec || {}
   execution.value={mouldCount:from.mouldCount ?? 1,craft:crafts.includes(from.craft)?from.craft:crafts.includes(next.processRequirements)?next.processRequirements:'',
     material:materials.includes(from.material)?from.material:materials.includes(next.materialDescription)?next.materialDescription:''}
   reorderPrefilled.value=true
  }
  if(searchId)execution.value.searchId=searchId
  await loadSourceThumbs()
 }catch(e){reorderError.value=e.message||'无法读取原订单资料'}
 finally{reorderLoading.value=false}
}
onMounted(()=>{if(reorderFrom)loadReorderDraft()})
onMounted(loadOrderDictData)
const fields=['productName','clientCode','designNo','quantity','businessOrderType','orderDate','requestDate']
  .map(key=>creationFields.find(([name])=>name===key))
const extraFields=creationFields.slice(7)
const requirementLabel=label=>label==='电镀'?'电镀要求':label
const extrasOpen=ref(false)
const extrasFilled=computed(()=>extraFields.filter(([name])=>sheet.value[name]?.trim()).map(([,label])=>label))
const lockReason=computed(()=>busy.value ? (created.value ? '正在处理已创建的订单，请稍候。' : '正在创建订单，请等待结果。')
  : reorderLoading.value ? '正在读取原订单资料，请等加载完成。'
  : created.value ? '订单已创建，内容已锁定。请点“继续处理已创建订单”。'
  : pending.value ? '建单结果待确认，请先点“重试原建单请求”。'
  : staging.value ? '图稿正在暂存，请等图片保存完成。' : '')
const artworkWait=computed(()=>lockReason.value || (copyingArtworks.value ? '正在复制原图稿，请等复制完成。' : ''))
const createWait=computed(()=>reorderFrom && reorderError.value ? '原订单资料读取失败，请核对原订单和权限后重新打开续订。'
  : busy.value || staging.value || copyingArtworks.value || reorderLoading.value ? artworkWait.value
  : recognizing.value ? '正在识别或采用图稿，请等处理完成再建单。' : '')
const recognizing=ref(false),recognitionNotice=ref(''),recognitionNeedsAdoption=ref(false),recognitionPanel=ref(null)
const dateOrigins=ref(saved?.dateOrigins||{orderDate:saved?'manual':'default',requestDate:saved?.sheet?.requestDate?'manual':'empty'})
const duplicateState=ref('idle'),duplicateOrders=ref([]),duplicateConfirmed=ref(false)
const missingReason=computed(()=>{
  if (created.value || pending.value) return ''
  const missing=[]
  if (!serialNo.value) missing.push('生产流水号')
  if (!sheet.value.productName?.trim()) missing.push('产品')
  if (!createBody.value.execution.salesUserId) missing.push('业务员')
  if (files.value.length>1 && !primaryFile.value) missing.push('本单黑白稿')
  if (missing.length) return '还需填写或选择'+missing.join('、')
  if (duplicateState.value==='found' && !duplicateConfirmed.value) return '请核对相同订单，确认是否继续创建'
  return serialError(serialNo.value,reorderSource.value?.serialNo) || validateSheet(sheet.value)
})
let duplicateTimer,duplicateVersion=0
async function findDuplicates(designNo,clientCode,version){
 duplicateState.value='loading';const matches=[]
 try{
  let page=1,total=0
  do{
   const response=await api('/mes/orders',{query:{designNo,clientCode,pageNum:page,pageSize:100}})
   const data=response.data
   if(!Array.isArray(data?.rows)||!Number.isFinite(Number(data.total)))throw new Error('查询结果不完整')
   for(const row of data.rows)if(String(row.designNo??'').trim().toLowerCase()===designNo.toLowerCase()&&String(row.clientCode??'').trim().toLowerCase()===clientCode.toLowerCase())matches.push(row)
   total=Number(data.total);if(!data.rows.length&&((page-1)*100)<total)throw new Error('查询结果不完整')
   page++
  }while((page-1)*100<total)
  if(version!==duplicateVersion)return
  duplicateOrders.value=matches;duplicateState.value=matches.length?'found':'none'
  if(reorderFrom&&matches.length)duplicateConfirmed.value=true
 }catch{if(version===duplicateVersion){duplicateOrders.value=[];duplicateState.value='error'}}
}
watch(()=>[String(sheet.value.designNo??'').trim(),String(sheet.value.clientCode??'').trim()],([designNo,clientCode])=>{
 clearTimeout(duplicateTimer);const version=++duplicateVersion;duplicateOrders.value=[];duplicateConfirmed.value=false
 if(!designNo||!clientCode){duplicateState.value='idle';return}
 if(!session.can('mes:pro:workorder:list')){duplicateState.value='error';return}
 duplicateState.value='loading';duplicateTimer=setTimeout(()=>findDuplicates(designNo,clientCode,version),350)
},{immediate:true})
function applyRecognition(result){if(locked.value)return;const patch=recognitionPatch(sheet.value,result,dateOrigins.value);for(const [name,value] of Object.entries(patch)){sheet.value[name]=value;if(['orderDate','requestDate'].includes(name))dateOrigins.value[name]='image'}const count=Object.keys(patch).length;recognitionNotice.value=count?`已找到资料，已填入 ${count} 项；请核对生产订单信息。`:'已完成识别，请核对生产订单信息；已有内容已保留。'}
function applyImageDate({field,value}){if(locked.value||dateOrigins.value[field]==='manual')return;sheet.value[field]=value;dateOrigins.value[field]='image'}
function dateEdited(name){dateOrigins.value[name]='manual'}
async function adoptRecognizedCrops(crops){
 if(locked.value||staging.value)throw new Error('订单正在处理，暂不能更换图稿。')
 const existing=await stagedFiles(user,'draft:'+draftId),manual=existing.filter(row=>row.origin!=='recognition-crop'),old=existing.filter(row=>row.origin==='recognition-crop')
 if(manual.length+crops.length>20)throw new Error('每单最多20张图稿，请减少截图或手动附件。')
 const added=[],selected=[]
 try{
  for(const crop of crops){const box=crop.region,cropKey=JSON.stringify([crop.sourceSha256,box.id,box.x,box.y,box.width,box.height,crop.caption]);let record=old.find(row=>row.cropKey===cropKey);if(!record){record=await stageFile(user,'draft:'+draftId,crop.file,crop.caption,{origin:'recognition-crop',cropKey,regionId:box.id,sourceSha256:crop.sourceSha256,cropBox:{x:box.x,y:box.y,width:box.width,height:box.height}});added.push(record)}selected.push(record)}
 }catch(e){for(const record of added)await removeStaged(record);throw e}
 for(const record of old)if(!selected.some(row=>row.key===record.key))await removeStaged(record)
 await reorderStaged(user,'draft:'+draftId,[...manual,...selected].map(row=>row.key));await loadFiles()
}
async function moveImage(image,direction){if(locked.value||staging.value)return;try{const rows=await stagedFiles(user,'draft:'+draftId),index=rows.findIndex(row=>row.key===image.key),target=index+direction;if(target<0||target>=rows.length)return;[rows[index],rows[target]]=[rows[target],rows[index]];await reorderStaged(user,'draft:'+draftId,rows.map(row=>row.key));await loadFiles()}catch(e){error.value=e.message}}
const legacyExtras=computed(()=>legacyDraftExtras(sheet.value,pending.value?.body?.productionSheet))
const legacyDownloaded=ref(false)
function downloadLegacy(){
 try{const backup={draftId,extras:legacyExtras.value};const data=JSON.stringify(backup,null,2);localStorage.setItem('forgeflow-order-legacy:'+user+':'+draftId,data);const url=URL.createObjectURL(new Blob([data],{type:'application/json'})),a=document.createElement('a');a.href=url;a.download='FORGEFLOW-旧草稿附加资料.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);legacyDownloaded.value=true;error.value=''}catch{error.value='无法备份旧草稿附加资料，请检查浏览器存储后重试。'}
}

const fieldError = key => !validation.value?'': key==='productName'&&!sheet.value.productName?.trim()?'请填写产品名称':key==='quantity'&&sheet.value.quantity&&!/^\d+(\.\d{1,2})?$/.test(String(sheet.value.quantity))?'请输入非负数，最多两位小数':['orderDate','requestDate'].includes(key)&&sheet.value[key]&&!/^\d{4}-\d{2}-\d{2}$/.test(sheet.value[key])?'请使用 YYYY-MM-DD 格式':''
function draftPayload(){return {draftId,sheet:sheet.value,dateOrigins:dateOrigins.value,execution:execution.value,serialNo:serialNo.value,remark:remark.value,primary:primary.value,...(reorderFrom?{reorderPrefilled:reorderPrefilled.value}:{})}}
function canPersistDraft(){return !reorderFrom||reorderPrefilled.value||!!saved||!!reorderError.value}
watch([sheet,serialNo,remark,execution,primary],()=>{matched.value=null;conflictSerial.value='';if(validation.value&&!validateSheet(sheet.value))error.value='';if(!canPersistDraft())return;try{sessionStorage.setItem(key,JSON.stringify(draftPayload()));draftError.value=''}catch{draftError.value='草稿无法保存到本机，请检查浏览器存储后重试。'}},{deep:true,immediate:true})
watch(dateOrigins,()=>{if(!canPersistDraft())return;try{sessionStorage.setItem(key,JSON.stringify(draftPayload()))}catch{draftError.value='日期核对来源暂存失败，请保留本页后重试。'}},{deep:true})
async function loadFiles(){files.value.forEach(f=>URL.revokeObjectURL(f.url));files.value=(await stagedFiles(user,'draft:'+draftId)).map(f=>({...f,url:URL.createObjectURL(f.file),originalName:f.file.name}));syncCopyFlag()}
function syncCopyFlag(){copySourceArtworks.value=sourceArtworks.value.length>0&&sourceArtworks.value.every(art=>files.value.some(f=>f.origin==='reorder-copy'&&String(f.sourceArtworkId)===String(art.artworkId)))}
async function toggleCopySourceArtworks(checked){
 if(locked.value||staging.value||copyingArtworks.value)return
 error.value=''
 if(!checked){
  copySourceArtworks.value=false
  try{for(const row of await stagedFiles(user,'draft:'+draftId))if(row.origin==='reorder-copy')await removeStaged(row);await loadFiles()}catch{error.value='取消复制原图稿失败，请重试'}
  syncCopyFlag();return
 }
 copySourceArtworks.value=true
 if(!canCopySourceArtworks.value){error.value='当前账号没有复制原图稿所需的查看和上传权限';syncCopyFlag();return}
 copyingArtworks.value=true
 const added=[]
 try{
  const existing=await stagedFiles(user,'draft:'+draftId)
  const have=new Set(existing.filter(row=>row.origin==='reorder-copy').map(row=>String(row.sourceArtworkId)))
  const missing=sourceArtworks.value.filter(art=>!have.has(String(art.artworkId)))
  if(existing.length+missing.length>20)throw new Error('每单最多20张图稿，请减少原图稿或手动附件后再复制。')
  for(const art of missing){
   const blob=await api(`/mes/orders/${reorderFrom}/artworks/${art.artworkId}/content`,{responseType:'blob'})
   if(!(blob instanceof Blob))throw new Error('原图稿内容无法读取，请稍后重试')
   const file=new File([blob],art.originalName||('原图稿-'+art.artworkId+'.png'),{type:art.mimeType||blob.type||'image/png'})
   added.push(await stageFile(user,'draft:'+draftId,file,art.caption||'',{origin:'reorder-copy',sourceOrderId:reorderFrom,sourceArtworkId:art.artworkId}))
  }
  await loadFiles()
 }catch(e){
  for(const row of added){try{await removeStaged(row)}catch{}}
  try{await loadFiles()}catch{}
  error.value=e.message||'复制原图稿失败，请重试'
 }
 finally{copyingArtworks.value=false;syncCopyFlag()}
}
async function addFiles(selected){
 if(locked.value||staging.value||copyingArtworks.value||!session.can('mes:order:artwork:upload'))return
 staging.value=true;error.value='';try{for(const file of selected){if(files.value.length>=20)throw new Error('每单最多选择20张图稿');if(file.size>10*1024*1024||!['image/png','image/jpeg'].includes(file.type))throw new Error('请选择10MB以内的 PNG 或 JPEG 图片');try{await stageFile(user,'draft:'+draftId,file)}catch{throw new Error('图稿暂存失败，请检查浏览器存储并保留原图后重试')}await loadFiles()}}catch(e){error.value=e.message||'浏览器暂存失败，请保留原图后重试'}finally{staging.value=false}
}
async function selectFiles(event){try{await addFiles(event.target.files)}finally{event.target.value=''}}
function dragEnter(event){if(!locked.value&&!staging.value&&event.dataTransfer?.types.includes('Files'))dragDepth.value++}
function dragLeave(){dragDepth.value=Math.max(0,dragDepth.value-1)}
async function dropFiles(event){dragDepth.value=0;if(event.dataTransfer)await addFiles(event.dataTransfer.files)}

async function remove(image){try{await removeStaged(image);if(image.regionId)recognitionPanel.value?.forgetAdoptedRegion(image.regionId);await loadFiles()}catch{error.value='移除图稿失败，请重试'}}
async function finishCreated(){
 if(!created.value)return
 try{
  // Persist the identity before removing the replayable operation or moving images.
  sessionStorage.setItem(receiptKey,JSON.stringify(created.value))
  journal.clear();pending.value=null
  await assignStaged(user,'draft:'+created.value.draftId,created.value.workorderId)
  sessionStorage.removeItem(key)
  const result=await router.replace('/orders/'+created.value.workorderId+'?tab=sheet')
  if(isNavigationFailure(result))throw new Error('无法打开订单详情')
  sessionStorage.removeItem(receiptKey)
 }catch(e){recoveryError.value='订单已创建，图稿暂存处理或页面跳转尚未完成。请保留此页面并点击“继续处理已创建订单”，不要重新建单。'}
}
async function create(){
 if(busy.value||staging.value||recognizing.value||copyingArtworks.value)return
 if(reorderFrom&&(reorderLoading.value||reorderError.value)){error.value=reorderError.value||'正在读取原订单资料，请稍候。';return}
 if(recognitionNeedsAdoption.value){error.value='请先采用所选图稿，或取消不需要的截图后更新附件。';return}
 if(legacyExtras.value&&!legacyDownloaded.value){error.value='旧草稿含附加资料，请先下载备份，再继续处理。';return}
 if(created.value){busy.value=true;recoveryError.value='';try{await finishCreated()}finally{busy.value=false}return}
 if(!pending.value&&duplicateState.value==='loading'){error.value='正在查询相同图号和客户的订单，请稍候。';return}
 if(!pending.value&&duplicateState.value==='found'&&!duplicateConfirmed.value){error.value='请先核对已有订单，并确认继续创建。';return}
 if(!pending.value){validation.value=true;error.value=validateSheet(sheet.value);if(error.value)return
  error.value=serialError(serialNo.value,reorderSource.value?.serialNo)
  if(error.value)return
  if(!createBody.value.execution.salesUserId){error.value='请选择本单业务员。';return}
  if(files.value.length>1&&!primaryFile.value){error.value='请从已选图稿中指定本单黑白稿。';return}
  busy.value=true
  try {
    const body=createBody.value
    const hash=await digestArtwork(primaryFile.value?.file)
    journal.prepare('/mes/orders',{...body,execution:{...body.execution,...(hash?{artworkSha256:hash}:{})}},true)
    pending.value=journal.read()
  } catch {
    busy.value=false
    error.value='无法核对原图或保存提交记录，请检查浏览器存储后重试。'
    return
  }
 }
 busy.value=true;error.value='';matched.value=null;conflictSerial.value=''
 try{
  await journal.send(api,({data})=>{
    if(!data?.workorderId)throw new Error('服务器未返回订单身份')
    const result=data.intakeReceipt
    const original=pending.value.body
    if(result && (!result.receiptId || result.operationId!==original.createOperationId ||
      result.workorderId!==data.workorderId || !['CREATED','MATCHED'].includes(result.outcome) ||
      String(data.serialNo).replace(/^0+/,'')!==String(original.serialNo).replace(/^0+/,'')))
      throw new Error('入单回执与本次提交不符，请核对原操作，未关联暂存图稿。')
    if(result?.outcome==='MATCHED'){
      matched.value={workorderId:data.workorderId,serialNo:data.serialNo,receiptId:result.receiptId}
      return
    }
    created.value={workorderId:data.workorderId,serialNo:data.serialNo||'',draftId}
    sessionStorage.setItem(receiptKey,JSON.stringify(created.value))
  })
  if(matched.value){pending.value=null;return}
  await finishCreated()
 }catch(e){if(created.value)recoveryError.value='订单已创建，但保存恢复信息失败。请保持页面打开并点击“继续处理已创建订单”；不要重新建单。';else{error.value=e.message;pending.value=journal.read();if(e.code===409){conflictSerial.value=serialNo.value;error.value+=' 请核对已有订单，必要时从原订单提交变更。'}}}finally{busy.value=false}
}

onMounted(()=>loadFiles().catch(()=>{error.value='无法读取浏览器暂存图稿，请检查浏览器存储权限'}))
onBeforeUnmount(()=>{clearTimeout(duplicateTimer);duplicateVersion++;files.value.forEach(f=>URL.revokeObjectURL(f.url));Object.values(sourceThumbs.value).forEach(url=>URL.revokeObjectURL(url))})
</script>
<template>
<div class="create-page">
  <header class="create-header"><div><h1>创建订单</h1><p>按生产流水号开单。缺图或工序未核定时先保存待核。</p></div></header>
  <section v-if="legacyExtras" class="legacy-notice" role="status"><strong>旧草稿含附加资料</strong><p>客户名称或交期补充说明不属于原生产单，新订单不会提交这两项。请先下载备份；资料也会保留在此浏览器。<span v-if="pending">此前已发出的旧请求包含附加资料，将按原样重试以避免重复建单。</span></p><el-button @click="downloadLegacy">{{ legacyDownloaded?'重新下载旧资料':'下载旧资料并继续' }}</el-button></section>
  <el-alert v-if="created" :title="`订单已创建${created.serialNo ? '，流水号 ' + created.serialNo : ''}。`" type="success" :closable="false" class="notice" show-icon role="status" />
  <el-alert v-if="created&&recoveryError" :title="recoveryError" type="warning" :closable="false" class="notice" show-icon role="alert" />
  <el-alert v-if="error&&!created" :title="error" type="error" :closable="false" class="notice" show-icon role="alert" />
  <div v-if="conflictSerial" class="notice"><OrderIntakeReceipts :serial="conflictSerial" /></div>
  <div v-if="matched" class="tracking-note notice" role="status">
    已匹配原单 {{matched.serialNo}}，回执 #{{matched.receiptId}}。未重复建单，暂存图稿仍在本机。
    <router-link :to="'/orders/'+matched.workorderId+'?tab=sheet'">核对原单</router-link>
  </div>
  <el-alert v-if="draftError" :title="draftError" type="error" :closable="false" class="notice" show-icon role="alert" />
  <el-alert v-if="pending&&!busy&&!created" title="建单结果尚未确认，当前资料已冻结。重试会保留相同编号和全部原始内容。" type="warning" :closable="false" class="notice" show-icon />
  <div class="create-layout"><div class="form-stack">
    <section v-if="reorderFrom" class="form-card reorder-card" aria-label="续订来源">
      <div class="section-head"><div><h2>续订订单</h2>
        <p v-if="reorderSource">原订单 <router-link :to="'/orders/'+reorderFrom" target="_blank">{{ reorderSource.serialNo||reorderSource.orderNo }}</router-link>（{{ reorderSource.productName||reorderSource.designNo||'原订单' }}）保持不变；本次创建全新订单，自动生成新流水号和流程，从第一道工序开始。数量、交期请重新填写。</p>
        <p v-else-if="reorderLoading">正在读取原订单资料…</p>
      </div></div>
      <p v-if="reorderError" class="reorder-error" role="alert">{{ reorderError }}</p>
      <p v-if="reorderSource">请填写新流水号和订购量，逐项确认本次工序。原图稿只作参考，可选复制后重新核对。旧模需由刻模部门验证。</p>
      <p v-if="reorderLegacy" class="reorder-hint">已从历史详情带入资料，请核对续单来源后再提交。</p>
    </section>
    <OrderPhotoSearch v-if="!reorderFrom && session.can('mes:pro:workorder:query','mes:pro:workorder:list') && session.can('mes:order:artwork:read')"
      v-model="execution.searchId" :locked="locked" :reason="lockReason"/>
    <OrderImageRecognition v-if="session.can('mes:order:artwork:upload')" ref="recognitionPanel" :user="user" :draft-id="draftId" :locked="locked||staging" :lock-reason="lockReason" :sheet="sheet" :date-origins="dateOrigins" :adopt-crops="adoptRecognizedCrops" @recognized="applyRecognition" @date-selected="applyImageDate" @busy="value=>recognizing=value" @needs-adoption="value=>recognitionNeedsAdoption=value"/><p v-if="recognitionNotice" class="recognition-notice" role="status">{{ recognitionNotice }}</p>
    <section v-if="duplicateState!=='idle'" class="form-card duplicate-check" aria-label="相同订单查询" role="status">
      <p v-if="duplicateState==='loading'">正在查询相同图号和客户的订单…</p>
      <p v-else-if="duplicateState==='none'">未找到相同图号和客户的订单，可继续创建。</p>
      <p v-else-if="duplicateState==='error'">相同订单查询暂不可用，请核对后继续创建。</p>
      <template v-else><p>找到 {{ duplicateOrders.length }} 条相同图号和客户的订单，请核对是否为续单。</p>
        <ul><li v-for="order in duplicateOrders" :key="order.workorderId"><router-link :to="'/orders/'+order.workorderId" target="_blank">流水号 {{ order.serialNo||'—' }}</router-link> · 下单 {{ order.orderDate||'—' }} · 数量 {{ order.quantity??'—' }}</li></ul>
        <label><input v-model="duplicateConfirmed" type="checkbox" :disabled="locked"> 已核对，继续创建订单</label>
        <small v-if="locked" class="action-reason">{{ lockReason }}</small>
      </template>
    </section>
    <section class="form-card order-form-card" aria-label="生产订单信息">
      <div class="section-head"><h2>生产订单信息</h2><span><b>*</b> 必填</span></div>
      <small v-if="locked" id="sheet-locked" class="action-reason" role="status">{{ lockReason }}</small>
      <ExecutionFields class="order-entry" v-model="execution" :body="sheet.productName?.trim() ? createBody : null" :reorder="!!reorderFrom" :locked="locked"
        :reason="lockReason" @picked="(kind,value)=>syncExecutionField(sheet,kind,value)">
        <template #order="{ sales }">
          <div class="fields">
            <label class="field serial-entry">
              <span>生产流水号 <b>*</b></span>
              <input v-model.trim="serialNo" aria-label="生产流水号" aria-required="true" maxlength="18" inputmode="numeric"
                :placeholder="reorderFrom?'续单请使用新编号':'填写生产流水号'" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined" autocomplete="off">
            </label>
            <template v-for="[name,label,max,placeholder] in fields" :key="name">
              <div class="field sheet-field" :class="{'has-error':fieldError(name)}">
                <span>{{ label }} <b v-if="name==='productName'">*</b></span>
                <el-date-picker v-if="name==='orderDate'||name==='requestDate'" v-model="sheet[name]" :aria-label="label" :aria-invalid="!!fieldError(name)" type="date" @change="dateEdited(name)" value-format="YYYY-MM-DD" format="YYYY-MM-DD" :placeholder="placeholder" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined" />
                <div v-else class="field-control" :class="{'has-dictionary':dictCategories(name)}">
                  <input v-model="sheet[name]" :aria-label="label" :aria-required="name==='productName'" :aria-invalid="!!fieldError(name)" :maxlength="max" :placeholder="placeholder" :inputmode="name==='quantity'?'decimal':'text'" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined" autocomplete="off">
                  <OrderDictPicker v-if="dictCategories(name)" v-model:current-value="sheet[name]" :label="label" :categories="dictCategories(name)" :mode="dictMode(name)" :multiple="dictMultiple(name)" :maxlength="max" :disabled="locked" :disabled-reason="lockReason"/>
                </div>
                <small v-if="fieldError(name)" class="field-error">{{ fieldError(name) }}</small>
              </div>
              <label v-if="name==='productName'" class="field">
                <span>业务员 <b>*</b></span>
                <select aria-label="业务员" aria-required="true" v-model="execution.salesUserId" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined">
                  <option :value="undefined">请选择</option>
                  <option v-for="person in sales" :key="person.userId" :value="person.userId">{{ person.name }}</option>
                </select>
              </label>
            </template>
          </div>
        </template>
      </ExecutionFields>
      <button type="button" class="more-fields" :aria-expanded="extrasOpen" aria-controls="sheet-extras" @click="extrasOpen=!extrasOpen">
        {{ extrasOpen?'收起':'展开' }}生产单补充项
        <span>{{ extrasFilled.length ? '已填 '+extrasFilled.length+' 项 · '+extrasFilled.join('、') : '工艺、尺寸、配件、包装等' }}</span>
      </button>
      <div v-show="extrasOpen" class="fields extra-fields" id="sheet-extras">
        <div v-for="[name,label,max] in extraFields" :key="name" class="field sheet-field" :class="{'order-instructions':name==='productionInstructions'}">
          <span>{{ requirementLabel(label) }}</span>
          <div class="field-control" :class="{'has-dictionary':dictCategories(name)}">
            <textarea v-model="sheet[name]" :aria-label="requirementLabel(label)" :maxlength="max" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined" :rows="name==='productionInstructions'?3:2"
              :placeholder="name==='productionInstructions'?'填写生产说明，例如细节、颜色或特别要求':'填写'+label+'要求'"></textarea>
            <OrderDictPicker v-if="dictCategories(name)" v-model:current-value="sheet[name]" :label="label" :categories="dictCategories(name)" :mode="dictMode(name)" :multiple="dictMultiple(name)" :maxlength="max" :disabled="locked" :disabled-reason="lockReason"/>
          </div>
        </div>
      </div>
      <label class="field order-remark">备注<input v-model="remark" maxlength="500" :disabled="locked" :aria-describedby="locked?'sheet-locked':undefined" placeholder="内部备注，不打印"></label>
    </section>
  </div><aside class="create-aside">
      <section v-if="reorderFrom&&(reorderLoading||sourceArtworks.length)" class="form-card artwork-card reorder-art-card">
        <div class="section-head"><div><h2>原订单图稿</h2><p>仅供参考，默认不复制到新订单；流程图片不会复制。</p></div><span v-if="sourceArtworks.length" class="count">{{ sourceArtworks.length }} 张</span></div>
        <p v-if="reorderLoading&&!sourceArtworks.length" class="upload-unavailable">正在读取原订单图稿…</p>
        <div v-if="sourceArtworks.length" class="artworks">
          <figure v-for="art in sourceArtworks" :key="art.artworkId">
            <button type="button" class="image-preview" :aria-label="'预览原图稿 '+art.originalName" :disabled="!sourceThumbs[art.artworkId]" @click="preview=sourceThumbs[art.artworkId]||''"><img v-if="sourceThumbs[art.artworkId]" :src="sourceThumbs[art.artworkId]" :alt="art.originalName"><span v-else-if="sourceThumbErrors[art.artworkId]">无法预览</span><span v-else>加载中</span></button>
            <small v-if="!sourceThumbs[art.artworkId]" class="action-reason">{{ sourceThumbErrors[art.artworkId] ? '图稿无法显示，请到原订单核对。' : '正在加载图稿，请稍候。' }}</small>
            <figcaption>{{ art.originalName }}</figcaption>
          </figure>
        </div>
        <label v-if="sourceArtworks.length&&canCopySourceArtworks" class="reorder-copy"><input type="checkbox" :checked="copySourceArtworks" :disabled="locked||staging||copyingArtworks" @change="toggleCopySourceArtworks($event.target.checked)">{{ copyingArtworks?'正在复制原图稿…':'复制原图稿到新单' }}</label>
        <p v-else-if="sourceArtworks.length" class="upload-unavailable action-reason">复制原图稿需要图稿查看与上传权限，请联系管理员核对。</p>
        <small v-if="sourceArtworks.length && canCopySourceArtworks && artworkWait" class="action-reason">{{ artworkWait }}</small>
      </section>
      <section class="form-card artwork-card"><div class="section-head"><div><h2>图稿附件</h2><p>选择本单黑白稿，上传后再核对流水号和图号。</p></div><span v-if="files.length" class="count">{{ files.length }} / 20</span></div>
      <div v-if="session.can('mes:order:artwork:upload')" class="upload-box" :class="{'is-dragging':dragDepth>0,'is-disabled':locked||staging||copyingArtworks}" @dragenter.prevent="dragEnter" @dragover.prevent @dragleave.prevent="dragLeave" @drop.prevent="dropFiles"><div class="upload-icon" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M12 16V4m-4 4 4-4 4 4M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3"/></svg></div><strong>{{ copyingArtworks?'正在复制原图稿…':staging?'正在暂存图片…':dragDepth>0?'松开以添加图稿':'拖拽图稿到这里' }}</strong><p>PNG 或 JPEG · 单张不超过 10 MB · 最多 20 张</p><label class="upload-button" :class="{disabled:locked||staging||copyingArtworks}">选择图片<input type="file" aria-label="插入图稿" accept="image/png,image/jpeg" multiple :disabled="locked||staging||copyingArtworks" @change="selectFiles"></label></div>
      <p v-else class="upload-unavailable action-reason">当前账号没有上传图稿的权限。请联系管理员授权，或请有权限的同事补图。</p>
      <small v-if="artworkWait && session.can('mes:order:artwork:upload')" id="artwork-wait" class="action-reason">{{ artworkWait }}</small>
      <div v-if="files.length" class="artworks"><figure v-for="(image,imageIndex) in files" :key="image.key"><button type="button" class="image-preview" :aria-label="'预览 '+image.originalName" @click="preview=image.url"><img :src="image.url" :alt="image.originalName"></button><figcaption>{{ image.originalName }}</figcaption><label v-if="files.length>1" class="primary-art"><input v-model="primary" :aria-describedby="artworkWait?'artwork-wait':undefined" type="radio" :value="image.key" :disabled="locked||staging">本单黑白稿</label><button type="button" class="remove-image" :aria-label="'移除 ' + image.originalName" :title="'移除 ' + image.originalName" :disabled="locked||staging" @click="remove(image)"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M4 7h16M9 7V4h6v3m-9 0 1 12a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2l1-12M10 11v6m4-6v6"/></svg></button></figure></div>
    </section><div class="draft-card"><div class="draft-mark" :class="{'draft-failed':draftError}"></div><div><strong>{{ draftError?'草稿未保存':'本机草稿' }}</strong><p>{{ draftError||'填写内容暂存在当前浏览器，刷新后可继续编辑。' }}</p></div></div><div class="tracking-note"><strong>图号与流水号</strong><p>图号可重复。生产流水号由开单员填写，建单后固定，系统生成对应的二维码。</p></div></aside></div>
  <footer class="create-actions"><div class="actions-inner"><small v-if="createWait || missingReason" class="action-reason" role="status">{{ createWait || missingReason }}</small><span v-else>核对生产流水号和工序后确认</span><div class="header-actions"><router-link class="back-link" to="/orders">返回列表</router-link><el-button type="primary" :loading="busy" :disabled="!!createWait" @click="create">{{ busy?(created?'正在处理…':'正在创建…'):created?'继续处理已创建订单':pending?'重试原建单请求':'确认创建' }}</el-button></div></div></footer>
  <el-dialog :model-value="!!preview" title="图稿预览" width="90%" @close="preview='' "><img v-if="preview" :src="preview" alt="图稿放大预览" class="preview-image"></el-dialog>
</div>
</template>
<style scoped>
.primary-art { display:flex; align-items:center; gap:9px; min-width:0; font-weight:600 }
.primary-art { justify-content:center; min-height:40px; font-size:13px; color:#165041 }
.primary-art input { accent-color:#14604a }

.create-page{max-width:1480px;margin:0 auto;color:#1e3431}.create-header{display:flex;align-items:flex-end;justify-content:space-between;gap:24px;margin-bottom:28px}.eyebrow{font-size:12px;font-weight:600;color:#728984;letter-spacing:.04em;margin-bottom:12px}.eyebrow span{margin:0 8px;color:#b3c1bd}.create-header h1{font-size:30px;letter-spacing:-.8px;margin:0 0 8px;color:#163a34}.create-header p,.section-head p{margin:0;color:#788b87;font-size:13px;line-height:1.7}.header-actions{display:flex;align-items:center;gap:12px;flex-shrink:0}.header-actions :deep(.el-button){height:42px;padding:0 24px;font-weight:600}.back-link{display:flex;align-items:center;height:42px;padding:0 16px;color:#536f68;font-size:13px;font-weight:600;border:1px solid #d9e5e0;border-radius:7px;background:#fff}.back-link:hover{background:#f1f8f5}.notice{margin-bottom:16px}.create-layout{display:grid;grid-template-columns:minmax(0,1fr) 280px;gap:24px;align-items:start}.form-stack{display:grid;gap:18px}.form-card{background:#fff;border:1px solid #e1eae6;border-radius:12px;padding:26px 28px;box-shadow:0 3px 14px rgba(20,60,48,.035)}.section-head{display:flex;align-items:flex-start;gap:14px;margin-bottom:23px}.section-number{display:grid;place-items:center;width:36px;height:36px;flex-shrink:0;background:#edf6f1;border-radius:9px;color:#347b66;font-size:12px;font-weight:700}.section-head h2{margin:0 0 4px;font-size:16px;letter-spacing:-.2px;color:#183c34}.section-head p{font-size:12px}.section-head b,.field b{color:#c45d4a}.fields{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px 16px}.field{position:relative;min-width:0;display:flex;flex-direction:column;gap:7px;font-size:13px;font-weight:600;color:#36534c}.field-wide{grid-column:span 2}.field input,.field textarea{width:100%;min-width:0;border:1px solid #d9e4df;border-radius:7px;background:#fff;color:#243d36;padding:10px 12px;font-size:13px;font-weight:400;line-height:1.5;outline:none;transition:border-color .16s,box-shadow .16s,background .16s}.field input{height:42px}.field textarea{resize:vertical;min-height:64px}.field input::placeholder,.field textarea::placeholder{color:#aab8b3}.field input:hover,.field textarea:hover{border-color:#a4beb3}.field input:focus,.field textarea:focus{border-color:#2d816c;box-shadow:0 0 0 3px rgba(45,129,108,.13)}.field input:disabled,.field textarea:disabled{background:#f4f7f5;color:#8c9b95;cursor:not-allowed}.field small{font-weight:400;font-size:11px;color:#8a9c96}.field .field-error{color:#bb493a}.has-error input{border-color:#cf685b}.count{margin-left:auto;background:#eef6f2;color:#578476;font-size:12px;padding:5px 9px;border-radius:20px}.upload-box{border:1px dashed #bed2c8;background:#f9fcfa;border-radius:10px;text-align:center;padding:24px 14px}.upload-icon{width:38px;height:38px;margin:0 auto 10px;display:grid;place-items:center;border-radius:10px;background:#e8f3ed;color:#46836d}.upload-icon svg{width:21px;height:21px}.upload-box strong{font-size:13px;color:#2a5146}.upload-box p{color:#82958c;font-size:12px;margin:7px 0 14px}.upload-button{display:inline-flex;position:relative;align-items:center;justify-content:center;min-height:36px;padding:0 15px;border:1px solid #bfd6cb;background:#fff;border-radius:7px;font-size:12px;font-weight:600;color:#236c57;cursor:pointer}.upload-button:hover{background:#eaf5ef}.upload-button:focus-within{outline:3px solid #b0d9c8}.upload-button.disabled{opacity:.5;cursor:not-allowed}.upload-button input{position:absolute;inset:0;width:100%;height:100%;opacity:0;cursor:pointer}.upload-unavailable{color:#7c8d86;font-size:13px}.artworks{display:grid;grid-template-columns:repeat(auto-fill,minmax(125px,1fr));gap:14px;margin-top:18px}.artworks figure{min-width:0;margin:0}.image-preview{width:100%;height:110px;border:1px solid #e1e9e5;border-radius:8px;background:#f7faf8;cursor:zoom-in}.image-preview img{width:100%;height:100%;object-fit:contain}.artworks figcaption{font-size:12px;color:#526c63;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;margin:7px 0}.remove-image{border:0;background:none;color:#a84d3f;font-size:12px;padding:3px 0;cursor:pointer}.create-aside{display:grid;gap:15px;position:sticky;top:24px}.aside-card{background:#153f35;color:#fff;border-radius:12px;padding:26px 23px}.aside-label{font-size:11px;letter-spacing:.08em;color:#a6cbb8;font-weight:600}.aside-card h2{font-size:22px;line-height:1.4;letter-spacing:-.5px;margin:15px 0 11px}.aside-card>p{font-size:12px;color:#b8d2c4;line-height:1.8;margin:0}.aside-divider{height:1px;background:rgba(255,255,255,.13);margin:23px 0}.guidance{display:flex;gap:12px;margin-top:19px}.guidance>span{color:#87bba3;font-size:11px;font-weight:700;padding-top:2px}.guidance strong{display:block;font-size:12px}.guidance small{display:block;color:#a8c6b6;line-height:1.65;margin-top:5px;font-size:11px}.draft-card{display:flex;gap:12px;background:#fff;border:1px solid #e1eae6;border-radius:10px;padding:17px}.draft-mark{width:8px;height:8px;background:#55a985;border-radius:50%;margin-top:5px;flex-shrink:0}.draft-mark.draft-failed{background:#c45d4a}.draft-card strong{font-size:12px;color:#355b4e}.draft-card p{font-size:11px;line-height:1.7;color:#82958d;margin:5px 0 0}button:focus-visible,a:focus-visible{outline:3px solid #9bd3bc;outline-offset:3px}@media(max-width:1100px){.fields{grid-template-columns:repeat(2,minmax(0,1fr))}}@media(max-width:900px){.create-layout{grid-template-columns:1fr}.create-aside{position:static;grid-template-columns:1fr 1fr}.aside-card h2 br{display:none}}@media(max-width:540px){.create-header{align-items:flex-start;flex-direction:column}.header-actions{width:100%}.header-actions :deep(.el-button){flex:1}.fields{grid-template-columns:1fr}.field-wide{grid-column:auto}.form-card{padding:20px}.create-aside{grid-template-columns:1fr}.create-header h1{font-size:26px}}@media(prefers-reduced-motion:reduce){.field input,.field textarea{transition:none}}

.create-page{max-width:none;padding-bottom:104px}.field input,.field textarea,.upload-button,.image-preview{scroll-margin-bottom:110px}.create-layout{grid-template-columns:minmax(0,1fr) minmax(300px,360px);gap:22px}.create-aside{position:static;display:grid;gap:14px}.artwork-card{padding:24px}.artwork-card .section-head{margin-bottom:16px}.upload-box{padding:22px 12px;transition:border-color .16s,background .16s,box-shadow .16s}.upload-box.is-dragging{border-color:#237e66;background:#eaf7f0;box-shadow:0 0 0 3px #cce9d9}.upload-box.is-disabled{opacity:.6}.artworks{grid-template-columns:repeat(2,minmax(0,1fr))}.create-header{margin-bottom:24px}.tracking-note{border:1px solid #dfeae4;background:#f5faf7;border-radius:10px;padding:18px;color:#345a4e}.tracking-note strong{font-size:13px}.tracking-note p,.draft-card p{font-size:13px;line-height:1.65;color:#526f63;margin:6px 0 0}.section-head p,.field small,.upload-box p{font-size:13px;color:#607b70}.guidance small{font-size:13px}.create-actions{position:fixed;z-index:20;bottom:0;right:0;left:var(--nav-width,220px);background:rgba(255,255,255,.97);border-top:1px solid #dfe9e4;box-shadow:0 -5px 22px rgba(24,60,48,.07);padding:12px 36px max(12px,env(safe-area-inset-bottom))}.actions-inner{flex-wrap:wrap;max-width:1480px;margin:auto;display:flex;align-items:center;justify-content:space-between;gap:16px}.actions-inner>span{font-size:13px;color:#627c70}.header-actions :deep(.el-button),.back-link{min-height:44px}.upload-button{min-height:44px}.header-actions :deep(.el-button:active),.back-link:active,.upload-button:active{transform:translateY(1px)}.field :deep(.el-date-editor){width:100%;height:42px}.field :deep(.el-input__wrapper){border-radius:7px;box-shadow:0 0 0 1px #d9e4df inset}.field :deep(.el-input__wrapper.is-focus){box-shadow:0 0 0 1px #2d816c inset,0 0 0 3px rgba(45,129,108,.13)}.field :deep(.el-input__inner){padding:0;height:auto;border:0;box-shadow:none}.field.has-error :deep(.el-input__wrapper){box-shadow:0 0 0 1px #cf685b inset}.image-preview:focus-visible,.remove-image:focus-visible{outline:3px solid #9bd3bc;outline-offset:2px}.remove-image{min-height:36px}.remove-image:hover{color:#7f3026}.artwork-card .section-head{align-items:center}@media(max-width:1100px){.create-layout{grid-template-columns:minmax(0,1fr) 300px}}@media(max-width:900px){.create-layout{grid-template-columns:1fr}.create-aside{grid-template-columns:1fr;position:static}.create-actions{left:0;padding:10px 16px max(10px,env(safe-area-inset-bottom))}}@media(max-width:540px){.create-actions .actions-inner>span{display:none}.create-actions .header-actions{width:100%}.create-actions .back-link{justify-content:center;flex:1}.create-actions .header-actions :deep(.el-button){flex:2}.create-page{padding-bottom:90px}.form-card{padding:20px}.artworks{grid-template-columns:repeat(2,minmax(0,1fr))}}@media(prefers-reduced-motion:reduce){.upload-box{transition:none}}
.remove-image{display:inline-grid;place-items:center;width:44px;height:44px;min-height:44px;border:1px solid #dce7e1;border-radius:9px;background:#fff;color:#607c70;transition:background .16s,border-color .16s,color .16s}.remove-image svg{width:19px;height:19px}.remove-image:hover:not(:disabled){background:#fff1ef;border-color:#eac4bd;color:#a54033}.remove-image:active:not(:disabled){background:#f9e1dc}.remove-image:disabled{opacity:.42;cursor:not-allowed}.remove-image:focus-visible{outline:3px solid #8bc9ae;outline-offset:2px}@media(prefers-reduced-motion:reduce){.remove-image{transition:none}}.preview-image{display:block;margin:auto;max-width:100%;max-height:calc(85dvh - 100px);width:auto;height:auto;object-fit:contain}.legacy-notice{padding:18px 20px;margin-bottom:16px;border:1px solid #ead8b0;border-radius:10px;background:#fffbf1;color:#684f25}.legacy-notice strong{font-size:14px}.legacy-notice p{font-size:13px;line-height:1.7;margin:7px 0 12px}.legacy-notice span{display:block;margin-top:5px;font-weight:600}.order-form-card{padding:22px 24px}.order-form-card .section-head{margin-bottom:16px}.order-form-card .section-head h2{margin:0}.order-form-card .fields{gap:14px 16px}.order-form-card .field{gap:6px}.order-form-card .field textarea{min-height:56px;padding:8px 12px}.order-instructions{grid-column:1 / -1}.order-instructions textarea{min-height:100px}@media(max-width:540px){.order-form-card{padding:18px}.order-form-card .fields{gap:14px}}
.recognition-card{padding:18px 24px}.recognition-heading{display:flex;align-items:center;justify-content:space-between;gap:16px}.recognition-heading h2{margin:0;font-size:16px;color:#173f34}.recognition-heading p,.recognition-note{margin:7px 0 0;color:#607b70;font-size:13px;line-height:1.6}.recognition-upload{position:relative;display:inline-flex;align-items:center;justify-content:center;min-height:40px;flex-shrink:0;padding:0 15px;border:1px solid #b8d5c7;border-radius:7px;background:#f3faf6;color:#175e4a;font-size:13px;font-weight:600;cursor:pointer;transition:background .16s,border-color .16s}.recognition-upload:hover{background:#e8f5ed;border-color:#82bba0}.recognition-upload:focus-within{outline:3px solid #b0d9c8}.recognition-upload.disabled{opacity:.5;cursor:not-allowed}.recognition-upload input{position:absolute;inset:0;width:100%;height:100%;opacity:0;cursor:pointer}.recognition-note{margin-top:10px}.recognition-card :deep(.el-alert){margin-top:12px}@media(max-width:600px){.recognition-card{padding:18px}.recognition-heading{align-items:flex-start;flex-direction:column}.recognition-upload{width:100%}}
.reorder-card{padding:20px 24px;border-color:#bfd9cc;background:#f5faf7}.reorder-card .section-head{margin-bottom:10px}.reorder-card h2{margin:0 0 4px}.reorder-card p{margin:0 0 6px;color:#365a4e;font-size:13px;line-height:1.7}.reorder-card p.reorder-error{color:#b03a2e;font-weight:600}.reorder-card a{color:#17624f;font-weight:600}.reorder-copy{display:flex;align-items:center;gap:8px;margin-top:14px;font-size:13px;font-weight:600;color:#1e4b3e;cursor:pointer}.reorder-copy input{width:16px;height:16px}.reorder-art-card .artworks{margin-top:10px}.reorder-art-card figure figcaption{overflow-wrap:anywhere}
.create-actions .actions-inner:has(.action-reason){row-gap:4px}
.field-control{min-width:0;display:flex;align-items:flex-start}
.field-control.has-dictionary{border:1px solid #d9e4df;border-radius:7px;background:#fff;transition:border-color .16s,box-shadow .16s}
.field-control.has-dictionary:hover{border-color:#a4beb3}
.field-control.has-dictionary:focus-within{border-color:#2d816c;box-shadow:0 0 0 3px rgba(45,129,108,.13)}
.field.has-error .field-control.has-dictionary{border-color:#cf685b}
.order-form-card .field .field-control.has-dictionary>input,
.order-form-card .field .field-control.has-dictionary>textarea{flex:1;width:0;min-width:0;box-sizing:border-box;border:0;background:transparent;box-shadow:none;border-radius:6px}
.field-control.has-dictionary>input{height:40px}
.field-control.has-dictionary:has(>input:disabled),.field-control.has-dictionary:has(>textarea:disabled){background:#f4f7f5;border-color:#d9e4df}
@media(prefers-reduced-motion:reduce){.field-control.has-dictionary{transition:none}}
.form-stack,.order-form-card { min-width:0 }
.form-stack { gap:12px }
.form-stack :deep(.photo-lookup) { margin-bottom:0 }
.create-header { margin-bottom:14px }
.order-form-card .section-head { align-items:center; justify-content:space-between; color:#607b70; font-size:12px }
.order-form-card .fields { gap:12px 14px }
.order-form-card .field { gap:5px }
.field select { width:100%; height:42px; border:1px solid #d9e4df; border-radius:7px; color:#243d36; background:#fff; padding:0 8px; font-size:13px }
.field select:focus-visible { outline:2px solid #14604a }
.order-form-card .order-remark { flex-direction:row; align-items:center; gap:12px; margin-top:10px }
.order-remark input { flex:1 }
.more-fields { display:flex; align-items:center; gap:6px 12px; flex-wrap:wrap; width:100%; margin-top:12px; padding:10px 0; border:0; border-block:1px solid #e1eae6; color:#14604a; background:transparent; font-size:14px; font-weight:600; min-height:44px; cursor:pointer; text-align:left }
.more-fields span { color:#507264; font-size:12px; font-weight:400 }
.more-fields::after { content:''; height:7px; width:7px; margin:0 6px 4px auto; border:solid currentColor; border-width:0 2px 2px 0; transform:rotate(45deg) }
.more-fields[aria-expanded=true]::after { transform:rotate(225deg); margin-block:4px 0 }
.extra-fields { padding-block:12px }
@media(max-width:1100px) {
  .serial-entry { grid-column:1/-1 }
}
@media(max-width:600px) {
  .create-page { padding-bottom:130px }
  .create-header,.order-form-card .section-head,.artwork-card .section-head { margin-bottom:10px }
  .tracking-note,.draft-card:not(:has(.draft-failed)) { display:none }
  .form-stack,.create-aside,.create-layout { gap:10px }
  .form-card,.order-form-card { padding:14px }
  .order-form-card .fields { gap:10px; grid-template-columns:repeat(2,minmax(0,1fr)) }
  .field :deep(.el-input__wrapper) { padding-inline:7px }
  .field input,.field select,.field :deep(.el-date-editor) { height:46px }
  .field-control.has-dictionary>input { height:44px }
  .field-control :deep(.dict-trigger) { margin-block:0 }
  .create-actions .actions-inner:has(.action-reason) { gap:6px }
  .create-actions .action-reason { width:100%; margin:0; text-align:center }
  .upload-box { padding:12px 9px; display:flex; align-items:center; justify-content:space-between; gap:8px }
  .upload-box .upload-icon,.upload-box:not(.is-disabled) > strong { display:none }
  .upload-box p { margin:0; font-size:12px; text-align:left }
  .upload-box .upload-button { flex-shrink:0; margin:0 }
}
@media(max-width:359px) {
  .order-form-card .fields { grid-template-columns:1fr }
}
</style>
