<script setup>
import { computed,onBeforeUnmount,ref } from 'vue'
import { api } from '../api'
import { uuidV4 } from '../uuid'
import { artVersion,ruleProblem } from '../quality-artwork.js'
import QualityArtwork from './QualityArtwork.vue'
import QualityArtRecord from './QualityArtRecord.vue'

const endpoint='/mes/quality/artwork'
const query=ref(''), result=ref(null), selected=ref(null), art=ref(null), items=ref([])
const busy=ref(''), error=ref(''), notice=ref(''), retry=ref(null), disable=ref(false), showing=ref(null)
const life=new AbortController()
onBeforeUnmount(()=>life.abort())
const locked=computed(()=>!!busy.value || !!retry.value)
const stage=computed(()=>result.value?.stages.find(s=>s.stageId===selected.value))
const issue=computed(()=>busy.value || result.value?.blocked || (!stage.value?'请选择本单需要质检的工序。':
  !art.value?'请先选定本单图稿。':disable.value?'':ruleProblem(items.value)))
const presets=['颜色','位置','尺寸','电镀效果','外观缺陷']
function changeStage() {
  const row=stage.value
  const images=result.value.originals
  art.value=images.length===1?images[0].artworkId:row?.review?null:images.find(a=>a.artworkId===row?.artworkId)?.artworkId || null
  items.value=(row?.items || []).map(item=>({...item}))
  disable.value=false
  showing.value=null
  error.value=''
}
async function search(keep=false) {
  if (locked.value || !query.value.trim()) return
  const prior=keep?selected.value:null
  result.value=null
  error.value=''
  if (!keep) notice.value=''
  busy.value='正在核对本单路线和有效图稿，请稍候。'
  try {
    const {data}=await api(endpoint,{query:{query:query.value.trim()},signal:life.signal})
    result.value=data
    selected.value=data.stages.find(s=>s.stageId===prior)?.stageId || null
    changeStage()
  } catch(e) {error.value=e.message}
  finally {busy.value=''}
}
async function save() {
  if (busy.value || (!retry.value && issue.value)) return
  const body=retry.value || {orderId:result.value.orderId,stageId:selected.value,artworkId:art.value,
    snapshot:stage.value.snapshot,enabled:!disable.value,items:disable.value?[]:items.value.map(i=>({...i})),operationId:uuidV4()}
  busy.value='正在保存本工序检查项，请稍候。'
  error.value=notice.value=''
  try {
    const {data}=await api(endpoint,{method:'POST',body,signal:life.signal,headers:{'Idempotency-Key':body.operationId}})
    retry.value=null
    notice.value=stage.value.name+(body.enabled?'的检查项已保存':'的图稿检查已停用')+'，记录 #'+data.ruleId+'。已检批次保留原结果。'
  } catch(e) {retry.value=e.uncertain?body:null;error.value=e.message;return}
  finally {busy.value=''}
  await search(true)
}
</script>

