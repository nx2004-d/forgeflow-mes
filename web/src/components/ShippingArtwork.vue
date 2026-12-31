<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api'
import ImageGallery from './ImageGallery.vue'

const props = defineProps({
  workorderId:{ type:[Number, String], required:true },
  serialNo:[Number,String],
  orders:Array,
  artworks:{ type:Array, required:true },
  compact:Boolean,
  blocked:Boolean,
  selected:[Number, String],
  selectable:Boolean
})
const emit = defineEmits(['select','gallery-close'])
const thumbs = ref({})
const cell = ref(null)
const gallery = ref(null)
const visible = ref(!props.compact)
let observer
onMounted(() => {
  if (!props.compact) return
  if (!window.IntersectionObserver) {
    visible.value = true
    return
  }
  observer = new IntersectionObserver(entries => {
    if (entries.some(entry => entry.isIntersecting)) {
      visible.value = true
      observer.disconnect()
    }
  })
  observer.observe(cell.value)
})
onBeforeUnmount(() => observer?.disconnect())
const imageViewer=ref(null)
const cover = computed(() => props.artworks.find(item => String(item.artworkId) === String(props.selected)) || props.artworks[0])
const images = computed(() => props.compact && cover.value ? [cover.value] : props.artworks)

function contentPath(item, id=props.workorderId) {
  const orderId = String(id), artworkId = String(item.artworkId)
  const prefix = '/mes/shipping/orders/' + orderId + '/artworks/' + artworkId
  if (!/^[1-9]\d*$/.test(orderId) || !/^[1-9]\d*$/.test(artworkId)
    || (item.contentUrl !== prefix && item.contentUrl !== prefix + '/content')) {
    throw new Error('订单图稿地址无法识别')
  }
  return item.contentUrl
}

watch([images, visible], ([items, show], _, onCleanup) => {
  if (!show) return
  const controller = new AbortController()
  const urls = []
  thumbs.value = {}
  onCleanup(() => {
    controller.abort()
    urls.forEach(url => URL.revokeObjectURL(url))
  })
  for (const item of items) {
    void (async () => {
      try {
        const blob = await api(contentPath(item), {
          query:{ thumbnail:true }, responseType:'blob', signal:controller.signal
        })
        if (!controller.signal.aborted && blob.type.startsWith('image/')) {
          const url = URL.createObjectURL(blob)
          urls.push(url)
          thumbs.value[item.artworkId] = url
        }
      } catch {
        // Keep the original preview available if its thumbnail cannot be loaded.
      }
    })()
  }
}, { immediate:true })

function openArtwork(item) { imageViewer.value?.open(props.artworks.findIndex(row=>row.artworkId===item.artworkId)) }
function loadOriginal(item,thumbnail,signal,id=props.workorderId){return api(contentPath(item,id),{query:thumbnail?{thumbnail:true}:undefined,responseType:'blob',timeoutMs:60000,signal})}
function galleryGroup(){
  const list=props.orders?.length ? props.orders.filter(row=>row.artworks?.length && (row.stageStatus!=='BLOCKED'||String(row.workorderId)===String(props.workorderId))) : [{workorderId:props.workorderId,serialNo:props.serialNo,artworks:props.artworks}]
  const sources=list.map(row=>({key:row.workorderId,title:`${row.serialNo||''} · 原订单图稿`,loadList:async()=>row.artworks,loadImage:(item,thumb,signal)=>loadOriginal(item,thumb,signal,row.workorderId)}))
  return {sources,index:Math.max(0,sources.findIndex(source=>String(source.key)===String(props.workorderId)))}
}
const confirmed=ref(null)
function selectArtwork(item,source,ready,close){if(props.selectable&&ready&&item){confirmed.value={orderId:source?.key??props.workorderId,artworkId:item.artworkId};close()}}
function finish(source){const selection=confirmed.value;confirmed.value=null;if(source && String(source.key)!==String(props.workorderId))emit('gallery-close',source.key,selection);else if(selection)emit('select',selection.artworkId)}

function review() {
  if (!props.selectable) return
  if (props.artworks.length === 1) openArtwork(props.artworks[0])
  else gallery.value?.querySelector('button')?.focus()
}
defineExpose({ review })
</script>

