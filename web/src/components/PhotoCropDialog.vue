<script setup>
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { adjustPhotoCrop, applyPhotoCrop, fullPhotoBounds, photoCropMime, photoUploadMaxBytes } from '../photo-crop'

const props = defineProps({
  file: { type:Object, default:null },
  preserveDetail: { type:Boolean, default:true },
  dialogContainer: Object
})
const emit = defineEmits(['apply', 'close'])
const corners = [
  { id:'nw', label:'调整左上角' }, { id:'ne', label:'调整右上角' },
  { id:'sw', label:'调整左下角' }, { id:'se', label:'调整右下角' }
]
const keyboardDirections = { ArrowLeft:[-1,0], ArrowRight:[1,0], ArrowUp:[0,-1], ArrowDown:[0,1] }
const instructionsId = useId()
const surface = ref(null), image = ref(null), src = ref('')
const bounds = ref({ ...fullPhotoBounds }), ready = ref(false), applying = ref(false), error = ref('')
let generation = 0, gesture = null

const selectionStyle = computed(() => ({
  left:`${bounds.value.left * 100}%`, top:`${bounds.value.top * 100}%`,
  width:`${(bounds.value.right - bounds.value.left) * 100}%`, height:`${(bounds.value.bottom - bounds.value.top) * 100}%`
}))

function reclaimSource() {
  if (src.value) URL.revokeObjectURL(src.value)
  src.value = ''
}

watch(() => props.file, file => {
  generation++
  gesture = null
  reclaimSource()
  bounds.value = { ...fullPhotoBounds }
  ready.value = false
  applying.value = false
  error.value = ''
  if (!file) return
  if (!photoCropMime(file) || file.size <= 0 || file.size > photoUploadMaxBytes) {
    error.value = '请选择 10 MB 以内的 JPEG 或 PNG 照片。'
    return
  }
  src.value = URL.createObjectURL(file)
}, { immediate:true })

function imageReady(event) {
  const decoded = event.currentTarget
  if (decoded.src !== src.value) return
  ready.value = decoded.naturalWidth > 0 && decoded.naturalHeight > 0
}

function imageFailed(event) {
  if (event.currentTarget.src !== src.value) return
  ready.value = false
  error.value = '照片无法打开，请重新选择。'
}

function reset() {
  gesture = null
  bounds.value = { ...fullPhotoBounds }
  if (ready.value) error.value = ''
}

function cancel() {
  generation++
  emit('close')
}

function startGesture(event, handle) {
  if (!ready.value || applying.value || gesture || event.button !== 0) return
  const box = surface.value.getBoundingClientRect()
  if (!box.width || !box.height) return
  gesture = { id:event.pointerId, handle, box, bounds:bounds.value, x:event.clientX, y:event.clientY }
  surface.value.setPointerCapture(event.pointerId)
}

function adjust(initial, handle, dx, dy, box) {
  bounds.value = adjustPhotoCrop(initial, handle, dx / box.width, dy / box.height,
    Math.min(.25, 56 / box.width), Math.min(.25, 56 / box.height))
  error.value = ''
}

function movePointer(event) {
  if (event.pointerId !== gesture?.id) return
  const { bounds:initial, handle, box, x, y } = gesture
  adjust(initial, handle, event.clientX - x, event.clientY - y, box)
}

function endGesture(event) {
  if (event.pointerId === gesture?.id) gesture = null
}

function finishGesture(event) {
  movePointer(event)
  endGesture(event)
}

function keyAdjust(event, handle) {
  const direction = keyboardDirections[event.key]
  if (!direction || !ready.value || applying.value) return
  event.preventDefault()
  event.stopPropagation()
  const step = event.shiftKey ? 12 : 2
  const box = surface.value.getBoundingClientRect()
  if (box.width && box.height) adjust(bounds.value, handle, direction[0] * step, direction[1] * step, box)
}

async function apply() {
  if (!props.file || !ready.value || applying.value) return
  applying.value = true
  error.value = ''
  const attempt = generation
  try {
    const result = await applyPhotoCrop(props.file, bounds.value, image.value, props.preserveDetail)
    if (attempt === generation) emit('apply', result)
  } catch (cause) {
    if (attempt === generation) error.value = cause instanceof Error ? cause.message : '裁剪失败，请重试。'
  } finally {
    if (attempt === generation) applying.value = false
  }
}

onBeforeUnmount(() => { generation++; reclaimSource() })
</script>

