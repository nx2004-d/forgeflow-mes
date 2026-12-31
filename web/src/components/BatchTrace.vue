<script setup>
import { computed } from 'vue'
import { pieces } from '../workshop-trace'
import { batchTrace } from '../batch-trace'

const props=defineProps({data:{type:Object,required:true}})
const trace=computed(()=>batchTrace(props.data))
</script>
<template>
  <details v-if="trace" class="ws-step batch-trace">
    <summary>分批核对<small>仅本轮 · 按实际记录</small></summary>
    <details v-for="batch in trace.batches" :key="batch.dispatchLineId" class="ws-step">
      <summary>
        <span>{{batch.batchKey||'电镀'}} · 外发明细 {{batch.dispatchLineId}}</span>
        <small>送出 {{pieces(batch.quantity)}} · 已签 {{pieces(batch.received)}}</small>
      </summary>
      <p>首次回厂 {{pieces(batch.first)}}<template v-if="batch.reworked!=null">，返镀回厂 {{pieces(batch.reworked)}}（单列）</template></p>
      <p v-if="batch.pending" class="danger">还有 {{batch.pending}} 条派单待收件人签收。</p>
      <p v-if="batch.mismatch" class="danger">请收发双方核对派单数量与实收记录。</p>
      <div class="ws-log">
        <article v-for="line in batch.lines" :key="line.returnLineId">
          <b>回厂 {{line.returnLineId}} · {{pieces(line.quantity)}}</b>
          <small v-if="line.replate">返镀来源 {{line.sourceReturnLineId?'回厂 '+line.sourceReturnLineId:'待核对'}}</small>
          <p v-if="!line.checks.length">尚无电镀品检记录</p>
          <div v-for="check in line.checks" :key="check.inspectionId">
            <p>品检 {{check.inspectionId}} · 合格 {{pieces(check.qualified)}} · 返镀 {{pieces(check.replate)}} · 不良 {{pieces(check.defects)}}</p>
            <p v-for="(h,i) in check.receipts" :key="i">H-{{h.handoffId}} · {{h.nextName}} · {{h.receiver||'收件人待核对'}} · 派单 {{pieces(h.quantity)}} · {{h.receivedAt?'实收 '+pieces(h.received):'待签收'}}</p>
          </div>
        </article>
      </div>
    </details>
    <div v-if="trace.hasPackaging||trace.hasShipping" class="packing">
      <b v-if="trace.hasPackaging">包装通过 {{pieces(trace.packed)}}</b>
      <span v-if="trace.hasShipping">实际出货 {{pieces(trace.shipped)}}</span>
      <span v-if="trace.spare != null">留厂备用 {{pieces(trace.spare)}}</span>
      <p v-if="trace.difference" class="danger">{{trace.spare == null ? '出货' : '实发加备用'}}比包装通过{{trace.difference>0?'多':'少'}} {{pieces(Math.abs(trace.difference))}}，请出货岗位核对差异记录。</p>
      <p v-for="(pack,i) in trace.passed" :key="i">包装批次 {{pack.batchKey||'待核对'}} · {{pieces(pack.quantity)}}{{pack.releaseKind==='RECHECK'?' · 复检放行':pack.releaseKind==='INITIAL'?' · 初检放行':''}}</p>
      <small>按本轮包装放行与发货记录核对。逐箱来源请由有权限的人员在装箱记录中核实。</small>
    </div>
  </details>
</template>
<style scoped>
.batch-trace{background:#f3f8f6;border-radius:6px;margin-bottom:12px}
.batch-trace>.ws-step,.packing{padding:0 10px 10px}
.packing{padding-top:8px}
.packing span{display:inline-block;margin-left:8px}
.batch-trace p{margin:4px 0;font-size:14px}
.batch-trace summary small{text-align:right}
</style>
