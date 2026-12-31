<script setup>
import { ref, onBeforeUnmount, onMounted } from 'vue'
import { Camera, Picture, Check } from '@element-plus/icons-vue'
import { api } from '../api'
import { isSupportedProgressImage } from '../progress-image-upload'
import { uuidV4 } from '../uuid'
import { base, photoPath } from '../plating-mobile'
import PhotoCropDialog from './PhotoCropDialog.vue'
const props=defineProps({row:Object, existing:Object, disabled:Boolean, disabledReason:String})
const emit=defineEmits(['ready','busy'])
const camera=ref(), album=ref(), file=ref(null), url=ref(''), cropping=ref(false), saved=ref(false)
const error=ref(''), saving=ref(false), uncertain=ref(false)
let token='', disposed=false
function show(blob) {
  if (disposed) return
  URL.revokeObjectURL(url.value)
  url.value=URL.createObjectURL(blob)
}
function select(event) {
  const next=event.target.files?.[0]
  event.target.value=''
  if (next) setFile(next)
}
function setFile(next) {
  cropping.value=false
  if(!next.size || !isSupportedProgressImage(next)) {error.value='请选择不超过 10 MB 的 JPEG 或 PNG 照片';return}
  token=uuidV4()
  file.value=next
  saved.value=false
  error.value=''
  emit('ready',false)
  show(next)
}
async function upload() {
  if(saving.value || !file.value || props.disabled) return
  saving.value=true; emit('busy',true);error.value=''
  const body=new FormData()
  body.append('operationId',token)
  body.append('returnLineId',String(props.row.returnLineId))
  body.append('file',file.value)
  try {
    await api(base+'/returns/'+props.row.returnId+'/photos',{method:'POST',body,headers:{'Idempotency-Key':token},timeoutMs:60000})
    saved.value=true;uncertain.value=false;emit('ready',true)
  }catch(e){error.value=e.message;uncertain.value=!!e.uncertain}
  finally{saving.value=false;emit('busy',false)}
}
onMounted(async()=>{
  if(!props.existing) return
  try {
    const blob=await api(photoPath(props.existing),{query:{thumbnail:true},responseType:'blob'})
    if(!file.value&&!disposed) {show(blob);saved.value=true;emit('ready',true)}
  }catch{if(!file.value)error.value='未能加载已有凭证，请重新打开或补拍'}
})
onBeforeUnmount(()=>{disposed=true;URL.revokeObjectURL(url.value)})
</script>
<template>
  <div class="proof">
    <input hidden ref="camera" aria-label="拍照上传" type="file" accept="image/jpeg,image/png" capture="environment" @change="select">
    <input hidden ref="album" aria-label="从相册选择" type="file" accept="image/jpeg,image/png" @change="select">
    <div v-if="url" class="proof-preview">
      <img :src="url" alt="本批镀层凭证预览">
      <span v-if="saved"><Check/> 已上传</span>
      <button v-else-if="!uncertain" type="button" :disabled="saving || disabled" @click="cropping=true">裁剪</button>
    </div>
    <div class="proof-actions">
      <button type="button" :disabled="saving || disabled || uncertain" @click="camera.click()"><Camera/>{{ url?'重拍':'拍照' }}</button>
      <button type="button" :disabled="saving || disabled || uncertain" @click="album.click()"><Picture/>相册</button>
      <button v-if="file && !saved" type="button" :disabled="saving || disabled" @click="upload">{{saving?'上传中…':uncertain?'重试上传':'确认上传'}}</button>
    </div>
    <small v-if="saving || disabled || uncertain" class="action-reason" role="status">
      {{ saving ? '正在上传照片，请稍候。' : disabled ? disabledReason : '原照片结果待确认，请先重试上传。' }}
    </small>
    <p v-if="error" role="alert">{{ error }}</p>
    <PhotoCropDialog :file="cropping ? file : null" @apply="setFile" @close="cropping=false" />
  </div>
</template>
<style scoped>
.proof-preview{position:relative;margin-bottom:10px;background:#eee;border-radius:12px;overflow:hidden}
.proof-preview img{display:block;width:100%;height:min(24dvh,185px);object-fit:contain}
.proof-preview span,.proof-preview button{position:absolute;right:10px;bottom:10px;display:flex;align-items:center;border:0;color:white;background:#12382de0;padding:7px 12px;border-radius:8px}
.proof-actions{display:flex;gap:8px}
.proof-actions button{flex:1;border:1px solid #9dc7b8;border-radius:9px;min-height:48px;display:flex;align-items:center;justify-content:center;gap:5px;background:#eff8f4;color:#09593f;font-weight:bold;cursor:pointer}
.proof-actions button:nth-child(3){background:#10573f;color:white}
.proof svg{width:21px;height:21px}
.proof button:disabled{opacity:.5}
.proof p{color:#a63728}
</style>
