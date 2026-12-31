<script setup>
import {computed,ref,watch} from 'vue'
import {ArrowLeft,ArrowRight,FullScreen} from '@element-plus/icons-vue'
const props=defineProps({
  visible:{type:Array,required:true}, thumbnails:{type:Map,required:true}, pages:Number, issues:Object
})
const emit=defineEmits(['preview','change'])
const currentKey=defineModel('currentKey',{default:''}),rail=ref()
const currentIndex=computed(()=>Math.max(0,props.visible.findIndex(item=>item.key===currentKey.value)))
const current=computed(()=>props.visible[currentIndex.value])
const art=computed(()=>props.thumbnails.get(current.value?.key))
function focusTask(item){
  emit('change')
  currentKey.value=item.key
}
watch(()=>current.value?.key,key=>{
  currentKey.value=key||''
  const tile=rail.value?.querySelector('[aria-current=true]')
  if(tile)rail.value.scrollLeft=tile.offsetLeft-(rail.value.clientWidth-tile.offsetWidth)/2
},{flush:'post',immediate:true})
</script>

<template>
  <section v-if="current" class="plm-focus" aria-label="当前电镀任务">
    <div class="plm-turn">
      <strong>{{pages>1?'本页':'共'}} {{visible.length}} 项</strong>
      <template v-if="visible.length>1">
        <button aria-label="上一单" @click="focusTask(visible[(currentIndex+visible.length-1)%visible.length])"><ArrowLeft/></button>
        <span>{{currentIndex+1}} / {{visible.length}}</span>
        <button aria-label="下一单" @click="focusTask(visible[(currentIndex+1)%visible.length])"><ArrowRight/></button>
      </template>
    </div>
    <div ref="rail" class="plm-rail" role="group" aria-label="切换电镀批次">
      <button v-for="item in visible" :key="item.key" :aria-current="current.key===item.key"
        :aria-label="'切换至 '+(item.serialNo||item.orderNo)+' '+(item.sourceBatch||item.orderNo||'')"
        @click="focusTask(item)">
        <img v-if="thumbnails.get(item.key)?.url" :src="thumbnails.get(item.key).url" alt="">
        <small v-else>{{thumbnails.get(item.key)?.label||'加载中…'}}</small>
        <span>{{item.serialNo||item.orderNo}}</span><i v-if="issues?.[item.lane]">!</i>
      </button>
    </div>
    <div class="plm-job" :class="{'plm-no-art':!art?.url}">
      <button class="plm-hero" type="button" :disabled="!art?.preview&&!art?.retry"
        :aria-label="art?.preview?'放大当前图稿':art?.reason||'正在读取图稿'"
        @click="art?.preview?emit('preview',current):art?.retry?.()">
        <img v-if="art?.url" :src="art.url" alt="当前批次图稿">
        <span v-else>{{art?.label||'加载中…'}}</span>
        <FullScreen v-if="art?.preview"/>
      </button>
      <div class="plm-data">
        <small v-if="art?.reason" class="action-reason" role="status">{{art.reason}}</small>
        <slot :current="current"/>
      </div>
    </div>
  </section>
</template>
