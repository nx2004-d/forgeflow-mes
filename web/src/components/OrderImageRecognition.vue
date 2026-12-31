<script setup>
import {ref,computed,watch,onMounted,onBeforeUnmount} from 'vue'
import {api} from '../api'
import {uuidV4} from '../uuid'
import {creationFields} from '../create-sheet-fields'
import {orderImageDraft} from '../order-image-store'
import {boundedCrop,cropOriginalPixels,cropSelectionFingerprint,dimensionUnitWarnings} from '../order-image-recognition'
import {sha256Hex} from '../sha256'

const props=defineProps({user:[Number,String],draftId:String,locked:Boolean,lockReason:String,sheet:Object,dateOrigins:Object,adoptCrops:Function})
const emit=defineEmits(['recognized','dateSelected','busy','needsAdoption'])
const store=orderImageDraft(props.user,props.draftId)
const consent=ref(false),source=ref(null),sourceUrl=ref(''),image=ref({width:0,height:0,sha256:''}),result=ref(null),regions=ref([]),active=ref(''),drawing=ref(false),zoom=ref(1)
const busy=ref(false),adopting=ref(false),error=ref(''),draftError=ref(''),notice=ref(''),adoptedFingerprint=ref(''),thumbnails=ref([]),preview=ref(null),board=ref(null)
let previewTimer,saveTimer,progressTimer,progressStarted,previewEpoch=0,restoring=false,gesture=null
const progressStep=ref(''),elapsedSeconds=ref(0)
function startProgress(){progressStep.value='准备图片';elapsedSeconds.value=0;progressStarted=Date.now();clearInterval(progressTimer);progressTimer=setInterval(()=>{elapsedSeconds.value=Math.floor((Date.now()-progressStarted)/1000)},1000)}
function stopProgress(){clearInterval(progressTimer);progressTimer=null;progressStep.value=''}
const sourceExpanded=ref(false),toolsOpen=ref(false)
watch(source,value=>{if(value)toolsOpen.value=true})
const selected=computed(()=>regions.value.filter(region=>region.selected!==false))
const current=computed(()=>regions.value.find(region=>region.id===active.value))
const fingerprint=computed(()=>cropSelectionFingerprint(image.value.sha256,regions.value))
const needsAdoption=computed(()=>selected.value.length?fingerprint.value!==adoptedFingerprint.value:!!adoptedFingerprint.value&&fingerprint.value!==adoptedFingerprint.value)
const disabledReason=computed(()=>props.locked ? props.lockReason : busy.value ? '正在识别下单资料，请等待识别完成。' : adopting.value ? '正在采用所选图稿，请稍候。' : '')
const labels=Object.fromEntries(creationFields.map(([key,label])=>[key,label]))
const uncertainLabels=computed(()=>[...new Set((result.value?.review||[]).filter(row=>row.status==='uncertain').map(row=>labels[row.field]).filter(Boolean))])
const unitWarnings=computed(()=>dimensionUnitWarnings(result.value))
const originalDesignText=computed(()=>result.value?.review?.find(row=>row.field==='designNo')?.rawValue)
watch(needsAdoption,value=>emit('needsAdoption',value),{immediate:true})
watch([busy,adopting],()=>emit('busy',busy.value||adopting.value))

function replaceSource(file){sourceExpanded.value=false;drawing.value=false;zoom.value=1;if(sourceUrl.value)URL.revokeObjectURL(sourceUrl.value);source.value=file;sourceUrl.value=file?URL.createObjectURL(file):''}
async function save(){if(restoring)return;try{await store.save({source:source.value,image:{...image.value},result:result.value?JSON.parse(JSON.stringify(result.value)):null,regions:regions.value.map(r=>({...r})),adoptedFingerprint:adoptedFingerprint.value});draftError.value=''}catch{draftError.value='识别草稿暂存失败，请保留原图；仍可手动填写和添加图稿。'}}
function saveSoon(){clearTimeout(saveTimer);saveTimer=setTimeout(save,250)}
function releaseThumbnails(){thumbnails.value.forEach(item=>URL.revokeObjectURL(item.url));thumbnails.value=[]}
async function previews(){const epoch=++previewEpoch;if(!source.value||!regions.value.length){releaseThumbnails();return}try{const cropped=await cropOriginalPixels(source.value,regions.value);if(epoch!==previewEpoch)return;releaseThumbnails();thumbnails.value=cropped.map(item=>({...item,url:URL.createObjectURL(item.file)}))}catch(e){if(epoch===previewEpoch)error.value=e.message}}
function previewsSoon(){clearTimeout(previewTimer);previewTimer=setTimeout(previews,180)}
watch(regions,()=>{saveSoon();if(!gesture)previewsSoon()},{deep:true})

