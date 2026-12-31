<script setup>
import {computed,shallowRef,watch,onBeforeUnmount} from 'vue'
import {api} from '../api'
import {artworkPath} from '../plating-mobile'

const props=defineProps({row:Object,standard:Boolean,compact:Boolean})
const emit=defineEmits(['preview','thumbnail'])
const art=shallowRef(null)
const denied={blocked:true,label:'无权查看',next:'请联系主管',reason:'无图稿查看权限，请联系主管核对授权。'}
const missing={blocked:true,label:'暂无原图',next:'请开单员补传',reason:'暂无原图，请开单员核对并补传图稿。'}
const failed={label:'读取失败',next:'点此重试',reason:'缩略图读取失败，原图待核，请点图重试。',retry:load}
const multiple={label:'多张图稿',next:'请逐张核对',reason:'本单有多张图稿，请点击后逐张核对。',preview:true}
const original={label:'查看原图',next:'缩略图缺失',reason:'未取到缩略图，点击可查看已登记的原图。',preview:true}
const path=computed(()=>props.standard
  ?props.row.serialNo&&'/mes/plating/eligible-orders/'+encodeURIComponent(props.row.serialNo)+'/artwork'
  :props.row.workorderId&&artworkPath(props.row))
const name=computed(()=>props.row.serialNo||props.row.orderNo||'当前批次')
let controller
function publish(value){
  if(art.value?.url)URL.revokeObjectURL(art.value.url)
  art.value=value
  emit('thumbnail',value)
}
function cancel(){
  controller?.abort()
  publish(null)
}
async function load(){
  cancel()
  const target=path.value
  if(!target)return publish({label:'标识不全',next:'请核对工单',reason:'工单标识不全，请开单员核对。'})
  controller=new AbortController()
  const signal=controller.signal
  try{
    const blob=await api(target,{query:{full:false},responseType:'blob',signal})
    if(signal.aborted)return
    publish(blob instanceof Blob&&blob.size&&blob.type.startsWith('image/')
      ?{url:URL.createObjectURL(blob),preview:true}:failed)
  }catch(error){
    if(signal.aborted)return
    if(error.code!==404)return publish(error.code===403?denied:failed)
    // A thumbnail 404 can also mean the order has left this stage. Only an empty scoped list proves absence.
    try{
      const {data}=await api(target+'s',{signal})
      if(!signal.aborted)publish(!Array.isArray(data)?failed:data.length>1?multiple:data.length?original:missing)
    }catch(listError){
      if(!signal.aborted)publish(listError.code===403?denied:failed)
    }
  }
}
function broken(event){
  if(art.value?.url===event.target.getAttribute('src'))publish(failed)
}
watch(path,load,{immediate:true})
onBeforeUnmount(cancel)
</script>
<template>
  <button class="plate-art" type="button" :disabled="!art?.preview&&!art?.retry"
    :aria-label="art?.preview?'查看 '+name+' 原图':name+' '+(art?.reason||'正在读取图稿')"
    @click.stop="art?.preview?emit('preview',row):art?.retry?.()">
    <img v-if="art?.url" :key="art.url" :src="art.url" alt="订单图稿" @error="broken">
    <small v-else-if="!compact&&art?.reason" class="action-reason">{{art.label}}<br>{{art.next}}</small>
    <span v-else :class="{'art-status':art}">{{art?.label||'加载中…'}}</span>
  </button>
</template>
<style scoped>
.plate-art{width:100%;aspect-ratio:1;display:grid;place-items:center;border-radius:9px;overflow:hidden;padding:0;border:0;background:#f2f4f3;color:#5d7065;cursor:zoom-in;font-size:14px}
.plate-art:disabled{cursor:default;opacity:1}
.plate-art .action-reason{margin:0;line-height:1.35;white-space:normal;overflow-wrap:anywhere}
.plate-art .art-status{color:#a4311b;line-height:1.25;max-width:4em;overflow-wrap:anywhere;text-wrap:balance}
img{display:block;width:100%;height:100%;object-fit:contain;min-width:0;min-height:0}
</style>
