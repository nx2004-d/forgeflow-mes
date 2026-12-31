<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import PhotoCropDialog from '../components/PhotoCropDialog.vue'
import { isSupportedProgressImage } from '../progress-image-upload'

const props = defineProps({ saving:Boolean, finishing:Boolean, saveError:String,
  productionType:String, typeSaving:Boolean, captureBlocked:Boolean, blockedReason:String })
const emit = defineEmits(['close','confirm'])
const camera = ref(null), album = ref(null)
const remark = ref('')
const drafts = ref([]), uploadError = ref('')
const cropDraftId = ref(null)
const cropDraft = computed(() => drafts.value.find(draft => draft.id===cropDraftId.value) || null)
let nextPhotoId = 0

const locked = computed(() => props.saving || props.finishing || props.typeSaving)
const canCapture = computed(() => !locked.value && !props.captureBlocked && !cropDraft.value)
const hasDrafts = computed(() => drafts.value.length>0)
const readyToSave = computed(() => canCapture.value && Boolean(props.productionType) && hasDrafts.value)
const saveReason = computed(() => {
  if (cropDraft.value) return '正在裁剪，请先确认或取消裁剪。'
  if (props.blockedReason) return props.blockedReason
  if (!canCapture.value) return '照片暂时无法编辑，请核对待传照片和报工记录。'
  if (!props.productionType) return '请先选择样品或大货。'
  return hasDrafts.value ? '' : '请先拍照或从相册选择照片。'
})

function chooseFiles(input) {
  if (props.productionType && canCapture.value) input?.click()
}

function selectFiles(event) {
  const files = Array.from(event.target.files || [])
  event.target.value = ''
  if (!files.length || !canCapture.value || !props.productionType) return
  const supported = files.filter(file => file.size>0 && isSupportedProgressImage(file))
  const rejected = files.length-supported.length
  uploadError.value = rejected ? '有 ' + rejected + ' 张未添加，请选择 10 MB 以内的 JPG 或 PNG 图片' : ''
  drafts.value.push(...supported.map(file => ({ id:++nextPhotoId, file, url:URL.createObjectURL(file) })))
}

function removePhoto(draft) {
  URL.revokeObjectURL(draft.url)
  drafts.value = drafts.value.filter(item => item.id!==draft.id)
}

function openCrop(draft) {
  if (canCapture.value) cropDraftId.value = draft.id
}

function closeCrop() {
  cropDraftId.value = null
}

function applyCrop(file) {
  const draft = cropDraft.value
  closeCrop()
  if (!draft || !canCapture.value || file === draft.file) return
  const url = URL.createObjectURL(file)
  URL.revokeObjectURL(draft.url)
  draft.file = file
  draft.url = url
}

function capturePayload() {
  return {
    productionType:props.productionType, remark:remark.value.trim(), files:drafts.value.map(draft => draft.file)
  }
}

function confirm() {
  if (readyToSave.value) emit('confirm',capturePayload())
}
function clearDrafts() {
  closeCrop()
  for (const draft of drafts.value) URL.revokeObjectURL(draft.url)
  drafts.value = []
  remark.value = ''
  uploadError.value = ''
}

defineExpose({capturePayload,clearDrafts,hasDrafts,readyToSave,saveReason})
onBeforeUnmount(clearDrafts)
</script>

<template>
  <input ref="camera" type="file" accept="image/jpeg,image/png" capture="environment" hidden aria-label="印刷图片相机" @change="selectFiles">
  <input ref="album" type="file" accept="image/jpeg,image/png" multiple hidden aria-label="印刷图片相册" @change="selectFiles">

  <section class="capture-panel" aria-label="添加印刷照片">
      <template v-if="productionType">
        <div class="capture-media">
          <el-button :disabled="!canCapture" @click="chooseFiles(camera)">拍照</el-button>
          <el-button type="primary" :disabled="!canCapture" @click="chooseFiles(album)">从相册选多张</el-button>
          <small v-if="!canCapture" class="action-reason action-reason--row" role="status">{{ saveReason }}</small>
        </div>
        <label class="capture-remark">
          备注（选填）
          <textarea v-model="remark" maxlength="200" rows="2" :disabled="!canCapture"></textarea>
        </label>
      </template>
      <small v-else class="action-reason" role="status">{{ saveReason }}</small>
      <p v-if="uploadError" class="capture-error" role="alert">{{ uploadError }}</p>
      <p v-if="saveError" class="capture-error" role="alert">{{ saveError }}</p>

      <p v-if="drafts.length" class="capture-context" role="status">已选 {{ drafts.length }} 张照片</p>
      <ol v-if="drafts.length" class="capture-list">
        <li v-for="(draft,index) in drafts" :key="draft.id" class="capture-card">
          <div class="capture-card-head">
            <span>{{ draft.file.name }}</span>
            <button type="button" class="capture-text" :aria-label="'裁剪照片 '+(index+1)" :disabled="!canCapture" @click="openCrop(draft)">裁剪</button>
            <button type="button" class="capture-text" :aria-label="'移除照片 '+(index+1)" :disabled="!canCapture" @click="removePhoto(draft)">移除</button>
          </div>
          <small v-if="!canCapture" class="action-reason">{{ saveReason }}</small>
          <figure class="capture-image">
            <img :src="draft.url" :alt="'待保存的印刷照片 '+(index+1)">
          </figure>
        </li>
      </ol>
      <div class="capture-actions">
        <el-button :disabled="locked || Boolean(cropDraft)" @click="emit('close')">收起添加照片</el-button>
        <el-button :disabled="!readyToSave" :loading="saving" @click="confirm">保存照片</el-button>
        <small v-if="saveReason && (hasDrafts || (productionType && canCapture))" class="action-reason action-reason--row" role="status">{{ saveReason }}</small>
      </div>
  </section>
  <PhotoCropDialog :file="cropDraft?.file" :preserve-detail="true" @apply="applyCrop" @close="closeCrop" />
</template>

<style scoped>
.capture-panel { overflow-wrap:anywhere; margin-top:10px; padding:10px 0 0; border-top:1px solid #dfe7df; }
.capture-context,.capture-error { margin:6px 0; font-size:13px; color:#55685c; }
.capture-error { color:#893b25; }
.capture-remark { display:grid; gap:4px; margin-top:7px; min-width:0; }
.capture-remark textarea { min-width:0; width:100%; padding:5px 7px; border:1px solid #cbdace; border-radius:7px; color:#243b2d; background:#fff; font:inherit; font-size:16px; }
.capture-media,.capture-actions { display:flex; flex-wrap:wrap; gap:6px; margin-top:7px; }
.capture-actions { justify-content:flex-end; }
.capture-media :deep(.el-button),.capture-actions :deep(.el-button) { margin-left:0; min-height:44px; }
.capture-list { list-style:none; margin:6px 0; padding:0; }
.capture-card { padding:7px; margin-bottom:6px; border:1px solid #dfe7df; border-radius:8px; }
.capture-card-head { display:flex; gap:5px 7px; align-items:center; flex-wrap:wrap; }
.capture-card-head span { flex:1; min-width:0; }
.capture-image { width:fit-content; max-width:100%; margin:0 auto; }
.capture-image img { display:block; max-width:100%; max-height:128px; object-fit:contain; }
.capture-text { min-width:44px; min-height:44px; padding:3px 2px; border:none; color:#16543c; background:none; text-decoration:underline; font:inherit; cursor:pointer; }
</style>
