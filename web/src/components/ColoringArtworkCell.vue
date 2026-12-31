<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api, coloringApi } from '../api'
import { downloadOriginalImage } from '../image-preview'
import { useSession } from '../session'
import ImageGallery from './ImageGallery.vue'

const props = defineProps({
  jobId: [Number, String],
  orderId: [Number, String],
  serialNo: [Number, String],
  orderKey: [Number, String],
  discover: Boolean,
  orderSources: Function,
  designSerialNo: [Number, String],
  count: Number,
  firstId: [Number, String],
  tile: Boolean
})
const emit = defineEmits(['order-change', 'gallery-close'])
const host = ref(null)
const gallery = ref(null)
const thumbnail = ref('')
const thumbnailError = ref(false)
const discoveredCount = ref(null)
const displayCount = computed(() => discoveredCount.value ?? props.count ?? null)
const session = useSession()
const title = computed(() => `${props.serialNo || props.designSerialNo || ''}${props.serialNo || props.designSerialNo ? ' · ' : ''}订单图稿`)
const base = props.orderId != null
  ? '/mes/orders/' + props.orderId + '/artworks'
  : props.designSerialNo == null
    ? '/jobs/' + props.jobId + '/artworks'
    : '/design-orders/' + encodeURIComponent(props.designSerialNo) + '/artworks'
const client = props.orderId != null ? api : coloringApi
const canDownload = computed(() => session.can('mes:order:artwork:download'))
let observer
let mounted = true
let loadingThumbnail = false

function release(slot) {
  if (slot.value) URL.revokeObjectURL(slot.value)
  slot.value = ''
}

async function listArtworks() {
  const { data } = await client(base)
  if (!Array.isArray(data)) throw new Error('图稿列表无法读取')
  if (mounted) discoveredCount.value = data.length
  return data
}

function artworkContent(artworkId, { thumbnail = false, signal } = {}) {
  if (!/^[1-9][0-9]*$/.test(String(artworkId))) throw new Error('图稿编号无效')
  const query = thumbnail ? { thumbnail: 'true' } : undefined
  return client(base + '/' + artworkId + '/content', { query, responseType: 'blob', signal })
}

async function loadThumbnail() {
  if (loadingThumbnail || thumbnail.value || (!props.tile && displayCount.value>1)) return
  loadingThumbnail = true
  thumbnailError.value = false
  try {
    const id = props.firstId || (await listArtworks())[0]?.artworkId
    if (!id) return
    const image = await artworkContent(id, { thumbnail: true })
    if (mounted) thumbnail.value = URL.createObjectURL(image)
  } catch {
    if (mounted) thumbnailError.value = true
  } finally {
    loadingThumbnail = false
  }
}

function openPreview() { gallery.value?.open() }
function loadGalleryImage(item, thumbnail, signal) {
  return artworkContent(item.artworkId, { thumbnail, signal })
}
function downloadArtwork(item) {
  return downloadOriginalImage(base + '/' + item.artworkId + '/content', {
    client, query: { download: true }, filename: item.originalName || '订单图稿'
  })
}

// The selected task and its mobile shortcut reuse this cell's thumbnail and preview.
function ensureThumbnail() {
  if (mounted && (displayCount.value > 0 || props.discover && displayCount.value == null) && !thumbnailError.value) loadThumbnail()
}
function gallerySource() {
  return { key: props.orderKey, title: title.value, loadList: listArtworks, loadImage: loadGalleryImage,
    downloadImage: canDownload.value ? downloadArtwork : undefined }
}
defineExpose({ thumbnail, thumbnailError, ensureThumbnail, loadThumbnail, openPreview, gallerySource })

onMounted(() => {
  if (!(props.count > 0) && !props.discover) return
  if (!window.IntersectionObserver) {
    loadThumbnail()
    return
  }
  observer = new IntersectionObserver(entries => {
    if (entries.some(entry => entry.isIntersecting)) {
      observer.disconnect()
      loadThumbnail()
    }
  })
  observer.observe(host.value)
})

onBeforeUnmount(() => {
  mounted = false
  observer?.disconnect()
  release(thumbnail)
})
</script>

<template>
  <div ref="host" class="art-cell" :class="{ 'art-tile': tile }" @click.stop>
    <button v-if="thumbnailError" type="button" @click="loadThumbnail">{{ tile ? '重试图稿' : '图稿加载失败，重试' }}</button>
    <span v-else-if="displayCount === null || displayCount === 0" class="art-empty">{{ discover && displayCount === null ? '图稿加载中' : '无图稿' }}</span>
    <button v-else-if="!tile && displayCount>1" type="button" @click="openPreview">预览图稿，共 {{ displayCount }} 张</button>
    <button v-else type="button" :disabled="!thumbnail" :aria-label="'预览图稿，共 ' + displayCount + ' 张'" @click="openPreview">
      <img v-if="thumbnail" :src="thumbnail" alt="首张图稿缩略图">
      <span v-if="!tile || (thumbnail && displayCount > 1)" :class="{ 'art-count': tile }">共 {{ displayCount }} 张</span>
    </button>
    <small v-if="displayCount > 0 && (tile || displayCount===1) && !thumbnail && !thumbnailError" class="action-reason" role="status">图稿加载中，请稍候。</small>
    <ImageGallery ref="gallery" :title="title" :load-list="listArtworks" :load-image="loadGalleryImage" :order-sources="orderSources" :download-image="canDownload ? downloadArtwork : undefined" @order-change="emit('order-change', $event)" @close="emit('gallery-close', $event)" />
  </div>
</template>

<style scoped>
.art-cell{min-height:30px;display:flex;align-items:center}
.art-cell>button{display:inline-flex;align-items:center;gap:8px;background:transparent;border:0;color:#24634f;cursor:pointer}
.art-cell>button:disabled{cursor:wait}
.art-cell>button img{width:48px;height:42px;object-fit:contain;border:1px solid #dce6e0;border-radius:4px}
.art-tile{display:grid;position:relative;place-items:center;aspect-ratio:4/3;background:#edf3ee;border-bottom:1px solid #e1eae3}
.art-tile>button{display:grid;position:absolute;inset:0;place-items:center;width:100%;padding:4px;border-radius:0;color:#285747;font-size:11px}
.art-tile>button img{width:100%;height:100%;min-height:0;min-width:0;display:block;border:0;object-fit:contain}
.art-tile .art-empty{font-size:10px;color:#566d61;text-align:center}
.art-tile>.action-reason{text-align:center;padding-inline:4px}
.art-tile .art-count{position:absolute;right:3px;bottom:3px;padding:1px 4px;border-radius:3px;background:#fff;color:#285747;font-size:9px;line-height:1.35}
</style>
