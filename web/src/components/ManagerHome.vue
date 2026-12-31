<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import OrderArtworkCell from './OrderArtworkCell.vue'
import { workshopGalleryRow } from '../order-gallery'
import { useRouter } from 'vue-router'
import { useSession } from '../session'
import { api } from '../api'
import { navigation } from '../router'
import { countText, rate, taskTitle, threshold } from '../workshop'
import { caseStatus } from '../coordination'
import { Search, Tickets, CircleCheck, Van, DataAnalysis } from '@element-plus/icons-vue'
import '../styles/manager-home.css'

const session=useSession(),router=useRouter()
const data=ref(null),cases=ref(null),busy=ref(false),error=ref(''),search=ref(''),panel=ref('ISSUE')
const pinKey='forgeflow-manager-pins-'+session.user.userId
const links=navigation(session).filter(item=>item.name!=='home')
const pins=ref(['orders','workshop','quality']),editing=ref(false),choices=ref([])
try {
  const saved=JSON.parse(localStorage.getItem(pinKey))
  if(Array.isArray(saved))pins.value=saved.filter(k=>links.some(x=>x.name===k)).slice(0,5)
}catch{}
function edit() { choices.value=[...pins.value];editing.value=true }
function commit(){
  pins.value=choices.value.slice(0,5);editing.value=false
  try{localStorage.setItem(pinKey,JSON.stringify(pins.value))}catch{error.value='浏览器暂不能保存常用入口，仅本次生效。'}
}
const canSeeArtwork=computed(()=>session.can('mes:order:artwork:read') &&
  session.can('mes:pro:workorder:list','mes:pro:workorder:query','badge:progress:board'))
