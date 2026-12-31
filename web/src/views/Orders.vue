<script setup>
import OrderIntakeReceipts from '../components/OrderIntakeReceipts.vue'
import PageBoundary from '../components/PageBoundary.vue'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import { Search, Filter } from '@element-plus/icons-vue'
import { ref,computed,onMounted,watch,onBeforeUnmount } from 'vue'
import '../styles/core-pages.css'
import { useMobile, useListDate } from '../use-mobile'
import { useRouter } from 'vue-router'
import { api,label } from '../api'
import { useSession } from '../session'
import { businessColumns } from '../order-model'
import OrderTable from '../components/OrderTable.vue'
import OrderStatusFilter from '../components/OrderStatusFilter.vue'
import OrderListStatus from '../components/OrderListStatus.vue'
import OrderCustomerFilter from '../components/OrderCustomerFilter.vue'
import { flowDisplayRows } from '../flow-display-status'
import OrderArtworkCell from '../components/OrderArtworkCell.vue'
import { isSupportedProgressImage } from '../progress-image-upload'
import { progressImageJournal } from '../progress-image-journal'
import { progressImagesEnabled,batchProgressEnabled } from '../feature-flags'
import BatchProgressDialog from '../components/BatchProgressDialog.vue'
import RecognitionComparison from '../components/RecognitionComparison.vue'
import RecognitionLoopDialog from '../components/RecognitionLoopDialog.vue'
const props=defineProps({board:Boolean}),router=useRouter(),session=useSession()
const mobile=useMobile()
const listDate=useListDate(mobile)
const moreFilters=ref(false)
const departments=ref([]),departmentError=ref(false)
const initialFilters = () => ({
  keyword: '', customerId: '', productName: '', businessOrderType: '', displayStatus: '',
  orderFrom: '', orderTo: '', dueFrom: '', dueTo: '', departmentId: ''
})
const listKey=ref(0)
const rows=ref([]),total=ref(0),page=ref(1),size=ref(props.board?30:10),busy=ref(false),error=ref(''),filters=ref(initialFilters()),sort=ref({sort:'serialNo',direction:'desc'})
const boardSearch=ref('')
const boardStatus = ref('')
const boardDates=ref({dateFrom:'',dateTo:''})
const orderDates=computed(()=>({dateFrom:filters.value.orderFrom,dateTo:filters.value.orderTo}))
function setOrderDates(range) {
  filters.value.orderFrom=range.dateFrom
  filters.value.orderTo=range.dateTo
  search()
}
function setBoardDates(range) {
  boardDates.value=range
  search()
}
function setStatus(value) {
  if (props.board) boardStatus.value = value
  else filters.value.displayStatus = value
  search()
}
function setCustomer(value) {
  filters.value.customerId = value
  page.value = 1
  load()
}
const extraCount=computed(()=>Object.entries(filters.value).filter(([key,value])=>!['keyword','displayStatus','orderFrom','orderTo'].includes(key) && value).length)
const columns=computed(()=>businessColumns.filter(([key])=>key!=='artworkCount'&&(!key.startsWith('finance.')||session.can('mes:order:finance:read'))))
const desktopColumns=computed(()=>{
  const priority=['quantity','requestDate','designNo','businessOrderType','orderDate']
  const rank=key=>priority.includes(key)?priority.indexOf(key):priority.length
  return [...columns.value].sort(([a],[b])=>rank(a)-rank(b))
})
watch(mobile,value=>{if(!value && extraCount.value)moreFilters.value=true})
const canReadArtwork=computed(()=>session.can('mes:order:artwork:read'))
const canUploadProgressImage=computed(()=>progressImagesEnabled&&!props.board&&session.can('mes:pro:workorder:list')&&session.can('mes:order:artwork:upload'))
const progressImageInput=ref(null),progressImageDialog=ref(false),progressImageBusy=ref(false),progressImageError=ref(''),progressImageResult=ref(null),progressImageFile=ref(null),photoPending=ref(null)
const photoJournal=progressImageJournal(session.user.userId,'global')
const photoHistory=ref([]),selectingReplacement=ref(false),replaceAcknowledged=ref(false)
const photoDraftFile=ref(null),photoPreview=ref(''),photoQualityHint=ref('')
const photoSearchScope=ref('RECENT'),photoElapsed=ref(0)
let photoTimer,photoStarted
function startPhotoTimer(){photoElapsed.value=0;photoStarted=Date.now();clearInterval(photoTimer);photoTimer=setInterval(()=>photoElapsed.value=Math.floor((Date.now()-photoStarted)/1000),1000)}
function stopPhotoTimer(){clearInterval(photoTimer);photoTimer=null}
const unknownPhotoHistory=computed(()=>photoHistory.value.filter(row=>row.state==='UNKNOWN'))
const comparisonChoice=ref(''),knowledgeConsent=ref(false),knowledgeReview=ref(null),knowledgeReviewBusy=ref(false)
const photoWait=computed(()=>progressImageBusy.value ? '正在处理照片请求，请等结果返回。'
  : knowledgeReviewBusy.value ? '正在复核工序，请等复核完成。' : '')
const photoReason=computed(()=>photoWait.value || (!photoPending.value ? ''
  : photoPending.value.localOnly ? '已暂存一张照片，请点“仅识别新照片（不报工）”完成识别，或在下方确认换图。'
  : '原照片结果待确认，请先点“查询原请求结果”，核对进度后再换图。'))
