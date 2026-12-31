<script setup>
import { onBeforeUnmount, ref, watch } from 'vue'
import { isSupportedProgressImage } from '../progress-image-upload'
import PhotoCropDialog from './PhotoCropDialog.vue'

const props = defineProps({ file:Object, disabled:Boolean, disabledReason:String })
const emit = defineEmits(['update:file','ready'])
const camera = ref(null), album = ref(null), cropFile = ref(null)
const preview = ref(''), error = ref('')

function releasePreview() {
  if (preview.value) URL.revokeObjectURL(preview.value)
}

watch(() => props.file, file => {
  releasePreview()
  preview.value = file ? URL.createObjectURL(file) : ''
  error.value = ''
  emit('ready', false)
}, { immediate:true })

function choose(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (!file || props.disabled) return
  if (!isSupportedProgressImage(file) || file.size === 0) {
    error.value = '请选择 10 MB 以内的 JPEG 或 PNG 照片。'
    return
  }
  error.value = ''
  emit('update:file', file)
}

function applyCrop(file) {
  if (!props.disabled && cropFile.value === props.file) emit('update:file', file)
  cropFile.value = null
}

function imageLoaded(event) {
  if (event.currentTarget.src === preview.value) emit('ready', true)
}

function imageFailed(event) {
  if (event.currentTarget.src !== preview.value) return
  error.value = '照片无法打开，请重新选择。'
  emit('ready', false)
}

onBeforeUnmount(releasePreview)
</script>

<template>
  <fieldset class="coating-proof-photo" :disabled="disabled">
    <legend>凭证照片</legend>
    <input ref="camera" type="file" accept="image/jpeg,image/png" capture="environment" aria-label="镀层凭证照片相机" hidden @change="choose">
    <input ref="album" type="file" accept="image/jpeg,image/png" aria-label="镀层凭证照片相册" hidden @change="choose">
    <div class="proof-photo-actions">
      <button type="button" @click="camera?.click()">拍照</button>
      <button type="button" @click="album?.click()">从相册选择</button>
      <button v-if="file" type="button" @click="cropFile = file">裁剪照片</button>
      <button v-if="file" type="button" @click="emit('update:file', null)">移除照片</button>
    </div>
    <small v-if="disabled" class="action-reason" role="status">{{ disabledReason }}</small>
    <p v-else-if="!file">请添加一张照片，再登记凭证。</p>
    <figure v-if="preview" class="proof-photo-preview">
      <img :key="preview" :src="preview" alt="待上传镀层凭证照片" @load="imageLoaded" @error="imageFailed">
      <figcaption>{{ file.name }}</figcaption>
    </figure>
    <p v-if="error" class="proof-photo-error" role="alert">{{ error }}</p>
  </fieldset>
  <PhotoCropDialog :file="cropFile" @apply="applyCrop" @close="cropFile = null" />
</template>

<style scoped>
.coating-proof-photo { display:grid; min-width:0; gap:8px; margin:0; padding:9px; border:1px solid #d1ddd4; border-radius:7px; }
.coating-proof-photo legend { font-size:13px; font-weight:700; }
.coating-proof-photo p, .coating-proof-photo figure { margin:0; font-size:12px; overflow-wrap:anywhere; }
.proof-photo-actions { display:flex; flex-wrap:wrap; gap:5px; }
.proof-photo-actions button { min-height:40px; padding:4px 8px; border:1px solid #c9d9cd; border-radius:6px;
  background:#fff; color:#1d5a43; font:inherit; cursor:pointer; }
.proof-photo-actions button:disabled { opacity:.55; cursor:default; }
.proof-photo-preview img { display:block; max-width:100%; max-height:165px; object-fit:contain; margin:0 auto 5px; }
.coating-proof-photo .proof-photo-error { color:#922f28; }
</style>
