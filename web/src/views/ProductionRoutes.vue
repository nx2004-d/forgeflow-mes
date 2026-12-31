<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '../api'
import { operationJournal } from '../operations'
import { useSession } from '../session'
import { productionRouteAccess } from '../router'
import { inspectionRetryKey, visibleArrivalsKey } from '../production-arrivals'
import { inspectionSelection, loadInspectionOrders, visibleInspection } from '../inspection-arrivals'
import PlatingAssignedReceipts from '../components/PlatingAssignedReceipts.vue'
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import RouteOrder from '../components/RouteOrder.vue'
import RouteTemplates from '../components/RouteTemplates.vue'
import { dateRange } from '../filter-dates'
import '../styles/production-routes.css'

const session = useSession(), router = useRouter(), route = useRoute()
const readOnly = productionRouteAccess(session) === 'receipts'
const templatePage = computed(() => route.name==='route-templates' || route.query.scope==='templates')
const receiptFocus = computed(() => !templatePage.value && route.query.receipt !== undefined)
const canInspect = !readOnly && session.can('mes:route:inspect','badge:flow:complete')
const markViewed = inject(visibleArrivalsKey,null)
const inspectionRetry = inject(inspectionRetryKey,ref(0))
const journal = operationJournal(sessionStorage, session.user.userId, 'production-routes')
const pending = ref(readOnly ? null : journal.read()), loading = ref(false), sending = ref(false)
const reviewer = !readOnly && session.can('badge:flow:rework:approve') && !session.can('badge:progress:report:any','mes:route:inspect','badge:flow:complete')
const defaultScope = reviewer ? 'pending' : 'mine'
const config = ref(null), scope = ref(defaultScope), search = ref(''), rows = ref([]), current = ref(null)
const orderDate = computed(() => ['pending','unmatched'].includes(scope.value))
const arrivalDates = ref(dateRange()), orderDates = ref(dateRange())
const range = computed(() => orderDate.value ? orderDates.value : arrivalDates.value)
const selection = ref(null), hint = ref(''), target = ref(null)
const error = ref(''), notice = ref(''), revision = ref(0), feedback = ref(null)
watch([error,notice], () => {
  if (error.value || notice.value) feedback.value?.scrollIntoView({block:'nearest'})
}, {flush:'post'})
const tabs = computed(() => [
  ['mine','我的工单'], ['alloy','合金胚子品检'], ['sample','上色样品品检'],
  ...(!readOnly && config.value?.canReview ? [['pending','待审批']] : []),
  ...(!readOnly && (config.value?.canCreate || config.value?.canManage) ? [['unmatched','待核对']] : [])
])
const busy = computed(() => loading.value || sending.value)
const canManageTemplates = computed(() => !readOnly && config.value?.canManage && session.can('mes:route:manage'))
const templateRequest = url => /^\/mes\/routes\/(templates|presets)$/.test(url || '')
const pendingOnOtherPage = computed(() => !!pending.value && templatePage.value !== templateRequest(pending.value.url))
const stage = row => row.stages?.find(s => s.stageId === row.currentStageId)
function showList(key = scope.value, clear = true) {
  current.value = null
  error.value = notice.value = hint.value = ''
  if (clear || selection.value?.targets.length === 1 || route.query.id) {
    search.value = ''
    scope.value = key
    selection.value = null
    const to = {path:route.path,query:key === defaultScope ? {} : {scope:key}}
    if (route.fullPath !== router.resolve(to).fullPath) return router.replace(to)
  }
  return load()
}
let request, returnTimer
function refreshReturnQueue() {
  if (document.hidden || busy.value || pending.value || receiptFocus.value || scope.value === 'templates') return
  // Leave editable receipt and approval forms alone. A worker waiting for approval has no draft.
  if (current.value && !(current.value.pending && !current.value.canReview)) return
  load(current.value?.workorderId || route.query.id)
}
function applyDates(value) {
  const dates = orderDate.value ? orderDates : arrivalDates
  dates.value = dateRange(value)
  load()
}
onMounted(() => {
  returnTimer = setInterval(refreshReturnQueue,45000)
  window.addEventListener('focus',refreshReturnQueue)
})
onBeforeUnmount(() => {
  request?.abort()
  clearInterval(returnTimer)
  window.removeEventListener('focus',refreshReturnQueue)
})
async function load(id, reloadConfig = false) {
  request?.abort()
  request = new AbortController()
  const { signal } = request
  loading.value = true
  error.value = hint.value = ''
  try {
    selection.value = inspectionSelection(route.query)
    if (!config.value || reloadConfig) {
      const {data} = await api('/mes/routes/config',{signal})
      if (signal.aborted) return
      config.value = data
    }
    if (templatePage.value) {
      if (!canManageTemplates.value) throw Error('当前账号没有路线模板管理权限。')
      scope.value = 'templates'
      revision.value++
      return
    }
    if (!tabs.value.some(([key]) => key === scope.value)) scope.value = 'mine'
    if (id && (Array.isArray(id) || !/^[1-9]\d{0,18}$/.test(String(id)))) throw Error('订单编号不正确，请从订单进度重新进入。')
    if (selection.value) {
      const {stage,targets} = selection.value
      const active = rows.value.find(row => String(row.workorderId) === String(id))
      const selected = id && targets.length > 1
        ? targets.filter(t => t.id ? t.id === String(id) : active && t.serial === String(active.serialNo))
        : targets
      if (!selected.length) throw Error('这张工单不在本次到站列表，请刷新后核对。')
      const result = await loadInspectionOrders(api,{...selection.value,targets:selected},signal)
      if (signal.aborted) return
      current.value = result.current
      rows.value = result.rows
      if (result.missing.length) hint.value = '流水号 ' + result.missing.join('、') + ' 已处理、工序已变化或不在当前岗位范围，请核对工单或联系主管。'
      if (current.value?.state === 'ROUTE_HOLD') hint.value = ''
      else if (current.value?.canWork === false || !canInspect) hint.value = '当前账号无法办理这道品检，请联系主管核对工序和岗位权限。'
      else if (current.value?.state === 'IN_PROGRESS') hint.value = '此单已进入品检，请核实已有记录后继续办理。'
      if (canInspect && current.value?.canWork !== false) markViewed?.(item => visibleInspection(item,stage,result.rows))
    } else if (scope.value !== 'templates') {
      if (id) {
        const {data} = await api('/mes/routes/orders/' + id,{signal})
        if (signal.aborted) return
        current.value = data
      } else {
        const {data} = await api('/mes/routes/orders',{
          query:{scope:scope.value,search:search.value.trim(),...range.value},signal
        })
        if (signal.aborted) return
        rows.value = data
      }
    }
    if (readOnly && current.value) {
      Object.assign(current.value,{canWork:false,canRequest:false,canReview:false,canConfirm:false,revocableReturnId:null})
    }
    revision.value++
  } catch (e) {
    if (signal.aborted) return
    current.value = null
    rows.value = []
    error.value = selection.value && [403,404].includes(e.code)
      ? '工单已流转或当前账号无权打开，请刷新待办或联系主管核对岗位。' : e.message
  } finally { if (!signal.aborted) loading.value = false }
}
async function submit(path, body) {
  if (busy.value || readOnly || pendingOnOtherPage.value || (templatePage.value && !canManageTemplates.value)) return
  const startedAt = route.fullPath
  sending.value = true
  notice.value = error.value = ''
  try {
    const record = pending.value || journal.prepare('/mes/routes/' + path, body)
    await journal.send(api)
    pending.value = null
    window.dispatchEvent(new Event('forgeflow-rework-changed'))
    if (route.fullPath !== startedAt) return
    const id = record.url.match(/^\/mes\/routes\/orders\/(\d+)\/action$/)?.[1]
    const result = {
      REQUEST:'申请已提交，请等待主管审批。', APPROVE:'已批准，请由工人核对实物并确认交接。', REJECT:'已驳回，原路线保留。',
      REVOKE_RETURN:'已撤回整单退回批准。请原岗位到质量中心继续办理，处理完成后再判断是否需要整单返工。',
      CONFIRM:'已确认生产路线。', RETURN:'已确认退回，请返工部门接收。', PASS:'已交接，请下一工序接收。'
    }[record.body.action]
    if (id && scope.value === 'templates') scope.value = 'mine'
    if (result && record.body.action !== 'REQUEST') {
      // The previous department or reviewer may no longer have read access to this order.
      if (['APPROVE','REJECT','REVOKE_RETURN'].includes(record.body.action)) scope.value = 'pending'
      await showList()
    } else {
      await load(id, !id)
    }
    notice.value = error.value ? '已保存，请刷新查看最新记录。' : (result || '已保存。')
  } catch (e) {
    pending.value = journal.read()
    error.value = e.message
  } finally { sending.value = false }
}
watch([() => route.fullPath,inspectionRetry], () => {
  if (!['production-routes','route-templates'].includes(route.name)) return
  scope.value = templatePage.value ? 'templates' : typeof route.query.scope === 'string' ? route.query.scope : defaultScope
  search.value = notice.value = ''
  current.value = selection.value = null
  rows.value = []
  if (receiptFocus.value) {
    request?.abort()
    loading.value = false
    return
  }
  load(route.query.id)
}, {immediate:true})
watch(revision, () => {
  if (selection.value) target.value?.scrollIntoView({block:'start'})
}, {flush:'post'})
</script>