<template>
  <el-dialog :model-value="Boolean(file)" title="裁剪照片" destroy-on-close
    :append-to="dialogContainer || 'body'" :append-to-body="!dialogContainer"
    width="min(660px, calc(100% - 20px))" top="4vh" :close-on-click-modal="false" :before-close="cancel">
    <p :id="instructionsId" class="photo-crop-instructions">拖动边角调整范围，拖动框内移动。可用方向键微调。</p>
    <div v-if="src" class="photo-crop-workspace" :aria-busy="!ready && !error">
      <div ref="surface" class="photo-crop-surface" data-testid="photo-crop-surface"
        @pointermove="movePointer" @pointerup="finishGesture" @pointercancel="endGesture" @lostpointercapture="endGesture">
        <img :key="src" ref="image" :src="src" class="photo-crop-image" alt="待裁剪照片" draggable="false"
          @load="imageReady" @error="imageFailed">
        <div v-if="ready" class="photo-crop-selection" :style="selectionStyle" data-testid="photo-crop-selection"
          role="group" tabindex="0" aria-label="移动裁剪框" :aria-describedby="instructionsId"
          @pointerdown.prevent="startGesture($event, 'move')" @keydown="keyAdjust($event, 'move')">
          <button v-for="corner in corners" :key="corner.id" :class="['photo-crop-handle', 'photo-crop-handle-' + corner.id]"
            type="button" :data-testid="'photo-crop-' + corner.id" :aria-label="corner.label" :aria-describedby="instructionsId"
            @pointerdown.stop.prevent="startGesture($event, corner.id)" @keydown="keyAdjust($event, corner.id)"></button>
        </div>
      </div>
    </div>
    <p v-if="error" class="photo-crop-error" role="alert">{{ error }}</p>
    <small v-if="!ready || applying" class="action-reason" role="status">
      {{ applying ? '正在生成裁剪照片，请稍候。' : error ? '照片无法读取，请取消裁剪后重新选图。' : '正在读取照片，请等图片显示后再裁剪。' }}
    </small>
    <template #footer>
      <div class="photo-crop-actions">
        <el-button :disabled="!ready || applying" @click="reset">重置</el-button>
        <el-button @click="cancel">取消</el-button>
        <el-button type="primary" :disabled="!ready" :loading="applying" @click="apply">应用裁剪</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.photo-crop-instructions { margin: 0 0 10px; color: #456053; font-size: 13px; line-height: 1.55; }
.photo-crop-workspace { display: flex; justify-content: center; align-items: center; background: #17231d; border-radius: 8px; overflow: hidden; }
.photo-crop-surface { position: relative; max-width: 100%; overflow: hidden; touch-action: none; user-select: none; }
.photo-crop-image { display: block; max-width: 100%; max-height: min(52vh, 460px); max-height: min(52dvh, 460px); image-orientation: from-image; }
.photo-crop-selection { position: absolute; box-sizing: border-box; border: 2px solid #fff; box-shadow: 0 0 0 180vmax rgb(14 24 18 / .58); cursor: move; }
.photo-crop-selection:focus-visible { outline: 2px solid #47eaa0; outline-offset: -5px; }
.photo-crop-handle { position: absolute; width: 44px; height: 44px; padding: 0; background: transparent; border: 0; }
.photo-crop-handle::after { content: ''; position: absolute; width: 17px; height: 17px; border: 0 solid #b8ffdb; }
.photo-crop-handle:focus-visible { outline: 2px solid #47eaa0; outline-offset: -3px; }
.photo-crop-handle-nw, .photo-crop-handle-ne { top: 0; }
.photo-crop-handle-sw, .photo-crop-handle-se { bottom: 0; }
.photo-crop-handle-nw, .photo-crop-handle-sw { left: 0; }
.photo-crop-handle-ne, .photo-crop-handle-se { right: 0; }
.photo-crop-handle-nw::after, .photo-crop-handle-ne::after { top: 0; border-top-width: 3px; }
.photo-crop-handle-sw::after, .photo-crop-handle-se::after { bottom: 0; border-bottom-width: 3px; }
.photo-crop-handle-nw::after, .photo-crop-handle-sw::after { left: 0; border-left-width: 3px; }
.photo-crop-handle-ne::after, .photo-crop-handle-se::after { right: 0; border-right-width: 3px; }
.photo-crop-handle-nw, .photo-crop-handle-se { cursor: nwse-resize; }
.photo-crop-handle-ne, .photo-crop-handle-sw { cursor: nesw-resize; }
.photo-crop-error, .photo-crop-progress { margin: 10px 0 0; font-size: 13px; }
.photo-crop-error { color: #a3281d; }
.photo-crop-progress { color: #456053; }
.photo-crop-actions { display: flex; align-items: center; justify-content: flex-end; gap: 8px; text-align: left; }
.photo-crop-actions :deep(.el-button) { margin: 0; min-height: 44px; }
.photo-crop-actions :deep(.el-button:first-child) { margin-right: auto; }
</style>
