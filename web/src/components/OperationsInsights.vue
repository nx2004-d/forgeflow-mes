<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import OperationsLedger from './OperationsLedger.vue'
import OperationsSuppliers from './OperationsSuppliers.vue'

const props=defineProps({orderId:[String,Number],refreshKey:Object,compact:Boolean})
const emit=defineEmits(['changed'])
const open=ref(!props.compact),data=ref(null),busy=ref(false),error=ref(''),saved=ref(false)
const forecast=computed(()=>data.value?.forecast)
const risk={ON_TRACK:'预计按期',AT_RISK:'有延期风险',LATE:'已逾期',UNKNOWN:'风险待核',CLOSED:'已结束或停用'}
let seq=0
async function load(){
  const n=++seq,id=props.orderId
  if(!open.value)return
  busy.value=true;error.value=''
  try{
    const response=await api('/mes/operations/orders/'+encodeURIComponent(id)+'/planning')
    if(n!==seq)return
    if(response.data?.id==null||String(response.data.id)!==String(id))throw new Error('工单不匹配，请重新读取当前工单。')
    data.value=response.data
  }catch(e){
    if(n===seq){error.value=e.message||'预测读取失败，请重试';data.value=null}
  }finally{if(n===seq)busy.value=false}
}
function changed(){
  saved.value=true
  if(props.compact)load()
  else emit('changed')
}
function toggle(ev){
  if(!props.compact)return
  open.value=ev.target.open
  if(open.value)load()
}
watch(()=>[props.orderId,props.refreshKey],([id],previous)=>{
  if(previous&&previous[0]!==id){
    data.value=null;saved.value=false;busy.value=false;error.value=''
  }
  load()
},{immediate:true})
onBeforeUnmount(()=>{seq++})
</script>

<template>
<details :open="open" :class="['insights',{compact}]" @toggle="toggle">
  <summary>交期预测与主管排产</summary>
  <p v-if="saved" role="status">已保存调整，工单进度与承诺交期保持不变。</p>
  <p v-if="busy" role="status">正在核对实际工序与产能…</p>
  <p v-else-if="error" class="warn" role="alert">{{error}} <button @click="load">重新读取</button></p>
  <template v-else-if="forecast">
    <div class="dates">
      <div>承诺交期<b>{{forecast.committedDate||'待核'}}</b></div>
      <div>预计完工<b>{{forecast.finishDate||'待核'}}</b></div>
      <div>预计出货<b>{{forecast.shipDate||'待核'}}</b></div>
      <div>延期风险<b :class="{warn:['AT_RISK','LATE'].includes(forecast.risk)}">{{risk[forecast.risk]}}</b></div>
    </div>
    <p>截至 {{forecast.asOf}} · {{data.phase==='SAMPLE'?'样品':data.phase==='BULK'?'大货':'原流程'}} · 预测仅供排产参考。<button @click="load">重新核对</button></p>
    <p v-for="reason in forecast.reasons" :key="reason" class="reason">{{reason}}</p>
    <details>
      <summary>核对各工序、批次与等待时间</summary>
      <p>使用近 365 天同模板、同生产阶段的实际工序耗时，按剩余件数估算。先看已确认预约，必要时再用同一资源的空余产能。日历缺失时由管理员核实班次和节假日。</p>
      <p v-if="forecast.stages.some(s=>s.scheduledFromToday!=null)">本轮累计保留过去日期的计划。今日起已排件数加上本次新增件数，不能超过订量或当前待加工件数。</p>
      <article v-for="s in forecast.stages" :key="s.stageId" class="step">
        <b>{{s.name}} · 第 {{s.attempt}} 轮 · {{s.status==='DONE'?'已完成':s.estimatedDate||'日期待核'}}</b>
        <p v-if="!s.dispatch">待加工 {{s.remaining??'待核'}} · 待回 {{s.outside}} · 本轮累计已排 {{s.planned??'待核'}} 件<span v-if="s.scheduledFromToday!=null"> · 今日起已排 {{s.scheduledFromToday}} 件</span> · 实际等待 {{s.waitMinutes??'待核'}} 分钟</p>
        <p>历史 {{s.historyCount}} 次 · 平均等待 {{s.historyWaitMinutes??'待核'}} 分钟 · 预计加工 {{s.workMinutes??'待核'}} 分钟</p>
        <p v-if="s.lotIds.length">在制批次 B{{s.lotIds.join('、B')}}</p>
        <small v-if="s.reason" class="reason">{{s.reason}}</small>
      </article>
    </details>
    <OperationsSuppliers :key="'suppliers-'+data.id" :order="data" :report="data.outsourcing" @changed="changed"/>
    <OperationsLedger :key="'ledger-'+data.id" :order="data" tab="设备排产" :compact="compact" @changed="changed"/>
  </template>
</details>
</template>

<style scoped>
.insights {margin:10px 0;min-width:0;font-size:14px;line-height:1.55;color:#21483e;overflow-wrap:anywhere}
summary {font-weight:600;cursor:pointer;padding:7px 0}
p {margin:6px 0;font-size:13px}
.dates {display:grid;grid-template-columns:repeat(auto-fit,minmax(min(125px,100%),1fr));gap:6px}
.dates div {background:#edf6f3;padding:8px;border-radius:7px;font-size:13px}
.dates b {display:block;font-size:16px}
.reason {color:#76481a}
.warn,.compact :deep(.risk),.compact :deep(.action-reason){color:#a33222}
.step {padding:8px 0;border-top:1px solid #dbe7e3}
.compact :deep(fieldset){border:0;padding:0;margin:0;min-width:0}
.compact :deep(.ops-form){display:grid;gap:8px;grid-template-columns:repeat(auto-fit,minmax(min(170px,100%),1fr))}
.compact :deep(.ops-form label){display:grid;min-width:0}
.compact :deep(.ops-line),.compact :deep(.ledger article){display:flex;align-items:center;flex-wrap:wrap;gap:6px;margin:8px 0}
.compact :deep(.wide){grid-column:1/-1}
.compact :deep(:is(input,select,button)){box-sizing:border-box;max-width:100%;min-width:0;padding:6px;color:inherit;background:white;border:1px solid #b9d0ca;border-radius:6px;font:inherit;min-height:38px}
.compact :deep(button){cursor:pointer}
.compact :deep(button.primary){color:white;background:#046953}
.compact :deep(button:disabled){opacity:.55;cursor:not-allowed}
</style>