const selectedPhotoCandidate=computed(()=>{const candidates=photoComparisonItem.value.candidates,id=comparisonChoice.value||progressImageResult.value?.order?.workorderId;return id?candidates.find(c=>String(c.workorderId)===String(id)):candidates.length===1?candidates[0]:null})
watch([comparisonChoice,progressImageFile],()=>{knowledgeReview.value=null})
async function reviewPhotoStage(){
 const candidate=selectedPhotoCandidate.value,file=progressImageFile.value
 if(!candidate||!file||!knowledgeConsent.value||knowledgeReviewBusy.value)return
 knowledgeReviewBusy.value=true;progressImageError.value='';knowledgeReview.value=null
 try{
  const form=new FormData();form.append('file',file,file.name);form.append('externalProcessingConsent','true')
  if(candidate.referenceEvidenceId)form.append('referenceEvidenceId',String(candidate.referenceEvidenceId))
  else if(candidate.archiveReferenceId)form.append('archiveReferenceId',candidate.archiveReferenceId)
  else{const refs=(await api('/mes/orders/'+candidate.workorderId+'/progress-image/references')).data||[];if(refs.length!==1)throw new Error('此订单没有唯一可核对的索引黑白稿，请先到订单中人工核对。');form.append('archiveReferenceId',refs[0].assetId)}
  knowledgeReview.value=(await api('/mes/orders/'+candidate.workorderId+'/progress-image/knowledge-review',{method:'POST',body:form,timeoutMs:420000})).data
 }catch(e){progressImageError.value=e.message}finally{knowledgeReviewBusy.value=false}
}
const photoComparisonItem=computed(()=>{
  const result=progressImageResult.value||{},candidates=result.candidates?.length?result.candidates:result.order?[result.order]:[]
  return {candidates,choice:comparisonChoice.value||result.order?.workorderId||'',designNo:result.order?.designNo,working:progressImageBusy.value,receipt:result.progressApplied&&result.order?result.order:null}
})
watch(()=>photoDraftFile.value||progressImageFile.value,file=>{
  if(photoPreview.value)URL.revokeObjectURL(photoPreview.value)
  photoPreview.value=file?URL.createObjectURL(file):''
  photoQualityHint.value=''
})
function checkPhotoDimensions(event){
  const image=event.currentTarget
  if(image.getAttribute('src')!==photoPreview.value)return
  photoQualityHint.value=Math.min(image.naturalWidth,image.naturalHeight)<480
    ? '图片分辨率较低，建议靠近后重拍，保证纹路和编号清晰。'
    : ''
}
function warnUnreadablePhoto(event){
  if(event.currentTarget.getAttribute('src')===photoPreview.value){
    photoQualityHint.value='当前照片无法预览，建议重新选择能正常打开的原图。'
  }
}
onBeforeUnmount(()=>{stopPhotoTimer();if(photoPreview.value)URL.revokeObjectURL(photoPreview.value)})
const blackWhiteDialog=ref(false),mouldDialog=ref(false),canBatchProgress=computed(()=>batchProgressEnabled&&!props.board&&session.can('mes:pro:workorder:list')&&session.can('mes:order:artwork:upload')&&session.can('mes:order:artwork:read'))
const recognitionLoopDialog=ref(false),recognitionInitialPhoto=ref(null),canRecognitionLoop=computed(()=>!props.board&&session.can('mes:pro:workorder:list')&&session.can('mes:order:artwork:upload')&&session.can('mes:order:artwork:read'))
const disabledProgressTools=computed(()=>{
 if(props.board||!session.can('mes:pro:workorder:list')||!session.can('mes:order:artwork:upload'))return ''
 const names=[]
 if(!batchProgressEnabled&&session.can('mes:order:artwork:read'))names.push('批量报工')
 if(!progressImagesEnabled)names.push('进度图片识别')
 return names.length?'未启用'+names.join('和')+'，请在订单的生产进度中按工序办理。':''
})
let latest=0
let boardTimer
function refreshBoard() {
  if (props.board && !busy.value && !document.hidden) load()
}
onMounted(() => {
  if (!props.board) return
  window.addEventListener('focus', refreshBoard)
  boardTimer = setInterval(() => {
    if (rows.value.some(row => row.flowStatus === 'ON_HOLD')) refreshBoard()
  }, 60000)
})
onBeforeUnmount(() => {
  clearInterval(boardTimer)
  window.removeEventListener('focus', refreshBoard)
})
async function load() {
  const request = ++latest
  busy.value = true
  error.value = ''
  const criteria = props.board
    ? { search: boardSearch.value.trim(), displayStatus: boardStatus.value, ...boardDates.value }
    : { ...filters.value, keyword: filters.value.keyword.trim(), ...sort.value }
  try {
    const { data } = await api(props.board ? '/badge/flow/board' : '/mes/orders', {
      query: { ...criteria, pageNum: page.value, pageSize: size.value }
    })
    if (request !== latest) return
    total.value = data.total
    if (!props.board) {
      rows.value = data.rows
      return
    }
    await flowDisplayRows(data.rows, next => {
      if (request !== latest) return
      rows.value = next
      busy.value = false
    }, session.can('mes:pro:workorder:query','mes:pro:workorder:list'))
  } catch (e) {
    if (request !== latest) return
    error.value = e.message
    rows.value = []
    total.value = 0
  } finally {
    if (request === latest) busy.value = false
  }
}
const COMPLETED_STATES=['CLOSED','FINISHED','HISTORICAL_UNACTIVATED']
const isCompleted=row=>COMPLETED_STATES.includes(row.displayStatus||row.flowStatus||row.status)
const canReorder=row=>session.can('mes:pro:workorder:add')&&isCompleted(row)
function reorder(row){router.push({path:'/orders/new',query:{from:row.workorderId}})}
function search(){moreFilters.value=false;page.value=1;load()}
function resetList(){moreFilters.value=false;filters.value=initialFilters();page.value=1;size.value=10;sort.value={sort:'serialNo',direction:'desc'};listKey.value++;load()}
function changeSort({prop,order}){sort.value={sort:prop||'serialNo',direction:order==='ascending'?'asc':'desc'};search()}
async function refreshPhotoJournal(){photoPending.value=await photoJournal.read();photoHistory.value=await photoJournal.history()}
async function openProgressImage(){
  progressImageError.value=''
  progressImageResult.value=null
  replaceAcknowledged.value=false
  comparisonChoice.value=''
  try{
    await refreshPhotoJournal()
    const last=photoHistory.value.at(-1)
    if(photoPending.value)photoDraftFile.value=null
    progressImageFile.value=photoPending.value?.file||last?.file||null
    if(!photoPending.value)progressImageResult.value=last?.outcome||null
  }catch{progressImageError.value='无法恢复待确认照片，请检查浏览器存储。'}
  progressImageDialog.value=true
}
function openRecognitionLoop(photo=null){
  recognitionInitialPhoto.value=photo
  recognitionLoopDialog.value=true
}
function openPhotoRegionReview(){
  progressImageDialog.value=false
  openRecognitionLoop(photoPending.value ? null : photoDraftFile.value)
}
function chooseProgressImage(replacement=false){selectingReplacement.value=replacement||unknownPhotoHistory.value.length>0;progressImageInput.value?.click()}
async function selectProgressImage(event){
  const file=event.target.files?.[0];event.target.value='';if(!file)return
  const replacement=selectingReplacement.value;selectingReplacement.value=false
  if(!isSupportedProgressImage(file)){progressImageError.value='请选择10MB以内的 PNG/JPEG 图片';return}
  if(replacement){
    try{const record=await photoJournal.replace(file,photoPending.value);await refreshPhotoJournal();progressImageFile.value=record.file;progressImageResult.value=null;progressImageError.value='新照片仅已保存在本机，尚未上传识别或报工。原请求和原照片已保留，可在下方查询。';replaceAcknowledged.value=false}catch(e){progressImageError.value=e.message}
    return
  }
  photoDraftFile.value=file
  progressImageError.value=''
}
async function queryProgressReceipt(record){
  if(progressImageBusy.value)return
  progressImageBusy.value=true;progressImageError.value=''
  try{
    const data=(await api('/mes/orders/progress-image/operations/'+encodeURIComponent(record.operationId))).data
    if(data?.status==='SUCCESS'&&data.result&&typeof data.result.progressApplied==='boolean'){
      await photoJournal.confirm(record,data.result);progressImageFile.value=record.file;comparisonChoice.value='';progressImageResult.value=data.result;await refreshPhotoJournal();if(data.result.progressApplied)await load()
  }else progressImageError.value=(data?.message||'尚无可确认回执；不能据此认定原请求未生效，请核对订单进度。')+(record.localOnly?' 此照片仅请求识别，未提交报工操作。':'')
  }catch(e){progressImageError.value=e.code===404?'服务尚未提供此原请求的可查询回执。原照片与请求编号仍已保留，请人工核对生产进度；未重新提交报工。':e.message}
  finally{progressImageBusy.value=false}
}
async function sendProgressImage(file,scope='RECENT'){
  if(progressImageBusy.value||knowledgeReviewBusy.value)return
  if(!isSupportedProgressImage(file)){progressImageError.value='请选择10MB以内的 PNG/JPEG 图片';return}
  progressImageFile.value=file;photoSearchScope.value=scope;progressImageBusy.value=true;progressImageError.value='';progressImageResult.value=null;startPhotoTimer()
  knowledgeReview.value=null
  try{
    const before=await photoJournal.read()
    if(before&&!before.localOnly){progressImageError.value='原请求结果尚未确认，请查询原请求结果；没有重新提交可能报工的旧接口。';return}
    const record=await photoJournal.prepare(file,{localOnly:true,searchScope:scope});photoPending.value=record
    if(file===photoDraftFile.value)photoDraftFile.value=null
    const requestScope=record.searchScope||scope;photoSearchScope.value=requestScope
    await photoJournal.markSubmitted(record)
    const form=new FormData();form.append('operationId',record.operationId);form.append('file',record.file,record.file.name);form.append('searchScope',requestScope)
    comparisonChoice.value=''
    const result=(await api('/mes/orders/progress-image/preview',{method:'POST',body:form,timeoutMs:420000})).data
    if(result?.progressApplied!==false)throw new Error('纯识别接口尚未确认未报工；原请求已保留，请核对回执。')
    await photoJournal.confirm(record,result);await refreshPhotoJournal();progressImageResult.value=result
  }catch(e){progressImageError.value=e.code===404&&photoPending.value?.localOnly?'当前服务尚不支持仅识别新照片。照片和新请求编号已保留，没有调用旧报工接口。':e.message;await refreshPhotoJournal().catch(()=>{})}
  finally{progressImageBusy.value=false;stopPhotoTimer()}
}
const sortable=key=>['serialNo','orderDate','requestDate'].includes(key)
const display=(row,key)=>key.startsWith('finance.')?row.finance?.[key.slice(8)]:(row[key]??'—')
const mobileColumns=computed(()=>columns.value.filter(([key])=>![
  'businessOrderType','productName','packagingRequirements','designNo','quantity','orderDate','requestDate'
].includes(key)))
function mobileStatus(state){
  const detail=label(state)
  if(['ON_HOLD','ROUTE_HOLD','REWORK_HOLD'].includes(state))return {tone:'exception',text:'异常',detail}
  if(['ACTIVE','IN_PROGRESS'].includes(state))return {tone:'active',text:'生产中',detail}
  if(state==='SHIPPED')return {tone:'ended',text:label('SHIPPED'),detail}
  if(['CLOSED','FINISHED','DONE','COMPLETED'].includes(state))return {tone:'ended',text:'结束',detail}
  return {tone:'pending',text:detail,detail}
}
const mobileRows=computed(()=>rows.value.map(row=>({
  ...row,
  badge:mobileStatus(row.displayStatus||row.flowStatus||row.status),
  typeMark:['样品','大货'].includes(row.businessOrderType)?row.businessOrderType[0]:row.businessOrderType
})))
const canReadDepartments=session.can('mes:md:workshop:list','system:user:add','system:user:edit')
onMounted(()=>{if(props.board||session.can('mes:pro:workorder:list'))load();if(canReadDepartments)api('/mes/md/workshop/listAll').then(r=>{departments.value=r.data||[]}).catch(()=>{departmentError.value=true})})
watch(()=>props.board,()=>{size.value=props.board?30:10;page.value=1;load()})
</script>
<template><div v-if="board" class="management-page"><Teleport defer to="#management-header"><div class="management-heading"><h1>生产进度看板</h1><small v-if="busy" class="action-reason" role="status">正在读取生产进度，请稍候。</small><el-button :disabled="busy" @click="load">刷新看板</el-button></div></Teleport><div class="row"><p class="management-intro">统一查看订单当前工序、生产状态及全流程记录。点击流水号直接进入生产进度。</p><router-link v-if="router.hasRoute('production-routes')" :to="{name:'production-routes'}">路线待办与审批 ›</router-link></div><el-alert v-if="error" :title="error" type="error" :closable="false" class="error" /><form class="date-order-search" aria-label="看板查询" @submit.prevent="search">
  <el-input v-model="boardSearch" aria-label="按流水号或工单号查询" placeholder="流水号 / 工单号" maxlength="80" clearable @clear="search" />
  <DateRangeFilter :model-value="boardDates" label="开单日期" @update:model-value="setBoardDates" />
  <el-button type="primary" native-type="submit">查询</el-button>
