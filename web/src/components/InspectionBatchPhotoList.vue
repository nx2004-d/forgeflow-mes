<script setup>
import { onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { useImagePreview } from '../image-preview'

const props = defineProps({
  orderId: { type:[Number,String], required:true },
  photos: { type:Array, required:true },
  submitted: Boolean
})
const thumbnails = ref({}), unavailable = ref({}), selected = ref(null)
const { url, error, loading, open, close } = useImagePreview()
let request = 0

function contentPath(photo) {
  if (!/^[1-9]\d*$/.test(String(props.orderId)) || !/^[1-9]\d*$/.test(String(photo.photoId))) {
    throw new Error('照片地址无法识别。')
  }
  return `/mes/stamping/orders/${props.orderId}/inspection-photos/${photo.photoId}`
}

function clear() {
  Object.values(thumbnails.value).forEach(value => URL.revokeObjectURL(value))
  thumbnails.value = {}
  unavailable.value = {}
  closePreview()
}

function closePreview() {
  selected.value = null
  close()
}

async function loadPhotos() {
  const current = ++request
  clear()
  await Promise.all(props.photos.map(async photo => {
    try {
      const blob = await api(contentPath(photo), { responseType:'blob', query:{ thumbnail:true } })
      if (!(blob instanceof Blob) || !blob.type.startsWith('image/')) throw new Error('照片无法预览。')
      if (current === request) thumbnails.value[photo.photoId] = URL.createObjectURL(blob)
    } catch {
      if (current === request) unavailable.value[photo.photoId] = true
    }
  }))
}

function openPhoto(photo, index) {
  selected.value = `品检照片 ${index + 1}`
  void open(contentPath(photo), { originalOnly:true, filename:photo.originalFilename || selected.value })
}

watch(() => [props.orderId, ...props.photos.map(photo => photo.photoId)], loadPhotos, { immediate:true })
onBeforeUnmount(() => { request++; clear() })
</script>

<template>
  <div v-if="photos.length" class="inspection-photo-list">
    <button v-for="(photo,index) in photos" :key="photo.photoId" type="button" class="inspection-photo-thumb"
      :aria-label="'查看' + (submitted ? '已提交' : '本批') + '品检照片 ' + (index + 1)" @click="openPhoto(photo,index)">
      <img v-if="thumbnails[photo.photoId]" :src="thumbnails[photo.photoId]" alt="">
      <span v-else>{{ unavailable[photo.photoId] ? '查看照片' : '加载中…' }}</span>
    </button>
    <el-dialog :model-value="!!selected" :title="selected || '品检照片'" width="min(780px, 94%)" append-to-body
      @update:model-value="value => { if (!value) closePreview() }">
      <p v-if="loading" role="status">正在读取原图…</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <img v-if="url" :src="url" :alt="selected" class="inspection-photo-full">
    </el-dialog>
  </div>
</template>

<style scoped>
.inspection-photo-list { display:flex; flex-wrap:wrap; gap:6px; }
.inspection-photo-thumb { width:66px; height:66px; padding:0; overflow:hidden; border:1px solid #d7e3db; border-radius:6px;
  background:#edf3ef; color:#476057; font-size:11px; cursor:zoom-in; }
.inspection-photo-thumb img { display:block; width:100%; height:100%; object-fit:contain; }
.inspection-photo-full { display:block; max-width:100%; max-height:75vh; object-fit:contain; margin:auto; }
</style>
