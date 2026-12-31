<script setup>
import PageBoundary from '../components/PageBoundary.vue'
import { ref,onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { api,label } from '../api'
import { useSession } from '../session'
const session=useSession(),router=useRouter(),rows=ref([]),total=ref(0),page=ref(1),query=ref(''),busy=ref(false),error=ref(''),detail=ref(null),dialog=ref(false)
async function load(){busy.value=true;error.value='';try{const r=await api('/mes/pro/workorder/list',{query:{pageNum:page.value,pageSize:30,workorderCode:query.value}});rows.value=r.rows;total.value=r.total}catch(e){error.value=e.message}finally{busy.value=false}}
async function open(row){
  error.value=''
  try{
    // Only an explicit 404 identifies a historical order. Never downgrade 401/403/transport failures.
    try{const r=await api('/badge/flow/orders/'+row.workorderId+'/allowed-actions');await router.push('/orders/'+r.data.order.workorderId);return}
    catch(e){if(e.code!==404)throw e}
    detail.value=(await api('/mes/pro/workorder/'+row.workorderId)).data;dialog.value=true
  }catch(e){error.value=e.message}
}
onMounted(load)
</script>
<template><div class="management-page"><Teleport defer to="#management-header"><div class="management-heading"><h1>旧订单只读查询</h1></div></Teleport><p class="management-intro">保留历史数据读取；识别到新流程订单时转入新详情页。</p><small v-if="busy" class="action-reason" role="status">正在读取旧订单，请等加载完成再操作。</small>
<div class="panel" v-loading="busy"><div class="toolbar"><el-input v-model="query" placeholder="订单编号" @keyup.enter="page=1;load()" /><el-button @click="page=1;load()">查询</el-button></div><el-alert v-if="error" :title="error" type="error" :closable="false" /><el-table :data="rows" stripe border><el-table-column prop="workorderCode" label="订单编号" min-width="180" /><el-table-column prop="workorderName" label="名称" min-width="170" /><el-table-column label="状态"><template #default="{row}">{{ label(row.status) }}</template></el-table-column><el-table-column prop="requestDate" label="交期" /><el-table-column label="操作"><template #default="{row}"><el-button v-if="session.can('mes:pro:workorder:query')" link @click="open(row)">查看</el-button></template></el-table-column></el-table><el-pagination v-model:current-page="page" :total="total" :page-size="30" layout="total, prev, pager, next" @current-change="load" />
<PageBoundary :loading="busy" :failed="!!error" :page="page" :size="30" :total="total" /></div>
<el-dialog v-model="dialog" title="历史订单 · 只读" width="550px"><el-descriptions v-if="detail" :column="1" border><el-descriptions-item label="订单编号">{{ detail.workorderCode }}</el-descriptions-item><el-descriptions-item label="名称">{{ detail.workorderName }}</el-descriptions-item><el-descriptions-item label="产品">{{ detail.productName }}</el-descriptions-item><el-descriptions-item label="数量">{{ detail.quantity??'未填写' }}</el-descriptions-item><el-descriptions-item label="交期">{{ detail.requestDate||'未填写' }}</el-descriptions-item><el-descriptions-item label="状态">{{ label(detail.status) }}</el-descriptions-item></el-descriptions><p class="muted">历史订单不使用新流转写入接口。本页不提供编辑、删除或关单操作。</p></el-dialog></div></template>