</form>
<DateRangeSummary :model-value="boardDates" label="开单" @clear="setBoardDates({dateFrom:'',dateTo:''})" />
<div class="panel" v-loading="busy">
  <OrderTable :rows="rows" show-gallery>
    <template #statusFilter>
      <span v-if="mobile" class="core-caption">共 {{ total }} 条</span>
      <OrderStatusFilter :model-value="boardStatus" title="状态" @update:model-value="setStatus" />
    </template>
  </OrderTable>
</div>
<el-pagination v-model:current-page="page" v-model:page-size="size" :page-sizes="[20,30,50,100]" :total="total" layout="total, sizes, prev, pager, next" @current-change="load" @size-change="search" /><PageBoundary :loading="busy" :failed="!!error" :page="page" :size="size" :total="total" /></div><div v-else class="core-page orders-page">
<el-alert v-if="error" :title="error" type="error" :closable="false" class="error" />
<div v-if="board" class="core-card" v-loading="busy"><OrderTable :rows="rows" /></div>
<template v-else-if="session.can('mes:pro:workorder:list')">
<section class="core-card order-search">
<form class="order-filters" @submit.prevent="search">
  <div class="date-order-search">
  <el-input v-model="filters.keyword" aria-label="搜索流水号或 PO" placeholder="搜索流水号或 PO" clearable @clear="search">
    <template #prefix><Search width="19" height="19" aria-hidden="true" /></template>
  </el-input>
  <DateRangeFilter :model-value="orderDates" label="开单日期" @update:model-value="setOrderDates" />
  <el-button type="primary" native-type="submit">查询</el-button>
  </div>
  <div class="order-filter-actions">
  <OrderStatusFilter v-if="mobile" :model-value="filters.displayStatus" @update:model-value="setStatus" />
  <el-button :aria-expanded="moreFilters" aria-controls="order-advanced" @click="moreFilters=!moreFilters">
    <Filter width="17" height="17" aria-hidden="true" />
    {{ moreFilters?'收起':'筛选' }}{{ extraCount || '' }}
  </el-button>
  <el-button v-if="!mobile" @click="resetList">刷新</el-button>
  <OrderIntakeReceipts />
  </div>
  <DateRangeSummary :model-value="orderDates" label="开单" @clear="setOrderDates({dateFrom:'',dateTo:''})" />
