<script setup>
import {ref,computed,onMounted,onBeforeUnmount} from 'vue'
import {api} from '../api'
import ImageGallery from './ImageGallery.vue'
import {orderGallerySource,orderGalleryGroup,focusGalleryRow} from '../order-gallery'
import {useSession} from '../session'
const props=defineProps({orderId:{type:Number,required:true},count:Number,discover:Boolean,compact:Boolean,serialNo:[String,Number],galleryKey:[String,Number],galleryLabel:String,orders:Array})
const session=useSession()
const host=ref(null),thumb=ref(''),gallery=ref(null),thumbError=ref(false)
const emit=defineEmits(['gallery-open','order-change','gallery-close'])
const discoveredCount=ref(null),displayCount=computed(()=>discoveredCount.value??props.count)
let observer,alive=true,loading=false
const base=()=>'/mes/orders/'+props.orderId+'/artworks'
function release(slot){if(slot.value)URL.revokeObjectURL(slot.value);slot.value=''}
async function loadThumb(){
 if(loading||thumb.value)return
 loading=true;thumbError.value=false
 try{
  const {data}=await api(base());if(!alive)return
  if(!Array.isArray(data))throw Error('invalid artwork list')
  discoveredCount.value=data.length
  if(!data.length)return
  const blob=await api(base()+'/'+data[0].artworkId+'/content',{query:{thumbnail:true},responseType:'blob'})
  if(alive)thumb.value=URL.createObjectURL(blob)
 }catch{if(alive)thumbError.value=true}finally{loading=false}
}
const ownSource=()=>orderGallerySource({orderId:props.orderId,serialNo:props.serialNo,galleryKey:props.galleryKey,galleryLabel:props.galleryLabel},session.can('mes:order:artwork:download'))
function group(){return orderGalleryGroup(props.orders,props.galleryKey??props.orderId,ownSource(),session.can('mes:order:artwork:download'))}
function show(i){gallery.value?.open(i)}
function finish(source){
 if(source?.key!=null){focusGalleryRow(host.value,source.key);emit('gallery-close',source)}
}
// The workbench uses the same scoped cell for list, selector and enlarged image.
function ensureThumbnail(){
 if(alive && !thumbError.value && displayCount.value!==0)loadThumb()
}
defineExpose({thumbnail:thumb,thumbnailError:thumbError,ensureThumbnail,loadThumbnail:loadThumb,openPreview:()=>show(0)})
onMounted(()=>{
 if(props.count===0||(!props.discover&&props.count==null))return
 if(!window.IntersectionObserver){loadThumb();return}
 observer=new IntersectionObserver(entries=>{if(entries.some(e=>e.isIntersecting)){observer.disconnect();ensureThumbnail()}})
 observer.observe(host.value)
})
onBeforeUnmount(()=>{alive=false;observer?.disconnect();release(thumb)})
</script>
<template><div ref="host" class="art-cell" :data-gallery-order="galleryKey??orderId" :class="{compact, single:displayCount===1}" @click.stop>
 <button v-if="thumbError" type="button" @click="loadThumb">图稿加载失败，重试</button>
 <span v-else-if="displayCount==null">{{ discover?'图稿加载中':'—' }}</span><span v-else-if="displayCount===0">无图稿</span>
 <button v-else type="button" :disabled="!thumb" :aria-label="'预览图稿，共 '+displayCount+' 张'" @click="show(0)">
  <img v-if="thumb" :src="thumb" alt="首张图稿缩略图"><span>共 {{ displayCount }} 张</span>
 </button>
 <small v-if="!thumbError && displayCount > 0 && !thumb" class="action-reason">正在读取缩略图，请稍候。</small>
 <ImageGallery ref="gallery" :load-list="ownSource().loadList" :load-image="ownSource().loadImage" :order-sources="group" @open="emit('gallery-open')" @order-change="emit('order-change',$event)" @close="finish" />
</div></template>
<style scoped>
.art-cell{min-height:30px;display:flex;align-items:center}.art-cell button{display:inline-flex;align-items:center;gap:8px;background:transparent;border:0;color:#24634f;cursor:pointer}.art-cell img{width:48px;height:42px;object-fit:contain;border:1px solid #dce6e0;border-radius:4px}
.art-cell.compact { flex:0 0 60px; width:60px; min-width:0; min-height:60px; justify-content:center; font-size:12px; text-align:center; overflow-wrap:anywhere }
.art-cell.compact button { position:relative; display:flex; width:100%; font-size:12px; padding:0; background:white; color:#24634f; border:0; min-height:44px; justify-content:center; align-items:center }
.art-cell.compact img { width:60px; height:60px; border-radius:7px; box-sizing:border-box }
.art-cell.compact img + span { position:absolute; bottom:0; right:0; border-radius:4px; background:#173b35dd; color:white; padding:1px 4px }
.art-cell.compact.single img + span { display:none }
</style>
