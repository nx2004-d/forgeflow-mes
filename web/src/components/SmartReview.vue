<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { api } from '../api'

const props = defineProps({ stage:String, rows:Array, warnings:Array, action:String })
const emit = defineEmits(['finish'])
const dialog = ref(null)
const images = ref([]), unavailable = ref([])
const controller = new AbortController()
const owned = []
async function thumbnail(row, index) {
  const { signal } = controller
  if (row.imageUrl?.startsWith('blob:')) {
    images.value[index] = row.imageUrl
    return
  }
  try {
    const blob = row.loadImage ? await row.loadImage(signal)
      : row.imageUrl?.startsWith('/mes/') && await api(row.imageUrl, { query:{ thumbnail:true }, responseType:'blob', signal })
    if (signal.aborted || !blob) return
    const url = URL.createObjectURL(blob)
    owned.push(url)
    images.value[index] = url
  } catch { /* No fallback to an older image. */ }
  finally { if (!signal.aborted && !images.value[index]) unavailable.value[index] = true }
}
onMounted(() => {
  dialog.value.showModal()
  props.rows.forEach(thumbnail)
})
onBeforeUnmount(() => {
  controller.abort()
  owned.forEach(url => URL.revokeObjectURL(url))
  dialog.value.close()
})
</script>

<template>
  <dialog ref="dialog" class="smart-review" aria-labelledby="review-title"
    @keydown.enter.capture.stop.prevent @cancel.prevent="emit('finish', false)">
    <header><small>请按现场实物核对</small><h2 id="review-title">{{ stage }} · 提交前核对</h2></header>
    <div class="details">
      <article v-for="(row,i) in rows" :key="i">
        <div class="identity">
          <img v-if="images[i]" :src="images[i]" alt="本单图稿" @error="images[i]='';unavailable[i]=true">
          <small v-else class="missing">暂无缩略图</small>
          <div><strong>流水号 {{ row.serialNo || '待核对' }}</strong><p>{{ row.batch || '批次待核对' }}</p></div>
        </div>
        <small v-if="unavailable[i]" class="warning">缩略图不可用，请核对原工单或联系开单员。</small>
        <p v-if="row.detail">{{ row.detail }}</p>
        <div class="numbers">
          <span v-if="row.expected!=null">{{ row.expectedLabel || '计划 / 应收' }} <b>{{ row.expected }}</b> {{ row.unit || '件' }}</span>
          <span v-if="row.actual!=null" class="actual">本次 <b>{{ row.actual }}</b> {{ row.unit || '件' }}</span>
          <span v-if="row.good!=null">良品 <b>{{ row.good }}</b></span>
          <span v-if="row.bad!=null" :class="{warning:row.bad>0}">不良 <b>{{ row.bad }}</b></span>
        </div>
      </article>
      <p v-for="warning in warnings.filter(Boolean)" :key="warning" class="warning">{{ warning }}</p>
    </div>
    <footer>
      <button type="button" autofocus @click="emit('finish',false)">返回修改</button>
      <button class="commit" type="button" @click="emit('finish',true)">{{ action }}</button>
    </footer>
  </dialog>
</template>

<style scoped>
.smart-review { position:fixed; inset:0; margin:auto; width:min(440px,94vw); max-width:none; max-height:88dvh;
  border:none; border-radius:16px; padding:0; color:#19392e; background:white; text-align:left; font:15px/1.5 system-ui,sans-serif; overflow-wrap:anywhere; }
.smart-review[open] { display:flex; flex-direction:column; }
.smart-review::backdrop { background:#081d19a8; }
header,footer { padding:14px 16px; flex:none; }
h2,p { margin:0; font-size:inherit; }
h2 { font-size:19px; }
.details { padding:0 16px; overflow:auto; overscroll-behavior:contain; }
article { border-top:1px solid #dce6df; padding:12px 0; display:grid; gap:8px; }
.identity,footer,.numbers { display:flex; align-items:center; gap:10px; }
img,.missing { flex:none; width:58px; height:58px; object-fit:contain; border-radius:6px; background:#f4f6f5; }
.missing { display:grid; place-content:center; text-align:center; color:#526158; font-size:11px; }
.numbers { flex-wrap:wrap; background:#edf6f1; border-radius:8px; padding:8px 10px; justify-content:space-between; }
.numbers b { font-size:18px; font-variant-numeric:tabular-nums; }
.actual { color:#086445; }
.warning { color:#952f12; font-weight:600; background:#fff2e7; padding:9px; border-radius:6px; margin-bottom:6px; }
footer { border-top:1px solid #e1e9e5; padding-bottom:max(14px,env(safe-area-inset-bottom)); }
button { background:white; border:1px solid #aac2b7; border-radius:9px; min-height:48px; padding:8px 12px; font:inherit; color:inherit; cursor:pointer; }
.commit { flex:1; border-color:#126149; background:#126149; color:white; font-weight:700; }
</style>