<div id="order-advanced" v-show="moreFilters">
<OrderCustomerFilter v-if="moreFilters" :model-value="filters.customerId" @update:model-value="setCustomer" />
<el-input v-for="[key,title] in [['productName','产品'],['businessOrderType','类型']]" :key="key" v-model="filters[key]" :aria-label="title" :placeholder="title" clearable />
<el-select v-if="canReadDepartments" v-model="filters.departmentId" :placeholder="departmentError?'部门选项暂不可用':'全部生产部门'" aria-label="当前生产部门" clearable :disabled="departmentError"><el-option v-for="department in departments" :key="department.workshopId" :value="String(department.workshopId)" :label="department.workshopName" /></el-select>
<small v-if="canReadDepartments && departmentError" class="action-reason" role="status">生产部门列表加载失败，请重新加载网页后再筛选。也可用流水号查询。</small>
<label v-for="[key,title] in [['dueFrom','交期起始'],['dueTo','交期截止']]" :key="key">{{ title }}<input v-model="filters[key]" type="date" :aria-label="title"></label><div class="core-actions filter-actions"><el-button type="primary" native-type="submit">{{mobile?'应用筛选':'搜索全部订单'}}</el-button><el-button v-if="mobile" native-type="button" @click="resetList">重置</el-button></div>
</div></form></section>
<small v-if="busy" class="action-reason" role="status">正在读取订单列表，请等待查询完成。</small>
<small v-else-if="disabledProgressTools" class="action-reason" role="status">{{ disabledProgressTools }}</small>
<section :key="listKey" class="core-card order-grid" v-loading="busy"><div class="list-heading"><div><h2>订单列表 <small v-if="!mobile">共 {{ total }} 条</small></h2></div><div class="list-heading-actions"><el-button v-if="canBatchProgress" @click="blackWhiteDialog=true" aria-label="黑白稿批量报工">{{mobile?'黑白稿报工':'黑白稿批量报工'}}</el-button><el-button v-if="canBatchProgress" @click="mouldDialog=true" aria-label="模具照片报工">{{mobile?'模具报工':'模具照片报工'}}</el-button><el-button v-if="canUploadProgressImage" :disabled="progressImageBusy" @click="openProgressImage" aria-label="上传图片并识别">{{mobile?'图片识别':'上传图片并识别'}}</el-button><el-button v-if="canRecognitionLoop" @click="openRecognitionLoop()" aria-label="资料识别与人工审核">{{mobile?'人工审核':'资料识别与人工审核'}}</el-button></div></div><small v-if="canUploadProgressImage && progressImageBusy && !progressImageDialog" class="action-reason" role="status">{{ photoWait }}</small>
<div v-if="mobile" class="order-stack">
  <div class="mobile-sort">
    <span class="core-caption">共 {{total}} 条</span>
    <label>
      <select aria-label="排序字段" v-model="sort.sort" @change="search">
        <option value="serialNo">流水号</option><option value="orderDate">下单日期</option><option value="requestDate">交期</option>
      </select>
    </label>
    <button @click="sort.direction=sort.direction==='asc'?'desc':'asc';search()">{{sort.direction==='asc'?'升序 ↑':'降序 ↓'}}</button>
    <button @click="resetList">重置</button>
  </div>
  <p v-if="!busy && !error && !rows.length" class="empty-note">未找到订单，请核对流水号、PO 或筛选条件。</p>
  <article v-for="row in mobileRows" :key="row.workorderId" class="order-line">
    <div class="order-main">
      <OrderArtworkCell v-if="canReadArtwork && row.artworkCount" :key="row.artworkCount" :order-id="row.workorderId" :serial-no="row.serialNo || row.orderNo" :orders="rows"
        :count="row.artworkCount" compact />
      <router-link :to="'/orders/'+row.workorderId">
        <div class="identity">
          <strong>{{row.serialNo || row.orderNo || '旧订单'}}</strong>
          <span v-if="row.typeMark" class="order-type" :aria-label="row.businessOrderType">{{row.typeMark}}</span>
          <OrderListStatus :due-in-days="row.dueInDays" overdue-class="order-state">
            <span class="order-state" :class="row.badge.tone" :title="row.badge.detail">{{row.badge.text}}</span>
          </OrderListStatus>
        </div>
        <div class="order-spec">
          <span v-if="row.designNo && (row.serialNo || row.designNo!==row.orderNo)">{{row.designNo}}</span>
          <b v-if="row.quantity!=null">{{row.quantity}} 件</b>
        </div>
        <div class="order-dates">
          <span>下单 {{listDate(row.orderDate)||'—'}}</span>
          <span>交期 {{listDate(row.requestDate)||'—'}}</span>
        </div>
      </router-link>
    </div>
    <button v-if="canReorder(row)" class="renew" @click="reorder(row)">续订</button>
    <details>
      <summary>更多</summary>
      <dl>
        <dt>生产状态</dt><dd><OrderListStatus :due-in-days="row.dueInDays">{{row.badge.detail}}</OrderListStatus></dd>
        <template v-for="[key,title] in mobileColumns" :key="key">
          <template v-if="display(row,key)!=null && display(row,key)!=='—' && display(row,key)!==''">
            <dt>{{title}}</dt><dd>{{display(row,key)}}</dd>
          </template>
        </template>
      </dl>
    </details>
  </article>
