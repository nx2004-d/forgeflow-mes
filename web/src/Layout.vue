<script setup>
import { computed, provide, ref, watch } from 'vue'
import { useSession } from './session'
import { useCoordinationInbox } from './coordination-inbox'
import { useReworkInbox } from './rework-inbox'
import { canReviewRework } from './rework-workbench'
import { Fold, Expand, Menu, Close, ArrowRight, House, Tickets, List, DataLine, Operation,
  CircleCheck, Van, Setting, Brush, Printer, Box, User, Bell, Document, Stamp,
  OfficeBuilding, Tools, Finished, Calendar } from '@element-plus/icons-vue'
import { useMobile } from './use-mobile'
import './styles/workspace.css'
import AdminNavigation from './components/AdminNavigation.vue'
import { arrivalDestination, inspectionRetryKey, useProductionArrivals } from './production-arrivals'
import ProductionArrivalBadge from './components/ProductionArrivalBadge.vue'
import ProductionArrivalToast from './components/ProductionArrivalToast.vue'
import ShippingReminderBadge from './components/ShippingReminderBadge.vue'
import { canPollArrivals, coloringOnly, mouldOnly, navigation, platingOnly, printingOnly, usesInspectionShell, workshopPersonalOnly } from './router'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
const session=useSession(), route=useRoute(), router=useRouter()
const inbox=workshopPersonalOnly(session) ? ref(null) : useCoordinationInbox()
provide('coordinationInbox',inbox)
const { inbox:reworkInbox, refresh:refreshReworkInbox } = useReworkInbox(() => canReviewRework(session))
provide('reworkInbox',reworkInbox)
provide('refreshReworkInbox',refreshReworkInbox)
const manager=computed(()=>inbox.value?.admin && session.can('mes:route:manage'))
const inboxPath=computed(()=>inbox.value?.pending?'/coordination?status=PENDING':'/coordination')
const inspectionOperator = computed(() => usesInspectionShell(session))
const operator = computed(() => coloringOnly(session) || mouldOnly(session) || printingOnly(session) || platingOnly(session) || inspectionOperator.value)
const mobile = useMobile()
const menuOpen = ref(false)
const folded = ref(false)
const menuButton = ref()
const links = computed(() => navigation(session).filter(link => link.name !== 'order-dict'))
const icons = {
  home:House, orders:Tickets, samples:CircleCheck, lots:Box, workshop:List, 'workshop-alerts':Bell, board:DataLine, 'production-routes':Operation, 'route-templates':Setting, quality:CircleCheck,
  'mould-intake':Tools, 'stamping-inspection':Stamp, plating:Box, coloring:Brush, printing:Printer,
  'packaging-qc':Finished, shipping:Van, 'shipping-customers':Tickets, 'shipping-reminders':Bell, departments:OfficeBuilding,
  'system-management':Setting, users:User, 'staff-positions':Setting, roles:Setting, legacy:Document, operations:Calendar, rework:Bell
}
// Entry points follow the same permission-filtered navigation as the main menu.
// Keep clear of workbenches with their own fixed action bars.
const shortcutNames = ['home','orders','workshop','board']
const shortcuts = computed(() => {
  if (!mobile.value || operator.value || !shortcutNames.includes(route.name)) return []
  const allowed = shortcutNames.map(name => links.value.find(link => link.name === name)).filter(Boolean)
  return allowed.length > 1 ? allowed : []
})
// Short shop-floor menus fit in one row, so switching stations takes one tap.
const stationLinks = computed(() => {
  const items=links.value.filter(link => link.name !== route.name &&
    !(link.name==='workshop-alerts' && ['lots','workshop'].includes(route.name)) &&
    !(link.name==='lots' && ['production-routes','quality','workshop'].includes(route.name)))
  // Keep the four station shortcuts when alerts are also reachable from workshop or lots.
  return items.length===5 && items.some(link=>['workshop','lots'].includes(link.name))
    ? items.filter(link=>link.name!=='workshop-alerts') : items
})
const quickNav = computed(() => mobile.value && !manager.value && stationLinks.value.length <= 4
  && !links.value.some(link => link.name === 'orders'))
