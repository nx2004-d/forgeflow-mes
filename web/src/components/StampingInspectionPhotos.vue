<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import { progressImageJournal } from '../progress-image-journal'
import { isSupportedProgressImage } from '../progress-image-upload'
import { useSession } from '../session'
import InspectionBatchPhotoList from './InspectionBatchPhotoList.vue'
import PhotoCropDialog from './PhotoCropDialog.vue'

const props = defineProps({
  orderId: { type:[Number,String], required:true },
  attemptNo: { type:[Number,String], required:true },
  batchNo: { type:String, required:true },
  disabled: Boolean,
  disabledReason: String
})
const emit = defineEmits(['ready'])
const session = useSession()
const path = `/mes/stamping/orders/${props.orderId}/inspection-photos`
const batch = { batchNo:props.batchNo, attemptNo:props.attemptNo }
const journal = progressImageJournal(session.user?.userId || session.user?.userName, `stamping:${props.orderId}:${batch.attemptNo}:${batch.batchNo}`)
const camera = ref(null), album = ref(null), crop = ref(null)
const file = ref(null), preview = ref(''), previewReady = ref(false), previewFailed = ref(false)
const photos = ref([]), pending = ref(null)
const restoring = ref(true), reading = ref(true), uploading = ref(false)
const listError = ref(''), uploadError = ref('')
const busy = computed(() => restoring.value || reading.value || uploading.value)
const busyReason = computed(() => uploading.value ? '正在上传本批照片，请稍候。'
  : restoring.value || reading.value ? '正在读取本批照片，请稍候。' : props.disabled ? props.disabledReason : '')
const previewReason = computed(() => {
  if (busyReason.value) return busyReason.value
  if (crop.value) return '请先完成或取消裁剪。'
  if (previewFailed.value) return pending.value ? '原照片无法预览，请重新打开该订单。' : '照片无法打开，请重新选择。'
  return previewReady.value ? '' : '正在生成预览，请稍候再上传。'
})
const canSelect = computed(() => !props.disabled && !busy.value && !pending.value)
const ready = computed(() => photos.value.length > 0 && !busy.value && !file.value && !pending.value)
let disposed = false

function isPhoto(photo) {
  return /^[1-9]\d*$/.test(String(photo?.photoId || ''))
}

async function loadPhotos() {
  reading.value = true
  listError.value = ''
  try {
    const { data } = await api(path, { query:batch })
    if (!Array.isArray(data) || data.some(photo => !isPhoto(photo))) throw new Error('无法识别已上传的照片。')
    if (!disposed) photos.value = data
  } catch (err) {
    if (!disposed) listError.value = err.message
  } finally {
    if (!disposed) reading.value = false
  }
}

async function recoverUpload() {
  try {
    const record = await journal.read()
    if (!disposed && record) {
      pending.value = record
      file.value = record.file
    }
  } catch {
    if (!disposed) uploadError.value = '无法读取本机保留的上传照片。'
  } finally {
    if (!disposed) restoring.value = false
  }
}

function choose(event) {
  const selected = event.target.files?.[0]
  event.target.value = ''
  if (!selected || !canSelect.value) return
  if (!isSupportedProgressImage(selected) || selected.size === 0) {
    uploadError.value = '请选择 10 MB 以内的 JPEG 或 PNG 照片。'
    return
  }
  uploadError.value = ''
  file.value = selected
}

function clearSelection() {
  if (!canSelect.value) return
  file.value = null
  uploadError.value = ''
}

function applyCrop(cropped) {
  if (canSelect.value) file.value = cropped
  crop.value = null
}

async function upload() {
  if (props.disabled || busy.value || crop.value || !file.value || !previewReady.value) return
  uploading.value = true
  uploadError.value = ''
  let record
  try {
    record = pending.value || await journal.prepare(file.value, batch)
    pending.value = record
    const form = new FormData()
    form.append('batchNo', batch.batchNo)
    form.append('attemptNo', String(batch.attemptNo))
    form.append('operationId', record.operationId)
    form.append('file', record.file, record.file.name)
    const { data } = await api(path, { method:'POST', body:form, timeoutMs:120000 })
    if (!isPhoto(data)) throw new Error('上传结果尚未确认，请重试原照片。')
    await journal.clear(record)
    if (!disposed) {
      photos.value = [...photos.value.filter(photo => String(photo.photoId) !== String(data.photoId)), data]
      pending.value = file.value = null
    }
  } catch (err) {
    if (record && !err.uncertain && err.code >= 400 && err.code < 500 && err.code !== 401) {
      try {
        await journal.clear(record)
        pending.value = null
      } catch {
        if (!disposed) uploadError.value = '无法清除原上传记录，请重试。'
        return
      }
    }
    if (!disposed) uploadError.value = err.message
  } finally {
    if (!disposed) uploading.value = false
  }
}