</div>
<div v-else class="core-scroll"><el-table :data="rows" row-key="workorderId" style="width:100%" :default-sort="{prop:sort.sort,order:sort.direction==='asc'?'ascending':'descending'}"  @sort-change="changeSort" @row-click="row=>router.push('/orders/'+row.workorderId)" class="spreadsheet-orders">
<el-table-column prop="serialNo" label="流水号" :width="canReadArtwork?240:166" fixed sortable="custom" :sort-orders="['ascending','descending']">
  <template #default="{row}">
    <div class="order-serial-artwork">
      <div class="order-serial">
        <strong v-if="row.productName" :title="row.productName">{{ row.productName }}</strong>
        <router-link class="core-status" :to="'/orders/'+row.workorderId">{{ row.serialNo||(row.historicalImport?'历史订单':'旧订单') }}</router-link>
        <small v-if="!row.serialNo" class="muted">{{ row.orderNo }}</small>
      </div>
      <OrderArtworkCell v-if="canReadArtwork" :key="row.workorderId+':'+row.artworkCount" :order-id="row.workorderId" :serial-no="row.serialNo || row.orderNo" :orders="rows" :count="row.artworkCount" />
      <span v-else-if="row.artworkCount!=null" class="muted">共 {{ row.artworkCount }} 张</span>
    </div>
  </template>
</el-table-column>
<el-table-column label="生产状态" width="125" fixed>
  <template #header>
    <OrderStatusFilter :model-value="filters.displayStatus" @update:model-value="setStatus" />
  </template>
  <template #default="{row}">
    <OrderListStatus :due-in-days="row.dueInDays" overdue-class="core-status">
      <span class="core-status" :class="mobileStatus(row.displayStatus||row.flowStatus||row.status).tone">{{ label(row.displayStatus||row.flowStatus||row.status) }}</span>
    </OrderListStatus>
  </template>
