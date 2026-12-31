<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {api} from '../api'
const props=defineProps({upload:Object,item:Object,sourceUrl:String,active:Boolean})
const emit=defineEmits(['select'])
const candidates=computed(()=>props.item?.candidates||[])
const candidate=computed(()=>{
 const receipt=props.item?.receipt,id=receipt?.workorderId||props.item?.choice
 if(id)return candidates.value.find(c=>String(c.workorderId)===String(id))||(receipt?{...receipt,designNo:receipt.designNo||props.item.designNo}:null)
 return candidates.value.length===1?candidates.value[0]:null
})
const source=ref(''),reference=ref(''),sourceError=ref(''),referenceError=ref(''),loading=ref(false),artworks=ref([]),artworkId=ref(''),preview=ref(null)
const hasEvidence=computed(()=>positive(candidate.value?.referenceEvidenceId))
const isMould=computed(()=>props.upload?.sourceKind==='MOULD_PHOTO')
const uploadTitle=computed(()=>isMould.value?'本次上传的模具照片':'本次上传图片')
const hasArchive=computed(()=>/^[a-f0-9]{64}$/.test(String(artworkId.value)))
const referenceTitle=computed(()=>hasEvidence.value?'订单已关联黑白稿':isMould.value?(hasArchive.value?'图号对应的索引黑白稿':'黑白稿'):'订单设计附件（非关联黑白稿）')
const canSelect=computed(()=>!props.item?.receipt&&!props.item?.working&&!props.item?.pendingComplete)
let generation=0,referenceGeneration=0,ownedSource='',ownedReference=''
function serial(value){return value?.serialNo??'暂不可用'}
function positive(value){return /^[1-9]\d*$/.test(String(value||''))}
function releaseSource(){if(ownedSource)URL.revokeObjectURL(ownedSource);ownedSource='';source.value=''}
function releaseReference(){if(ownedReference)URL.revokeObjectURL(ownedReference);ownedReference='';reference.value=''}
function validImage(blob){if(!(blob instanceof Blob)||!['image/png','image/jpeg'].includes(blob.type))throw Error('未返回可预览的PNG/JPEG图片。');return blob}
function feedback(){
 if(props.item?.receipt)return '已报工到流水号 '+serial(props.item.receipt)
 if(candidate.value)return (candidates.value.length>1?'已选候选流水号 ':'候选匹配流水号 ')+serial(candidate.value)
 if(candidates.value.length)return '找到 '+candidates.value.length+' 个候选流水号，请选择后对照'
 return '未匹配到订单流水号，请核对图号后重试'
}
async function loadSource(epoch){
 sourceError.value=''
 if(props.sourceUrl?.startsWith('blob:')){source.value=props.sourceUrl;return}
 if(!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(String(props.upload?.uploadId||''))){sourceError.value='原图暂不可用，请重新选择原文件。';return}
 try{const blob=validImage(await api('/mes/batch-progress/uploads/'+props.upload.uploadId+'/content',{responseType:'blob'}));if(epoch!==generation)return;ownedSource=URL.createObjectURL(blob);source.value=ownedSource}
 catch(e){if(epoch===generation)sourceError.value=e.message}
}
async function loadReference(){
 const epoch=generation,request=++referenceGeneration,c=candidate.value
 releaseReference();referenceError.value=''
 if(!c)return
 const orderId=c.workorderId
 if(!positive(orderId)){referenceError.value='候选缺少可核验订单，无法加载对照。';return}
 loading.value=true
 try{
  let path
  if(hasEvidence.value)path='/mes/batch-progress/evidence/'+c.referenceEvidenceId+'/content'
  else if(isMould.value&&hasArchive.value)path='/mes/orders/'+orderId+'/progress-image/reference/'+artworkId.value
  else {
   if(isMould.value||!positive(artworkId.value)){referenceError.value=isMould.value?'此流水号暂无可对照的黑白稿。':'此流水号暂无可用订单图稿。';return}
   path='/mes/orders/'+orderId+'/artworks/'+artworkId.value+'/content'
  }
  const blob=validImage(await api(path,{responseType:'blob'}))
  if(epoch!==generation||request!==referenceGeneration)return
  ownedReference=URL.createObjectURL(blob);reference.value=ownedReference
 }catch(e){if(epoch===generation&&request===referenceGeneration)referenceError.value=e.message}
 finally{if(epoch===generation&&request===referenceGeneration)loading.value=false}
}
async function refresh(){
 const epoch=++generation;++referenceGeneration;releaseSource();releaseReference();artworks.value=[];artworkId.value='';sourceError.value='';referenceError.value='';preview.value=null;loading.value=false
 if(!props.active)return
 void loadSource(epoch)
 const c=candidate.value
 if(!c||!positive(c.workorderId))return
 if(hasEvidence.value){await loadReference();return}
 loading.value=true
 try{
  if(isMould.value&&/^[a-f0-9]{64}$/.test(String(c.archiveReferenceId||''))){
   artworkId.value=c.archiveReferenceId
   await loadReference()
   return
  }
  const {data}=await api('/mes/orders/'+c.workorderId+(isMould.value?'/progress-image/references':'/artworks'))
  if(epoch!==generation)return
  const available=Array.isArray(data)?data:[]
  artworks.value=isMould.value
   ? available.filter(a=>/^[a-f0-9]{64}$/.test(String(a.assetId))).map(a=>({artworkId:a.assetId,originalName:a.name}))
   : available.filter(a=>positive(a.artworkId)&&!String(a.caption||'').startsWith('进度识别照片'))
  artworkId.value=artworks.value[0]?.artworkId||''
  await loadReference()
 }catch(e){if(epoch===generation)referenceError.value=e.message}
 finally{if(epoch===generation)loading.value=false}
}
watch(()=>[props.active,props.upload?.uploadId,props.sourceUrl,isMould.value,candidate.value?.workorderId,candidate.value?.referenceEvidenceId,candidate.value?.archiveReferenceId],refresh,{immediate:true})
onBeforeUnmount(()=>{++generation;++referenceGeneration;releaseSource();releaseReference()})
</script>