<template>
  <section class="rt-panel art-rules" aria-label="图稿质检设置">
    <h2>图稿检查项</h2>
    <p>按本单的产品、工艺、图稿版本和工序设置。后续批次与复检沿用本版标准，每批重新检查。</p>
    <form class="rt-search" @submit.prevent="search()">
      <input v-model="query" aria-label="图稿质检工单号或流水号" placeholder="完整工单号或流水号" required maxlength="128" :disabled="locked"
        @input="result=null;notice='';error=''">
      <button type="submit" :disabled="locked">核对图稿</button>
    </form>
    <small v-if="busy" role="status" class="action-reason">{{busy}}</small>
    <p v-if="notice" role="status">{{notice}}</p>
    <small v-if="error" role="alert" class="action-reason">{{error}}</small>
    <div v-if="retry && !busy">
      <small class="action-reason">保存结果待确认，请重试同一条记录。</small>
      <button type="button" @click="save">重试本次保存</button>
    </div>
    <template v-if="result">
      <p><strong>{{result.serialNo}} · {{result.orderNo}}</strong>　{{result.productName}} · {{result.craft}} · {{result.designNo || '图号未登记'}}
        <template v-if="result.phase!=='LEGACY'"> · {{artVersion(result)}}</template>
      </p>
      <fieldset :disabled="locked || !!result.blocked">
        <div class="pair">
          <label>检查工序
            <select v-model="selected" @change="changeStage">
              <option :value="null">请选择工序</option>
              <option v-for="s in result.stages" :key="s.stageId" :value="s.stageId">{{s.name}}{{s.review?' · 待核对新版本':s.enabled?' · 已启用':''}}</option>
            </select>
          </label>
          <label>本单有效图稿
            <select v-model="art" @change="showing=null">
              <option :value="null">请选择图稿</option>
              <option v-for="img in result.originals" :key="img.artworkId" :value="img.artworkId">原稿 #{{img.artworkId}} {{img.name}}</option>
            </select>
          </label>
        </div>
        <button v-if="art && result.canRead" type="button" @click="showing=showing==='preview'?null:'preview'">{{showing==='preview'?'收起原稿':'查看选定原稿'}}</button>
        <QualityArtwork v-if="showing==='preview'" :key="art" :order="result" :rule="{...result,artworkId:art,items:[],verdicts:[]}" review/>
        <template v-if="stage">
          <small v-if="stage.review || stage.enabled && art!==stage.artworkId" class="action-reason">版本已变更。以下为原稿 #{{stage.artworkId}} 的检查标准，请逐条复核当前图稿再保存。</small>
          <label v-if="stage.enabled" class="disable"><input type="checkbox" v-model="disable"> 停用本单本阶段该工序的图稿检查，保留原有质检和历史</label>
          <template v-if="!disable">
            <div v-if="items.length<20" class="presets">
              <button v-for="name in [...presets,'']" :key="name" type="button" @click="items.push({name,standard:''})">＋{{name || '自定义'}}</button>
            </div>
            <div v-for="(item,i) in items" :key="i" class="rule-row">
              <input v-model="item.name" :aria-label="'第'+(i+1)+'项名称'" placeholder="检查名称" maxlength="32">
              <textarea v-model="item.standard" :aria-label="'第'+(i+1)+'项标准'" rows="2" maxlength="200" placeholder="写明核对位置、色号或实际允差"/>
              <button type="button" :aria-label="'移除第'+(i+1)+'项'" @click="items.splice(i,1)">移除</button>
            </div>
          </template>
        </template>
        <small v-if="issue && !busy" class="action-reason" role="status">{{issue}}</small>
        <button type="button" class="primary" :disabled="!!issue" @click="save">{{disable?'确认停用图稿检查':'保存本工序检查项'}}</button>
      </fieldset>
      <details v-if="result.history.length"><summary>本单最近 {{result.history.length}} 笔图稿检查</summary>
        <article v-for="row in result.history" :key="row.id">
          <strong>#{{row.id}} {{row.stageName}} · {{row.batchKey || '整单'}} · 第 {{row.attemptNo}} 轮 · {{row.roundNo===1?'首检':'复检 '+(row.roundNo-1)}}</strong>
          <p>实检 {{row.quantity}} 件 · 不良 {{row.rejected}} 件 {{row.origin==='CANCELED'?'（已撤销）':row.origin==='PENDING'?'（待交原表）':''}}</p>
          <QualityArtRecord :record="row.artCheck"/>
          <button v-if="result.canRead" type="button"
            @click="showing=showing===row.id?null:row.id">{{showing===row.id?'收起标记':'在原稿上查看标记'}}</button>
          <QualityArtwork v-if="showing===row.id" :rule="row.artCheck" :order="result" review/>
        </article>
      </details>
    </template>
  </section>
</template>

<style scoped>
.art-rules,fieldset,article,label { display:grid; gap:9px; min-width:0; overflow-wrap:anywhere }
fieldset { padding:0; margin:0; border:0 }
.pair,.rule-row { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px }
.rule-row { grid-template-columns:minmax(100px,1fr) minmax(150px,3fr) auto; align-items:center }
.art-rules :is(input:not([type=checkbox]),select,textarea) { width:100%; min-width:0; padding:8px; box-sizing:border-box; font:inherit; border:1px solid #bad0cb; border-radius:7px; min-height:42px }
.presets,.disable { display:flex; align-items:center; gap:6px; flex-wrap:wrap }
summary { cursor:pointer; padding:10px 0 }
article { border-top:1px solid #dae6e1; padding:10px 0 }
.art-rules .action-reason { color:#a5311e }
@media(max-width:600px) {
  .pair { grid-template-columns:1fr }
  .rule-row { grid-template-columns:1fr auto }
  .rule-row textarea { grid-row:2; grid-column:1/-1 }
}
</style>