</el-table-column>
<el-table-column v-for="[key,title] in desktopColumns" :key="key" :prop="key" :label="title" :width="['remark','progressDetail'].includes(key)?220:key==='quantity'?104:142" :sortable="sortable(key)?'custom':false" :sort-orders="['orderDate','requestDate'].includes(key)?['ascending','descending']:undefined" show-overflow-tooltip><template #default="{row}"><b v-if="key==='quantity' && row.quantity!=null">{{ row.quantity }} 件</b><span v-else>{{ display(row,key) }}</span></template></el-table-column>
<el-table-column label="操作" width="86" fixed="right"><template #default="{row}"><el-button v-if="canReorder(row)" link type="primary" @click.stop="reorder(row)">续订</el-button><router-link v-else class="open-order" :to="'/orders/'+row.workorderId" @click.stop>详情 <span aria-hidden="true">›</span></router-link></template></el-table-column></el-table></div>
<p v-if="!mobile" class="core-caption">横向滚动查看全部业务字段。金额按录入值显示；旧订单保留原编号。</p><div class="pagination-scroll"><el-pagination v-model:current-page="page" :page-size="size" :total="total" layout="total, prev, pager, next" @current-change="load" /></div><PageBoundary :loading="busy" :failed="!!error" :page="page" :size="size" :total="total" /></section></template>
<div v-if="board" class="pagination-scroll"><el-pagination v-model:current-page="page" v-model:page-size="size" :page-sizes="[20,30,50,100]" :total="total" layout="total, sizes, prev, pager, next" @current-change="load" @size-change="search" /><PageBoundary :loading="busy" :failed="!!error" :page="page" :size="size" :total="total" /></div><BatchProgressDialog v-if="canBatchProgress" v-model="blackWhiteDialog" kind="BLACK_WHITE" @updated="load"/><BatchProgressDialog v-if="canBatchProgress" v-model="mouldDialog" kind="MOULD" @updated="load"/><RecognitionLoopDialog v-if="canRecognitionLoop" v-model="recognitionLoopDialog" :user-id="session.user.userId" :initial-photo="recognitionInitialPhoto"/>
<el-dialog v-if="canUploadProgressImage" v-model="progressImageDialog" title="上传图片并识别" width="min(960px,96%)">
<input ref="progressImageInput" type="file" accept="image/png,image/jpeg" aria-label="模具照片原图" hidden @change="selectProgressImage">
<p class="core-caption">每张照片正拍一件模具的一面，让完整图案占据画面。用柔和侧光减少反光，铭牌或图号可另外拍清晰特写。</p>
<div class="photo-actions">
 <el-button :type="photoDraftFile ? 'default' : 'primary'" :disabled="progressImageBusy||knowledgeReviewBusy||!!photoPending" @click="chooseProgressImage(false)">{{ photoDraftFile ? '重新选择照片' : '选择模具照片' }}</el-button>
 <el-button v-if="canRecognitionLoop" :disabled="progressImageBusy||knowledgeReviewBusy" @click="openPhotoRegionReview">多件同框？前往框选识别</el-button>
</div>
<small v-if="photoReason" class="action-reason" role="status">{{ photoReason }}</small>
<figure v-if="photoDraftFile" class="photo-draft">
 <figcaption>{{ photoDraftFile.name }} · 待确认上传</figcaption>
 <img v-if="photoPreview" :src="photoPreview" alt="待上传的模具原图" class="pending-photo-preview" @load="checkPhotoDimensions" @error="warnUnreadablePhoto">
 <p v-if="photoQualityHint" class="core-caption" role="status">{{ photoQualityHint }}</p>
 <div class="photo-actions">
  <el-button type="primary" :loading="progressImageBusy" :disabled="knowledgeReviewBusy||!!photoPending" @click="sendProgressImage(photoDraftFile)">开始识别</el-button>
  <el-button :disabled="progressImageBusy" @click="photoDraftFile=null">取消选择</el-button>
 </div>
</figure>
<p class="core-caption">此入口仅识别并对照黑白稿，生产状态由订单流程处理。</p>
<div v-if="progressImageBusy" class="photo-search-progress" role="status" aria-live="polite"><div>{{ photoSearchScope==='ALL'?'正在搜索全部图稿':'正在搜索最近十天图稿' }} · 已等待 {{ photoElapsed }} 秒</div><div class="photo-progress-track" role="progressbar" aria-label="图片匹配进行中"><span></span></div></div>
<div v-if="photoPending" class="progress-image-message">
 <p v-if="!photoPending.localOnly">原照片的处理结果尚未确认，旧请求可能已更新订单。重新选图不会撤销原请求；原照片和请求编号会保留。</p>
 <p v-else>新照片使用独立请求编号，仅用于识别。旧照片、未知结果和已有回执均保留，不会因换图被作废。</p>
 <el-button v-if="!photoPending.localOnly" :loading="progressImageBusy" @click="queryProgressReceipt(photoPending)">查询原请求结果</el-button>
 <el-button v-else type="primary" :loading="progressImageBusy" @click="sendProgressImage(photoPending.file)">仅识别新照片（不报工）</el-button>
 <label class="photo-replace-ack"><input v-model="replaceAcknowledged" type="checkbox" :disabled="progressImageBusy">我知道换图不会撤销旧请求，旧请求可能已经生效</label>
 <el-button :disabled="progressImageBusy||!replaceAcknowledged" @click="chooseProgressImage(true)">重新上传图片</el-button>
 <small v-if="!progressImageBusy && !replaceAcknowledged" class="action-reason">请先核对旧请求的结果，确认了解换图的影响后勾选上方复选框。</small>
</div>
<el-alert v-if="progressImageError" :title="progressImageError" type="warning" :closable="false" class="progress-image-message"/>
<template v-if="progressImageResult&&!photoDraftFile">
 <el-alert :title="progressImageResult.progressApplied?'原请求回执确认生产状态曾更新，请核对当前进度':(progressImageResult.progressApplyReason||'识别完成，未修改生产状态')" :type="progressImageResult.progressApplied?'success':'info'" :closable="false"/>
 <p v-if="progressImageResult.searchScope==='RECENT'" class="core-caption">近期范围按文件修改时间计算；压缩包内图片按压缩包修改时间计算。结果仅供核对。</p>
 <div v-if="progressImageResult.searchScope==='RECENT'&&!progressImageResult.indexUnavailable&&progressImageFile" class="progress-image-message">
  <p>{{ photoComparisonItem.candidates.length ? '如果近期候选与照片不符，可以扩大搜索范围。' : '近十天没有找到可核对的候选，可以扩大搜索范围。' }}</p>
  <el-button :disabled="progressImageBusy||knowledgeReviewBusy||!!photoPending" @click="sendProgressImage(progressImageFile,'ALL')">搜索全部图稿</el-button>
  <small v-if="photoReason" class="action-reason">{{ photoReason }}</small>
 </div>
 <RecognitionComparison :upload="{originalFilename:progressImageFile?.name||'原照片',sourceKind:'MOULD_PHOTO'}" :item="photoComparisonItem" :source-url="photoPreview" :active="progressImageDialog" @select="comparisonChoice=$event"/>
 <div v-if="selectedPhotoCandidate" class="progress-image-message"><label class="photo-replace-ack"><input v-model="knowledgeConsent" type="checkbox" :disabled="knowledgeReviewBusy">我同意将选中的照片、订单对照图和相关工艺资料片段发送至识别服务，用于工序判断及必要时的知识辅助复核。</label><el-button :disabled="!knowledgeConsent||!progressImageFile" :loading="knowledgeReviewBusy" @click="reviewPhotoStage">识别工序并在不确定时复核</el-button>
