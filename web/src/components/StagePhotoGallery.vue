<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {api,label} from '../api'
import {useImagePreview} from '../image-preview'
import {useSession} from '../session'
import {progressImageJournal} from '../progress-image-journal'
import {isSupportedProgressImage} from '../progress-image-upload'
import {latestStagePhoto,mouldPhotoLabel,mouldStagePhotos,stagePhotoContentPath,stagePhotosInCurrentRound} from '../stage-photo-model'
import PhotoCropDialog from './PhotoCropDialog.vue'

const props=defineProps({readonly:Boolean,orderId:[Number,String],currentStageId:[Number,String],stages:{type:Array,default:()=>[]},photos:{type:Array,default:()=>[]},version:[Number,String],active:{type:Boolean,default:true},compact:Boolean,loading:Boolean,error:String})
const emit=defineEmits(['uploaded','refresh'])
const session=useSession(),images=ref({}),imageErrors=ref({}),zoom=ref(null),uploadOpen=ref(false),selectedStage=ref(null),selectedFile=ref(null),pending=ref(null),uploading=ref(false),uploadError=ref('')
const albumInput=ref(null),cameraInput=ref(null),cropFile=ref(null),recoveringUpload=ref(false)
const canUpload=computed(()=>!props.readonly&&session.can('mes:order:artwork:upload'))
const canSelectFile=computed(()=>!uploading.value&&!recoveringUpload.value&&!pending.value)
const detailedStages = new Set(['FORGEFLOW-N002','FORGEFLOW-N005','FORGEFLOW-N014','FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017','FORGEFLOW-N023'])
const isCoatingProof = photo => photo.coatingProof === true || photo.kind === 'COATING_PROOF'

function previousCoatingProofs(stage) {
  if (props.compact) return []
  const rounds = new Map()
  return props.photos.filter(photo => {
    const attempt = Number(photo.attemptNo)
    return isCoatingProof(photo) && String(photo.stageId) === String(stage.stageId)
      && Number.isSafeInteger(attempt) && attempt > 0 && attempt < Number(stage.attemptNo)
  }).sort((a,b) => Number(b.attemptNo) - Number(a.attemptNo)).map(photo => {
    const attempt = Number(photo.attemptNo)
    const index = (rounds.get(attempt) || 0) + 1
    rounds.set(attempt, index)
    return { photo, label:'第 ' + attempt + ' 轮镀层放行凭证' + (index > 1 ? ' ' + index : ''), historical:true }
  })
}