<template>
<section class="route-ui rt-board">
  <div class="rt-line">
    <h1>{{templatePage?'路线模板':router.hasRoute('board')?'路线待办与审批':'生产路线'}}</h1>
    <router-link v-if="router.hasRoute('board')" to="/progress/board">返回进度看板</router-link>
    <router-link v-if="templatePage && router.hasRoute('production-routes')" :to="{name:'production-routes'}">返回路线待办</router-link>
    <router-link v-if="!templatePage && router.hasRoute('lots')" :to="{name:'lots',query:current?.workorderId?{id:current.workorderId}:{}}">{{current?.workorderId?'办理本单批次':'查看批次作业'}}</router-link>
    <div v-if="!receiptFocus" class="rt-buttons">
      <router-link v-if="!templatePage && router.hasRoute('rework')" to="/rework">异常处理工作台</router-link>
      <router-link v-if="!templatePage && router.hasRoute('order-new')" to="/orders/new">创建订单</router-link>
      <button type="button" :disabled="busy" @click="load(current?.workorderId || route.query.id, true)">刷新</button>
    </div>
  </div>
  <p v-if="receiptFocus && !session.can('badge:flow:receive')" class="rt-note rt-blocked" role="alert">
    当前账号没有签收权限，请联系主管核对岗位。
  </p>
  <small v-if="!receiptFocus && busy" class="action-reason" role="status">{{ sending ? '正在提交路线操作，请等待结果。' : '正在读取路线，请等刷新完成。' }}</small>
  <PlatingAssignedReceipts v-if="!templatePage" :key="receiptFocus ? route.fullPath : 'inbox'" @changed="!receiptFocus && load(current?.workorderId)"/>
  <template v-if="!receiptFocus">
  <p v-if="!templatePage && router.hasRoute('board')" class="rt-meta">这里办理路线确认、变更审批、品检和交接；查看全厂订单进度请返回进度看板。</p>
  <nav v-if="!templatePage" aria-label="生产路线分类" class="rt-tabs">
    <button v-for="[key,title] in tabs" :key="key" type="button" :disabled="busy" :aria-pressed="(!current || !!selection) && scope === key" @click="showList(key)">{{ title }}</button>
  </nav>
  <div v-if="pending" class="rt-note" role="alert"><small v-if="!sending" class="action-reason">上一笔操作结果未确认，请重试原操作，避免重复登记。</small>
    <router-link v-if="pendingOnOtherPage && templatePage" :to="{name:'production-routes'}">前往路线待办恢复原操作</router-link>
    <router-link v-else-if="pendingOnOtherPage && router.hasRoute('route-templates')" :to="{name:'route-templates'}">前往路线模板恢复原操作</router-link>
    <small v-else-if="pendingOnOtherPage || (templatePage && !canManageTemplates)">当前页无权恢复此请求，请联系管理员核对。</small>
    <button v-else type="button" :disabled="busy" @click="submit()">重试原操作</button>
  </div>
  <div v-if="notice || error" ref="feedback">
    <p v-if="notice" role="status">{{ notice }}</p>
    <p v-if="error" role="alert" class="rt-note rt-blocked">{{ error }}</p>
  </div>
  <p v-if="readOnly" role="status">本岗位可签收派给本人的电镀批次。生产路线仅供查阅。</p>
  <div v-if="selection" ref="target">
    <div class="rt-line">
      <strong>本次到站 {{ selection.targets.length }} 单</strong>
      <button type="button" :disabled="busy" @click="showList()">查看本工序全部</button>
    </div>
    <p v-if="hint" role="status" class="rt-note rt-blocked">{{ hint }}</p>
  </div>
  <fieldset v-if="config" class="rt-content" :disabled="busy || !!pending">
    <template v-if="templatePage"><RouteTemplates v-if="scope==='templates' && canManageTemplates" :key="revision" :config="config" @submit="submit" /></template>
    <template v-else-if="current">
      <router-link v-if="route.query.from && router.hasRoute('order')" :to="{name:'order',params:{id:current.workorderId},query:{tab:'progress',from:route.query.from==='board'?'board':undefined}}">← 返回本单生产进度</router-link>
      <button v-else type="button" @click="showList(scope,false)">← 返回工单列表</button>
      <RouteOrder v-if="current.routed" :key="revision" :order="current" :config="config" @submit="submit" />
      <p v-else>此单沿用原有流程，请到订单进度或对应工序工作台办理。</p>
    </template>
    <template v-else>
      <form v-if="!selection" class="rt-search rt-search--dated" @submit.prevent="load()">
        <input type="search" v-model="search" aria-label="查找工单" placeholder="查流水号、订单号或产品" maxlength="100">
        <DateRangeFilter :model-value="range" :label="orderDate?'开单日期':'到岗日期'"
          :disabled="busy || !!pending" @update:model-value="applyDates" />
        <button class="primary">查询</button>
      </form>
      <DateRangeSummary v-if="!selection" :model-value="range" :label="orderDate?'开单':'到岗'"
        :disabled="busy || !!pending" @clear="applyDates()" />
      <p v-if="!loading && !rows.length && !error && !hint">当前没有符合条件的工单。</p>
      <div class="rt-orders">
        <div v-for="row in rows" :key="row.workorderId" class="rt-entry">
          <MobileOrderArt :order-id="row.workorderId" :serial-no="row.serialNo || row.orderNo" :orders="rows" />
          <button type="button" class="rt-order" @click="notice=''; load(row.workorderId)">
          <span class="rt-line"><strong>{{ row.rootSerialNo || row.serialNo || row.orderNo }}</strong><span>{{ row.quantity }} 件</span></span>
          <span v-if="row.batchCode" class="rt-meta">批次 {{row.batchCode}} · 操作流水号 {{row.serialNo}}</span>
          <span>{{ row.productName || row.orderNo }}</span>
          <span class="rt-meta">{{ [row.material,row.craft,row.print?'需印刷':''].filter(Boolean).join(' · ') }}</span>
          <span class="rt-line"><b>{{ stage(row)?.name || '查看进度' }}</b>
            <span>{{ row.pending?'待审批':row.returnStageId?(scope==='pending'?'退回待核对':'待退回'):row.canConfirm?'待核对':'查看' }} ›</span>
          </span>
          </button>
        </div>
      </div>
    </template>
  </fieldset>
  </template>
</section>
</template>

<style scoped>
.route-ui .rt-search--dated {grid-template-columns:minmax(0,1fr) auto auto;gap:8px}
</style>