<template><section class="recognition-comparison" aria-label="识别反馈与图片对照">
 <div class="comparison-feedback" role="status" aria-live="polite"><strong>{{ feedback() }}</strong><span v-if="candidate">单号 {{ candidate.designNo||item.designNo||'待核对' }}</span><router-link v-if="candidate" :to="'/orders/'+candidate.workorderId" target="_blank" rel="noopener">查看该订单</router-link></div>
 <p v-if="!item.receipt" class="comparison-note">这是识别匹配反馈；是否已报工以处理回执为准。</p>
 <div v-if="candidates.length>1&&!item.receipt" class="comparison-candidates"><label>选择对照流水号 <select :value="item.choice||''" :disabled="!canSelect" aria-label="对照流水号" @change="emit('select',$event.target.value)"><option value="">请选择流水号</option><option v-for="c in candidates" :key="c.workorderId" :value="c.workorderId">{{ serial(c) }} · {{ c.designNo }}</option></select></label></div>
 <small v-if="candidates.length>1 && !item.receipt && !canSelect" class="action-reason" role="status">
  {{ item.working ? '正在处理本条记录，请稍候再切换流水号。' : '报工结果待确认，请先重试原报工请求。' }}
 </small>
 <div class="comparison-grid">
  <figure><figcaption>{{ uploadTitle }}</figcaption><button v-if="source" type="button" class="comparison-image" aria-label="放大上传图片" @click="preview={url:source,title:uploadTitle}"><img :src="source" :alt="uploadTitle" @error="sourceError='上传图片无法显示，请核对原文件。'"></button><p v-else>{{ sourceError||'正在加载上传图片…' }}</p><p v-if="sourceError&&source" class="comparison-error">{{ sourceError }}</p><button v-if="sourceError" type="button" @click="refresh">重新加载上传图</button><small>{{ upload.originalFilename }}</small></figure>
  <figure><figcaption>{{ referenceTitle }}<span v-if="candidate"> · 流水号 {{ serial(candidate) }}</span></figcaption>
   <label v-if="artworks.length>1">选择图稿 <select v-model="artworkId" aria-label="选择对照图稿" @change="preview=null;loadReference()"><option v-for="(a,index) in artworks" :key="a.artworkId" :value="a.artworkId">{{ index+1 }} · {{ a.originalName||'图稿' }}</option></select></label>
   <button v-if="reference" type="button" class="comparison-image" aria-label="放大订单对照图" @click="preview={url:reference,title:referenceTitle+' · 流水号 '+serial(candidate)}"><img :src="reference" :alt="referenceTitle+' · 流水号 '+serial(candidate)" @error="referenceError='订单对照图无法显示，请重新加载。'"></button>
   <p v-else>{{ !candidate?'请选择候选流水号查看对照图':loading?'正在加载订单对照图…':referenceError||'暂无对照图稿' }}</p><p v-if="referenceError&&reference" class="comparison-error">{{ referenceError }}</p><button v-if="candidate&&referenceError" type="button" @click="refresh">重新加载对照图</button>
   <small v-if="isMould&&hasArchive&&!hasEvidence">按图号取自最新黑白稿目录，供人工核对。</small>
   <small v-if="!isMould&&!hasEvidence&&candidate">设计附件仅供人工对照，不能代替已确认的黑白稿证据。</small>
  </figure>
 </div>
 <el-dialog :model-value="!!preview" :title="preview?.title||'图片对照'" width="min(1000px,95%)" append-to-body @close="preview=null"><img v-if="preview" class="comparison-full" :src="preview.url" :alt="preview.title"></el-dialog>
</section></template>

<style scoped>
.recognition-comparison{margin:12px 0;border:1px solid #d7e5dd;border-radius:8px;padding:12px;background:#f7faf8}.comparison-feedback{display:flex;gap:12px;align-items:center;flex-wrap:wrap;color:#245840}.comparison-feedback a{font-size:13px}.comparison-note,small{font-size:12px;color:#63746b}.comparison-grid{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:14px}.comparison-grid figure{margin:0;min-width:0;background:white;border:1px solid #e1e8e3;border-radius:6px;padding:10px;display:flex;flex-direction:column;gap:8px}.comparison-grid figcaption{font-size:13px;font-weight:600;overflow-wrap:anywhere}.comparison-image{height:220px;width:100%;padding:4px;border:0;background:#f3f5f4;cursor:zoom-in}.comparison-image img{height:100%;width:100%;object-fit:contain}.comparison-grid small{overflow-wrap:anywhere}.comparison-grid p{min-height:70px;font-size:13px}.comparison-error{color:#a43b30}.comparison-candidates{margin:10px 0}select{max-width:100%;padding:6px}.comparison-full{display:block;max-width:100%;max-height:75vh;object-fit:contain;margin:auto}@media(max-width:600px){.comparison-grid{grid-template-columns:1fr}.comparison-image{height:200px}.comparison-feedback{align-items:flex-start;flex-direction:column;gap:6px}}
</style>
