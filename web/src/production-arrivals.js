import { inject, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { api } from './api'
import { inspectionScopes } from './inspection-arrivals'

const POLL_INTERVAL = 3000
const MAX_RETRY_DELAY = 30000
const ARRIVAL_EVENT = 'forgeflow-production-arrivals'
const MAX_SEEN = 1000
export const visibleArrivalsKey = Symbol('visibleArrivals')
export const inspectionRetryKey = Symbol('inspectionRetry')
const stageRoutes = {
  'FORGEFLOW-N002':'mould-intake',
  'FORGEFLOW-N005':'stamping-inspection',
  'FORGEFLOW-N008':'plating',
  'FORGEFLOW-N009':'plating',
  'FORGEFLOW-N011':'coloring',
  'FORGEFLOW-N013':'coloring',
  'FORGEFLOW-N014':'coloring',
  'FORGEFLOW-N015':'printing',
  'FORGEFLOW-N016':'printing',
  'FORGEFLOW-N017':'printing',
  'FORGEFLOW-N020':'packaging-qc'
}

function validCursor(value) {
  return typeof value === 'string' && /^(0|[1-9]\d{0,19})$/.test(value)
}

export function arrivalSerials(value) {
  return [...new Set((typeof value === 'string' ? value : '').split(',').filter(validCursor))].slice(0, 100)
}

export function arrivalDestination(router, items) {
  const item = items[0]
  if (!item) return null
  if (item.kind === 'LOT_RECEIVE') {
    if (!router.hasRoute('lots') || ![item.workorderId,item.lotId,item.stageId].every(validCursor)) return null
    return {name:'lots', query:{id:item.workorderId, arrivalLot:item.lotId,
      arrivalStage:item.stageId, arrivalAttempt:String(item.attemptNo)}}
  }
  const scope = inspectionScopes[item.stageCode]
  if (scope) {
    if (!router.hasRoute('production-routes')) return null
    const group = items.slice(0,100)
    if (group.some(row => row.stageCode !== item.stageCode || !/^[1-9]\d{0,18}$/.test(row.workorderId))) return null
    return { name:'production-routes', query:{
      scope, stage:item.stageCode, arrivals:group.map(row => row.serialNo || row.workorderId).join(','),
      arrivalWorkorders:group.map(row => row.workorderId).join(','),
      ...(group.every(row => row.stageId && row.attemptNo)
        ? { arrivalSteps:group.map(row => row.stageId + '.' + row.attemptNo).join(',') } : {}),
      ...(group.length === 1 ? { id:item.workorderId } : {})
    } }
  }
  const preferred = item.kind === 'PRINTING_DISPATCH' ? 'printing' : stageRoutes[item.stageCode]
  if ((!preferred || !router.hasRoute(preferred)) && !router.hasRoute('home')) return null
  const name = preferred && router.hasRoute(preferred) ? preferred : 'home'
  const group = items.slice(0,100)
  const serials = arrivalSerials(group.map(row => row.serialNo || row.workorderId).join(','))
  const query = { arrivals:serials.join(','), stage:item.stageCode, arrivalKind:item.kind }
  if (group.every(row=>row.stageId && row.attemptNo)) query.arrivalSteps=group.map(row=>row.stageId+'.'+row.attemptNo).join(',')
  if (name === 'home') query.arrivalWorkorders = group.map(row => row.workorderId).join(',')
  if (name === 'mould-intake' && item.serialNo) query.serial=item.serialNo
  return { name, query }
}

// 导航和列表上的单号入口不代表已读。只确认本轮页面实际显示的服务器记录。
export function visibleArrival(item, query, rows) {
  if (item.kind==='LOT_RECEIVE' || item.kind!==query.arrivalKind || item.stageCode!==query.stage) return false
  const index=arrivalSerials(query.arrivals).indexOf(item.serialNo || item.workorderId)
  if (index<0 || (query.arrivalSteps && String(query.arrivalSteps).split(',')[index]!==item.stageId+'.'+item.attemptNo)) return false
  return rows.some(row=>row && row.canRead!==false &&
    (item.serialNo ? String(row.serialNo)===item.serialNo : String(row.workorderId)===item.workorderId) &&
    (row.workorderId==null || String(row.workorderId)===item.workorderId) &&
    (row.stageCode==null || row.stageCode===item.stageCode) &&
    (row.stageId==null || String(row.stageId)===item.stageId) &&
    (row.attemptNo==null || Number(row.attemptNo)===item.attemptNo))
}

export function useVisibleArrivals(route, visibleRows) {
  const markViewed=inject(visibleArrivalsKey,null)
  if (!markViewed) return
  const name=route.name
  watch(()=>route.name===name && route.query.arrivals && {query:route.query,rows:visibleRows()}, result=>{
    if (result?.rows?.length) markViewed(item=>visibleArrival(item,result.query,result.rows))
  },{flush:'post'})
}

export function visibleLotArrival(item, order) {
  return item.kind==='LOT_RECEIVE' && item.workorderId===String(order.workorderId) && !!order.lots?.some(lot=>
    lot.canRead!==false && item.lotId===String(lot.lotId) && item.stageId===String(lot.stageId)
    && Number(item.attemptNo)===Number(lot.attemptNo) && lot.actions?.includes('RECEIVE'))
}

export function groupProductionArrivals(items, router) {
  const groups = new Map()
  for (const item of items) {
    const key = item.stageCode + ':' + item.kind
    const stageName = item.kind === 'STAMPING_ROUTING' ? '冲压待归组'
      : item.kind === 'LOT_RECEIVE' ? item.stageName+'批次待接收' : item.stageName
    if (!groups.has(key)) groups.set(key, { key, stageName, items:[] })
    const group = groups.get(key)
    if (!group.items.some(row => row.workorderId === item.workorderId)) group.items.push(item)
  }
  if (router) for (const group of groups.values()) {
    if (!arrivalDestination(router,group.items)) {
      group.reason = '当前账号无法打开该工序，请联系主管核对岗位和权限。'
    }
  }
  return [...groups.values()]
}

export function useArrivalRefresh(stageCodes, refresh) {
  function sync(event) {
    const items = event.detail
    if (!Array.isArray(items)) return
    const matching = stageCodes ? items.filter(item => stageCodes.includes(item.stageCode)) : items
    if (matching.length) refresh(matching)
  }
  onMounted(() => window.addEventListener(ARRIVAL_EVENT, sync))
  onBeforeUnmount(() => window.removeEventListener(ARRIVAL_EVENT, sync))
}

function storedArrivals(key) {
  try {
    const state = JSON.parse(localStorage.getItem(key))
    if (!validCursor(state?.cursor) || !Array.isArray(state.pending) || !Array.isArray(state.seen)) return null
    return { cursor:state.cursor, pending:state.pending.map(arrivalOrder).filter(Boolean), seen:state.seen }
  } catch {
    return null
  }
}

function storeArrivals(key, state) {
  try {
    localStorage.setItem(key, JSON.stringify(state))
    return true
  } catch {
    return false
  }
}

function arrivalOrder(row) {
  if (!validCursor(row?.workorderId)) return null
  return {
    workorderId:row.workorderId,
    lotId:validCursor(row.lotId) ? row.lotId : '',
    stageId:validCursor(row.stageId) ? row.stageId : '',
    serialNo:validCursor(row.serialNo) ? row.serialNo : '',
    stageCode:typeof row.stageCode === 'string' && /^FORGEFLOW-N\d{3}$/.test(row.stageCode) ? row.stageCode : '',
    stageName:row.stageName || '生产工序',
    attemptNo:Number.isSafeInteger(Number(row.attemptNo)) ? Number(row.attemptNo) : 1,
    kind:['PRINTING_DISPATCH', 'PRINTING_ASSIGNED', 'STAMPING_ROUTING', 'LOT_RECEIVE'].includes(row.kind) ? row.kind : 'HANDOFF'
  }
}

function arrivalKey(item) {
  const key = [item.workorderId, item.stageId || item.stageCode, item.attemptNo, item.kind]
  if (item.kind==='LOT_RECEIVE') key.push(item.lotId)
  return key.join(':')
}

export function pendingArrivalKey(item) {
  if (item.kind==='LOT_RECEIVE') return arrivalKey(item)
  return [item.workorderId, item.stageId || item.stageCode, item.kind].join(':')
}

export function useProductionArrivals(session, enabled = () => true) {
  const arrivals = ref([])
  const notice = ref([])
  let clearArrivals = () => {}
  provide(visibleArrivalsKey, matches => {
    const viewed = arrivals.value.filter(matches)
    if (viewed.length) clearArrivals(viewed)
  })
  watch(() => enabled() && session.ready && session.token ? session.user?.userId : null, (userId, _, onCleanup) => {
    arrivals.value = []
    notice.value = []
    clearArrivals = () => {}
    if (!userId) return
    const key = 'forgeflow-production-arrivals-v2:' + userId
    let state = storedArrivals(key)
    let useStorage = true
    let active = true
    let polling = false
    let retryDelay = POLL_INTERVAL
    let retryAfter = 0
    function current() {
      return (useStorage && storedArrivals(key)) || state
    }
    function display(next) {
      state = next
      arrivals.value = next?.pending || []
    }
    function update(next) {
      display(next)
      if (useStorage) useStorage = storeArrivals(key, next)
    }
    function syncStorage(event) {
      if (event.key !== key || !useStorage) return
      const previousKeys = new Set(state?.seen || [])
      const next = storedArrivals(key)
      display(next)
      const unread = new Set(arrivals.value.map(arrivalKey))
      notice.value = notice.value.filter(item => unread.has(arrivalKey(item)))
      const fresh = (next?.pending || []).filter(item => !previousKeys.has(arrivalKey(item)))
      if (fresh.length) window.dispatchEvent(new CustomEvent(ARRIVAL_EVENT, { detail:fresh }))
    }
    clearArrivals = items => {
      const latest = current()
      const read = items ? new Set(items.map(arrivalKey)) : null
      notice.value = read ? notice.value.filter(item => !read.has(arrivalKey(item))) : []
      if (!latest) return
      update({ ...latest, pending:read ? latest.pending.filter(item => !read.has(arrivalKey(item))) : [] })
    }

    async function poll() {
      if (!active || polling || document.visibilityState !== 'visible'
        || navigator.onLine === false || Date.now() < retryAfter) return
      polling = true
      const after = current()?.cursor ?? null
      try {
        const { data } = await api('/mes/production-arrivals', {
          query:after === null ? undefined : { after },
          timeoutMs:8000
        })
        if (!active || document.visibilityState !== 'visible') return
        if (!validCursor(data?.cursor) || !Array.isArray(data.arrivals)) throw new Error('Invalid arrival feed')
        retryDelay = POLL_INTERVAL
        retryAfter = 0
        const latest = current()
        if ((latest?.cursor ?? null) !== after) {
          // Another tab already fetched this interval.
          display(latest)
          return
        }
        if (latest?.cursor === data.cursor && data.arrivals.length === 0) return
        const unread = latest?.pending || []
        const pending = new Map(unread.map(item => [pendingArrivalKey(item), item]))
        const seen = new Set([...(latest?.seen || []), ...unread.map(arrivalKey)])
        const fresh = new Map()
        for (const row of data.arrivals) {
          const item = arrivalOrder(row)
          if (!item || seen.has(arrivalKey(item))) continue
          seen.add(arrivalKey(item))
          const key = pendingArrivalKey(item)
          pending.delete(key)
          pending.set(key, item)
          fresh.set(key, item)
        }
        update({ cursor:data.cursor, pending:[...pending.values()], seen:[...seen].slice(-MAX_SEEN) })
        if (fresh.size) {
          const previous = notice.value.filter(item => !fresh.has(pendingArrivalKey(item)))
          notice.value = [...previous, ...fresh.values()]
          window.dispatchEvent(new CustomEvent(ARRIVAL_EVENT, { detail:[...fresh.values()] }))
        }
      } catch {
        retryAfter = Date.now() + retryDelay
        retryDelay = Math.min(MAX_RETRY_DELAY, retryDelay * 2)
      } finally {
        polling = false
      }
    }

    function resumeOnline() {
      retryAfter = 0
      void poll()
    }
    window.addEventListener('focus', poll)
    window.addEventListener('online', resumeOnline)
    window.addEventListener('storage', syncStorage)
    document.addEventListener('visibilitychange', poll)
    const timer = window.setInterval(poll, POLL_INTERVAL)
    display(state)
    poll()
    onCleanup(() => {
      active = false
      window.clearInterval(timer)
      window.removeEventListener('focus', poll)
      window.removeEventListener('online', resumeOnline)
      window.removeEventListener('storage', syncStorage)
      document.removeEventListener('visibilitychange', poll)
    })
  }, { immediate:true })
  return { arrivals, notice, markRead:items => clearArrivals(items), dismissNotice:() => { notice.value = [] } }
}