<small v-if="!knowledgeConsent || !progressImageFile || knowledgeReviewBusy" class="action-reason" role="status">
 {{ knowledgeReviewBusy ? photoWait : !progressImageFile ? '请先选择要复核的照片。' : '复核需要发送照片和工艺资料。获得授权后请勾选同意，或改为人工核对。' }}
</small><p class="core-caption">只提供判断建议，不能证明工序完成；不会自动更新进度。</p><div v-if="knowledgeReview"><p>初次判断：{{ knowledgeReview.initialRecognition?.stageName||'未确定工序' }} · {{ knowledgeReview.initialRecognition?.reason||'请核对图片' }}</p><p v-if="knowledgeReview.knowledgeSuggestion">知识复核建议：{{ knowledgeReview.knowledgeSuggestion.stageName||'仍无法确定工序' }} · {{ knowledgeReview.knowledgeSuggestion.reason }}</p><p v-if="knowledgeReview.knowledgeReviewStatus==='UNAVAILABLE'||knowledgeReview.knowledgeReviewStatus==='FAILED'">知识资料未能用于复核，请人工核对。</p><details v-if="knowledgeReview.knowledgeSources?.length"><summary>查看参考资料来源</summary><p v-for="(source,index) in knowledgeReview.knowledgeSources" :key="index">{{ source.source }} · {{ source.location }}：{{ source.excerpt }}</p></details></div></div>
 <div v-if="progressImageResult.order" class="progress-image-result"><strong>流水号 {{ progressImageResult.order.serialNo||progressImageResult.order.orderNo }}</strong><span v-if="progressImageResult.order.designNo">单号 {{ progressImageResult.order.designNo }}</span><span>{{ progressImageResult.stageName||'未确定工序' }}</span><router-link :to="'/orders/'+progressImageResult.order.workorderId+'?tab=progress'" target="_blank" rel="noopener">打开订单进度核对</router-link></div>
</template>
<template v-else-if="!photoDraftFile&&photoPreview">
 <img :src="photoPreview" alt="当前选择的模具照片，尚无识别结果" class="pending-photo-preview" @load="checkPhotoDimensions" @error="warnUnreadablePhoto">
 <p v-if="photoQualityHint&&photoPending?.localOnly&&!progressImageBusy" class="core-caption" role="status">{{ photoQualityHint }}</p>