watch(file, selected => {
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = selected ? URL.createObjectURL(selected) : ''
  previewReady.value = false
  previewFailed.value = false
})
watch(ready, value => emit('ready', value), { immediate:true })
onMounted(() => { void loadPhotos(); void recoverUpload() })
onBeforeUnmount(() => { disposed = true; if (preview.value) URL.revokeObjectURL(preview.value) })
</script>

<template>
  <section class="batch-photo" aria-label="本批品检照片">
    <h3>本批品检照片</h3>
    <input ref="camera" type="file" accept="image/jpeg,image/png" capture="environment" aria-label="拍摄品检照片" hidden @change="choose">
    <input ref="album" type="file" accept="image/jpeg,image/png" aria-label="选择品检照片" hidden @change="choose">
    <div class="batch-photo-actions">
      <button type="button" :disabled="!canSelect" @click="camera?.click()">拍照</button>
      <button type="button" :disabled="!canSelect" @click="album?.click()">从相册选择</button>
    </div>
    <small v-if="!canSelect" class="action-reason" role="status">{{ busyReason || '原照片上传结果待确认，请先重试原照片上传。' }}</small>
    <p v-else-if="photos.length" class="batch-photo-success" role="status">已上传 {{ photos.length }} 张品检照片</p>
    <p v-else-if="!file">上传本批照片后可判定并保存。</p>
    <div v-if="listError" class="batch-photo-error" role="alert">
      {{ listError }} <button type="button" :disabled="busy || disabled" @click="loadPhotos">重试读取照片</button>
    </div>
    <InspectionBatchPhotoList v-if="photos.length" :order-id="orderId" :photos="photos" />
    <figure v-if="preview" class="batch-photo-preview">
      <img :src="preview" alt="待上传品检照片" @load="previewReady = true" @error="previewReady = false; previewFailed = true">
      <figcaption>{{ file?.name }}</figcaption>
      <div class="batch-photo-actions">
        <button v-if="!pending" type="button" :disabled="!canSelect || previewFailed" @click="crop = file">裁剪照片</button>
        <button v-if="!pending" type="button" :disabled="!canSelect" @click="clearSelection">取消选择</button>
        <button class="upload-photo" type="button" :disabled="busy || disabled || !!crop || !previewReady" @click="upload">
          {{ uploading ? '正在上传照片…' : pending ? '重试原照片上传' : '确认上传照片' }}
        </button>
      </div>
      <small v-if="previewReason" class="action-reason" role="status">{{ previewReason }}</small>
    </figure>
    <p v-if="uploadError" class="batch-photo-error" role="alert">{{ uploadError }}</p>
    <PhotoCropDialog :file="crop" @apply="applyCrop" @close="crop = null" />
  </section>
</template>

<style scoped>
.batch-photo { display:grid; gap:7px; margin:0 0 10px; padding:9px; border:1px solid #d7e3db; border-radius:7px; background:#fafcfb; }
.batch-photo h3, .batch-photo p, .batch-photo figure { margin:0; font-size:13px; }
.batch-photo h3 { font-size:14px; }
.batch-photo-actions { display:flex; flex-wrap:wrap; gap:6px; }
.batch-photo button { min-height:44px; padding:4px 9px; border:1px solid #cbdad0; border-radius:6px; background:#fff; color:#145d52; font:inherit; }
.batch-photo button.upload-photo { border-color:#145d52; background:#145d52; color:#fff; }
.batch-photo button:disabled { opacity:.5; }
.batch-photo-success { color:#24614a; }
.batch-photo-error { color:#922f28; overflow-wrap:anywhere; }
.batch-photo-preview { display:grid; gap:6px; }
.batch-photo-preview img { display:block; max-width:100%; max-height:165px; object-fit:contain; margin-inline:auto; }
.batch-photo-preview figcaption { color:#476057; overflow-wrap:anywhere; }
</style>
