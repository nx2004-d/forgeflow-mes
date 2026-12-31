<script setup>
import { ref, onMounted, inject, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, label } from '../api'
import { useSession } from '../session'
import DepartmentRework from '../components/DepartmentRework.vue'
import ManagerHome from '../components/ManagerHome.vue'
import ArrivalSelection from '../components/ArrivalSelection.vue'
import OrderTable from '../components/OrderTable.vue'
import { flowDisplayRows } from '../flow-display-status'
import { arrivalSerials, useArrivalRefresh, useVisibleArrivals } from '../production-arrivals'
import { canReviewRework } from '../rework-workbench'
const session=useSession(), rows=ref([]),total=ref(0),busy=ref(false),error=ref('')
const lane = ref('')
const visibleRows = computed(() => lane.value
  ? rows.value.filter(row => row.currentStage?.stageStatus === lane.value)
  : rows.value)
const route = useRoute(), router = useRouter()
const inbox=inject('coordinationInbox',null)
const management=computed(()=>inbox?.value?.admin && session.can('mes:route:manage') && route.query.view!=='personal' && !route.query.arrivals)
let latest=0
async function load(){const request=++latest;busy.value=true;error.value='';try{const r=await api('/badge/flow/my/queue',{query:{pageNum:1,pageSize:10}});if(request!==latest)return;total.value=r.data.total;await flowDisplayRows(r.data.rows.slice(0,10),next=>{if(request===latest){rows.value=next;busy.value=false}})}catch(e){if(request===latest)error.value=e.message}finally{if(request===latest)busy.value=false}}
function openArrival(serial) {
  const serials = arrivalSerials(route.query.arrivals)
  const ids = arrivalSerials(route.query.arrivalWorkorders)
  const index = serials.indexOf(serial)
  const workorderId = ids[index]
  if (workorderId) void router.push({ name:'order', params:{ id:workorderId }, query:{
    tab:'progress', arrivals:serial, stage:route.query.stage, arrivalKind:route.query.arrivalKind,
    arrivalSteps:typeof route.query.arrivalSteps==='string' ? route.query.arrivalSteps.split(',')[index] : undefined
  } })
}
useVisibleArrivals(route,()=>busy.value || error.value || management.value ? [] : visibleRows.value)
useArrivalRefresh(null, () => { void load() })
onMounted(load)
</script>
<template><ManagerHome v-if="management"/><div v-else class="management-page personal-home"><Teleport defer to="#management-header"><div class="management-heading"><h1>生产工作台</h1><router-link v-if="session.can('mes:pro:workorder:add')" to="/orders/new"><el-button type="primary">创建生产订单</el-button></router-link></div></Teleport><DepartmentRework v-if="canReviewRework(session)" /><p class="management-intro">查看当前任务，推进每一次部门交接</p>
<div class="grid"><div class="stat"><span class="muted">我的待办总数</span><strong>{{ total }}</strong><span class="muted">已分配部门的待接收 / 进行中订单</span></div>
<div v-for="state in ['WAIT_RECEIVE','IN_PROGRESS']" :key="state" class="stat"><span class="muted">最近10条 · {{ label(state) }}</span><strong>{{ rows.filter(o=>o.currentStage?.stageStatus===state).length }}</strong><span class="muted">按最近10条的当前工序计算</span></div><div class="stat"><span class="muted">流程原则</span><h3>按工序流转，再完工</h3><p class="muted">完成后自动交给下一部门</p></div></div>
<small v-if="busy" class="action-reason" role="status">正在读取部门队列，请等加载完成再操作。</small>
<div class="panel" v-loading="busy"><div class="page-head"><h2>我的部门队列</h2><el-button @click="load">刷新</el-button></div><ArrivalSelection @select="openArrival" /><el-alert v-if="error" :title="error" type="error" :closable="false" /><nav class="mh-tabs" aria-label="最近十条任务筛选">
  <button v-for="([key,title]) in [['','全部'],['WAIT_RECEIVE','待接收'],['IN_PROGRESS','生产中']]"
    :key="key" type="button" :aria-pressed="lane===key" @click="lane=key">{{title}}</button>
</nav>
<OrderTable :rows="visibleRows" /><p class="muted">显示最近10条。管理员的全局订单请前往进度看板；看板权限不会扩大部门待办范围。</p></div></div></template>
