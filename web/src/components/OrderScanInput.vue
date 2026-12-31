<script setup>
import { nextTick, onBeforeUnmount, ref } from 'vue'
import { startCameraScan, stopCameraScan } from '../coloring-scan'
import { readQrPayload } from '../mould-intake'
import { scanTarget, scanError } from '../scan-order'
import ScanSearchField from './ScanSearchField.vue'

const props = defineProps({ disabled:Boolean })
const emit = defineEmits(['lookup','reset'])
const live = ref(false), reading = ref(false), video = ref(null), error = ref('')
let generation = 0
function close() {
  generation++
  if (live.value) stopCameraScan()
  live.value = reading.value = false
}
function reset(clearInput=false) {
  close()
  error.value = ''
  emit('reset',clearInput)
}
function accept(payload) {
  if (props.disabled) return
  close()
  const target = scanTarget(payload)
  if (target) emit('lookup', target)
  else error.value = '未识别到唯一有效的工单码。请只拍一张标签，或手动输入流水号。'
}
function fail(e) {
  close()
  error.value = scanError(e)
}
async function camera() {
  reset(true)
  const request = generation
  live.value = true
  await nextTick()
  if (request !== generation) return
  try {
    await startCameraScan(video, accept, { onError:fail })
  } catch (e) {
    if (request === generation) fail(e)
  }
}
async function photo(file) {
  reset(true)
  const request = generation
  reading.value = true
  try {
    const payload = await readQrPayload(file)
    if (request === generation) accept(payload)
  } catch (e) {
    if (request === generation) fail(e)
  }
}
onBeforeUnmount(close)
defineExpose({ reset })
</script>

<template>
  <div class="order-scan">
    <ScanSearchField label="扫码查单" live :disabled="disabled || reading" @open="reset" @select="photo" @live="camera">
      <slot />
    </ScanSearchField>
    <div v-if="live" class="finder">
      <div><video ref="video" playsinline muted /></div>
      <p>请将一张标签对准中心，保持稳定。</p>
      <button type="button" @click="close">关闭摄像头</button>
    </div>
    <small v-if="error || reading" class="action-reason" role="status">{{error || '正在本机识别图片，请稍候。'}}</small>
  </div>
</template>
<style scoped>
.order-scan { flex:1; min-width:0; overflow-wrap:anywhere }
.order-scan :deep(input) { width:100%; min-width:0; box-sizing:border-box }
.finder > div { position:relative }
.finder > div::after { content:''; position:absolute; inset:14%; border:2px solid white; border-radius:8px }
.finder video { display:block; width:100%; background:#14261d }
.finder p { font-size:13px }
.finder button { min-height:44px }
</style>