async function select(event){
 const file=event.target.files?.[0];event.target.value='';if(!file||props.locked||busy.value||adopting.value)return
 error.value='';notice.value=''
 if(file.size>10*1024*1024||!['image/png','image/jpeg'].includes(file.type)){error.value='请选择 10 MB 以内的 PNG 或 JPEG 下单资料图片。';return}
 if(!consent.value){error.value='请先确认有权将本图发送至识别服务；也可以继续手动建单。';return}
 busy.value=true;startProgress()
 try{
  replaceSource(file);result.value=null;regions.value=[];active.value='';adoptedFingerprint.value=''
  const [bitmap,bytes]=await Promise.all([createImageBitmap(file,{imageOrientation:'from-image'}),file.arrayBuffer()]);const width=bitmap.width,height=bitmap.height;bitmap.close()
  if(width*height>40000000)throw new Error('图片超过4000万像素，请压缩后重试。')
  const sha256=await sha256Hex(bytes)
  image.value={width,height,sha256};await save()
  const form=new FormData();form.append('file',file,file.name);form.append('externalProcessingConsent','true')
  progressStep.value='上传并识别图片'
  const response=await api('/mes/orders/recognize-order-image',{method:'POST',body:form,timeoutMs:240000})
  if(props.locked){notice.value='订单正在提交，识别结果未填入。';return}
  progressStep.value='整理识别结果'
  const data=response.data
  if(data.image?.width!==width||data.image?.height!==height||data.image?.sha256!==sha256)throw new Error('识别图源与原图尺寸或内容不一致，请重新识别或手动截图。')
  result.value=data
  regions.value=(data.regions||[]).map((region,index)=>boundedCrop({...region,id:region.id||uuidV4(),label:region.label||'图稿'+(index+1),selected:true},image.value))
  active.value=regions.value[0]?.id||'';emit('recognized',data);await save();await previews()
  notice.value=regions.value.length?'请核对字段和每块截图，必要时调整或补截，再采用所选图稿。':''
 }catch(e){error.value=e.message||'识别失败，请手动填写和补截图稿。'}finally{busy.value=false;stopProgress()}
}

