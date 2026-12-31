<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { api, label } from '../api'
import { formatMinute } from '../format-minute'
import { useImagePreview } from '../image-preview'
import { stagePhotoContentPath } from '../stage-photo-model'
import { pieces, traceModel } from '../workshop-trace'
import { lotStates } from '../lot-actions'
import BatchTrace from './BatchTrace.vue'
import '../styles/workshop.css'

const sampleStates={PENDING:'待客户确认',APPROVED:'确认待放行',CONFIRMED:'确认待放行',RELEASED:'已放行',REJECTED:'改样',SUPERSEDED:'已换版'}
const props=defineProps({orderId:{type:[Number,String],required:true}})
const emit=defineEmits(['close'])
const loading=ref(false),error=ref(''),data=ref(null),expand=ref(false),zoom=ref('')
const {url,error:previewError,loading:previewBusy,open,close}=useImagePreview()
const stages=computed(()=>data.value?traceModel(data.value):[])
let request
async function load(){
  request?.abort()
  const current=request=new AbortController()
  loading.value=true;error.value='';data.value=null
  try{
    const result=await api('/mes/workshop/orders/'+props.orderId,{signal:current.signal})
    if(request===current)data.value=result.data
  }catch(e){if(!current.signal.aborted)error.value=e.message}
  finally{if(request===current)loading.value=false}
}
function photo(item,stage){
  const path=item.checkId?'/mes/quality/checks/'+item.checkId+'/photo':stagePhotoContentPath(props.orderId,item)
  zoom.value=(data.value.serialNo||data.value.orderNo)+' · '+stage
  open(path,{originalOnly:!!item.checkId})
}
onMounted(load)
onBeforeUnmount(()=>request?.abort())
</script>
<template>
<el-dialog :model-value="true" title="订单全程" width="min(96vw,820px)" top="4vh" append-to-body @close="emit('close')">
  <section class="ws-trace">
    <p v-if="loading" role="status">正在读取工序记录…</p>
    <div v-if="error" role="alert" class="ws-warning">{{error}} <button @click="load">重试</button></div>
    <template v-if="data">
      <div class="ws-line">
        <strong>{{data.serialNo||data.orderNo}}　{{pieces(data.quantity)}}</strong>
        <span>{{label(data.flowStatus)}}</span>
        <button type="button" @click="expand=!expand">{{expand?'仅展开当前工序':'展开全部记录'}}</button>
      </div>
      <p>{{data.orderNo}}　建单 {{formatMinute(data.createdAt)}}　交期 {{data.dueDate||'待核对'}}</p>
      <p v-if="!data.canSeePhotos" class="ws-note">此账号没有工序图稿查看权限，照片按各岗位权限展示。</p>
      <section v-if="data.execution" class="physical-trace">
        <h3>{{data.execution.phase==='SAMPLE'?'样品 · 第 '+data.execution.sampleRound+' 轮':'大货'}} · 第 {{data.execution.revision}} 版</h3>
        <p>图号 {{data.execution.designNo}} · {{data.execution.artworkId?'已核稿 #'+data.execution.artworkId:'待核稿'}}
          <span v-if="data.execution.sourceSerial"> · 续自 {{data.execution.sourceSerial}}</span></p>
        <p>开单 {{data.execution.clerk||'待核对'}} · 业务 {{data.execution.sales||'待分配'}}</p>
        <p v-for="lot in data.balances" :key="lot.lotId">
          <strong>B{{lot.lotId}} · {{lot.name}} · {{pieces(lot.quantity)}}</strong>
          {{lot.paused?'已暂停':lotStates[lot.state]||'请核对'}} {{lot.owner}}
          <br><small>{{formatMinute(lot.atTime)}} 起<span v-if="lot.parentId"> · 来自 B{{lot.parentId}}</span> · 第 {{lot.roundNo}} 轮</small>
        </p>
        <section v-if="data.heldBulk?.length">
          <strong>大货暂停，待样品重新放行</strong>
          <p v-for="lot in data.heldBulk" :key="lot.lotId">B{{lot.lotId}} · {{lot.name}} · {{lotStates[lot.state]}} · {{pieces(lot.quantity)}}</p>
        </section>
        <details v-if="data.samples?.length">
          <summary>样品确认记录 {{data.samples.length}} 条</summary>
          <p v-for="s in data.samples" :key="s.stageId+'-'+s.sampleRound">
            第 {{s.revision}} 版 · 第 {{s.sampleRound}} 轮 · {{s.name}} {{pieces(s.quantity)}} · {{sampleStates[s.status]||'待核对'}}
            <br>{{s.sales}} {{s.feedback}} <span v-if="s.clerk"> · {{s.clerk}} 放行</span>
          </p>
        </details>
        <p v-if="data.boxes && data.balances.some(lot=>lot.state==='PACKED')">
          <strong>实际装箱 {{pieces(data.boxes.reduce((n,box)=>n+Number(box.quantity),0))}}</strong>
          <span v-for="ship in data.shipped" :key="ship.stageId"> · 实发 {{pieces(ship.recordedQuantity)}} · 备用 {{pieces(ship.spareQuantity)}}</span>
        </p>
        <p v-for="box in data.boxes" :key="box.boxNo">箱号 {{box.boxNo}} · 第 {{box.revision}} 版 · {{pieces(box.quantity)}}</p>
        <p v-for="(item,i) in data.serviceCases" :key="i">售后 {{formatMinute(item.atTime)}} · {{item.batchRef||'批次待核'}}
          · {{item.resolved?'已解决':item.judged?'待解决':'待判责'}} {{item.responsibility}}</p>
      </section>
      <BatchTrace :data="data"/>
      <details v-for="step of stages" :key="(step.stageId||'all')+String(expand)" class="ws-step"
        :class="{current:step.stageId && step.stageId===data.currentStageId}" :open="expand||!!step.stageId&&step.stageId===data.currentStageId">
        <summary>
          <span>{{step.name}}<small v-if="step.attemptNo>1">　第 {{step.attemptNo}} 轮</small></span>
          <small>{{step.step<=0?'已调整':step.progressNote||(step.status?label(step.status):'')}}　{{step.entries.length}} 条</small>
        </summary>
        <div class="ws-log">
          <p v-if="step.arrivedAt">到站 {{formatMinute(step.arrivedAt)}}</p>
          <p v-if="step.receivedAt">接收 {{step.receiver||'待核对'}}　{{formatMinute(step.receivedAt)}}</p>
          <p v-if="step.completedAt">完成 {{step.finisher||'待核对'}}　{{formatMinute(step.completedAt)}}</p>
          <p v-if="!step.entries.length">尚无明细记录</p>
          <article v-for="(entry,i) in step.entries" :key="i">
            <b>{{entry.title}}</b>
            <small>{{entry.attempt&&step.attemptNo>1?'第 '+entry.attempt+' 轮　':''}}{{entry.routeRequest?'申请人 '+(entry.actor||'待核对'):entry.actor}}　{{formatMinute(entry.at)}}</small>
            <p v-if="entry.reviewerNames?.length" class="ws-reviewers">
              <span>可审批人员</span>
              <strong v-for="(name,index) in entry.reviewerNames" :key="index">{{name}}</strong>
            </p>
            <p v-else-if="entry.reviewerNames" class="danger">暂无可审批人员，请联系管理员核对路线审批权限。</p>
            <p v-if="entry.summary">{{entry.summary}}</p>
            <button v-if="entry.photo" type="button" @click="photo(entry.photo,step.name)">{{entry.photo.checkId?'查看质检照片':'查看工序照片'}}</button>
          </article>
        </div>
      </details>
    </template>
  </section>
</el-dialog>
<el-dialog v-if="zoom" :model-value="true" :title="zoom" append-to-body width="min(96vw,970px)" @close="close();zoom=''">
  <p v-if="previewBusy">正在读取照片…</p>
  <p v-if="previewError" class="ws-warning" role="alert">{{previewError}}</p>
  <img v-if="url" :src="url" :alt="zoom" style="display:block;max-width:100%;max-height:76vh;object-fit:contain;margin:auto">
</el-dialog>
</template>
<style scoped>
.physical-trace{background:#f2f7f4;border-radius:10px;padding:10px 14px;overflow-wrap:anywhere}
.physical-trace h3{margin:0;font-size:16px}
.physical-trace p{line-height:1.55;margin:6px 0}
.physical-trace summary{cursor:pointer;padding:10px 0;color:var(--ws-green)}
.ws-reviewers{display:flex;flex-wrap:wrap;align-items:center;gap:4px 10px;padding:5px 0;color:var(--ws-mid)}
.ws-reviewers strong{font-size:16px;color:var(--ws-green)}
</style>
