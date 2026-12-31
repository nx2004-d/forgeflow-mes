<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import { useSession } from '../session'
import { progressImageJournal } from '../progress-image-journal'
import { isSupportedProgressImage } from '../progress-image-upload'
import PhotoCropDialog from './PhotoCropDialog.vue'

const props = defineProps({
  orderId:{type:[String,Number],required:true}, version:Number, purpose:{type:String,required:true},
  readonly:Boolean, disabled:Boolean, disabledReason:String, lot:Object
})
const photoId = defineModel({type:[String, Number]})
const title = {INSPECT:'专检照片',PACKAGING:'成品照片',SHIPMENT:'发货照片',COMPLAINT:'问题照片'}[props.purpose]
const path = props.lot ? '/mes/routes/orders/'+props.orderId+'/lots/photos' : '/mes/shipping/orders/'+props.orderId+'/photos'
const session = useSession()
const operatorId = session.user.userId
const scope = ['shipping',props.orderId,props.purpose,props.version]
if (props.lot) scope.push(props.lot.revision,props.lot.stageId,props.lot.attemptNo,props.lot.lotId)
const journal = progressImageJournal(operatorId, scope.join(':'))
const camera = ref(), album = ref(), file = ref(), pending = ref(), crop = ref(false)
const original = ref(''), preview = ref(''), error = ref(''), ready = ref(false)
defineExpose({hasDraft:computed(()=>!!file.value || !!pending.value)})
const waiting = ref(''), busy = computed(() => !!waiting.value || props.disabled)
const reason = computed(() => waiting.value || (props.disabled ? props.disabledReason || '请先核对本单状态。'
  : pending.value ? '上次上传结果待确认，请重试原照片上传。' : file.value && !ready.value ? '请等待预览加载，打不开时请重新选择。' : ''))
let disposed = false
function choose(event) {
  const selected = event.target.files?.[0]
  event.target.value = ''
  if (!selected || pending.value || busy.value) return
  if (!selected.size || !isSupportedProgressImage(selected)) { error.value = '请选择 10 MB 以内的 JPEG 或 PNG 照片。'; return }
  error.value = ''
  file.value = selected
  photoId.value = null
}
watch(file, value => {
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = value ? URL.createObjectURL(value) : ''
  ready.value = false
})
function closeImage() {
  if (original.value) URL.revokeObjectURL(original.value)
  original.value = ''
}
watch(photoId, closeImage)
async function view() {
  if (waiting.value || !/^[1-9]\d*$/.test(String(photoId.value))) return
  waiting.value = '正在读取原图…'
  error.value = ''
  const id = photoId.value
  try {
    const blob = await api(path + '/' + id, {responseType:'blob'})
    if (!blob?.type?.startsWith('image/')) throw new Error('原图格式无效，请联系负责人核对。')
    if (!disposed && photoId.value === id) original.value = URL.createObjectURL(blob)
  } catch (e) { error.value = e.message }
  finally { waiting.value = '' }
}
onMounted(async () => {
  if (props.readonly || photoId.value) return
  waiting.value = '正在检查上次上传…'
  try {
    const record = await journal.read()
    if (disposed || !record) return
    pending.value = record
    file.value = record.file
  } catch { error.value = '上次上传记录读取失败，请重开此订单后再试。' }
  finally { waiting.value = '' }
})
async function upload() {
  if (busy.value || props.readonly || !file.value || !ready.value || crop.value) return
  waiting.value = '正在上传' + title + '，请稍候。'
  error.value = ''
  try {
    const record = pending.value || await journal.prepare(file.value)
    if (sessionStorage.getItem('forgeflow-shipping-user') !== String(operatorId)) {
      await journal.clear(record)
      return
    }
    if (disposed || session.user?.userId !== operatorId) return
    pending.value = record
    const body = new FormData()
    body.append('file',record.file,record.file.name)
    body.append('operationId',record.operationId)
    body.append('expectedVersion',String(props.version))
    body.append('purpose',props.purpose)
    if (props.lot) for (const field of ['revision','stageId','attemptNo','lotId']) {
      if (props.lot[field] != null) body.append(field,String(props.lot[field]))
    }
    const { data } = await api(path,{ method:'POST',body,timeoutMs:120000 })
    if (!/^[1-9]\d*$/.test(String(data?.photoId)) || data.contentUrl !== path + '/' + data.photoId)
      throw new Error('上传结果未核实，请重试原照片上传。')
    if (disposed) return
    await journal.clear(record)
    if (disposed) return
    photoId.value = data.photoId
    pending.value = file.value = null
  } catch (e) {
    if (pending.value && !e.uncertain && e.code >= 400 && e.code < 500 && e.code !== 401) {
      try { await journal.clear(pending.value); pending.value = null }
      catch { error.value = '无法更新本机上传记录，请重试。'; return }
    }
    error.value = e.message
  } finally { waiting.value = '' }
}
onBeforeUnmount(() => {
  disposed = true
  closeImage()
  if (preview.value) URL.revokeObjectURL(preview.value)
})
</script>

<template>
  <section class="evidence" :aria-label="title">
    <div class="actions">
      <strong>{{ title }}</strong>
      <button v-if="photoId" type="button" :disabled="!!waiting" @click="view">查看{{ title }}原图</button>
      <template v-if="!readonly">
        <input ref="camera" type="file" accept="image/jpeg,image/png" capture="environment" :aria-label="'拍摄'+title" hidden @change="choose">
        <input ref="album" type="file" accept="image/jpeg,image/png" :aria-label="'选择'+title" hidden @change="choose">
        <button type="button" :disabled="busy || !!pending" @click="camera.click()">拍照</button>
        <button type="button" :disabled="busy || !!pending" @click="album.click()">从相册选择</button>
      </template>
    </div>
    <p v-if="reason && !file" class="action-reason" role="status">{{ reason }}</p>
    <p v-if="error" role="alert">{{ error }}</p>
    <figure v-if="file">
      <p v-if="reason" class="action-reason" role="status">{{ reason }}</p>
      <img :src="preview" :alt="'待上传'+title" @load="ready = true" @error="error = '无法预览照片，请重新选择。'">
      <div class="actions">
        <template v-if="!pending">
          <button type="button" :disabled="busy || !ready" @click="crop = true">裁剪</button>
          <button type="button" :disabled="busy" @click="file = null">取消选择</button>
        </template>
        <button class="upload" type="button" :disabled="busy || !ready" @click="upload">{{ pending ? '重试原照片上传' : '上传'+title }}</button>
      </div>
    </figure>
    <PhotoCropDialog v-if="crop" :file="file" @apply="file = $event; crop = false" @close="crop = false" />
    <el-dialog :model-value="!!original" :title="title+'原图'" width="min(94vw, 1000px)" append-to-body @close="closeImage">
      <img v-if="original" :src="original" :alt="title+'原图'" style="display:block;max-width:100%;margin:auto">
    </el-dialog>
  </section>
</template>

<style scoped>
.evidence { display:grid; gap:6px; font-size:14px; min-width:0 }
figure, p { margin:0 }
.actions { display:flex; align-items:center; flex-wrap:wrap; gap:6px }
.actions button { min-height:40px; padding:5px 9px; border:1px solid #b9d2ca; border-radius:6px; color:#175e4a; background:#fff; font:inherit }
.actions .upload { background:#175e4a; color:white }
.actions button:disabled { opacity:.55 }
figure img { display:block; max-width:100%; max-height:160px; margin:4px 0 8px }
[role=alert] { color:#ae2a19; overflow-wrap:anywhere }
</style>