const cards = computed(() => props.stages.filter(stage => stage.workshopCodeSnapshot !== 'FORGEFLOW-N018')
  .sort((a,b) => a.seqNo-b.seqNo).map(stage => {
  const current = stagePhotosInCurrentRound(stage, props.photos)
  const key = stage.stageId + ':' + stage.attemptNo
  if (stage.workshopCodeSnapshot === 'FORGEFLOW-N005') {
    return { stage, grouped:true, entries:current.map((photo,index) => ({ photo, label:'品检照片 ' + (index + 1) })), key }
  }
  if (['FORGEFLOW-N008','FORGEFLOW-N009'].includes(stage.workshopCodeSnapshot)) {
    const proofPhotos = current.filter(isCoatingProof)
    const previous = previousCoatingProofs(stage)
    if (proofPhotos.length || previous.length) {
      const entries = proofPhotos.map((photo,index) => ({ photo, label:'镀层放行凭证 ' + (index + 1) }))
      const latest = latestStagePhoto(stage, current.filter(photo => !isCoatingProof(photo)))
      if (latest) entries.push({ photo:latest, label:'' })
      return { stage, grouped:true, entries:[...entries, ...previous], key }
    }
  }
  const grouped = stage.workshopCodeSnapshot === 'FORGEFLOW-N002'
    || current.some(photo => mouldPhotoLabel(photo.slot))
  const latest = grouped ? null : latestStagePhoto(stage, props.photos)
  const entries = grouped ? mouldStagePhotos(stage, props.photos) : latest ? [{ photo:latest, label:'' }] : []
  return { stage, grouped, entries, key }
}))
const imageKey = (key, photo) => key + ':' + photo.contentUrl
const zoomTitle = (stage, slot, historical) => historical ? slot : (slot || stage.workshopNameSnapshot) + ' · 第' + stage.attemptNo + '轮'
let generation=0
const { url:zoomUrl, error:zoomError, loading:zoomLoading, downloading:zoomDownloading, open:openPreview, close:closePreview, download:downloadPreview } = useImagePreview()
const uploadJournal=stage=>progressImageJournal(session.user.userId,'stage-photo:'+props.orderId+':'+stage.stageId+':'+stage.attemptNo)
function closeZoom(){zoom.value=null;closePreview()}
function showZoom(stage,photo,title){
 zoom.value={title,filename:photo.originalFilename}
 const originalOnly = detailedStages.has(stage.workshopCodeSnapshot)
  || /制模|刻模|模具|印刷|样品|大货/.test(stage.workshopNameSnapshot || '')
  || isCoatingProof(photo)
  || Boolean(mouldPhotoLabel(photo.slot))
 return openPreview(stagePhotoContentPath(props.orderId,photo),{filename:photo.originalFilename || '工序照片',originalOnly})
}
function releaseImages(){Object.values(images.value).forEach(url=>URL.revokeObjectURL(url));images.value={};imageErrors.value={};closeZoom()}
function imageFailed(key){if(images.value[key])URL.revokeObjectURL(images.value[key]);delete images.value[key];imageErrors.value[key]='照片无法显示，请核对原文件或重试。'}
async function loadImages(){
 const epoch=++generation;releaseImages()
 if(!props.active)return
 await Promise.all(cards.value.flatMap(({entries,key})=>entries.map(async({photo})=>{
  const imageId=imageKey(key,photo)
  try{
   const path=stagePhotoContentPath(props.orderId,photo),blob=await api(path,{query:{thumbnail:true},responseType:'blob'})
   const mime=blob instanceof Blob ? blob.type.split(';',1)[0].trim() : ''
   if(!['image/jpeg','image/png'].includes(mime))throw Error('未返回可预览图片，请核对证据。')
   if(epoch!==generation)return
   images.value[imageId]=URL.createObjectURL(blob)
  }catch(e){if(epoch===generation)imageErrors.value[imageId]=e.code===403?'没有查看该工序照片的权限。':e.message}
 })))
}
watch(()=>[props.active,String(props.orderId),JSON.stringify(cards.value.map(c=>[c.key,c.entries.map(({photo})=>photo.contentUrl)]))],loadImages,{immediate:true})
watch(uploadOpen,open=>{if(!open)cropFile.value=null})
onBeforeUnmount(()=>{++generation;releaseImages()})
async function openUpload(stage){
 if(!canUpload.value)return
 selectedStage.value={...stage};selectedFile.value=null;pending.value=null;cropFile.value=null;uploadError.value='';uploadOpen.value=true
 const selection=selectedStage.value
 recoveringUpload.value=true
 try{
  const record=await uploadJournal(stage).read()
  if(selectedStage.value!==selection)return
  pending.value=record
  if(record)selectedFile.value=record.file
 }catch{
  if(selectedStage.value===selection)uploadError.value='无法恢复原上传，请检查浏览器存储。'
 }finally{
  if(selectedStage.value===selection)recoveringUpload.value=false
 }
}
function chooseFile(event){const file=event.target.files?.[0];event.target.value='';if(!file||!canSelectFile.value)return;if(!isSupportedProgressImage(file)){selectedFile.value=null;uploadError.value='请选择10MB以内的PNG/JPEG照片。';return}selectedFile.value=file;uploadError.value=''}
function applyCrop(file){
 if(canSelectFile.value&&cropFile.value===selectedFile.value&&isSupportedProgressImage(file))selectedFile.value=file
 cropFile.value=null
}
async function upload(){
 if(!canUpload.value)return
 if(uploading.value||recoveringUpload.value||cropFile.value||!selectedStage.value||!selectedFile.value)return
 const stage=selectedStage.value,store=uploadJournal(stage)
 uploading.value=true;uploadError.value=''
 try{
  const record=await store.prepare(selectedFile.value,{stageId:stage.stageId,attemptNo:stage.attemptNo,expectedVersion:props.version});pending.value=record
  const form=new FormData();form.append('operationId',record.operationId);form.append('stageId',String(record.stageId));form.append('attemptNo',String(record.attemptNo));form.append('expectedVersion',String(record.expectedVersion));form.append('file',record.file,record.file.name)
  const result=(await api('/mes/orders/'+props.orderId+'/stage-photos',{method:'POST',body:form,timeoutMs:120000})).data
  if(String(result?.stageId)!==String(record.stageId)||Number(result?.attemptNo)!==Number(record.attemptNo))throw Error('服务尚未确认绑定到原选定工序和轮次，请保留原请求核对。')
  stagePhotoContentPath(props.orderId,result)
  await store.confirm(record,result);pending.value=null;uploadOpen.value=false;emit('uploaded',result)
 }catch(e){uploadError.value=e.code===404?'当前服务尚未启用工序照片上传，原照片和请求已保留；未调用任何报工接口。':e.code===409?'工序轮次、订单版本或原请求已发生冲突，请刷新核对；原上传已保留，没有改写后重试。':e.message}
 finally{uploading.value=false}
}
</script>

