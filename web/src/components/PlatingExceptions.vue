<script setup>
import {ref,onMounted} from 'vue'
import {api} from '../api'
import {stageHandoffBase} from '../feature-flags'
import StageHandoffWorkbench from './StageHandoffWorkbench.vue'
const props=defineProps({mode:String,serial:String})
const emit=defineEmits(['changed'])
const term=ref(props.serial||''),rows=ref([]),loading=ref(false),error=ref(''),page=ref(1),next=ref(false)
const codes=['FORGEFLOW-N008','FORGEFLOW-N009']
async function load(number=1){
  if(loading.value)return
  loading.value=true;error.value=''
  try{
    const results=await Promise.all(['BEFORE','AFTER'].map(async stageKey=>{
      try{return (await api(stageHandoffBase+'/plating-orders',{query:{stageKey,search:term.value,pageNum:number,pageSize:15}})).data}
      catch(e){if(e.code===403)return {rows:[],total:0};throw e}
    }))
    const map=new Map()
    for(const row of results.flatMap(r=>r.rows)){
      if(!row.enabled || props.mode==='已签收更正'&&!row.hasSignedDeliveries&&!row.correctionPendingCount)continue
      map.set(row.workorderId,row)
    }
    rows.value=[...map.values()]
    page.value=number;next.value=results.some(r=>r.total>number*15)
  }catch(e){error.value=e.message}finally{loading.value=false}
}
function changed(){load();emit('changed')}
onMounted(()=>load())
</script>
<template>
  <form class="exception-lookup" @submit.prevent="load()"><input v-model.trim="term" placeholder="输入流水号或订单号" aria-label="查找异常工单"><button>查找</button></form>
  <p v-if="error" role="alert">{{error}}</p>
  <small v-else-if="loading" class="action-reason" role="status">正在查询异常工单，请稍候再查找或翻页。</small>
  <p v-else-if="!rows.length">本页没有相关记录，请按单号查找。</p>
  <article v-for="row in rows" :key="row.workorderId">
    <b>{{row.serialNo}}　{{row.orderNo}}</b>
    <StageHandoffWorkbench :order-id="row.workorderId" :workshop-codes="codes"
      :summary="mode==='已签收更正'||mode==='异常记录'?undefined:row" @changed="changed"
      v-slot="{enabled,visibleStages,canShow,actionCount,open}">
      <div v-for="stage in enabled?visibleStages:[]" :key="stage.stageId">
        <button v-if="mode==='异常收货' && canShow(stage,'receive')" @click="open('receive',stage.stageId)">{{stage.workshopName}} · 异常收货</button>
        <button v-if="mode==='补报审批' && canShow(stage,'makeup')" @click="open('makeup',stage.stageId)">{{stage.workshopName}} · 补报审批 {{actionCount(stage)||''}}</button>
        <template v-if="mode==='异常记录'">
          <button v-if="!stage.isFirstStage && canShow(stage,'receive')" @click="open('receive',stage.stageId)">{{stage.workshopName}} · 收货记录</button>
          <button v-if="canShow(stage,'makeup')" @click="open('makeup',stage.stageId)">{{stage.workshopName}} · 补报记录</button>
        </template>
      </div>
    </StageHandoffWorkbench>
  </article>
  <button v-if="page>1" @click="load(page-1)">上一页</button>
  <button v-if="next" @click="load(page+1)">下一页</button>
</template>
<style scoped>
.exception-lookup{display:flex;gap:6px;margin-bottom:12px}
input{min-width:0;flex:1;padding:10px;border:1px solid #b9cdc3;border-radius:8px;font-size:16px}
article{border-top:1px solid #dce6e2;padding:14px 0}
button{border:1px solid #97baad;background:white;color:#124f3a;border-radius:7px;padding:10px;cursor:pointer;margin:4px 4px 4px 0}
b{display:block;margin-bottom:6px}
</style>