</template>
<details v-if="photoHistory.length" class="photo-request-history"><summary>已保存的照片与请求记录（{{ photoHistory.length }}）</summary><p class="core-caption">未知不等于未执行。查询仅读取回执，不会重新识别或再次报工。</p><article v-for="record in photoHistory" :key="record.operationId"><strong>{{ record.file?.name||'原照片' }}</strong><span>{{ record.state==='CONFIRMED'?'结果已保存':record.state==='LOCAL_ONLY'?'仅在本机暂存，尚未提交':record.localOnly?'识别响应待确认，未提交报工请求':'原报工结果待确认，可能已经生效' }}</span><code>{{ record.operationId }}</code><el-button v-if="record.state==='UNKNOWN'" size="small" :disabled="progressImageBusy" @click="queryProgressReceipt(record)">查询此请求结果</el-button>
<small v-if="record.state==='UNKNOWN' && progressImageBusy" class="action-reason">{{ photoWait }}</small><p v-if="record.outcome">{{ record.outcome.progressApplied?'原回执记录过生产更新，需核对当前状态':'已返回识别结果；未自动更新生产状态' }}</p></article></details>
</el-dialog></div></template>
<style scoped>
.order-serial-artwork{display:flex;align-items:center;gap:8px}
.order-serial{flex:0 0 74px;min-width:0}
.order-serial a,.order-serial-artwork :deep(.art-cell button span){white-space:nowrap}
.order-serial small{display:block;overflow-wrap:anywhere}
.photo-actions{display:flex;flex-wrap:wrap;gap:8px;margin:10px 0}
.photo-actions :deep(.el-button+.el-button){margin-left:0}
.photo-draft{margin:12px 0;padding:12px;border:1px solid #d9e4df;border-radius:7px}
.photo-draft figcaption{overflow-wrap:anywhere}
</style>
<style scoped>.photo-search-progress{margin:12px 0;padding:10px 12px;border-radius:7px;background:#edf6f1;color:#285c47;font-size:13px}.photo-progress-track{height:7px;margin-top:8px;overflow:hidden;border-radius:5px;background:#d6e9de}.photo-progress-track span{display:block;width:35%;height:100%;background:#3b8b65;animation:photo-search-motion 1.5s ease-in-out infinite}@keyframes photo-search-motion{from{transform:translateX(-100%)}to{transform:translateX(300%)}}@media(prefers-reduced-motion:reduce){.photo-progress-track span{animation:none;width:100%}}.order-filters{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}.order-filters label{font-size:12px;color:#607b70;display:flex;gap:5px;flex-direction:column}.order-filters input[type=date]{border:1px solid #d9e4df;border-radius:7px;padding:9px;color:#203c34;min-width:0;height:40px}.filter-actions{align-self:end;grid-column:span 2}.spreadsheet-orders :deep(.el-table__row){cursor:pointer}.list-heading{display:flex;justify-content:space-between;align-items:start;gap:12px;margin-bottom:16px}.list-heading h2{margin-bottom:4px}.list-heading p{margin:0}.list-heading-actions{display:flex;align-items:center;gap:12px}.progress-image-message{margin-top:12px}.progress-image-result{display:flex;flex-wrap:wrap;gap:14px;margin-top:14px;color:#38594c}.progress-image-candidates{margin-top:14px}.progress-image-candidates p{margin:0 0 8px}.pagination-scroll{max-width:100%;overflow-x:auto;padding-top:10px}.pagination-scroll :deep(.el-pagination){width:max-content;min-width:0}@media(max-width:850px){.order-filters{grid-template-columns:repeat(2,minmax(0,1fr))}}@media(max-width:540px){.order-filters{grid-template-columns:1fr}.filter-actions{grid-column:auto}.filter-actions .el-button{flex:1}.list-heading-actions{align-items:flex-end;flex-direction:column;gap:6px}}.pending-photo-preview{display:block;max-width:100%;max-height:320px;object-fit:contain;margin:14px auto}.photo-request-history{margin-top:18px}.photo-request-history article{border-top:1px solid #dce6e0;padding:12px 0;display:flex;gap:8px;flex-wrap:wrap;align-items:center}.photo-request-history code{font-size:12px;overflow-wrap:anywhere}.progress-image-message .el-checkbox{display:block;white-space:normal;height:auto;margin:12px 0}.photo-request-history p{width:100%;margin:4px 0;font-size:12px}.photo-replace-ack{display:flex;align-items:flex-start;gap:8px;margin:12px 0;font-size:13px}.photo-replace-ack input{margin-top:3px;flex-shrink:0}</style>

<style scoped>
.orders-page .list-heading-actions { flex-wrap:wrap; justify-content:flex-end; gap:6px }
.list-heading-actions .el-button + .el-button { margin:0 }
.orders-page .list-heading h2 { white-space:nowrap }
@media(min-width:901px) {
  .orders-page .order-filters { grid-template-columns:repeat(auto-fit,minmax(146px,1fr)); gap:8px; align-items:end }
  .order-filters label input[type=date] { height:34px }
  .orders-page .filter-actions .el-button { min-height:34px }
}
@media(max-width:900px) {
  .orders-page .order-filters { grid-template-columns:minmax(0,1fr) auto auto; gap:6px }
  .orders-page .order-filters > :nth-child(n+4) { grid-column:1/-1 }
  .order-filters :deep(.el-button),.order-filters :deep(.el-input__wrapper),.order-filters :deep(.el-select__wrapper) { min-height:42px; margin:0 }
  .order-filters :deep(.el-button) { padding-inline:10px }
  .orders-page .list-heading { display:block; margin:0 }
  .orders-page .list-heading h2,.orders-page .list-heading p { display:none }
  .orders-page .list-heading-actions { flex-direction:row; gap:4px }
  .list-heading-actions .el-button { flex:1 0 auto; padding:0 3px; min-height:40px; font-size:13px }
  .order-stack { font-size:14px; overflow-wrap:anywhere }
  .mobile-sort,.mobile-sort label { display:flex; flex-wrap:wrap; align-items:center; gap:6px }
  .mobile-sort { margin-block:6px }
  .mobile-sort button:last-child { margin-left:auto }
  .order-stack :is(button,select,summary) { color:var(--mes-green); border:0; background:transparent; font:inherit; padding:0 4px; min-height:40px }
  .order-stack select { max-width:104px; border:1px solid var(--mes-line); border-radius:5px }
  .order-line { position:relative; border-top:1px solid var(--mes-line); padding:8px 0 }
  .order-main { display:flex; align-items:center; gap:9px; margin-right:46px; min-height:64px }
  .order-main a { flex:1; min-width:0; color:#173b35; font-variant-numeric:tabular-nums; line-height:1.4 }
  .identity,.order-spec,.order-dates { display:flex; align-items:center; flex-wrap:wrap; gap:2px 6px }
  .identity strong { font-size:18px; line-height:24px }
  .order-type,.order-state { font-size:12px; font-weight:600; padding:1px 5px; border-radius:4px }
  .order-type { background:#edf2fa; color:#335674 }
  .order-state.active { background:#dcf6ea; color:#006345 }
  .order-state.exception { background:#ffebe9; color:#b42318 }
  .order-state.ended { background:#eceef0; color:#535c65 }
  .order-state.pending { padding-inline:0; font-weight:400 }
  .order-spec,.order-dates { font-size:13px; color:#4f6662; column-gap:12px }
  .order-spec:not(:empty) { margin:2px 0 }
  .order-spec b,.order-dates span:last-child { color:#163d37; font-weight:600 }
  .order-dates span { white-space:nowrap }
  .order-line details { font-size:13px }
  .order-line summary,.order-line .renew { position:absolute; right:0; width:44px; display:flex; align-items:center; justify-content:center; padding:0; cursor:pointer }
  .order-line summary { top:18px; min-height:44px; gap:5px }
  .order-line summary::-webkit-details-marker { display:none }
  .order-line summary::after { content:''; width:6px; height:6px; border:solid currentColor; border-width:0 1.5px 1.5px 0; transform:translateY(-2px) rotate(45deg) }
  .order-line details[open] summary::after { transform:translateY(2px) rotate(225deg) }
  .order-line .renew { top:0; font-size:13px; font-weight:600 }
  .order-line .renew + details summary { top:40px; min-height:40px }
  .order-line dl { display:grid; grid-template-columns:6em minmax(0,1fr); margin:8px 0 0; gap:6px; background:#f4f8f7; padding:8px }
  .order-line dt { color:#546d68 }
  .order-line dd { margin:0 }
}
</style>

<style scoped>
.date-order-search{display:grid;grid-template-columns:minmax(0,1fr) auto auto;align-items:center;gap:8px;min-width:0}
.date-order-search :deep(.el-input__wrapper), .date-order-search > .el-button{min-height:44px}
.order-filters > .date-order-search{grid-column:span 2}
.order-filter-actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
.order-filter-actions > .el-button{margin:0}
@media(max-width:900px) {
  .order-filters > .date-order-search,.order-filters > .order-filter-actions {grid-column:1/-1}
  .order-filter-actions {justify-content:space-between}
  .order-filter-actions :deep(.order-status-filter svg) {margin-right:0}
}
@media(max-width:540px) {
  #order-advanced > .order-customer-filter,#order-advanced > .el-select {grid-column:1/-1}
}
@media(max-width:350px) {
  .date-order-search :deep(.el-input__prefix) {display:none}
}
</style>