function add(){if(props.locked||!source.value)return;drawing.value=true;sourceExpanded.value=true}
function closeSource(){sourceExpanded.value=false;drawing.value=false;gesture=null;previewsSoon()}
function position(event){const rect=board.value.getBoundingClientRect();return {x:Math.max(0,Math.min(image.value.width,(event.clientX-rect.left)/rect.width*image.value.width)),y:Math.max(0,Math.min(image.value.height,(event.clientY-rect.top)/rect.height*image.value.height))}}
function pointerDown(event,id,resize=false){
 if(props.locked||busy.value||adopting.value||!image.value.width)return
 const point=position(event)
 if(drawing.value){const region={id:uuidV4(),x:point.x,y:point.y,width:1,height:1,label:'补截图稿',kind:'manual',uncertain:false,selected:true};regions.value.push(region);active.value=region.id;gesture={mode:'draw',start:point,id:region.id};drawing.value=false}
 else if(id){active.value=id;gesture={mode:resize?'resize':'move',start:point,id,box:{...current.value}}}
 else return
 event.preventDefault();board.value.setPointerCapture(event.pointerId)
}
function pointerMove(event){if(!gesture)return;const point=position(event),region=regions.value.find(r=>r.id===gesture.id);if(!region)return
 const dx=point.x-gesture.start.x,dy=point.y-gesture.start.y
 if(gesture.mode==='draw')Object.assign(region,boundedCrop({...region,x:Math.min(point.x,gesture.start.x),y:Math.min(point.y,gesture.start.y),width:Math.abs(dx),height:Math.abs(dy)},image.value))
 else if(gesture.mode==='resize')Object.assign(region,boundedCrop({...region,width:gesture.box.width+dx,height:gesture.box.height+dy},image.value))
 else Object.assign(region,boundedCrop({...region,x:Math.max(0,Math.min(image.value.width-region.width,gesture.box.x+dx)),y:Math.max(0,Math.min(image.value.height-region.height,gesture.box.y+dy))},image.value))
}
function pointerUp(){if(!gesture)return;gesture=null;previewsSoon();saveSoon()}
function adjust(){if(current.value)Object.assign(current.value,boundedCrop(current.value,image.value));previewsSoon()}
function remove(id){regions.value=regions.value.filter(region=>region.id!==id);active.value=regions.value[0]?.id||''}
function move(id,direction){const index=regions.value.findIndex(region=>region.id===id),target=index+direction;if(target<0||target>=regions.value.length)return;const next=[...regions.value];[next[index],next[target]]=[next[target],next[index]];regions.value=next}
async function adopt(){
 if(props.locked||busy.value||adopting.value||!source.value)return
 error.value=''
 if(selected.value.length===1&&selected.value[0].width*selected.value[0].height>image.value.width*image.value.height*.95){error.value='不能将整张订单图作为唯一图稿，请缩小到独立图稿或分别补截。';return}
 adopting.value=true
 try{const crops=await cropOriginalPixels(source.value,selected.value);await props.adoptCrops(crops.map(item=>({...item,sourceSha256:image.value.sha256})));adoptedFingerprint.value=fingerprint.value;await save();notice.value='已采用 '+crops.length+' 张独立截图；请在右侧附件区核对后确认创建。'}catch(e){error.value=e.message}finally{adopting.value=false}
}
defineExpose({forgetAdoptedRegion(id){const pendingChanges=needsAdoption.value;const region=regions.value.find(row=>row.id===id);if(region)region.selected=false;if(!pendingChanges)adoptedFingerprint.value=fingerprint.value;saveSoon()}})
onMounted(async()=>{restoring=true;try{const saved=await store.read();if(saved?.source){replaceSource(saved.source);image.value=saved.image;result.value=saved.result;regions.value=saved.regions||[];adoptedFingerprint.value=saved.adoptedFingerprint||'';active.value=regions.value[0]?.id||'';await previews()}}catch{draftError.value='无法恢复识别草稿，请重新选择原图或手动添加附件。'}finally{restoring=false}})
onBeforeUnmount(()=>{stopProgress();clearTimeout(saveTimer);clearTimeout(previewTimer);++previewEpoch;void save();if(sourceUrl.value)URL.revokeObjectURL(sourceUrl.value);releaseThumbnails();emit('busy',false)})
</script>

<template>
<button type="button" class="recognition-toggle" :aria-expanded="toolsOpen" aria-controls="recognition-tools"
  @click="toolsOpen=!toolsOpen">{{toolsOpen?'收起':'展开'}}下单资料识别与图稿截图</button>
