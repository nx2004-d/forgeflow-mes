<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { scanSummary } from '../scan-order'

const props = defineProps({ order:{ type:Object, required:true } })
const summary = computed(() => scanSummary(props.order))
const preview = ref(''), error = ref('')
const artwork = computed(() => {
  const path = '/mes/routes/orders/' + props.order.workorderId + '/lots/artwork'
  return props.order.artworkUrl === path ? path : ''
})
let pending
function release() {
  pending?.abort()
  if (preview.value) URL.revokeObjectURL(preview.value)
  preview.value = error.value = ''
}
async function thumbnail() {
  release()
  if (!artwork.value) return
  const request = pending = new AbortController()
  try {
    const image = await api(artwork.value, { query:{ thumbnail:true }, responseType:'blob', signal:request.signal })
    if (request.signal.aborted) return
    if (!(image instanceof Blob) || !image.type.startsWith('image/')) throw new Error()
    preview.value = URL.createObjectURL(image)
  } catch {
    if (!request.signal.aborted) error.value = '当前图稿读取失败，请恢复网络后重试。'
  }
}
watch(() => props.order, thumbnail, { immediate:true })
onBeforeUnmount(release)
</script>
<template>
  <section class="scan-result" aria-label="扫码核对">
    <div class="scan-heading">
      <img v-if="preview" :src="preview" alt="当前核定图稿">
      <div>
        <strong>流水号 {{ order.serialNo }} · {{ order.designNo || '图号待核对' }}</strong>
        <p>当前工序 {{ order.name || '待核对' }} · 本阶段 {{ order.required ?? '待核对' }} 件</p>
        <small v-if="!artwork" class="action-reason">当前无可查看的核定图稿，请联系开单员核对。</small>
        <template v-else-if="error">
          <small class="action-reason">{{error}}</small>
          <button type="button" @click="thumbnail">重试图稿</button>
        </template>
        <small v-else>{{order.revision ? '第 ' + order.revision + ' 版 · ' : ''}}{{preview ? '当前核定图稿' : '正在加载缩略图…'}}</small>
      </div>
    </div>
    <p v-for="row in summary.batches" :key="row.id">批次 {{row.label}} · {{row.stage}} · {{row.quantity ?? '待核对'}} 件 · {{row.state}}</p>
    <p v-if="!summary.batches.length">暂无可见批次，请核对工序和派单。</p>
    <p v-if="summary.next"><strong>下一步</strong>　{{summary.next}}</p>
    <p v-if="summary.reason" class="action-reason">{{summary.reason}}</p>
    <small>扫码仅查单，未接单、未报工。请核对实物后再操作。</small>
    <slot />
  </section>
</template>
<style scoped>
.scan-result { margin:12px 0; padding:12px; border:1px solid #bed8ca; border-radius:12px; background:#f4faf6; overflow-wrap:anywhere }
.scan-heading { display:flex; align-items:center; gap:12px }
.scan-heading img { width:78px; height:78px; object-fit:contain; background:#fff; border-radius:8px }
.scan-result p { margin:5px 0 }
.scan-result small { display:block; line-height:1.5 }
.scan-result small:not(.action-reason) { color:#48675b }
</style>
