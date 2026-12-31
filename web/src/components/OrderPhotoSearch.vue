<script setup>
import { ref, computed, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api'
import { uuidV4 } from '../uuid'
import { useImagePreview } from '../image-preview'
import { isSupportedProgressImage } from '../progress-image-upload'
import PhotoCropDialog from './PhotoCropDialog.vue'

const props = defineProps({locked:Boolean,reason:String})
const searchId = defineModel()
const router = useRouter()
const photo = ref(), customer = ref(''), crop = ref(false), busy = ref(false)
const result = ref(), active = ref(), error = ref(''), viewed = ref(false)
const {url:image,loading,open,close,error:imageError} = useImagePreview()
const wait = computed(()=>props.locked ? props.reason || '请先完成当前操作。' : busy.value ? '正在比对本厂图稿，请稍候。'
  : loading.value ? '正在读取候选原图。' : '')
let operationId
function choose(file) {
  if(!file || wait.value) return
  if(!file.size || !isSupportedProgressImage(file)) { error.value='请选择 10 MB 以内的 JPEG 或 PNG 照片。'; return }
  reset()
  photo.value=file
  customer.value=URL.createObjectURL(file)
  operationId=uuidV4()
  searchId.value=undefined
}
function reset() {
  if(customer.value) URL.revokeObjectURL(customer.value)
  customer.value=error.value=''
  photo.value=result.value=active.value=null
  viewed.value=crop.value=false
  close()
}
async function search() {
  if(wait.value || !photo.value) return
  error.value=''
  busy.value=true
  try {
    const body=new FormData()
    body.append('file',photo.value)
    body.append('operationId',operationId)
    const {data}=await api('/mes/orders/execution/candidates',{method:'POST',body,timeoutMs:120000})
    if(!data?.searchId || !Array.isArray(data.candidates)) throw new Error('未能核实查找结果，请重试。')
    result.value=data
  } catch(e){error.value=e.message}
  finally{busy.value=false}
}
function inspect(row) {
  viewed.value=false
  active.value=null
  error.value=''
  const url='/mes/orders/'+row.workorderId+'/artworks/'+row.artworkId+'/content'
  if (!Number.isSafeInteger(row.workorderId) || !Number.isSafeInteger(row.artworkId) || row.artworkUrl!==url) {
    error.value='候选图稿与原单不符，请联系负责人核对。'
    return
  }
  active.value=row
  open(url,{originalOnly:true})
}
function chooseSource(row) {
  if(wait.value || !result.value) return
  if(row && row===active.value && viewed.value) {
    router.push({path:'/orders/new',query:{from:row.workorderId,searchId:result.value.searchId}})
  } else if(!row) {
    searchId.value=result.value.searchId
    reset()
  }
}
onBeforeUnmount(reset)
</script>

<template>
  <details class="photo-lookup">
    <summary>用客户照片查找旧单</summary>
    <p>只在本厂查找。先对照原图，再决定是否办理续单。</p>
    <p v-if="searchId">本次未匹配，请重绘并上传新黑白稿。</p>
    <small v-if="wait" class="action-reason">{{wait}}</small>
    <div class="row">
      <label>拍照<input type="file" aria-label="拍摄客户照片" hidden capture="environment" accept="image/jpeg,image/png" :disabled="!!wait" @change="choose($event.target.files[0]);$event.target.value=''"></label>
      <label>从相册选择<input type="file" aria-label="选择客户照片" hidden accept="image/jpeg,image/png" :disabled="!!wait" @change="choose($event.target.files[0]);$event.target.value=''"></label>
    </div>
    <img v-if="customer" :src="customer" alt="客户照片">
    <div v-if="photo && !result" class="row">
      <button type="button" :disabled="!!wait" @click="crop=true">裁剪客户照片</button>
      <button type="button" :disabled="!!wait" @click="search">查找历史图稿</button>
    </div>
    <PhotoCropDialog v-if="crop" :file="photo" @apply="choose($event)" @close="crop=false"/>
    <p v-if="error || imageError" role="alert">{{error || imageError}}</p>
    <template v-if="result">
      <p>{{result.advice}}</p>
      <article v-for="row in result.candidates" :key="row.artworkId">
        <strong>流水号 {{row.serialNo}} · 图号 {{row.designNo}} · 相似度 {{row.similarity}}%</strong>
        <button type="button" :disabled="!!wait" @click="inspect(row)">查看候选原图</button>
        <img v-if="active===row && image" :src="image" alt="候选原图" @load="viewed=true">
        <small v-if="active!==row || !viewed" class="action-reason">请查看原图，核对客户照片和原订单。</small>
        <button type="button" :disabled="!!wait || active!==row || !viewed" @click="chooseSource(row)">核对相符，作为续单</button>
      </article>
      <button type="button" :disabled="!!wait" @click="chooseSource(null)">未匹配，转重绘</button>
    </template>
  </details>
</template>

<style scoped>
.photo-lookup { margin-bottom:12px; border:1px solid #cfdfd6; background:#fff; border-radius:7px; padding:12px; font-size:14px; overflow-wrap:anywhere }
summary { font-weight:600; cursor:pointer; line-height:26px }
.row { display:flex; flex-wrap:wrap; gap:8px }
label,button { display:inline-flex; align-items:center; justify-content:center; padding:6px 12px; min-height:40px; border:1px solid #c3d9cd; border-radius:6px; background:#fff; color:#145c48; font:inherit; cursor:pointer; box-sizing:border-box }
img { display:block; max-width:100%; max-height:45vh; margin:10px 0 }
article { display:grid; gap:8px; padding:12px 0; border-top:1px solid #c3d9cd }
button:disabled { opacity:.55 }
[role=alert] { color:#a02f20 }
</style>