<section id="recognition-tools" class="order-recognition-panel" :class="{'tools-closed':!toolsOpen}">
 <div class="recognition-heading"><div><h2>下单资料识别与图稿截图</h2><p>仅填写空白字段。原订单图不会自动成为设计附件，也不会自动建单。</p></div><label class="recognition-picker" :class="{disabled:locked||busy||adopting||!consent}">{{ busy?'正在识别…':'上传下单资料并识别' }}<input aria-label="上传下单资料并识别" type="file" accept="image/png,image/jpeg" :disabled="locked||busy||adopting||!consent" @change="select"></label></div>
 <div v-if="busy" class="recognition-progress" role="status" aria-live="polite"><div class="recognition-progress-heading"><strong>{{ progressStep }}</strong><span>已等待 {{ elapsedSeconds }} 秒</span></div><div class="progress-track" role="progressbar" aria-label="图片识别进行中"><span></span></div><small>识别时间取决于图片和服务响应，可继续填写订单信息。</small></div>
 <small v-if="disabledReason || !consent" class="action-reason" role="status">{{ disabledReason || '上传识别需先获得外发授权，再勾选下方确认框。未获授权可手动填单。' }}</small>
 <label class="recognition-consent"><input v-model="consent" type="checkbox" :disabled="locked||busy||adopting">本图将发送至配置的识别服务，用于提取字段和定位图稿。我确认已获授权外发本图。</label>
 <p class="recognition-help">可随时手动填写和添加图稿。图中文字只作为待核对资料。如原图已截断，请补充原稿；调整截图范围无法恢复原图缺失的内容。</p>
 <el-alert v-if="error" :title="error" type="error" :closable="false" role="alert"/><el-alert v-if="draftError" :title="draftError" type="warning" :closable="false"/><p v-if="notice" role="status" class="recognition-help">{{ notice }}</p>
 <p v-if="result && uncertainLabels.length" class="recognition-help" role="status">待核对：{{ uncertainLabels.join('、') }}。请查看原图后填写。</p>
 <div v-if="result?.designName" class="recognition-review">
  <p>图稿名称（来自订单图）：{{ result.designName }}</p>
  <p v-if="originalDesignText" class="recognition-help">原文：{{ originalDesignText }}</p>
  <p class="recognition-help">已有产品名和说明不会被覆盖。</p>
 </div>
 <p v-for="warning in unitWarnings" :key="warning" class="recognition-help" role="status">{{ warning }}</p>
 <div v-if="sourceUrl" class="crop-workspace">
  <div class="source-compact">
   <button type="button" class="source-thumbnail" aria-label="放大上传原图" @click="sourceExpanded=true"><img :src="sourceUrl" alt="上传原图缩略图"></button>
   <div class="source-summary"><strong>{{ source?.name }}</strong><button type="button" :disabled="locked||busy||adopting" @click="add">补截图稿</button></div>
   <small v-if="disabledReason" class="action-reason">{{ disabledReason }}</small>
  </div>
  <el-dialog :model-value="sourceExpanded" title="上传原图" width="min(960px, 94vw)" append-to-body @close="closeSource">
   <div class="crop-tools"><label>原图缩放 <select v-model.number="zoom"><option :value="1">适应宽度</option><option :value="1.5">150%</option><option :value="2">200%</option></select></label><span v-if="drawing" class="recognition-help">在原图拖出一个矩形补截图稿。</span></div>
   <div class="source-scroll"><div ref="board" class="source-board" :class="{drawing}" :style="{width:zoom*100+'%'}" @pointerdown="pointerDown($event)" @pointermove="pointerMove" @pointerup="pointerUp" @pointercancel="pointerUp"><img :src="sourceUrl" alt="订单原图，仅用于识别与截图" draggable="false"><svg v-if="image.width" :viewBox="`0 0 ${image.width} ${image.height}`" preserveAspectRatio="none"><g v-for="(region,index) in regions" :key="region.id"><rect :x="region.x" :y="region.y" :width="region.width" :height="region.height" :class="{active:region.id===active,unselected:region.selected===false}" @pointerdown.stop="pointerDown($event,region.id)"/><text :x="region.x+4" :y="region.y+24" :font-size="Math.max(18,image.width/45)" pointer-events="none">{{ index+1 }}</text><rect class="resize-handle" :x="region.x+region.width-Math.max(12,image.width/70)" :y="region.y+region.height-Math.max(12,image.width/70)" :width="Math.max(12,image.width/70)" :height="Math.max(12,image.width/70)" @pointerdown.stop="pointerDown($event,region.id,true)"/></g></svg></div></div>
   <template #footer><el-button @click="closeSource">关闭原图</el-button></template>
  </el-dialog>
  <fieldset v-if="current" class="crop-coordinates" :disabled="locked||busy||adopting"><legend>调整当前截图 {{ regions.findIndex(region=>region.id===active)+1 }}</legend><label v-for="[key,title] in [['x','左边距'],['y','上边距'],['width','宽度'],['height','高度']]" :key="key">{{ title }}（像素）<input v-model.number="current[key]" type="number" min="0" :aria-label="'截图'+title" @change="adjust"></label><label>图稿名称<input v-model="current.label" aria-label="截图名称" @change="adjust"></label></fieldset>
  <div class="crop-list"><article v-for="(region,index) in regions" :key="region.id" class="crop-card" :class="{active:region.id===active}"><label><input v-model="region.selected" type="checkbox" :disabled="locked||busy||adopting">{{ index+1 }} · {{ region.label }} <small v-if="region.uncertain">需核对范围</small></label><button class="crop-preview" type="button" @click="preview=thumbnails.find(item=>item.region.id===region.id)"><img v-if="thumbnails.find(item=>item.region.id===region.id)" :src="thumbnails.find(item=>item.region.id===region.id).url" :alt="'截图预览'+(index+1)"><span v-else>正在准备预览</span></button><div class="crop-actions"><button type="button" :disabled="locked||busy||adopting" @click="active=region.id">调整范围</button><button type="button" :disabled="locked||busy||adopting||index===0" @click="move(region.id,-1)">上移</button><button type="button" :disabled="locked||busy||adopting||index===regions.length-1" @click="move(region.id,1)">下移</button><button type="button" :disabled="locked||busy||adopting" @click="remove(region.id)">删除截图</button></div>
   <small v-if="disabledReason" class="action-reason">{{ disabledReason }}</small>
   <small v-else-if="index===0 || index===regions.length-1" class="action-reason">{{ regions.length===1 ? '只有一张截图，无需调整顺序。' : index===0 ? '已在首位，只能下移。' : '已在末位，只能上移。' }}</small>
  </article></div>
  <el-button type="primary" :disabled="locked||busy||adopting||!needsAdoption" :loading="adopting" @click="adopt">采用所选图稿（{{ selected.length }}）</el-button><small v-if="disabledReason || !needsAdoption" class="action-reason" role="status">
    {{ disabledReason || (selected.length ? '当前选择已采用。更换截图或调整范围后可重新采用。' : '尚未选择图稿，请勾选要采用的截图。') }}
  </small>
  <span v-else class="recognition-help">尚有截图调整未采用，确认后才能建单。</span>
 </div>
 <el-dialog :model-value="!!preview" title="截图放大核对" width="90%" @close="preview=null"><img v-if="preview" :src="preview.url" :alt="preview.caption" class="crop-zoom"></el-dialog>
