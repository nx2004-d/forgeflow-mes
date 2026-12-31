<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { uuidV4 } from '../uuid'
import { batchDraft, batchIssue, onTimeLabel, reviewIssue } from '../production-operations'

const props=defineProps({report:{type:Object,required:true},order:Object})
const emit=defineEmits(['changed','select'])
const kinds={ALLOY:'合金',PLATING:'电镀',PRINT:'印刷'}
const sourceNames={LOT:'批次 B',PLATING:'电镀明细 #',REPLATE:'返镀 #',PRINT:'印刷外发工序 #',ALLOY:'合金收货工序 #'}
const label=b=>sourceNames[b.source]+b.sourceId+' · 第 '+b.attempt+' 轮'
const rate=value=>value==null?'待核':value+'%'
const selected=ref(null),action=ref(''),saving=ref(false),retry=ref(null),error=ref(''),form=ref({})
const issue=computed(()=>batchIssue(selected.value,action.value,form.value))
const batches=computed(()=>{
  const groups=new Map()
  for(const row of props.report.batches){
    if(!groups.has(row.groupId))groups.set(row.groupId,[])
    groups.get(row.groupId).push(row)
  }
  return groups
})
function clearForm(){
  selected.value=null;retry.value=null;saving.value=false;error.value='';form.value={}
}
watch(()=>[props.order,props.order?.version,props.order?.revision,props.report],clearForm)
onBeforeUnmount(clearForm)
const sameOrder=b=>props.order?.id!=null&&String(props.order.id)===String(b?.orderId)
function planAllowed(b){
  const o=props.order
  return o.flowStatus==='ACTIVE' && (!o.state||o.state==='ACTIVE') &&
    (o.phase??null)===(b.phase??null) && (o.revision??null)===(b.revision??null) &&
    (o.sampleRound??null)===(b.sampleRound??null) && o.forecast.stages.some(s=>s.stageId===b.stageId&&s.attempt===b.attempt&&s.status!=='DONE')
}
function edit(b,mode){
  if(retry.value||saving.value||!sameOrder(b))return
  if(mode==='reviewBatch'?reviewIssue(b):!planAllowed(b))return
  selected.value=b;action.value=mode;error.value=''
  form.value=batchDraft(b,mode)
}
async function save(){
  const b=selected.value,o=props.order
  if(saving.value||!sameOrder(b)||(!retry.value&&issue.value))return
  const body=retry.value||{action:action.value,orderId:o.id,source:b.source,sourceId:b.sourceId,attempt:b.attempt,
    expectedVersion:o.version,revision:o.revision??0,operationId:uuidV4(),confirmed:true,
    previousId:(action.value==='returnPlan'?b.etaId:b.reviewId)??0,...form.value}
  saving.value=true;error.value=''
  try{
    await api('/mes/operations/record',{method:'POST',body})
    if(selected.value!==b||props.order!==o)return
    clearForm();emit('changed')
  }catch(e){
    if(selected.value!==b||props.order!==o)return
    retry.value=(e.uncertain||!e.code||e.code>=500)?body:null
    error.value=e.code===409?e.message+' 请点击上方“重新核对”，再核实批次。':e.message
  }finally{if(selected.value===b&&props.order===o)saving.value=false}
}
</script>

