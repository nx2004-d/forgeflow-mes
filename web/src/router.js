import { createRouter, createWebHistory } from 'vue-router'
import { useSession } from './session'
import { api, safeReturn } from './api'
import { orderNoFromQr } from './mould-intake'
import { lookupLot, scanTarget } from './scan-order'
import { arrivalSerials } from './production-arrivals'
import { canReviewRework } from './rework-workbench'
import { stampingTitles, workshopPersonalOnly } from './workshop-access'
export { workshopPersonalOnly }
const mouldPath = '/mould-intake'
const stampingPath = '/stamping-inspection'
const packagingPath = '/packaging-qc'
const packagingPermission = 'mes:packaging-qc:work'
const shippingPath = '/shipping'
const shippingPermission = 'mes:shipping:work'
const customerPath = shippingPath + '/customers'
const customerPermissions = ['mes:sales:work','mes:service:judge']
const printingPath = '/printing'
const platingPath = '/plating'
const coloringPath = '/coloring'
const makeupApproval = 'mes:coating:reconcile'
const coatingReview = 'mes:coating:review'
const platingPermissions = ['mes:plating:work','mes:plating:manage','badge:flow:receive',makeupApproval,coatingReview]
const lotsPath = '/lots'
// Keep entry visibility aligned with RouteLotRules.canUse. The server checks each lot and department.
const lotPermissions = ['mes:route:manage','badge:flow:rework:approve','mes:stamping:work','mes:route:inspect',
  'mes:stamping:produce:iron','mes:stamping:produce:other','mes:mould:intake','mes:coloring:work',
  'mes:coloring:assign',packagingPermission]
const canUseLots = session => lotPermissions.some(key => session.permissions.includes(key))
const routePath = '/production-routes'
const qualityPath = '/quality'
const workshopPath = '/workshop'
const alertsPath = workshopPath+'/alerts'
const alertOfficePermissions=[...customerPermissions,'mes:pro:workorder:add',shippingPermission,'mes:order:approve']
const canBrowseAlerts=session=>canUseLots(session) || session.can('badge:progress:board')
const canViewAlerts=session=>canBrowseAlerts(session) || session.can(...alertOfficePermissions)
export const alertInboxOnly=session=>!canBrowseAlerts(session) && session.can(...alertOfficePermissions)
const routeTasks = ['mes:route:manage','mes:route:inspect','badge:flow:rework:approve','badge:flow:rework:request']
const qualityPermissions = ['mes:route:manage','mes:route:inspect','badge:flow:rework:approve',
  'badge:progress:report:any','badge:flow:complete',
  'mes:mould:intake','mes:stamping:work','mes:coloring:work','mes:printing:work','mes:printing:manage',
  'mes:plating:work','mes:plating:manage','badge:flow:receive',packagingPermission,shippingPermission]
const routePermissions = [...qualityPermissions,'badge:flow:rework:request',
  'mes:pro:workorder:add','mes:pro:workorder:list','badge:progress:board']
