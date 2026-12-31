<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSession } from '../session'
import { navigation } from '../router'
import { House, Tickets, Operation, CircleCheck, Van, Setting, ArrowDown } from '@element-plus/icons-vue'

const route=useRoute(), router=useRouter(), session=useSession()
const groups=[
 ['订单管理',Tickets,['orders','samples','legacy']],
 ['生产管理',Operation,['workshop','lots','workshop-alerts','operations','board','production-routes','mould-intake','plating','coloring','printing']],
 ['质量管理',CircleCheck,['quality','rework','stamping-inspection','packaging-qc']],
 ['出货管理',Van,['shipping','shipping-customers','shipping-reminders']],
 ['系统管理',Setting,['users','staff-positions','roles','departments','route-templates','order-dict']]
]
const props=defineProps({menuOpen:Boolean})
const open=ref('')
const sections=computed(()=>groups.map(([title,icon,keys])=>({
 title,icon,links:navigation(session).filter(r=>keys.includes(r.name))
})).filter(s=>s.links.length))
const activeName=computed(()=>route.name==='production-routes' && route.query.scope==='templates'?'route-templates'
  : route.name==='production-routes' && !navigation(session).some(r=>r.name==='production-routes')?'board'
  : route.name==='order' && route.query.from==='board'?'board'
  : route.name==='users-advanced'?'users'
  : ['order','order-new','order-print'].includes(route.name)?'orders':route.name)
const current=computed(()=>route.name==='system-management'?'系统管理':sections.value.find(s=>s.links.some(r=>r.name===activeName.value))?.title)
watch([()=>route.fullPath,current,()=>props.menuOpen],()=>{open.value=current.value||''},{immediate:true})
function toggleSection(item){
  if(item.title==='系统管理'&&Number(session.user?.userId)===1&&route.name!=='system-management'){
    router.push({name:'system-management'})
    return
  }
  open.value=open.value===item.title?'':item.title
}
</script>
<template>
<nav aria-label="主导航" class="admin-sections">
  <router-link to="/" class="home-link"><House/>管理首页</router-link>
  <div v-for="item in sections" :key="item.title" :class="{selected:current===item.title}">
    <button type="button" :aria-expanded="open===item.title" @click="toggleSection(item)">
      <component :is="item.icon"/>{{item.title}}<ArrowDown class="caret"/>
    </button>
    <div v-if="open===item.title" class="subnav">
      <router-link v-for="link in item.links" :key="link.name" :to="link.path">{{link.meta.title}}</router-link>
    </div>
  </div>
</nav>
</template>
<style scoped>
.sidebar .admin-sections{display:grid;gap:5px;overflow:visible}
.admin-sections button,.sidebar .admin-sections .home-link{display:flex;align-items:center;gap:12px;color:#e1f1ed;min-height:44px;padding:10px 13px;border:0;border-radius:8px;background:transparent;font:inherit;font-size:15px;cursor:pointer;text-decoration:none;width:100%;white-space:nowrap}
.admin-sections .selected button,.admin-sections button:is(:hover,[aria-expanded=true]),.sidebar .admin-sections .router-link-exact-active{background:#20574e;color:white}
.admin-sections svg{width:18px;height:18px;flex:none}
.admin-sections .caret{width:12px;margin-left:auto}
[aria-expanded=true] .caret{transform:rotate(180deg)}
.subnav{display:grid;padding:6px 0 4px 18px;gap:2px}
.sidebar .subnav a{padding:9px 14px;color:#d8eae6;text-decoration:none}
.sidebar .subnav a:hover{background:#27504c}
@media(max-width:900px){
 .sidebar .admin-sections{grid-template-columns:repeat(3,minmax(0,1fr));gap:3px;align-items:start;position:relative}
 .admin-sections button,.sidebar .admin-sections .home-link{font-size:13px;gap:4px;justify-content:center;padding:7px 2px;min-height:37px}
 .admin-sections svg{width:15px;height:15px}
 .admin-sections .caret{display:none}
 .admin-sections>div:has(.subnav){grid-column:1/-1;order:1}
 .subnav{display:flex;flex-wrap:wrap;justify-content:center;padding:2px}
 .sidebar .subnav a{padding:9px}
}
</style>
