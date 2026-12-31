<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api } from '../api'
import { artPoint, artVersion } from '../quality-artwork.js'

const props=defineProps({rule:{type:Object,required:true},order:Object,ticket:String,disabled:Boolean,review:Boolean})
const draft=defineModel({type:Object})
const answers=computed(()=>props.review?props.rule.verdicts:draft.value.verdicts)
const active=ref(null), source=ref(''), error=ref(''), loading=ref(false), board=ref(null)
const controller=new AbortController()
function clear() {
  if (source.value) URL.revokeObjectURL(source.value)
  source.value=''
}
async function load() {
  if (loading.value || props.rule.issue) return
  clear()
  loading.value=true
  error.value=''
  if (!props.review) draft.value.ready=false
  try {
    let image
    const options={responseType:'blob',signal:controller.signal}
    if (props.ticket) {
      image=await api('/mes/quality/artwork/original',{...options,method:'POST',body:{ticket:props.ticket}})
    } else if (props.review) {
      image=await api('/mes/orders/'+props.order.orderId+'/artworks/'+props.rule.artworkId+'/content',options)
    } else {
      const path='/mes/routes/orders/'+props.order.workorderId+'/lots/artwork'
      if (props.order.artworkUrl!==path) throw new Error('请由本单授权品检人员重新进入批次。')
      image=await api(path,options)
    }
    if (!controller.signal.aborted) source.value=URL.createObjectURL(image)
  } catch(e) {error.value=e.message}
  finally {loading.value=false}
}
onMounted(load)
onBeforeUnmount(()=>{controller.abort();clear()})
function verdict(i,pass) {
  if (props.disabled || props.review) return
  if (pass || answers.value[i].pass!==false) answers.value[i]={item:i,pass}
  active.value=pass?null:i
  if (!pass) board.value?.scrollIntoView({block:'center',behavior:'smooth'})
}
function mark(event) {
  if (props.review || props.disabled || active.value==null || !draft.value.ready) return
  const point=artPoint(event.currentTarget.getBoundingClientRect(),event.clientX,event.clientY)
  if (point) Object.assign(answers.value[active.value],point)
}
function keyboardPoint(i,axis,event) {
  const value=event.target.value.trim()
  answers.value[i][axis]=/^(?:\d{1,2}(?:\.\d{1,2})?|100(?:\.00?)?)$/.test(value)?Math.round(Number(value)*100):null
}
</script>

<template>
  <section class="quality-art" aria-label="图稿逐项检查">
    <strong>图稿核对 · {{ rule.designNo || '图号未登记' }}</strong>
    <small v-if="rule.issue" class="issue" role="alert">{{ rule.issue }}</small>
    <template v-else>
      <span>{{rule.productName}} · {{rule.craft}} · {{artVersion(rule)}}</span>
      <p v-if="loading">正在读取本单原稿…</p>
      <p v-if="error" class="issue" role="alert">{{error}} <button type="button" @click="load">重新读取图稿</button></p>
      <div v-if="source" ref="board" class="art-board">
        <img :src="source" alt="当前版本图稿" :class="{pointing:active!=null}" @click="mark"
             @load="!review && (draft.ready=true)" @error="error='图稿加载失败，请重试。'">
        <template v-for="a in answers" :key="a.item">
          <b v-if="a.pass===false && a.x!=null && a.y!=null" class="pin" :style="{left:a.x/100+'%',top:a.y/100+'%'}">{{a.item+1}}</b>
        </template>
      </div>
      <small v-if="active!=null" role="status">请点选「{{rule.items[active].name}}」的问题位置，再点可调整。原图会保留。</small>
      <a v-if="source" :href="source" target="_blank" rel="noopener">放大查看原稿</a>
      <div v-for="(item,i) in rule.items" :key="i" class="art-item">
        <strong>{{i+1}}　{{item.name}}</strong>
        <span>{{item.standard}}</span>
        <div v-if="!review" class="pair">
          <button type="button" :aria-label="item.name+'合格'" :aria-pressed="answers[i].pass===true" @click="verdict(i,true)">合格</button>
          <button class="defect" type="button" :aria-label="item.name+'不良'" :aria-pressed="answers[i].pass===false" @click="verdict(i,false)">{{answers[i].x!=null?'不良 · 调整标记':'不良 · 标记'}}</button>
        </div>
        <span v-else :class="{issue:!answers[i].pass}">{{answers[i].pass?'合格':'不良'}} {{answers[i].note}}</span>
        <template v-if="!review && answers[i].pass===false">
          <input v-model="answers[i].note" :aria-label="item.name+'标注说明'" maxlength="120" placeholder="标注说明（选填）">
          <details><summary>手动填写位置（从左上角起）</summary>
            <div class="pair">
              <label v-for="axis in ['x','y']" :key="axis">{{axis==='x'?'向右':'向下'}} %
                <input :value="answers[i][axis]==null?'':answers[i][axis]/100" inputmode="decimal" placeholder="0 至 100" @change="keyboardPoint(i,axis,$event)">
              </label>
            </div>
          </details>
        </template>
      </div>
    </template>
  </section>
</template>

<style scoped>
.quality-art,.art-item { display:grid; gap:7px; color:#1c3831; min-width:0; overflow-wrap:anywhere }
.quality-art { padding:10px; border:1px solid #c5dad3; border-radius:10px; font-size:14px; line-height:1.4 }
.art-item { border-top:1px solid #d4e3df; padding-top:8px }
.pair { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:7px }
.art-board { position:relative; margin:9px; min-width:0 }
.art-board img { display:block; width:100%; height:auto }
.pointing { cursor:crosshair }
.pin { position:absolute; transform:translate(-50%,-50%); border:2px solid white; background:#ae301e; color:white; font-size:12px; border-radius:50%; width:21px; height:21px; display:grid; place-items:center; pointer-events:none; box-shadow:0 0 0 1px #852112 }
.quality-art button,.quality-art input { box-sizing:border-box; font:inherit; border:1px solid #b7cbc6; border-radius:8px; color:inherit; min-height:42px; padding:7px; width:100%; background:white; min-width:0 }
.quality-art button[aria-pressed=true] { color:white; background:#12604f }
.quality-art .defect[aria-pressed=true] { background:#a53021 }
.quality-art button,summary { cursor:pointer }
.issue { color:#ad3225; font-size:13px }
.quality-art a { color:#11634e; justify-self:start }
</style>
