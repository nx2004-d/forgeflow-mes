<script setup>
import { onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { useSession } from '../session'

const props=defineProps({ serial:{type:String,default:''} })
const session=useSession(), visible=ref(false), busy=ref(false), error=ref('')
const serialNo=ref(''), batchId=ref(''), review=ref(false), rows=ref([]), more=ref(false)
const outcome={ CREATED:'已建单', MATCHED:'已匹配原单', REVIEW:'待核对', PARSE_ERROR:'解析异常' }
const approval={ PENDING:'待审批', APPROVED:'已批准变更', REJECTED:'已驳回变更' }
const action={ bind:'核定图稿', change:'申请变更', approve:'批准变更', reject:'驳回变更', cancel:'撤销', assign:'业务员分配' }
const downloading=ref(null), downloadError=ref(null)
let request, original
function canDownload(row) {
  return row.source==='EXCEL' && row.sheetName && row.rowNo && /^[1-9]\d*$/.test(row.batchId)
    && row.actor && String(session.user?.userId)===String(row.actor)
    && session.can('mes:pro:workorder:list') && session.can('mes:pro:workorder:add')
}
async function download(row) {
  if(downloading.value || !canDownload(row)) return
  const current=original=new AbortController(), token=session.token
  downloading.value=row.receiptId
  downloadError.value=null
  try {
    const blob=await api('/mes/orders/intake/batches/'+row.batchId+'/original',{
      responseType:'blob',timeoutMs:90000,signal:current.signal
    })
    if(current.signal.aborted || session.token!==token || !canDownload(row)) return
    if(!(blob instanceof Blob) || !blob.size || !blob.type.startsWith('application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'))
      throw new Error('工作簿原件格式异常，请联系管理员核对。')
    const url=URL.createObjectURL(blob)
    const link=document.createElement('a')
    link.href=url
    link.download='intake-'+row.batchId+'.xlsx'
    link.click()
    setTimeout(()=>URL.revokeObjectURL(url),1000)
  } catch(e) {
    if(current.signal.aborted || session.token!==token) return
    downloadError.value={id:row.receiptId,message:e.message || '原件下载失败，请重试。'}
  } finally {
    if(original===current) downloading.value=null
  }
}
function reset() {
  request?.abort()
  original?.abort()
  downloading.value=downloadError.value=null
  busy.value=more.value=false
  rows.value=[]
  error.value=''
}
async function load(append=false) {
  if (busy.value) return
  if (!append) reset()
  if ([serialNo.value,batchId.value].some(value=>value && (!/^\d{1,18}$/.test(value) || !/[1-9]/.test(value)))) {
    error.value='请填写有效的数字流水号或批次号。'
    return
  }
  const query={ serialNo:serialNo.value, batchId:batchId.value, review:review.value,
    before:append ? rows.value.at(-1)?.receiptId : undefined }
  busy.value=true
  error.value=''
  const current=request=new AbortController()
  try {
    const {data}=await api('/mes/orders/intake/receipts',{query,signal:current.signal})
    if (current.signal.aborted) return
    if (!Array.isArray(data?.rows)) throw new Error('回执格式异常，请重新查询。')
    rows.value=append ? [...rows.value,...data.rows] : data.rows
    more.value=data.more===true
  } catch(e) {
    if (!current.signal.aborted) {
      if ([401,403].includes(e.code)) reset()
      error.value=e.message || '回执查询失败，请稍后重试。'
    }
  } finally {
    if (current===request) busy.value=false
  }
}
function show(){
  visible.value=true
  serialNo.value=props.serial
  batchId.value=''
  review.value=false
  load()
}
watch(()=>session.token,()=>{visible.value=false;reset()})
onBeforeUnmount(reset)
</script>
<template>
  <el-button v-if="session.can('mes:pro:workorder:list') && session.can('mes:pro:workorder:add','mes:order:approve')"
    native-type="button" @click="show">入单回执</el-button>
  <el-dialog v-model="visible" title="入单回执" width="min(94vw,650px)" append-to-body destroy-on-close @close="reset">
    <form class="receipt-filter" aria-label="入单回执查询" @submit.prevent="load()">
      <input v-model.trim="serialNo" aria-label="回执流水号" placeholder="生产流水号" inputmode="numeric" maxlength="18" @input="reset">
      <input v-model.trim="batchId" aria-label="导入批次号" placeholder="导入批次号" inputmode="numeric" maxlength="18" @input="reset">
      <label><input type="checkbox" v-model="review" @change="reset();load()">待核对及异常</label>
      <el-button type="primary" :disabled="busy" native-type="submit">查询回执</el-button>
    </form>
    <small v-if="busy" class="action-reason" role="status">正在查询回执，请稍候。</small>
    <p v-else-if="error" role="alert" class="action-reason">{{error}}</p>
    <p v-else-if="!rows.length" role="status">当前范围内没有匹配的回执。</p>
    <p v-if="rows.some(row=>row.source==='EXCEL')" class="receipt-help">按经办人、文件摘要和工作表关联原件。行号由导入端提供，请与原表核对。</p>
    <section class="receipt-list" aria-label="入单记录">
      <article v-for="row in rows" :key="row.receiptId">
        <div><strong>{{row.serialNo ? '流水号 '+String(row.serialNo).padStart(6,'0') : '原始行待核对'}}</strong>
          <b>{{approval[row.reviewStatus] || outcome[row.outcome]}}</b></div>
        <p>{{row.source==='EXCEL'?'Excel 导入':'网页开单'}}<template v-if="row.batchId && row.rowNo && row.sheetName"> · 批次 {{row.batchId}} · {{row.sheetName}} 第 {{row.rowNo}} 行</template></p>
        <template v-if="row.source==='EXCEL'">
          <small v-if="!row.batchId || !row.rowNo || !row.sheetName" class="action-reason">未关联留存原件，请联系开单员核对原始资料。</small>
          <template v-else-if="canDownload(row)">
            <button class="receipt-download" type="button" :disabled="!!downloading" @click="download(row)">下载批次 {{row.batchId}} 整表原件</button>
            <small v-if="downloading" role="status" class="action-reason">正在核验并下载原件，请稍候。</small>
            <small v-else-if="downloadError?.id===row.receiptId" class="action-reason" role="alert">{{downloadError.message}}</small>
          </template>
          <small v-else class="action-reason">仅具备查单和开单权限的原经办人可下载整表。</small>
        </template>
        <small>回执 #{{row.receiptId}} · 经办人 #{{row.actor}} · {{row.createdAt?.replace('T',' ')}}</small>
        <p v-if="row.issue" class="action-reason">{{row.issue}}。<template v-if="row.outcome==='PARSE_ERROR'">请开单员修正原表后重新导入。</template>
          <template v-else-if="!row.reviewStatus">原单未覆盖，请开单员在原单核实，必要时申请变更。</template>
          <template v-else-if="row.reviewStatus==='PENDING'">请由另一名授权主管在原单复核。</template></p>
        <small v-if="row.decidedBy">审核人 #{{row.decidedBy}} · {{row.decidedAt?.replace('T',' ')}}</small>
        <p v-if="action[row.lastAction]">本单最近操作　{{action[row.lastAction]}}</p>
        <router-link v-if="row.workorderId" :to="'/orders/'+row.workorderId+'?tab=sheet'" @click="visible=false">核对原单与变更记录</router-link>
      </article>
    </section>
    <el-button v-if="more" :disabled="busy" @click="load(true)">加载更多回执</el-button>
  </el-dialog>
</template>
<style scoped>
.receipt-filter { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:8px; margin-bottom:10px }
.receipt-filter input:not([type=checkbox]) { width:100%; min-width:0; border:1px solid #cddcd5; padding:9px; border-radius:7px; box-sizing:border-box }
.receipt-filter input:not([type=checkbox]),.receipt-filter button,.receipt-filter label { min-height:44px }
.receipt-filter label { display:flex; align-items:center; gap:4px; font-size:13px }
.receipt-help { color:#53645e; font-size:13px }
.receipt-download { color:#13644b; border:1px solid #b9cfc4; background:white; min-height:44px; max-width:100%; border-radius:7px }
.receipt-list { max-height:55dvh; overflow:auto; overflow-wrap:anywhere; margin-bottom:10px }
.receipt-list article { padding:13px 0; border-top:1px solid #d9e6df; line-height:1.6 }
.receipt-list div { display:flex; justify-content:space-between; flex-wrap:wrap; gap:5px }
.receipt-list b,.receipt-list a { color:#13644b }
.receipt-list p { margin:4px 0 }
.receipt-list small { display:block }
.receipt-list a { display:inline-flex; min-height:44px; align-items:center }
</style>
