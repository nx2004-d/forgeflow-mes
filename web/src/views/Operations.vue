<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import { computed, onMounted, ref, nextTick } from 'vue'
import { api } from '../api'
import { useMobile, useListDate } from '../use-mobile'
import { dueLabel,kitLabel,money,subtotal } from '../production-operations'
import BoxTrace from '../components/BoxTrace.vue'
import OrderKitting from '../components/OrderKitting.vue'
import OperationsMetrics from '../components/OperationsMetrics.vue'
import OperationsLedger from '../components/OperationsLedger.vue'
import OperationsInsights from '../components/OperationsInsights.vue'
import McpGrants from '../components/McpGrants.vue'
import WorkshopTrace from '../components/WorkshopTrace.vue'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import { dateRange } from '../filter-dates'
import '../styles/operations.css'

const endpoint='/mes/operations/orders'
const query=ref(''),search=ref(''),page=ref(1),list=ref({}),order=ref(null),error=ref(''),panel=ref(null)
const orderDates=ref(dateRange())
const tab=ref('材料齐套'),loading=ref(false),tracing=ref(false)
const mobileDetail=ref(false),opening=ref(false),queue=ref(null),filter=ref('全部')
const mobile=useMobile()
const listDate=useListDate(mobile)
const overdue=row=>row.daysLeft<0 && !['SHIPPED','CLOSED','CANCELED'].includes(row.flowStatus) && !['CANCELED','FINISHED','HISTORICAL_UNACTIVATED'].includes(row.status)
const filters=[
  ['全部',()=>true],
  ['逾期',overdue],
  ['缺料',row=>row.shortages>0],
  ['待审批',row=>row.issues>0]
]
const groups=computed(()=>filters.map(([name,test])=>({name,rows:(list.value.rows||[]).filter(test)})))
const rows=computed(()=>groups.value.find(group=>group.name===filter.value).rows)
let listPosition=0
let request=0,detail=0
function applyFilter(name,reset=false){
  filter.value=name
  queue.value?.scrollTo(0,0)
  if(mobile.value){
    if(reset){detail++;order.value=null;opening.value=false;window.scrollTo(0,0)}
    return
  }
  if(!reset&&rows.value.some(row=>row.id===order.value?.id))return
  if(rows.value.length)select(rows.value[0].id,false)
  else {detail++;order.value=null;opening.value=false;tracing.value=false}
}
function moveFocus(event,direction){
  const target=direction===1?event.currentTarget.nextElementSibling:event.currentTarget.previousElementSibling
  target?.focus()
}
async function back(){
  mobileDetail.value=false
  if(opening.value){detail++;opening.value=false}
  error.value=''
  await nextTick()
  window.scrollTo(0,listPosition)
  queue.value?.querySelector('[aria-pressed=true]')?.focus({preventScroll:true})
}
async function refresh(n=page.value,choose=false){
  const seq=++request,selection=detail
  loading.value=true;error.value=''
  try{
    const {data}=await api(endpoint,{query:{page:n,search:search.value,...orderDates.value}})
    if(seq!==request)return
    list.value=data;page.value=n
    if(choose&&selection===detail)applyFilter('全部',true)
  }catch(e){if(seq===request)error.value=e.message}
  finally{if(seq===request)loading.value=false}
}
async function select(id,scroll=true,keep=false){
  const seq=++detail
  if(!keep){
    order.value=null;tracing.value=false;opening.value=true
    if(scroll&&mobile.value){
      listPosition=window.scrollY
      mobileDetail.value=true
      window.scrollTo(0,0)
    }
    panel.value?.scrollTo(0,0)
  }
  error.value=''
  try{
    const {data}=await api(endpoint+'/'+id)
    if(seq!==detail)return
    if(String(data?.id)!==String(id))throw new Error('工单与所选记录不符，请重新查询。')
    order.value=data
    if(scroll&&!mobile.value){await nextTick();panel.value?.scrollIntoView({block:'nearest'})}
  }catch(e){
    if(seq===detail){
      if(!keep&&mobileDetail.value)await back()
      error.value=e.message
    }
  }
  finally{if(seq===detail)opening.value=false}
}
function changed(){
  if(order.value)select(order.value.id,false,true)
  refresh()
}
function submit(){search.value=query.value.trim();refresh(1,true)}
function applyDates(value){orderDates.value=dateRange(value);submit()}
onMounted(()=>refresh(1,true))
</script>