const filters=[['ESCALATED','需介入'],['ISSUE','生产异常'],['DUE','已过交期'],['LATE','停留超时']]
const fullLink=computed(()=>panel.value==='ESCALATED'?'/coordination?status=ESCALATED':{path:'/workshop',query:{lane:panel.value}})
const backlog=computed(()=>data.value?.backlog||[])
const total=computed(()=>backlog.value.reduce((s,row)=>s+Number(row.orders),0))
const items=computed(()=>panel.value==='ESCALATED'?cases.value?.rows:data.value?.rows)
const taskGalleryRows=computed(()=>(items.value||[]).slice(0,5).map(workshopGalleryRow))
const overview=computed(()=>{
  const d=data.value
  if(!d)return []
  const volume=v=>countText(v.pieces)+' 件'+(v.unknown?' · '+v.unknown+' 单数量待核':'')
  return [
    [Tickets,'今日接单',countText(d.received.orders),'单',volume(d.received),'/orders'],
    [CircleCheck,'生产完工',countText(d.packed.pieces),'件',d.packed.orders+' 单完成包装品检','/workshop'],
    [Van,'实际出货',countText(d.shipped.pieces),'件',d.shipped.orders+' 单已出货','/shipping'],
    [DataAnalysis,'初检不良率',rate(d.quality),'',countText(d.quality.rejected)+' / '+countText(d.quality.inspected)+' 检查件次','/quality']
  ]
})
let request, timer
async function load(key=panel.value){
  if(document.hidden)return
  request?.abort()
  const current=request=new AbortController()
  busy.value=true;error.value=''
  let hours=24
  try{hours=threshold(localStorage.getItem('forgeflow-workshop-hours-'+session.user.userId))||24}catch{}
  try{
    const [view,queue]=await Promise.all([
      api('/mes/workshop/overview',{query:{lane:key==='ESCALATED'?'ISSUE':key,hours},signal:current.signal}),
      api('/mes/coordination/cases',{query:{status:'ESCALATED'},signal:current.signal})
    ])
    if(current!==request)return
    data.value=view.data;cases.value=queue.data
    if(!items.value && !data.value?.rows)throw new Error('请重新读取今日数据')
    panel.value=key
  }catch(e){if(!current.signal.aborted)error.value=e.message||'读取失败，请重试'}
  finally{if(current===request)busy.value=false}
}
function refresh(){if(!busy.value&&!editing.value)load()}
function lookup(){router.push({path:'/workshop',query:{lane:'TRACK',search:search.value.trim()||undefined}})}
onMounted(()=>{
  load()
  timer=setInterval(refresh,45000)
  window.addEventListener('forgeflow-coordination-refresh',refresh)
  window.addEventListener('forgeflow-rework-changed',refresh)
  window.addEventListener('focus',refresh)
  document.addEventListener('visibilitychange',refresh)
})
onBeforeUnmount(()=>{
  clearInterval(timer)
  request?.abort()
  window.removeEventListener('forgeflow-coordination-refresh',refresh)
  window.removeEventListener('forgeflow-rework-changed',refresh)
  window.removeEventListener('focus',refresh)
  document.removeEventListener('visibilitychange',refresh)
})
</script>
<template>
<div class="management-page manager-home">
  <Teleport defer to="#management-header"><div class="management-heading"><h1>管理首页</h1><time v-if="data?.asOf" class="mh-date">{{ String(data.asOf).slice(0,10) }}</time></div></Teleport>
  <div class="mh-top">
    <form @submit.prevent="lookup"><input v-model="search" maxlength="80" placeholder="流水号或工单号" aria-label="查找工单"><button><Search/>订单追溯</button></form>
    <router-link to="/workshop">生产日报</router-link><router-link class="mh-primary" to="/workshop?lane=TRACK">发起催办</router-link>
  </div>
  <div class="mh-pins">
    <template v-if="editing"><label v-for="r in links" :key="r.name"><input type="checkbox" v-model="choices" :value="r.name" :disabled="choices.length>=5&&!choices.includes(r.name)">{{r.meta.title}}</label>
    <small v-if="choices.length>=5 && links.some(r=>!choices.includes(r.name))" class="action-reason">已选满 5 项，请先取消一项再添加。</small>
    <button @click="commit">保存（最多 5 项）</button><button @click="editing=false">取消</button></template>
    <template v-else><router-link v-for="k in pins" :key="k" :to="{name:k}">{{links.find(l=>l.name===k)?.meta.title}}</router-link>
    <button @click="edit">编辑常用入口</button><router-link to="/?view=personal">部门队列</router-link></template>
  </div>
  <div role="alert" v-if="error">{{error}} <button @click="load()">重试</button></div>
  <template v-if="data">
    <section class="mh-stats" aria-label="今日生产日报">
      <router-link v-for="[ic,title,value,unit,note,url] in overview" :key="title" :to="url">
        <span><component :is="ic"/>{{title}}</span><strong>{{value}} <small>{{unit}}</small></strong><small>{{note}}</small>
      </router-link>
    </section>
    <div class="mh-grid">
      <section>
        <div class="mh-row"><h2>今日关注</h2><router-link to="/coordination">全部督办 ›</router-link></div>
        <nav class="mh-tabs" aria-label="关注类型"><button v-for="[k,title] in filters" :key="k" :aria-pressed="panel===k" :disabled="busy" @click="load(k)">{{title}} <b>{{k==='ESCALATED'?cases.total:data.counts[k]}}</b></button></nav>
        <small v-if="busy" class="action-reason" role="status">正在读取今日关注，请等刷新完成再切换。</small>
        <template v-if="panel==='ESCALATED'">
          <router-link v-for="row in items.slice(0,5)" :key="row.id" class="mh-item" :to="{path:'/coordination',query:{id:row.id}}">
            <span><b>{{row.serialNo||row.workorderCode}} · {{row.department}}</b><small>{{row.supervisorName}} · {{row.note}}</small></span><em>{{row.timedOut?'反馈超时':caseStatus(row)}} ›</em>
          </router-link>
          <div v-if="!items.length" class="mh-empty"><CircleCheck/><strong>暂无需要介入的督办</strong><small>主管上报或 24 小时无进展的督办会出现在这里</small></div>
        </template>
        <template v-else>
          <div v-for="row in taskGalleryRows" :key="row.galleryKey" class="mh-task">
            <OrderArtworkCell v-if="canSeeArtwork && row.orderId" :key="row.orderId" :order-id="row.orderId" :serial-no="row.rootSerialNo || row.serialNo || row.orderNo" :gallery-key="row.galleryKey" :gallery-label="row.galleryLabel" :orders="taskGalleryRows" compact discover />
            <router-link class="mh-item" :to="{path:'/workshop',query:{lane:panel,search:row.batchCode||row.serialNo||row.orderNo}}">
            <span><b>{{row.rootSerialNo||row.serialNo||row.orderNo}} · {{row.stageName||taskTitle(row,panel)}}</b><small v-if="row.batchCode">批次 {{row.batchCode}}</small><small>{{taskTitle(row,panel)}} · {{row.owner||row.note||'待岗位核实'}}</small>
              <small v-if="panel==='ISSUE' && row.note && row.owner" class="mh-issue-reason">{{row.note}}</small></span><em>查看 ›</em>
            </router-link>
          </div>
          <div v-if="!items.length" class="mh-empty">{{panel==='ISSUE'?'暂无待处理生产异常':'暂无记录'}}</div>
        </template>
        <router-link class="mh-all" :to="fullLink">查看完整清单 ›</router-link>
      </section>
      <section>
        <div class="mh-row"><h2>工序积压</h2><router-link to="/workshop?lane=TRACK">{{countText(total)}} 单在途 ›</router-link></div>
        <router-link v-for="item in backlog.slice(0,6)" :key="item.code" class="mh-bar" :to="{path:'/workshop',query:{lane:'TRACK',department:item.code}}">
          <span>{{item.name}}</span><i><b :style="{width:100*item.orders/backlog[0].orders+'%'}"></b></i><strong>{{item.orders}}</strong>
        </router-link>
        <p v-if="!backlog.length">暂无在途工单</p>
      </section>
    </div>
    <div class="mh-row mh-foot"><small>北京时间 {{String(data.asOf).replace('T',' ')}} · 接单按订单日期统计，异常按事项计。</small><small v-if="busy" class="action-reason" role="status">正在刷新，请稍候。</small><button @click="load()" :disabled="busy">刷新</button></div>
  </template>
  <p v-else-if="busy">正在读取生产日报和督办进度…</p>
</div>
</template>
<style scoped>
.mh-item .mh-issue-reason{white-space:normal;overflow-wrap:anywhere}
</style>