<template>
<section class="vendors">
  <h3>外协绩效</h3>
  <p>{{report.scope}} · 北京时间 {{report.asOf}}</p>
  <p v-if="report.undatedAlloy">旧合金累计收货 {{report.undatedAlloy}} 条缺少发出日，未纳入期间指标，可在原单核对。</p>
  <details>
    <summary>查看统计口径</summary>
    <p>准时率按有首次约定的完整回厂批及已逾期待回批计，尚未到期的待回批暂不计入。分批签收以末次收齐为准。调整预计时间保留首次约定。平均周期按收齐批从发出至末次签收的小时数计算。</p>
    <p>首检用合格件数除以实检件数。返工率用首检决定返工的件数除以已明确处置的首检件数，复检单列。待回取当前在外余额，补做冲回原单，已结短缺和厂内返镀不计在外。责任按不良及短缺件次统计，未判责单列。</p>
  </details>
  <p v-if="!report.summary.length">当前范围暂无可核对的外发批次。</p>
  <details v-for="g in report.summary" :key="g.groupId" class="vendor">
    <summary>
      <b>{{kinds[g.kind]}} · {{g.supplier||'加工方待核'}} · {{g.phase==='SAMPLE'?'样品':g.phase==='BULK'?'大货':'原流程'}}</b>
      <span>{{g.batches}} 批 · 待回 {{g.pending??'待核'}} 件{{g.pendingUnknown?'，另有 '+g.pendingUnknown+' 批余额待核':''}}</span>
      <span>准时率 {{onTimeLabel(g,batches.get(g.groupId))}} · 首检合格 {{rate(g.firstPassRate)}} · 返工 {{rate(g.reworkRate)}}</span>
    </summary>
    <div class="figures">
      <span>准时 {{g.onTime}} / 可判定 {{g.dated}} 批</span>
      <span>首检合格 {{g.passed??'待核'}} / {{g.inspected??'待核'}} 件</span>
      <span>返工 {{g.reworked??'待核'}} / {{g.reworkBase||'待核'}} 件</span>
      <span>复检合格 {{g.rechecked?g.recheckPassed:'待核'}} / {{g.rechecked||'待核'}} 件</span>
      <span v-if="g.pendingDisposition>0" class="reason">待处置不良 {{g.pendingDisposition}} 件次，含复检</span>
      <span>平均周期 {{g.avgHours==null?'待核':g.avgHours+' 小时'}} · {{g.cycleCount}} 批</span>
      <span>信息待核 {{g.incomplete}} 批</span>
    </div>
    <p>责任件次 · 加工方 {{g.supplierFault}} · 运输差异 {{g.transportDifference}} · 内部 {{g.internalFault}} · 待判 {{g.unknownFault}}</p>
    <article v-for="b in batches.get(g.groupId)" :key="[b.orderId,b.source,b.sourceId,b.attempt].join('/')">
      <b>{{label(b)}} · {{b.round>1?'返工回厂':'首次外发'}} {{b.dispatchNo}}</b>
      <p>发 {{b.sent}} · 收 {{b.received??'待核'}} · 待回 {{b.pending??'待核'}} 件 · 签收 {{b.signs??'待核'}} 次</p>
      <p>发出 {{b.sentAt||'待核'}} · 首约 {{b.dueAt||'待核'}} · 预计 {{b.expectedAt||'待核'}} · 末次签收 {{b.receivedAt||(b.received===0&&b.pending>0?'尚未签收':'待核')}}</p>
      <p v-if="b.notYetDue===true">尚未到期，暂不计准时率。</p>
      <p v-else-if="b.onTime==null" class="reason">准时情况待核，请核对发出、首次约定和签收记录，确认时间完整且数量一致。</p>
      <p v-else>{{b.onTime?'准时回厂':b.pending>0?'已逾期待回':'逾期回厂'}}</p>
      <p v-if="b.receiptIds">签收记录 {{b.receiptIds}}</p>
      <p v-if="b.checkIds">质检记录 {{b.checkIds}} · 初检 {{b.inspected??'未计'}} · 复检 {{b.rechecked??'未计'}} · 不良 {{b.rejected??'待核'}} 件次</p>
      <p v-if="b.pendingDisposition>0" class="reason">此批还有 {{b.pendingDisposition}} 件次不良待处置，请在原检验工序核对。</p>
      <p v-if="b.reviewStale" class="reason">原责任复核依据已变化，原分配不再计入。请主管重新核对签收和质检记录。</p>
      <p v-else-if="b.reviewId">主管复核 #{{b.reviewId}} · 加工方 {{b.reviewedSupplier}} · 运输 {{b.reviewedTransport}} · 内部 {{b.reviewedInternal}}</p>
      <p class="reason" v-if="b.missing.length">{{b.missing.join(' · ')}}</p>
      <button type="button" v-if="!order" @click="emit('select',b.orderId)">查看工单 #{{b.orderId}}</button>
      <small v-else-if="!sameOrder(b)" class="reason">批次与当前工单不符，请点击上方“重新核对”后再操作。</small>
      <template v-else-if="selected===b">
        <form @submit.prevent="save">
          <fieldset :disabled="saving||!!retry">
            <label v-if="action==='returnPlan'">预计回厂时间（北京时间）<input v-model="form.expectedAt" type="datetime-local" required/></label>
            <template v-else>
              <p>仅复核原始责任待核 {{b.reviewBase}} 件次，余量继续待核。不会改变检验结论。</p>
              <label v-for="[field,title] in [['supplierQty','加工方'],['transportQty','运输差异'],['internalQty','内部']]" :key="field">{{title}}
                <input v-model="form[field]" type="number" min="0" :max="b.reviewBase" required/></label>
            </template>
            <label>核对依据<input v-model.trim="form.note" maxlength="255" required/></label>
            <small v-if="issue||saving||retry" class="reason action-reason">{{saving?'正在提交，请稍候。':retry?'结果待核，请重试原操作。':issue}}</small>
            <button :disabled="!!issue" type="submit">{{action==='returnPlan'?'主管确认回厂计划':'主管确认责任分配'}}</button>
            <button type="button" @click="clearForm">取消</button>
          </fieldset>
          <button type="button" v-if="retry&&!saving" @click="save">重试原操作</button>
          <p class="reason" role="alert" v-if="error">{{error}}</p>
        </form>
      </template>
      <template v-else-if="!selected">
        <button type="button" v-if="b.pending>0&&planAllowed(b)" @click="edit(b,'returnPlan')">调整预计回厂</button>
        <small v-else-if="b.pending>0" class="reason">请主管核对当前流程、批次版本和工序轮次后调整。</small>
        <template v-if="b.reviewBase>0">
          <button type="button" :disabled="!!reviewIssue(b)" @click="edit(b,'reviewBatch')">复核责任</button>
          <small v-if="reviewIssue(b)" class="reason action-reason">{{reviewIssue(b)}}</small>
        </template>
      </template>
    </article>
  </details>
</section>
</template>

<style scoped>
.vendors {line-height:1.55;overflow-wrap:anywhere;margin:12px 0;color:#23463f}
h3 {font-size:15px;margin:0}
p {font-size:13px;margin:4px 0}
summary {cursor:pointer;padding:6px 0}
.vendor {margin-top:5px;border:1px solid #d5e3df;border-radius:7px;padding:4px 10px}
.vendor summary > span {display:block;font-size:13px}
.figures {display:grid;grid-template-columns:repeat(auto-fit,minmax(min(190px,100%),1fr));gap:6px;padding:8px;background:#f4f8f7}
article {padding:9px 0;border-top:1px solid #d7e6e1}
.vendors .reason {display:block;color:#a33222;font-size:13px}
fieldset {border:0;padding:4px 0;margin:0;min-width:0}
button,input {max-width:100%;font:inherit;border:1px solid #bdd3cb;background:white;color:inherit;border-radius:6px;min-height:38px;padding:6px;margin:2px}
input {box-sizing:border-box;display:block;width:100%}
button {cursor:pointer}
button:disabled {opacity:.6}
</style>