<template>
<div class="ops" :class="{'ops-open':mobileDetail}">
  <header class="ops-head">
    <button v-if="mobileDetail" class="ops-back" @click="back">‹ 返回列表</button>
    <h1>生产统筹</h1><McpGrants/><span>按交期优先排列 · 人工确认排产</span>
    <button :disabled="loading||opening" @click="changed">刷新</button>
    <small v-if="loading || opening" class="action-reason">{{ opening ? "正在打开工单，请稍候。" : "正在刷新列表，请稍候。" }}</small>
  </header>
  <div v-if="list.summary" class="ops-kpis">
    <div v-for="[key,label] in [['active','在制工单'],['late','逾期未结'],['undated','交期待核对'],['shortOrders','缺料工单'],['unchecked','齐套待核对']]" :key="key">
      <small>{{label}}</small><strong :class="{risk:list.summary[key]>0&&['late','shortOrders'].includes(key)}">{{list.summary[key]}}</strong>
    </div>
  </div>
  <OperationsMetrics @select="select"/>
  <p v-if="error" class="risk" role="alert">{{error}}</p>
  <div class="ops-grid">
    <section class="ops-card queue">
      <form class="ops-line ops-date-search" @submit.prevent="submit">
        <input v-model="query" type="search" enterkeyhint="search" aria-label="搜索工单" maxlength="80" placeholder="流水号、单号或产品"/>
        <DateRangeFilter :model-value="orderDates" label="开单日期" :disabled="loading" @update:model-value="applyDates" />
        <button class="primary" :disabled="loading">查询</button>
      </form>
      <small v-if="loading" class="action-reason" role="status">查询中，请等列表更新。</small>
      <div v-if="orderDates.dateFrom"><DateRangeSummary :model-value="orderDates" label="开单" :disabled="loading" @clear="applyDates()" /></div>
      <small>{{search?'含历史及已结工单':'在制工单'}} · 共 {{list.total??'…'}} 单 · 本页筛选</small>
      <div class="ops-filters" role="group" aria-label="本页筛选">
        <button v-for="group in groups" :key="group.name" :aria-pressed="filter===group.name" @click="applyFilter(group.name)">
          {{group.name}} <b>{{group.rows.length}}</b>
        </button>
      </div>
      <div ref="queue" class="ops-list" aria-label="工单列表">
        <template v-for="row in rows" :key="row.id">
        <div v-if="mobile" class="ops-mobile">
          <MobileOrderArt :order-id="row.id" :serial-no="row.serialNo || row.orderNo" :orders="rows" @gallery-close="source=>select(source.key,false)" />
          <button class="ops-item" :aria-pressed="order?.id===row.id" @click="select(row.id)">
            <span class="ops-summary">
              <span><b>{{row.serialNo||row.orderNo}}</b> <em>{{row.currentStage||row.flowStatus||'待核对'}}</em></span>
              <span>{{row.quantity??'待核对'}} 件 · <span :class="{risk:overdue(row)}">{{listDate(dueLabel(row))}}</span></span>
              <span :class="{risk:row.shortages>0}">{{kitLabel(row)}}{{row.issues?' · 待审批 '+row.issues:''}}</span>
            </span>
            <span class="ops-action">查看</span>
          </button>
        </div>
        <button v-else class="ops-item"  :aria-pressed="order?.id===row.id" @click="select(row.id)"
                @keydown.down.prevent="moveFocus($event,1)" @keydown.up.prevent="moveFocus($event,-1)">
          <b>{{row.serialNo||row.orderNo}}</b><span :class="{risk:overdue(row)}">{{listDate(dueLabel(row))}}</span>
          <small>{{row.productName||row.orderNo}}</small><span>{{row.quantity??'待核对'}} 件</span>
          <small class="ops-stage">{{row.currentStage||row.flowStatus||'待核对'}} · <span :class="{risk:row.shortages>0}">{{kitLabel(row)}}</span>{{row.issues?' · 待审批 '+row.issues:''}}</small>
        </button>
        </template>
        <p v-if="!rows.length&&!error" role="status">{{loading?'正在查询…':list.total?'本页无匹配工单，可切换筛选或翻页。':'暂无匹配工单'}}</p>
      </div>
      <div class="ops-line ops-pages"><button :disabled="page===1||loading" @click="refresh(page-1,true)">上一页</button>
        <span>{{page}} / {{Math.max(1,Math.ceil((list.total||0)/25))}}</span>
        <button :disabled="page*25>=list.total||loading" @click="refresh(page+1,true)">下一页</button>
        <small v-if="loading || page===1 || page*25>=list.total" class="action-reason">{{ loading ? '正在加载，请稍后翻页。' : !list.total ? '暂无记录，请调整查询条件。' : list.total<=25 ? '只有一页。' : page===1 ? '已是第一页。' : '已是最后一页。' }}</small>
      </div>
    </section>
    <section ref="panel" class="ops-card detail" :class="{'ops-empty':list.total===0&&!order&&!opening}">
      <p v-if="opening" role="status">正在读取工单…</p>
      <template v-else-if="order">
        <div class="ops-line"><h2>{{order.serialNo||order.orderNo}}　{{order.productName}}</h2>
          <router-link :to="'/orders/'+order.id+'?tab=progress'">订单详情</router-link>
          <button v-if="order.flowStatus" @click="tracing=true">查看全程</button></div>
        <p>{{order.orderNo}} · {{order.quantity??'待核对'}} 件 · {{order.currentStage||order.flowStatus||'未启用'}} · 承诺交期 {{listDate(order.dueDate)||'待核对'}}</p>
        <div class="ops-line status"><b>{{kitLabel(order)}}</b><span>待审批 {{order.issues}} 项</span><span>实际已知小计 {{money(order.costVariance ? order.costVariance.totals?.knownActual : subtotal(order))}} 元</span></div>
        <p v-if="order.missingBom" class="risk">仍有 {{order.missingBom}} 条工单 BOM 未纳入清单，请逐项核对。</p>
        <p v-if="['HISTORICAL_UNACTIVATED','CANCELED'].includes(order.status)" class="risk">工单未启用或已取消，仅供查阅。</p>
        <nav class="ops-tabs" aria-label="统筹功能">
          <button v-for="t in ['材料齐套','逐箱追溯','设备排产','成本核算','图稿与模具']" :key="t" :aria-pressed="tab===t" @click="tab=t">{{t}}</button>
        </nav>
        <div :key="order.id">
          <OrderKitting v-if="tab==='材料齐套'" :order-id="order.id" @changed="changed"/>
          <BoxTrace v-else-if="tab==='逐箱追溯'" :order-id="order.id" @changed="changed"/>
          <OperationsInsights v-else-if="tab==='设备排产'" :order-id="order.id" :refresh-key="order" @changed="changed"/>
          <OperationsLedger v-else :key="tab" :order="order" :tab="tab" @changed="changed" @kitting="tab='材料齐套'"/>
        </div>
        <WorkshopTrace v-if="tracing" :order-id="order.id" @close="tracing=false"/>
      </template>
      <template v-else-if="!loading&&list.total===0"><p>暂无匹配工单，可搜索历史单号或先登记设备。</p>
        <OperationsLedger tab="设备排产" :order="null" @changed="changed"/></template>
      <p v-else-if="!error&&!loading">请从列表中选择工单。</p>
    </section>
  </div>
</div>
</template>

<style scoped>
.ops .ops-date-search {flex-wrap:nowrap}
.ops .ops-date-search > :is(input,.primary) {min-width:0;height:44px}
.ops .ops-date-search > .primary {flex:none}
</style>