const workshopPermissions = [...qualityPermissions,'mes:pro:workorder:list','badge:progress:board']
const routes = [
  { path:'/', name:'home', component: () => import('./views/Home.vue'), meta:{ title:'工作台' } },
  { path:'/coordination', name:'coordination', component: () => import('./views/Coordination.vue'), meta:{ title:'督办核对', hidden:true } },
  { path:'/rework', name:'rework', component: () => import('./views/ReworkWorkbench.vue'), meta:{ title:'异常处理' } },
  { path:lotsPath, name:'lots', component: () => import('./views/LotWork.vue'), meta:{ title:'批次作业' } },
  { path:workshopPath, name:'workshop', component: () => import('./views/Workshop.vue'), meta:{ title:'车间任务', permissions:workshopPermissions } },
  { path:alertsPath, name:'workshop-alerts', component: () => import('./views/WorkshopAlerts.vue'), meta:{ title:'生产预警' } },
  { path:'/orders', name:'orders', component: () => import('./views/Orders.vue'), meta:{ title:'生产订单', permissions:['mes:pro:workorder:list','mes:pro:workorder:add'] } },
  { path:'/orders/new', name:'order-new', component: () => import('./views/OrderCreate.vue'), meta:{ title:'创建订单', hidden:true, permissions:['mes:pro:workorder:add'] } },
  { path:'/orders/:id/print', name:'order-print', component: () => import('./views/OrderPrint.vue'), meta:{ title:'生产单打印', hidden:true, permissions:['mes:order:print'] } },
  { path:'/orders/:id', name:'order', component: () => import('./views/OrderDetail.vue'), meta:{ title:'订单详情', hidden:true } },
  { path:'/progress/board', name:'board', component: () => import('./views/Orders.vue'), props:{ board:true }, meta:{ title:'进度看板', permissions:['badge:progress:board'] } },
  { path:routePath, name:'production-routes', component: () => import('./views/ProductionRoutes.vue'), meta:{ title:'生产路线', permissions:routePermissions } },
  { path:qualityPath, name:'quality', component: () => import('./views/QualityCenter.vue'), meta:{ title:'质量中心', permissions:qualityPermissions } },
  { path:mouldPath, name:'mould-intake', component: () => import('./views/MouldIntake.vue'), meta:{ title:'刻模报工', permissions:['mes:mould:intake'] } },
  { path:stampingPath, name:'stamping-inspection', component: () => import('./views/InspectionWorkbench.vue'), meta:{ title:'冲压品检', permissions:['mes:stamping:work'] } },
  { path:platingPath, name:'plating', component: () => import('./views/Plating.vue'), meta:{ title:'电镀工作台', permissions:platingPermissions } },
  { path:coloringPath, name:'coloring', component: () => import('./views/ColoringWorkV2.vue'), meta:{ title:'上色作业', coloring:true } },
  { path:printingPath, name:'printing', component: () => import('./views/PrintingDispatch.vue'), meta:{ title:'印刷订单', permissions:['mes:printing:work','mes:printing:manage'] } },
  { path:packagingPath, name:'packaging-qc', component: () => import('./views/PackagingInspectionPage.vue'), meta:{ title:'包装品检', permissions:[packagingPermission] } },
  { path:shippingPath, name:'shipping', component: () => import('./views/ShippingPage.vue'), meta:{ title:'出货', permissions:[shippingPermission] } },
  { path:'/samples', name:'samples', component: () => import('./views/SampleApprovals.vue'), meta:{ title:'样品确认', permissions:['mes:sales:work','mes:pro:workorder:add'] } },
  { path:customerPath, name:'shipping-customers', component: () => import('./views/CustomerOrders.vue'), meta:{ title:'客户确认与售后', permissions:customerPermissions } },
  { path:shippingPath+'/reminders', name:'shipping-reminders', component: () => import('./views/ShippingReminders.vue'), meta:{ title:'出货提醒', permissions:['mes:shipping:manage'] } },
  { path:'/system-management', name:'system-management', component: () => import('./views/SystemManagement.vue'), meta:{ title:'系统管理' } },
  { path:'/users', name:'users', component: () => import('./views/UsersHub.vue'), meta:{ title:'部门与员工', permissions:['system:user:list'] } },
  { path:'/staff-positions', name:'staff-positions', component: () => import('./views/StaffPositions.vue'), meta:{ title:'岗位默认权限', staffAdmin:true } },
  { path:'/users/advanced', name:'users-advanced', component: () => import('./views/StaffAdvancedUsers.vue'), meta:{ title:'高级员工授权', hidden:true, staffAdmin:true } },
  { path:'/roles', name:'roles', component: () => import('./views/Roles.vue'), meta:{ title:'角色权限', permissions:['system:role:list'] } },
  { path:'/departments', name:'departments', component: () => import('./views/Departments.vue'), meta:{ title:'生产工序', permissions:['mes:md:workshop:list','mes:md:workshop:query','mes:md:workshop:edit','mes:md:workshop:add'] } },
  { path:'/legacy-orders', name:'legacy', component: () => import('./views/Legacy.vue'), meta:{ title:'旧订单查询', permissions:['mes:pro:workorder:list'] } },
  { path:'/route-templates', name:'route-templates', component: () => import('./views/ProductionRoutes.vue'), meta:{ title:'路线模板', permissions:['mes:route:manage'] } },
  { path:'/operations', name:'operations', component: () => import('./views/Operations.vue'), meta:{ title:'生产统筹' } },
  { path:'/order-dict', name:'order-dict', component: () => import('./views/OrderDictAdmin.vue'), meta:{ title:'开单词典', permissions:['mes:order-dict:list'] } },
  { path:'/scan/upload', name:'scan', component: () => import('./views/Scan.vue'), meta:{ title:'扫码识别', hidden:true } }
]
export function mouldOnly(session) {
  return session.roles.includes('mould_intake') && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
}
export function stampingTitle(session) {
  return stampingTitles.get(session.roles.find(role => stampingTitles.has(role))) || '冲压品检'
}
export function stampingOnly(session) {
  return session.roles.some(role => stampingTitles.has(role)) && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
    && session.can('mes:stamping:work')
}
export function packagingOnly(session) {
  return session.roles.includes('packaging_qc_operator') && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
    && session.can(packagingPermission)
}
export function shippingOnly(session) {
  return session.roles.includes('shipping_operator') && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
    && session.can(shippingPermission)
}
export function printingOnly(session) {
  return session.roles.includes('printing_operator') && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
}
export function coloringOnly(session) {
  return session.roles.includes('coloring_operator') && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
}
export function platingOnly(session) {
  return (session.roles.some(role => ['plating_operator','plating_manager'].includes(role)) || !!coatingOnlyLane(session))
    && !session.roles.includes('admin') && !session.permissions.includes('*:*:*')
}
function coatingOnlyLane(session) {
  if (session.permissions.length && session.permissions.every(permission => permission === makeupApproval || permission === coatingReview)) {
    return session.can(makeupApproval) ? 'MAKEUP_REVIEW' : 'COAT_PROOF'
  }
  return ''
}
export function usesInspectionShell(session) {
  return stampingOnly(session) || packagingOnly(session) || shippingOnly(session)
}
function canViewCustomers(session) {
  return !workshopPersonalOnly(session) && customerPermissions.some(key => session.permissions.includes(key))
}
export function canPollArrivals(session) {
  return Number(session.user?.userId) === 1 || !session.roles.includes('shipping_operator')
    || session.roles.some(role => stampingTitles.has(role) || role === 'packaging_qc_operator')
}
function workshopTarget(session, target) {
  if ((!session.can('mes:route:manage') || workshopPersonalOnly(session))
    && new URLSearchParams(target.split('?')[1]?.split('#')[0]).getAll('view').includes('manage')) return workshopPath
  return target
}
// Match JwtAuthenticationTokenFilter. Its receipt exception allows route GETs, never route actions.
export function productionRouteAccess(session) {
  if (!session.can(...routePermissions)) return ''
  if (!workshopPersonalOnly(session)) return 'work'
  const roles = session.roles
  const inspection = roles.some(role => stampingTitles.has(role) || role === 'packaging_qc_operator' || role === 'shipping_operator')
  if (!inspection && roles.includes('coloring_operator')) return ''
  if (roles.includes('printing_operator') || roles.includes('packaging_qc_operator')) {
    return session.permissions.includes('badge:flow:receive') ? 'receipts' : ''
  }
  return ''
}
function routeOnly(session) {
  return !!productionRouteAccess(session) && session.can(...routeTasks) && session.permissions.every(p => routeTasks.includes(p) || p === 'badge:flow:receive')
}
function permitted(route, session) {
  if (route.name === 'system-management') {
    return Number(session.user?.userId) === 1 || permitted(routes.find(item => item.name === 'order-dict'), session)
  }
  if (route.meta.staffAdmin) return Number(session.user?.userId) === 1
  if (route.name === 'lots') return canUseLots(session)
  if (route.name === 'workshop-alerts') return canViewAlerts(session)
  if (route.name === 'shipping-customers') return canViewCustomers(session)
  if (route.name === 'samples') return !workshopPersonalOnly(session) && route.meta.permissions.some(key => session.permissions.includes(key))
  if (route.name === 'operations') return Number(session.user?.userId) === 1
  if (route.name === 'coordination') return !workshopPersonalOnly(session)
  if (route.name === 'rework') return canReviewRework(session)
  if (route.name === 'production-routes') return !!productionRouteAccess(session)
  if (route.name === 'route-templates') return productionRouteAccess(session)==='work' && session.can('mes:route:manage')
  if (route.name === 'quality' || route.name === 'workshop') return session.can(...route.meta.permissions)
  if (route.name === 'home' && routeOnly(session)) return false
  if (usesInspectionShell(session)) return (route.name === 'stamping-inspection' && stampingOnly(session))
    || (route.name === 'packaging-qc' && packagingOnly(session))
    || (route.name === 'shipping' && session.can(shippingPermission))
    || (route.name === 'shipping-reminders' && session.can('mes:shipping:manage'))
  if (route.meta.coloring) {
    // ColoringV2Service 要求上色岗位的显式权限，协作管理员和通配权限不能替代。
    return Number(session.user?.userId) === 1 || (session.user?.userName?.toLowerCase() !== 'admin'
      && session.roles.includes('coloring_operator') && session.permissions.includes('mes:coloring:work'))
  }
  if (coloringOnly(session)) return false
  if (route.name === 'plating') return session.can(...platingPermissions)
  const restrictedRoute = printingOnly(session) ? 'printing' : mouldOnly(session) ? 'mould-intake' : platingOnly(session) ? 'plating' : null
  return (!restrictedRoute || route.name === restrictedRoute) && (!route.meta.permissions || session.can(...route.meta.permissions))
}
async function coatingScanTarget(session, target) {
  if (usesInspectionShell(session) || coloringOnly(session) || !target.startsWith('/scan/upload?')
    || !session.can('badge:flow:receive',makeupApproval,coatingReview)) return null
  const code = orderNoFromQr(target)
  if (!code) return null
  const lane = session.can('badge:flow:receive') ? 'EXCEPTION_RECEIPT'
    : session.can(makeupApproval) ? 'MAKEUP_REVIEW' : 'COAT_PROOF'
  try {
    const { data } = await api('/mes/coating/lookup', { query:{ code, arrivalOnly:lane !== 'COAT_PROOF' || undefined } })
    return data?.rows?.length ? { path:platingPath, query:{ lane, batch:code } } : null
  } catch (error) {
    if (error.code === 401) return { path:'/login', query:{ redirect:target } }
    // Preserve the existing scanner if no authorized pilot lot can be returned.
    return null
  }
}
export async function scanOrLoginDestination(session, redirect) {
  const target = safeReturn(redirect)
  if (target.startsWith('/scan/upload?') && canUseLots(session)) return target
  return await coatingScanTarget(session, target) || loginDestination(session, target)
}
export function loginDestination(session, redirect) {
  let target = safeReturn(redirect)
  if ((target===alertsPath || target.startsWith(alertsPath+'?')) && canViewAlerts(session)) return target
  if (canUseLots(session) && (target===lotsPath || target.startsWith(lotsPath+'?')
    || (target==='/' && session.permissions.every(key=>key.startsWith('mes:stamping:produce:') || key==='mes:coloring:assign')))) return target==='/'?lotsPath:target
  if (target === '/coordination' || target.startsWith('/coordination?')) {
    if (!workshopPersonalOnly(session)) return target
    target = '/'
  }
  if ((target === '/rework' || target.startsWith('/rework?')) && canReviewRework(session)) return target
  if (target === '/' && canViewCustomers(session)
    && session.permissions.every(p => customerPermissions.includes(p) || p === 'mes:order:artwork:read')) return customerPath
  if (target === '/' && routeOnly(session)) return routePath
  if ((target === routePath || target.startsWith(routePath+'?')) && productionRouteAccess(session)) return target
  if ((target === workshopPath || target.startsWith(workshopPath+'?')) && session.can(...workshopPermissions)) return workshopTarget(session,target)
  if ((target === qualityPath || target.startsWith(qualityPath+'?')) && session.can(...qualityPermissions)) return target
  if (usesInspectionShell(session) && session.can(shippingPermission)
    && (target === shippingPath || target.startsWith(shippingPath + '?'))) return target
  if (packagingOnly(session) && (target === packagingPath || target.startsWith(packagingPath + '?'))) return target
  if (stampingOnly(session)) return target.startsWith(stampingPath + '?') ? target : stampingPath
  if (packagingOnly(session)) return packagingPath
  if (shippingOnly(session)) return shippingPath
  if (coloringOnly(session)) return target.startsWith(coloringPath + '?') ? target : coloringPath
  if (session.can(...platingPermissions) && (target === platingPath || target.startsWith(platingPath + '?'))) return target
  const coatingLane = coatingOnlyLane(session)
  if (coatingLane) return { path:platingPath, query:{ lane:coatingLane } }
  if (printingOnly(session)) {
    if (target === printingPath+'?view=report') return target
    const scanCode = target.startsWith('/scan/upload?') && orderNoFromQr(target)
    if (scanCode) return { path:printingPath, query:{ qr:scanCode } }
    if (target.startsWith(printingPath+'?')) {
      const query = new URLSearchParams(target.slice(printingPath.length+1))
      if (query.getAll('qr').length === 1 && orderNoFromQr(query.get('qr'))) return target
      const kind = query.get('arrivalKind')
      const serials = arrivalSerials(query.get('arrivals'))
      if (serials.length && (kind === 'PRINTING_ASSIGNED' || (kind === 'PRINTING_DISPATCH' && session.can('mes:printing:manage')))) {
        return { path:printingPath, query:{ arrivals:serials.join(','), arrivalKind:kind } }
      }
      const stage = query.get('stage'), arrivals = query.get('arrivals')
      if ((!kind || kind === 'HANDOFF') && query.getAll('stage').length === 1 && query.getAll('arrivals').length === 1
        && /^FORGEFLOW-N01[567]$/.test(stage) && /^[1-9]\d{0,18}(?:,[1-9]\d{0,18}){0,99}$/.test(arrivals)) {
        return { path:printingPath, query:{ stage, arrivals } }
      }
    }
    const personView = /^(\/printing\?personId=[1-9]\d{0,18})(?:&source=(?:archive|reference))?$/.exec(target)
    const multiPersonView = /^\/printing\?personIds=[1-9]\d{0,18}(?:,[1-9]\d{0,18}){1,99}$/.test(target)
    return personView?.[1] || (multiPersonView ? target : printingPath)
  }
  if (platingOnly(session)) {
    return session.can(...platingPermissions) ? platingPath : '/'
  }
  if (!mouldOnly(session)) return target
  if (!session.can('mes:mould:intake')) return '/'
  if (target === mouldPath || target.startsWith(mouldPath + '?')) return target
  const orderNo = orderNoFromQr(target)
  return orderNo && target.startsWith('/scan/upload?')
    ? { path:mouldPath, query:{ qr:orderNo } }
    : mouldPath
}
export function installRoutes(router, session) {
  routes.forEach(route => {
    if (router.hasRoute(route.name)) router.removeRoute(route.name)
    if (permitted(route, session)) router.addRoute('layout', route)
  })
}
export function makeRouter(pinia) {
  const router = createRouter({ history:createWebHistory(), routes:[
    { path:'/public/track/:token(.*)?', name:'public-track', component:() => import('./views/PublicTrack.vue') },
    { path:'/login', name:'login', component:() => import('./views/Login.vue'), meta:{ public:true } },
    { path:'/', name:'layout', component:() => import('./Layout.vue'), children:[] },
    { path:'/:pathMatch(.*)*', name:'missing', component:() => import('./views/Unavailable.vue') }
  ] })
  router.beforeEach(async to => {
    if (to.name === 'public-track') return true
    const session = useSession(pinia)
    if (!session.token) return to.meta.public ? true : { path:'/login', query:{ redirect:safeReturn(to.fullPath) } }
    if (!session.ready) {
      try { await session.load(); installRoutes(router,session); return to.fullPath }
      catch { session.clear(); routes.forEach(r => { if(router.hasRoute(r.name)) router.removeRoute(r.name) }); return { path:'/login', query:{ redirect:safeReturn(to.fullPath) } } }
    }
    if (to.path === '/login') return scanOrLoginDestination(session,to.query.redirect)
    if (to.path === '/scan/upload' && canUseLots(session) && Object.keys(to.query).length) {
      const target = scanTarget(to.fullPath)
      if (!target) return {name:'lots',query:{scanIssue:'invalid'},replace:true}
      try {
        const order = await lookupLot((path,query)=>api(path,{query}),target)
        if (order) return {name:'lots',query:{id:order.workorderId},replace:true}
        // Only a confirmed empty batch result may fall back to the legacy workbench.
      } catch (error) {
        if (error.code === 401) return {path:'/login',query:{redirect:to.fullPath}}
        const scanIssue = error.code===403 ? 'denied' : error.code===404 ? 'missing'
          : error.code===0 || error.code>=500 ? 'network' : 'conflict'
        return {name:'lots',query:scanIssue==='network' ? {...target,scanIssue} : {scanIssue},replace:true}
      }
    }
    if (to.path === printingPath + '/manage' && router.hasRoute('printing')) return { name:'printing', replace:true }
    if (to.path === '/' && routeOnly(session)) return routePath
    if (to.name === 'workshop' && permitted(to,session)) {
      return workshopTarget(session,to.fullPath) === to.fullPath || {name:'workshop',replace:true}
    }
    if (['lots','workshop-alerts','production-routes','route-templates','quality','coordination','rework'].includes(to.name) && permitted(to,session)) return true
    if (usesInspectionShell(session)) {
      const workbenchRoute = routes.find(route => route.name === to.name)
      if (workbenchRoute && permitted(workbenchRoute, session)) return true
      return loginDestination(session, to.fullPath)
    }
    if (coloringOnly(session) && to.path !== coloringPath) return coloringPath
    if (to.path === '/scan/upload') {
      const coating = await coatingScanTarget(session, to.fullPath)
      if (coating) return coating
    }
    if (to.name === 'plating' && session.can(...platingPermissions)) return true
    if (printingOnly(session) && to.path !== printingPath) return loginDestination(session,to.fullPath)
    if (mouldOnly(session) && to.path !== mouldPath && session.can('mes:mould:intake')) {
      return loginDestination(session,to.fullPath)
    }
    if (platingOnly(session) && session.can(...platingPermissions) && to.path !== platingPath) return loginDestination(session,to.fullPath)
    if (to.meta.permissions && !session.can(...to.meta.permissions)) return '/'
    return true
  })
  window.addEventListener('forgeflow-session-expired', () => {
    const session=useSession(pinia); session.clear()
    routes.forEach(r => { if(router.hasRoute(r.name)) router.removeRoute(r.name) })
    if (router.currentRoute.value.name === 'public-track') return
    router.replace({ path:'/login', query:{ redirect:safeReturn(router.currentRoute.value.fullPath) } })
  })
  return router
}
export function navigation(session) {
  const allowed = routes.filter(route => !route.meta.hidden && permitted(route, session))
  // The board is the order-list entry for managers; route-only and receipt-only roles keep their workbench.
  return allowed.some(route => route.name === 'board')
    ? allowed.filter(route => route.name !== 'production-routes')
    : allowed
}