</section></template>

<style scoped>
.recognition-toggle { display:block; text-align:left; font-size:14px; font-weight:600; color:#1e3932; background:white; border:1px solid #cde0d8; border-radius:7px; padding:10px 12px; min-height:44px; cursor:pointer }
.order-recognition-panel.tools-closed { display:none }
.recognition-progress{margin:14px 0;padding:12px;border-radius:7px;background:#edf6f1;color:#285c47;font-size:13px}.recognition-progress-heading{display:flex;justify-content:space-between;gap:12px}.recognition-progress small{display:block;margin-top:7px;color:#5b7468}.progress-track{height:7px;margin-top:9px;overflow:hidden;background:#d6e9de;border-radius:5px}.progress-track span{display:block;width:35%;height:100%;background:#3b8b65;border-radius:5px;animation:recognition-indeterminate 1.5s ease-in-out infinite}@keyframes recognition-indeterminate{from{transform:translateX(-100%)}to{transform:translateX(300%)}}@media(prefers-reduced-motion:reduce){.progress-track span{animation:none;width:100%}}.order-recognition-panel{border:1px solid #dce7e1;border-radius:10px;padding:20px;margin-bottom:22px;background:#fbfdfc}.recognition-heading,.crop-tools{display:flex;align-items:center;justify-content:space-between;gap:14px;flex-wrap:wrap}.recognition-heading h2{font-size:18px;margin:0 0 8px}.recognition-heading p,.recognition-help{font-size:13px;line-height:1.65;color:#5b7468}.recognition-picker{padding:10px 14px;border:1px solid #a6c8b8;border-radius:7px;background:#eff8f2;cursor:pointer;position:relative;overflow:hidden;font-size:13px}.recognition-picker input{position:absolute;inset:0;opacity:0;width:100%;cursor:pointer}.recognition-picker.disabled{opacity:.55;cursor:default}.recognition-consent{display:flex;gap:8px;align-items:flex-start;line-height:1.6;font-size:13px;margin-top:14px}.recognition-consent input{margin-top:4px}.recognition-review{margin:18px 0}.recognition-review h3{font-size:15px}.review-row{display:flex;align-items:baseline;gap:8px 16px;flex-wrap:wrap;padding:10px 0;border-bottom:1px solid #e4ebe7;font-size:13px}.review-row>strong{min-width:60px}.review-row small{display:block;color:#6c776e}.review-state{font-size:12px;background:#e8f4ed;border-radius:4px;padding:2px 5px}.review-state.uncertain{background:#fff1cc;color:#765a16}.crop-workspace{margin-top:14px;min-width:0}.source-compact{display:flex;gap:12px;align-items:flex-start}.source-thumbnail{width:min(128px,40%);height:96px;flex:none;padding:4px;border:1px solid #d7e2dc;border-radius:6px;background:#f2f6f3;cursor:zoom-in}.source-thumbnail img{height:100%;width:100%;object-fit:contain;display:block}.source-summary{display:grid;justify-items:start;gap:8px;font-size:13px;min-width:0;overflow-wrap:anywhere}.source-summary button{border:1px solid #ccdcd1;background:#fff;color:#2d624a;border-radius:5px;padding:6px 9px;cursor:pointer}.source-summary button:disabled{opacity:.45;cursor:default}.crop-tools strong{font-size:13px;overflow-wrap:anywhere}.source-scroll{max-height:620px;overflow:auto;border:1px solid #d7e2dc;background:#edf2ef}.source-board{position:relative;touch-action:none;line-height:0}.source-board img{width:100%;height:auto;display:block;pointer-events:none}.source-board svg{position:absolute;inset:0;width:100%;height:100%}.source-board svg rect{fill:#21694f13;stroke:#21694f;stroke-width:3;vector-effect:non-scaling-stroke;cursor:move}.source-board svg rect.active{stroke:#d77d13;fill:#d77d1315}.source-board svg rect.unselected{stroke-dasharray:8 6;opacity:.5}.source-board svg .resize-handle{fill:#21694f;stroke:white;cursor:nwse-resize}.source-board svg text{fill:#093f2f;font-weight:bold;paint-order:stroke;stroke:white;stroke-width:3}.source-board.drawing{cursor:crosshair}.crop-coordinates{display:flex;flex-wrap:wrap;gap:10px;border:1px solid #dce5df;margin:14px 0;padding:12px}.crop-coordinates label{display:grid;gap:5px;font-size:12px;color:#526c5e}.crop-coordinates input{width:100px;max-width:100%;padding:6px;border:1px solid #cbd9d0;border-radius:5px}.crop-list{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;margin:14px 0}.crop-card{border:1px solid #dce5df;border-radius:7px;padding:10px;min-width:0}.crop-card.active{border-color:#b57c2c}.crop-card>label{font-size:13px;display:flex;gap:6px;flex-wrap:wrap;align-items:center}.crop-card small{color:#93611a}.crop-preview{display:grid;place-items:center;height:180px;width:100%;border:0;background:white;margin:8px 0;cursor:zoom-in}.crop-preview img{max-width:100%;max-height:180px}.crop-actions{display:flex;flex-wrap:wrap;gap:8px}.crop-actions button,.crop-tools button,.review-row button{border:1px solid #ccdcd1;background:white;color:#2d624a;border-radius:5px;padding:6px 9px;font-size:12px;cursor:pointer}.crop-actions button:disabled,.crop-tools button:disabled{opacity:.45;cursor:default}.crop-zoom{display:block;max-width:100%;max-height:76vh;object-fit:contain;margin:auto}details{font-size:13px;color:#536e5e;margin:12px 0}@media(max-width:540px){.order-recognition-panel{padding:14px}.crop-list{grid-template-columns:1fr}.crop-coordinates input{width:90px}.source-scroll{max-height:460px}}
</style>