const visibleLinks = computed(() => quickNav.value ? stationLinks.value : links.value)
const management = computed(() => ['home','board','system-management','departments','users','users-advanced','staff-positions','roles','legacy','order-dict'].includes(route.name))
const detail = computed(() => ['order','order-print'].includes(route.name))
const orderScope = computed(() => management.value || detail.value || ['orders','order-new'].includes(route.name))
const viewKey = computed(() => {
  if (route.name==='rework' || route.name==='lots' || route.name==='workshop-alerts') return route.fullPath
  if (route.name==='coloring') {
    // Opening an image adds a same-page history entry. The detail's job query
    // can change when that entry is popped, and must not remount the workbench.
    const { job, ...query } = route.query
    return route.path + '?' + new URLSearchParams(query).toString()
  }
  if (operator.value) return route.name==='plating' && route.query.resumeCheck !== undefined ? route.fullPath : route.path
  return ['order','mould-intake','printing','production-routes'].includes(route.name) ? route.path : route.fullPath
})
watch([() => route.fullPath, mobile], () => { menuOpen.value = false })
function closeOnNavigation(event) {
  if (event.target.closest('a')) menuOpen.value = false
}
function closeMenu() {
  if (!menuOpen.value) return
  menuOpen.value = false
  menuButton.value?.focus()
}
const { arrivals, notice, markRead, dismissNotice } = useProductionArrivals(session, () => canPollArrivals(session))
provide('productionArrivals', arrivals)
// 核稿面板会在换页签及上传图稿后重建。未提交的生产资料只在本次工作台内保留。
provide('executionReview',{drafts:new Map(),saved:ref(null)})
const inspectionRetry = ref(0)
provide(inspectionRetryKey,inspectionRetry)
async function openArrivals(items) {
  const destination = arrivalDestination(router, items)
  if (!destination) return ElMessage.error('当前账号无法打开该工序，请联系主管核对岗位和权限。')
  if (route.fullPath === router.resolve(destination).fullPath) {
    inspectionRetry.value++
    return
  }
  try {
    if (await router.push(destination)) return
  } catch { return } // App.vue offers to reopen failed route imports.
}
async function logout() { try { await session.logout() } catch { ElMessage.warning('已清除本地登录状态') } finally { router.replace('/login') } }
</script>
<template>
  <div class="shell" :class="{
    'mould-shell':operator, 'order-scope':orderScope,
    'nav-folded':!mobile && folded, 'menu-open':mobile && menuOpen
  }" @keydown.esc="closeMenu">
    <aside id="mes-navigation" class="sidebar" @click="closeOnNavigation">
      <button v-if="mobile && !quickNav" ref="menuButton" type="button" class="nav-toggle" aria-label="功能菜单"
        :aria-expanded="menuOpen" aria-controls="mes-links" @click="menuOpen=!menuOpen">
        <component :is="menuOpen ? Close : Menu" />菜单
      </button>
      <span v-if="operator" class="brand">FORGEFLOW</span>
      <router-link v-else to="/" class="brand">FORGEFLOW</router-link>
      <div id="mes-links" v-show="!mobile || menuOpen || (quickNav && visibleLinks.length)" :class="{'quick-nav':quickNav}">
        <AdminNavigation v-if="manager && !operator" :menu-open="menuOpen" />
        <nav v-else class="flat-nav" :aria-label="operator?'工作台切换':'主导航'">
          <router-link v-for="item in visibleLinks" :key="item.name" :to="item.path">
            <component v-if="!mobile" :is="icons[item.name]" class="station-icon" aria-hidden="true"/>
            {{ item.name==='plating' && !session.can('mes:plating:work','mes:plating:manage') ? '电镀交接' : item.meta.title }}
          </router-link>
        </nav>
      </div>
      <div id="mes-account" class="sidebar-account">
        <span>{{ session.user?.nickName || session.user?.userName }}</span>
        <button type="button" class="logout" @click="logout">退出登录</button>
      </div>
    </aside>
    <div class="workspace" :class="{ 'with-shortcuts': shortcuts.length }">
      <header class="topbar">
        <button v-if="!mobile" type="button" class="nav-toggle" :aria-expanded="!folded" aria-controls="mes-navigation"
          :title="folded?'展开导航':'收起导航'" @click="folded=!folded"><component :is="folded ? Expand : Fold" /></button>
        <div v-if="route.name==='orders'" class="orders-heading">
          <h1>生产订单管理</h1>
          <router-link v-if="session.can('mes:pro:workorder:add')" to="/orders/new" class="orders-create">创建订单</router-link>
        </div>
        <div v-show="detail" id="order-detail-header" class="detail-header-target"></div>
        <div v-show="management" id="management-header" class="detail-header-target"></div>
        <div v-if="!mobile && !management && !detail && route.name!=='orders'" class="location">
          FORGEFLOW MES <ArrowRight /> <strong>{{ route.meta.title }}</strong>
        </div>
        <Teleport defer to="#mes-account" :disabled="!mobile">
          <router-link v-if="inbox" class="case-inbox" :to="inboxPath">
            {{manager?'督办记录':'督办核对'}}<b v-if="inbox.pending">{{inbox.pending}}</b>
            <span v-if="inbox.unavailable" title="待办数量更新失败">!</span>
          </router-link>
        </Teleport>
        <ShippingReminderBadge v-if="!operator && session.can('mes:shipping:manage') && session.user?.userId != null"
          :key="session.user.userId" :user-id="session.user.userId" />
        <ProductionArrivalBadge :arrivals="arrivals" @read="markRead()" @open="openArrivals" />
      </header>
      <main><router-view :key="viewKey" /></main>
      <nav v-if="shortcuts.length" class="mobile-shortcuts" aria-label="快捷导航">
        <router-link v-for="item in shortcuts" :key="item.name" :to="item.path">
          <component :is="icons[item.name]" aria-hidden="true"/>{{item.meta.title}}
        </router-link>
      </nav>
    </div>
  </div>
  <ProductionArrivalToast :arrivals="notice" @open="openArrivals" @dismiss="dismissNotice" />
</template>