<template>
  <span v-if="compact" ref="cell" class="ship-art" aria-hidden="true">
    <img v-if="cover && thumbs[cover.artworkId]" :src="thumbs[cover.artworkId]"
      alt="" @error="delete thumbs[cover.artworkId]">
    <template v-else>{{ blocked ? '待交接' : artworks.length ? '图稿' : '暂无图稿' }}</template>
    <small v-if="artworks.length > 1">{{ artworks.length }} 张</small>
  </span>
  <section v-else class="evidence" aria-label="原订单图稿">
    <slot />
    <h3>原订单图稿</h3>
    <p v-if="blocked" class="action-reason">包装品检交接后可查看图稿。</p>
    <p v-else-if="!artworks.length" class="action-reason">该订单缺少图稿，请联系管理员补图后重新查询。</p>
    <p v-else-if="selectable && selected == null" class="muted">请点开图稿核对原图，再点“确认使用这张图稿”。</p>
    <div v-if="artworks.length" ref="gallery" class="thumbs">
      <button v-for="(item, index) in artworks" :key="item.artworkId" class="thumb" type="button"
        :class="{ chosen:String(item.artworkId) === String(selected) }"
        :aria-label="'查看图稿 ' + (index + 1) + (item.originalName ? ' ' + item.originalName : '')"
        @click="openArtwork(item)">
        <img v-if="thumbs[item.artworkId]" :src="thumbs[item.artworkId]" alt="" @error="delete thumbs[item.artworkId]">
        <span v-else class="placeholder">查看原图</span>
        <span>{{ String(item.artworkId) === String(selected) ? '已核对' : '图稿 ' + (index + 1) }}</span>
      </button>
    </div>
    <ImageGallery ref="imageViewer" :title="(serialNo ? serialNo+' · ' : '')+'原订单图稿'" :load-list="()=>artworks" :load-image="loadOriginal" :order-sources="galleryGroup" @close="finish">
      <template #actions="{item,source,ready,close}">
        <small v-if="selectable && !ready" class="action-reason" role="status">正在读取原图，请等图片显示后再核对确认。</small>
        <el-button v-if="selectable" type="primary" :disabled="!ready" @click="selectArtwork(item,source,ready,close)">确认使用这张图稿</el-button>
      </template>
    </ImageGallery>
  </section>
</template>

<style scoped>
.ship-art { position:relative; display:grid; place-items:center; width:60px; height:60px; border:1px solid #d4e1d9; border-radius:7px; background:white; color:#4a675e; font-size:12px; overflow:hidden }
.ship-art img { width:58px; height:58px; object-fit:contain }
.ship-art small { position:absolute; bottom:0; right:0; padding:1px 4px; color:white; background:#173b35dd; border-radius:4px; font-size:12px }
.evidence h3 { margin:0; font-size:16px; }
.evidence p { margin:5px 0 10px; font-size:13px; }
.thumbs { display:grid; grid-template-columns:repeat(auto-fill, minmax(min(100%, 88px), 1fr)); gap:8px; max-width:700px; }
.thumb { min-width:0; display:grid; justify-items:center; align-content:start; gap:4px; min-height:84px; padding:4px; border:1px solid #cbd9d2; border-radius:6px; background:#f7faf8; color:#285547; font:inherit; font-size:13px; cursor:pointer; }
.thumb img, .placeholder { display:grid; place-items:center; width:100%; height:68px; object-fit:contain; background:#fff; }
.thumb.chosen { border-color:#17604b; background:#e4f2ea; font-weight:700; }
.thumb:focus-visible { outline:2px solid #166f56; outline-offset:2px; }
.original { display:grid; min-height:130px; place-items:center; }
.original img { max-width:100%; max-height:65dvh; object-fit:contain; }
@media(max-width:900px) {
  .evidence { display:grid; grid-template-columns:auto minmax(0,1fr); gap:6px 9px; align-items:center }
  .evidence h3 { display:none }
  .evidence p { grid-column:1/-1; margin:0 }
  .evidence .thumbs { grid-area:1/1; display:flex; flex-wrap:wrap; gap:4px; max-width:132px }
  .thumbs .thumb { width:60px; padding:0; min-height:60px; gap:0; font-size:12px }
  .thumbs .thumb img,.thumbs .placeholder { height:58px }
  .evidence:not(:has(.thumbs)) > header { grid-column:1/-1 }
  .evidence:has(.thumb:nth-child(2)) .thumbs { max-width:none; grid-area:2/1/3/3 }
  .evidence:has(.thumb:nth-child(2)) > header { grid-column:1/-1 }
}
</style>