<template><div class="stage-photo-gallery" :class="{compact}">
 <p v-if="loading" class="stage-photo-status">正在读取工序照片…</p>
 <div v-if="error&&!compact" class="stage-photo-error" role="alert"><p>{{ error }}</p><el-button size="small" @click="emit('refresh')">重新读取工序照片</el-button></div>
 <ol class="stage-photo-grid" :class="{single:compact}" aria-label="工序进度与照片">
  <li v-for="{stage,entries,key,grouped} in cards" :key="key" :data-stage-id="stage.stageId" :data-state="stage.stageStatus" :aria-current="stage.stageId===currentStageId?'step':undefined" :aria-label="stage.workshopNameSnapshot+' 第'+stage.attemptNo+'轮照片'">
   <template v-if="!compact"><div class="stage-photo-heading"><span>{{ String(stage.seqNo).padStart(2,'0') }}</span><strong>{{ stage.workshopNameSnapshot }}</strong><span v-if="stage.stageId===currentStageId">当前工序</span></div><p>{{ label(stage.stageStatus) }} · 第 {{ stage.attemptNo }} 轮</p></template>
   <template v-if="entries.every(entry => entry.historical)">
    <div class="stage-photo-placeholder">{{ error ? '本轮照片暂不可读取' : '本轮暂无照片' }}</div>
    <small v-if="!entries.length">不借用其他工序或旧返工轮次的照片</small>
   </template>
   <div v-if="entries.length" class="stage-photo-entries" :class="{grouped}">
    <div v-for="{photo,label:slotLabel,historical} in entries" :key="imageKey(key,photo)" class="stage-photo-entry">
     <strong v-if="slotLabel" class="stage-photo-slot-label">{{ slotLabel }}</strong>
     <button v-if="images[imageKey(key,photo)]" type="button" class="stage-photo-image"
       :aria-label="'放大'+(slotLabel || stage.workshopNameSnapshot+'第'+stage.attemptNo+'轮')+'照片'"
       @click="showZoom(stage,photo,zoomTitle(stage,slotLabel,historical))">
      <img :src="images[imageKey(key,photo)]" :alt="historical ? slotLabel + '照片' : (slotLabel || stage.workshopNameSnapshot)+' 第'+stage.attemptNo+'轮照片'" @error="imageFailed(imageKey(key,photo))">
     </button>
     <div v-else class="stage-photo-placeholder">
      <span>{{ imageErrors[imageKey(key,photo)] || (historical ? '正在加载照片…' : '正在加载本轮照片…') }}</span>
      <button v-if="imageErrors[imageKey(key,photo)]" type="button" @click="showZoom(stage,photo,zoomTitle(stage,slotLabel,historical))">查看照片</button>
     </div>
     <small><span v-if="photo.remark">备注：{{ photo.remark }}<br></span>{{ photo.originalFilename||'工序证据照片' }}<br>{{ photo.createdAt||'' }}</small>
    </div>
   </div>
   <el-button v-if="canUpload" size="small" :disabled="uploading" @click="openUpload(stage)">上传此工序照片</el-button>
   <small v-if="canUpload && uploading" class="action-reason">正在上传照片，请等本次上传完成。</small>
  </li>
 </ol>
 <el-dialog :model-value="!!zoom" :title="zoom?.title||'工序照片'" append-to-body width="min(1000px,96%)" @update:model-value="value=>{if(!value)closeZoom()}">
  <p>{{ zoom?.filename }}</p><p v-if="zoomLoading" role="status">正在读取图片…</p><p v-if="zoomError" role="alert">{{ zoomError }}</p>
  <img v-if="zoomUrl" :src="zoomUrl" :alt="zoom?.title" class="stage-photo-full">
  <template #footer><small v-if="zoomDownloading" class="action-reason" role="status">正在下载原图，请稍候。</small><el-button :loading="zoomDownloading" @click="downloadPreview">下载原图</el-button></template>
 </el-dialog>
 <el-dialog v-model="uploadOpen" title="绑定工序照片" append-to-body width="min(520px,94%)" :close-on-click-modal="!uploading" :close-on-press-escape="!uploading" :show-close="!uploading">
  <p>绑定到 <strong>{{ selectedStage?.workshopNameSnapshot }}</strong> · 第 {{ selectedStage?.attemptNo }} 轮</p><p>本次只保存照片，不接单、不完工、不修改订单生产进度。</p>
  <input ref="cameraInput" type="file" accept="image/png,image/jpeg" capture="environment" :disabled="!canSelectFile" aria-label="此工序照片相机" hidden @change="chooseFile">
  <input ref="albumInput" type="file" accept="image/png,image/jpeg" :disabled="!canSelectFile" aria-label="此工序照片" hidden @change="chooseFile">
  <div class="stage-photo-file">
   <el-button :disabled="!canSelectFile" @click="cameraInput?.click()">拍照</el-button>
   <el-button :disabled="!canSelectFile" @click="albumInput?.click()">从相册选择</el-button>
   <el-button v-if="selectedFile&&canSelectFile" @click="cropFile=selectedFile">裁剪</el-button>
  </div>
  <p v-if="selectedFile">{{ selectedFile.name }}</p><small v-if="uploading || recoveringUpload || pending" class="action-reason" role="status">
   {{ uploading ? '正在上传照片，请等待绑定完成。' : recoveringUpload ? '正在恢复上次上传，请稍候。' : '原上传结果尚待确认，不能换图。请点“重试原照片上传”，仍绑定原工序、轮次及版本。' }}
  </small><code v-if="pending">{{ pending.operationId }}</code>
  <p v-if="uploadError" role="alert" class="stage-photo-error">{{ uploadError }}</p>
  <template #footer>
   <small v-if="canSelectFile && (!selectedFile || cropFile)" class="action-reason" role="status">
    {{ cropFile ? '裁剪尚未结束，请先应用或取消裁剪。' : '还没有照片，请先拍照或从相册选择。' }}
   </small>
   <el-button :disabled="uploading" @click="uploadOpen=false">关闭并保留记录</el-button><el-button type="primary" :disabled="!selectedFile||recoveringUpload||!!cropFile" :loading="uploading" @click="upload">{{ pending?'重试原照片上传':'确认上传并绑定此工序' }}</el-button></template>
 </el-dialog>
 <PhotoCropDialog :file="cropFile" @apply="applyCrop" @close="cropFile=null" />
</div></template>

<style scoped>
.stage-photo-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,210px),1fr));list-style:none;padding:0;margin:0;gap:12px}.stage-photo-grid>li{min-width:0;border:1px solid #dce7df;border-radius:8px;padding:12px;display:flex;flex-direction:column;gap:8px;background:#fafcfb}.stage-photo-grid.single{display:block}.compact .stage-photo-grid>li{border:0;background:transparent;padding:10px 0 0}.stage-photo-heading{display:flex;gap:8px;align-items:center}.stage-photo-heading>span{font-size:12px;color:#537063}.stage-photo-heading strong{font-size:14px}.stage-photo-grid p{font-size:12px;color:#526c5e;margin:0}.stage-photo-image{display:block;border:1px solid #e1e9e4;background:#fff;border-radius:6px;padding:4px;cursor:zoom-in;height:155px;width:100%}.stage-photo-image img{width:100%;height:100%;object-fit:contain}.stage-photo-placeholder{min-height:130px;display:flex;align-items:center;justify-content:center;flex-direction:column;gap:8px;background:#edf2ef;color:#62766b;text-align:center;font-size:12px;padding:10px;box-sizing:border-box;border-radius:6px}.stage-photo-grid small{font-size:11px;color:#6d8075;overflow-wrap:anywhere;line-height:1.5}.stage-photo-full{display:block;max-width:100%;max-height:75vh;object-fit:contain;margin:auto}.stage-photo-error{color:#a4372e;font-size:13px}.stage-photo-warning{color:#8a5a13;font-size:13px}.stage-photo-file{display:flex;flex-direction:column;gap:8px;font-size:13px}code{overflow-wrap:anywhere;font-size:12px}.stage-photo-status{font-size:12px;color:#607b6a}
</style>

<style scoped>
.stage-photo-entries{display:grid;gap:8px}.stage-photo-entries.grouped{grid-template-columns:repeat(auto-fit,minmax(min(100%,116px),1fr))}.stage-photo-entry{display:grid;min-width:0;gap:5px}.stage-photo-slot-label{font-size:12px;color:#214d3a}.grouped .stage-photo-image{height:115px}
.stage-photo-file{flex-direction:row;flex-wrap:wrap}.stage-photo-file :deep(.el-button+.el-button){margin-left:0}
.stage-photo-grid>li[aria-current="step"]{border-color:#318366;background:#fff}
.stage-photo-grid [aria-current="step"] .stage-photo-heading span:last-child{margin-left:auto;color:#176044;font-weight:700;white-space:nowrap}
</style>
