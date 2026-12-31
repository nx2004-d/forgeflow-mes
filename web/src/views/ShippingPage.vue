<script setup>
import DateRangeFilter from '../components/DateRangeFilter.vue'
import DateRangeSummary from '../components/DateRangeSummary.vue'
import { useListDate, useMobile } from '../use-mobile'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import ShippingPhoto from '../components/ShippingPhoto.vue'
import { carriers, customerStatus, initialShippedQuantity, shipmentIssue } from '../shipping'
import ShippingArtwork from '../components/ShippingArtwork.vue'
import StageHandoffButtons from '../components/StageHandoffButtons.vue'
import StageHandoffOrderSearch from '../components/StageHandoffOrderSearch.vue'
import StageHandoffWorkbench from '../components/StageHandoffWorkbench.vue'
import { stageHandoffEnabled } from '../feature-flags'
import { api } from '../api'
import { formatMinute } from '../format-minute'
import { useSession } from '../session'
import { uuidV4 } from '../uuid'

const endpoint = '/mes/shipping/orders'
const quantityResults = { ENOUGH:'数量够', SHORT:'缺件', OVER:'多件' }
const paymentLabels = { PAID:'货款已付清', UNPAID:'货款未付清', UNKNOWN:'货款状态待核实' }
const route = useRoute()
const session = useSession()
const operatorId = session.user.userId
const scope = ref(route.query.status === 'CLOSED' ? 'CLOSED' : 'PENDING')
const search = ref(typeof route.query.search === 'string' ? route.query.search : '')
const arrivalDates = ref({ dateFrom:'', dateTo:'' })
function setArrivalDates(range) {
  arrivalDates.value = range
  submitSearch()
}
const orders = ref([])
const listOpen = ref(true)
const inList = computed(() => listOpen.value && orders.value.length > 1)
const drafts = new Map()
const selectedId = ref('')
const artworkPanel = ref(null)
const order = computed(() => orders.value.find(item => String(item.workorderId) === selectedId.value))
const activeOrder = computed(() => order.value && scope.value === 'PENDING' && !order.value.shipment)
const canRemindPayment = computed(() => order.value && (activeOrder.value || order.value.shipment)
  && order.value.paymentStatus !== 'PAID' && !order.value.paymentReminded)
const mobile = useMobile()
const listDate = useListDate(mobile)
const sheet = ref(null)
const draft = reactive({ artworkId:null, carrier:'', trackingNo:'', shippedQuantity:'', recipient:'', address:'', photoId:null })
const storedPending = new Map()
const pending = ref(null)
const loading = ref(false)
const saving = ref(false)
const reminding = ref(false)
const confirmOpen = ref(false)
const error = ref('')
const feedback = ref('')
const quantityFormat = new Intl.NumberFormat('zh-CN')
const listKey = computed(() => order.value ? orderKey(order.value) : '')
const busy = computed(() => saving.value || reminding.value)
const waitReason = computed(() => saving.value ? '正在登记发货，请等待结果，勿重复提交。'
  : reminding.value ? '正在发送货款提醒，请稍候。' : loading.value ? '正在查询出货订单，请等待查询完成。' : '')
const waitingForPackaging = computed(() => activeOrder.value && (order.value.canShip !== true || order.value.stageStatus === 'BLOCKED'))
const artworkConfirmed = computed(() => draft.artworkId != null && order.value?.artworks?.some(item => String(item.artworkId) === String(draft.artworkId)))
const needsArtworkReview = computed(() => activeOrder.value && !waitingForPackaging.value && !pending.value
  && !waitReason.value && order.value.artworks?.length && !artworkConfirmed.value)
const shipReason = computed(() => {
  if (waitReason.value || !activeOrder.value || pending.value) return waitReason.value
  return shipmentIssue(order.value, draft)
})
let request

function orderKey(item) {
  return item.workorderId + ':' + item.attemptNo + ':' + item.version
}

function operationKey(item) {
  return 'forgeflow-shipping-ship:' + operatorId + ':' + item.workorderId + ':' + item.attemptNo
}

function remember(item, payload) {
  const key = operationKey(item)
  if (payload) storedPending.set(key, payload)
  else storedPending.delete(key)
  try {
    if (payload) sessionStorage.setItem(key, JSON.stringify(payload))
    else sessionStorage.removeItem(key)
  } catch {
    // The in-memory record still allows an exact retry in this workbench.
  }
}

function readPending(item) {
  if (!item || item.shipment) return null
  const key = operationKey(item)
  if (storedPending.has(key)) return storedPending.get(key)
  try {
    return JSON.parse(sessionStorage.getItem(key)) || null
  } catch {
    return null
  }
}

// 未提交的输入按工单和工序轮次暂存。待确认的发货请求仍以原始提交为准。
watch(listKey, (key, previous) => {
  if (previous && !pending.value) {
    if (Object.values(draft).some(value => value != null && value !== '')) drafts.set(previous, { ...draft })
    else drafts.delete(previous)
  }
  confirmOpen.value = false
  pending.value = readPending(order.value)
  const saved = pending.value ?? (activeOrder.value ? drafts.get(key) : null)
  Object.assign(draft, {
    artworkId:saved?.artworkId ?? null, carrier:saved?.carrier ?? '', trackingNo:saved?.trackingNo ?? '',
    shippedQuantity:saved?.shippedQuantity ?? (activeOrder.value ? initialShippedQuantity(order.value) : ''),
    recipient:saved?.recipient ?? '',
    address:saved?.address ?? '', photoId:saved?.photoId ?? null
  })
})

async function loadOrders(preferred = selectedId.value, keepFeedback = false) {
  if (busy.value) return
  request?.abort()
  const current = new AbortController()
  request = current
  const status = scope.value
  loading.value = true
  error.value = ''
  if (!keepFeedback) feedback.value = ''
  try {
    const { data } = await api(endpoint, { query:{ search:search.value.trim(), status, ...arrivalDates.value }, signal:current.signal })
    if (current.signal.aborted) return
    if (!Array.isArray(data)) throw new Error('出货订单列表无法读取')
    orders.value = data
    for (const item of orders.value) {
      if (item.shipment) {
        remember(item, null)
        for (const key of drafts.keys()) if (key.startsWith(item.workorderId + ':')) drafts.delete(key)
      }
    }
    selectedId.value = orders.value.some(item => String(item.workorderId) === preferred)
      ? preferred : String(orders.value[0]?.workorderId ?? '')
    if (status === 'CLOSED') pending.value = null
  } catch (failure) {
    if (!current.signal.aborted) {
      orders.value = []
      selectedId.value = ''
      error.value = failure.message
    }
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}

function selectScope(status) {
  if (scope.value === status || busy.value) return
  listOpen.value = true
  scope.value = status
  orders.value = []
  void loadOrders()
}

async function selectOrder(id) {
  listOpen.value = false
  selectedId.value = id
  error.value = feedback.value = ''
  await nextTick()
  if (mobile.value) sheet.value?.scrollIntoView({ block:'nearest' })
}

async function finishArtworkOrder(id,selection){
  if(busy.value||loading.value||pending.value)return
  await selectOrder(String(id));await nextTick()
  if(selection && String(selection.orderId)===selectedId.value && activeOrder.value && !waitingForPackaging.value && !pending.value && order.value?.artworks?.some(item=>String(item.artworkId)===String(selection.artworkId)))draft.artworkId=selection.artworkId
}

function submitSearch() {
  listOpen.value = true
  void loadOrders()
}

async function remindPayment() {
  const current = order.value
  if (!canRemindPayment.value || busy.value || loading.value) return
  reminding.value = true
  error.value = feedback.value = ''
  try {
    await api(endpoint + '/' + current.workorderId + '/payment-reminder', {
      method:'POST', body:{ attemptNo:current.attemptNo }
    })
    current.paymentReminded = true
    feedback.value = '已提醒管理员核对货款。'
  } catch (failure) {
    error.value = failure.message
  } finally {
    reminding.value = false
  }
}

async function shipOrder() {
  const current = order.value
  if (!activeOrder.value || busy.value || loading.value || shipReason.value) return
  const payload = pending.value || {
    attemptNo:current.attemptNo, artworkId:draft.artworkId, carrier:draft.carrier, trackingNo:draft.trackingNo.trim(),
    expectedVersion:current.version, shippedQuantity:draft.shippedQuantity, recipient:draft.recipient.trim(),
    address:draft.address.trim(), photoId:draft.photoId,
    operationId:uuidV4()
  }
  remember(current, payload)
  pending.value = payload
  confirmOpen.value = false
  saving.value = true
  error.value = feedback.value = ''
  let completed = false
  try {
    const { data } = await api(endpoint + '/' + current.workorderId + '/ship', { method:'POST', body:payload })
    if (String(data?.workorderId) !== String(current.workorderId) || data?.shipment?.operationId !== payload.operationId ||
        data.shipment.shippedQuantity !== payload.shippedQuantity || String(data.shipment.photoId) !== String(payload.photoId))
      throw Object.assign(new Error('发货回执与本单不符，请重试本次发货核对结果。'), { uncertain:true })
    completed = true
    pending.value = null
    remember(current, null)
    feedback.value = '流水号 ' + current.serialNo + ' 已发货 ' + payload.shippedQuantity + ' 件，待客户确认。'
  } catch (failure) {
    if (!failure.uncertain && failure.code !== 401) {
      pending.value = null
      remember(current, null)
    }
    error.value = failure.message
    if (failure.code === 409) {
      saving.value = false
      feedback.value = failure.message + '，请核对最新记录。'
      await loadOrders(String(current.workorderId), true)
    }
  } finally {
    saving.value = false
  }
  if (completed) {
    listOpen.value = false
    scope.value = 'CLOSED'
    orders.value = []
    void loadOrders(String(current.workorderId), true)
  }
}

function describeQuantity(result, difference) {
  return result === 'SHORT' ? '缺 ' + difference + ' 件'
    : result === 'OVER' ? '多 ' + difference + ' 件'
      : quantityResults[result] || '—'
}

// 关闭图稿会回退同一网址的历史记录。仅在链接里的筛选值变化时重置手工查询。
watch([() => route.query.search, () => route.query.status], ([query, status]) => {
  search.value = typeof query === 'string' ? query : ''
  scope.value = status === 'CLOSED' ? 'CLOSED' : 'PENDING'
  void loadOrders()
})
onMounted(() => loadOrders(''))
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="shipping">
    <div class="heading">
      <h1>出货</h1>
      <div class="scopes" aria-label="出货状态">
        <button type="button" :aria-pressed="scope === 'PENDING'" :disabled="busy" @click="selectScope('PENDING')">待出货</button>
        <button type="button" :aria-pressed="scope === 'CLOSED'" :disabled="busy" @click="selectScope('CLOSED')">已发货</button>
      </div>
    </div>

    <StageHandoffOrderSearch v-if="stageHandoffEnabled" workbench="SHIPPING" :workshop-codes="['FORGEFLOW-N021']"
      :initial-search="search" @changed="loadOrders()" />

    <form class="search" @submit.prevent="submitSearch">
      <input v-model="search" aria-label="查找出货订单" type="search" placeholder="查流水号、订单号或图号" maxlength="80" :disabled="busy">
      <DateRangeFilter :model-value="arrivalDates" label="到岗日期" :disabled="busy" @update:model-value="setArrivalDates" />
      <button class="secondary" type="submit" :disabled="busy">{{ loading ? '查询中…' : '查询' }}</button>
    </form>
    <DateRangeSummary :model-value="arrivalDates" label="到岗" :disabled="busy" @clear="setArrivalDates({dateFrom:'',dateTo:''})" />
    <small v-if="busy || (loading && orders.length)" class="action-reason" role="status">{{ waitReason }}</small>
    <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
    <p v-if="feedback" class="feedback success" role="status">{{ feedback }}</p>
    <p v-if="!loading && !orders.length && !error" class="empty">{{ scope === 'PENDING' ? '暂无待出货订单' : '暂无已发货记录' }}</p>

    <nav v-if="inList" class="floor-queue with-art" aria-label="出货订单列表">
      <div class="queue-columns" aria-hidden="true">
        <span>图稿</span><span>流水号 / 图号</span><span>货款状态</span><span>订单数量</span><span>当前状态</span><span>操作</span>
      </div>
      <button v-for="item in orders" :key="orderKey(item)" type="button" class="ship-row queue-entry" :disabled="busy || loading"
        @click="selectOrder(String(item.workorderId))">
        <ShippingArtwork compact :workorder-id="item.workorderId" :artworks="item.artworks || []"
          :blocked="item.stageStatus === 'BLOCKED'" :selected="item.shipment?.artworkId" />
        <span class="queue-id"><strong>{{ item.serialNo || item.workorderId }}</strong>{{ item.designNo || '—' }}</span>
        <span class="queue-note" :class="{ alert:item.paymentStatus === 'UNPAID' }">
          {{ paymentLabels[item.paymentStatus] || paymentLabels.UNKNOWN }}
          <time v-if="item.shipment" :title="formatMinute(item.shipment.shippedAt || item.shipment.closedAt)">{{ listDate(formatMinute(item.shipment.shippedAt || item.shipment.closedAt)) }}</time>
        </span>
        <span class="queue-count">{{ item.quantity == null ? '待核对' : quantityFormat.format(item.quantity) + ' 件' }}</span>
        <span class="queue-state" :class="{ alert:!item.shipment && item.canShip !== true }">
          {{ item.shipment ? customerStatus(item.customerStatus) : item.canShip !== true ? '待交接' : '待出货' }}
        </span>
        <span class="queue-action">{{ item.shipment ? '查看' : '核对出货' }}</span>
      </button>
    </nav>

    <template v-else-if="order">
    <button v-if="orders.length > 1" type="button" class="queue-back" :disabled="busy || loading" @click="listOpen = true">返回列表</button>
    <article ref="sheet" class="sheet" :aria-busy="loading || busy">
      <StageHandoffWorkbench :key="order.workorderId" :order-id="order.workorderId" :workshop-codes="['FORGEFLOW-N021']"
        @changed="loadOrders(selectedId, true)" v-slot="{enabled,canShow,actionCount,visibleStages,open}">
        <StageHandoffButtons v-for="stage in enabled ? visibleStages : []" :key="stage.stageId" stage-name="出货"
          :can-receive="canShow(stage, 'receive')" :can-makeup="canShow(stage, 'makeup')" :count="actionCount(stage)"
          :disabled="loading || busy" :disabled-reason="waitReason" @receive="open('receive',stage.stageId)" @makeup="open('makeup',stage.stageId)" />
      </StageHandoffWorkbench>
      <header v-if="!mobile" class="order-meta">
        <div>
          <span>流水号</span>
          <h2>{{ order.serialNo || '—' }}</h2>
        </div>
        <dl>
          <div><dt>图号</dt><dd>{{ order.designNo || '—' }}</dd></div>
          <div><dt>订单数量</dt><dd>{{ order.quantity == null ? '—' : quantityFormat.format(order.quantity) + ' 件' }}</dd></div>
        </dl>
      </header>

      <div class="body">
        <ShippingArtwork :key="listKey" ref="artworkPanel" :workorder-id="order.workorderId" :serial-no="order.serialNo" :orders="busy || loading || pending ? [] : orders" @gallery-close="finishArtworkOrder" :artworks="order.artworks || []" :blocked="!!waitingForPackaging"
          :selectable="!!activeOrder && !waitingForPackaging && !pending && !busy && !loading" :selected="order.shipment?.artworkId ?? (artworkConfirmed ? draft.artworkId : null)"
          @select="draft.artworkId = $event">
          <header v-if="mobile" class="ship-identity">
            <h2>{{order.serialNo || '—'}}</h2>
            <strong>{{order.quantity == null ? '待核对' : quantityFormat.format(order.quantity) + ' 件'}}</strong>
            <span>图号 {{order.designNo || '—'}}</span>
          </header>
        </ShippingArtwork>

        <section class="payment" aria-label="货款状态">
          <div>
            <strong>{{ paymentLabels[order.paymentStatus] || paymentLabels.UNKNOWN }}</strong>
            <span v-if="order.paymentReminded" class="muted">已提醒管理员</span>
          </div>
          <button v-if="canRemindPayment" class="secondary"
            type="button" :disabled="busy || loading" @click="remindPayment">
            {{ reminding ? '发送中…' : '提醒管理员' }}
          </button>
          <small v-if="canRemindPayment && waitReason" class="action-reason action-reason--row">{{ waitReason }}</small>
        </section>

        <template v-if="activeOrder">
          <fieldset class="shipping-fields" :disabled="busy || loading || !!pending">
            <legend>出货登记</legend>
            <p class="quantities">终检合格 {{ order.qualifiedQuantity ?? '待核' }} · 已装箱 {{ order.boxedQuantity ?? '待核' }} · 留厂备用 {{ order.spareQuantity ?? '待核' }} 件</p>
            <p v-for="box in order.boxes" :key="box.boxNo" class="quantities">箱号 {{ box.boxNo }} · {{ box.quantity }} 件</p>
            <div class="tracking">
              <label>快递公司
                <select v-model="draft.carrier">
                  <option value="" disabled>请选择快递公司</option>
                  <option v-for="(name, carrier) in carriers" :key="carrier" :value="carrier">{{ name }}</option>
                </select>
              </label>
              <label>运单号
                <input v-model="draft.trackingNo" maxlength="128" autocomplete="off" spellcheck="false" placeholder="必填">
              </label>
              <label>实发件数
                <input v-model.number="draft.shippedQuantity" type="number" inputmode="numeric" min="1" step="1" :max="order.quantity">
              </label>
              <label>收件人
                <input v-model="draft.recipient" maxlength="100" autocomplete="off">
              </label>
              <label class="destination">收件地址
                <textarea v-model="draft.address" rows="2" maxlength="500" autocomplete="off"></textarea>
              </label>
            </div>
          </fieldset>
          <ShippingPhoto v-if="!waitingForPackaging && order.version != null" :key="'shipment:'+listKey"
            v-model="draft.photoId" :order-id="order.workorderId" :version="order.version" purpose="SHIPMENT"
            :readonly="!!pending" :disabled="loading || busy" :disabled-reason="waitReason" />
          <div class="submit">
            <small v-if="shipReason || pending" id="shipping-ship-reason" class="action-reason missing-steps" role="status">
              {{ shipReason || '上次发货结果待确认，出货登记已锁定。请点“重试本次发货”核对原提交。' }}
            </small>
            <button v-if="needsArtworkReview" class="review-artwork" type="button" @click="artworkPanel.review()">去核对图稿</button>
            <button v-if="pending" type="button" :disabled="busy || loading" aria-describedby="shipping-ship-reason" @click="shipOrder">
              {{ saving ? '正在登记发货…' : '重试本次发货' }}
            </button>
            <button v-else type="button" :disabled="!!shipReason" :aria-describedby="shipReason ? 'shipping-ship-reason' : undefined"
              @click="confirmOpen = true">登记发货</button>
          </div>
        </template>

        <dl v-else-if="order.shipment" class="receipt">
          <div><dt>快递公司</dt><dd>{{ carriers[order.shipment.carrier] || '—' }}</dd></div>
          <div><dt>运单号</dt><dd>{{ order.shipment.trackingNo || '—' }}</dd></div>
          <div v-if="order.shipment.shippedQuantity != null"><dt>实发件数</dt><dd>{{ order.shipment.shippedQuantity }} 件</dd></div>
          <div v-else><dt>历史数量核对</dt><dd>{{ describeQuantity(order.shipment.quantityResult, order.shipment.quantityDifference) }}</dd></div>
          <div><dt>发货时间</dt><dd>{{ formatMinute(order.shipment.shippedAt || order.shipment.closedAt) }}</dd></div>
          <div><dt>客户订单</dt><dd>{{ customerStatus(order.customerStatus) }}</dd></div>
          <div v-if="order.shipment.recipient"><dt>收件人</dt><dd>{{ order.shipment.recipient }}</dd></div>
          <div v-if="order.shipment.address"><dt>收件地址</dt><dd>{{ order.shipment.address }}</dd></div>
        </dl>
        <ShippingPhoto v-if="order.shipment?.photoId" :key="'receipt:'+listKey" :order-id="order.workorderId"
          :model-value="order.shipment.photoId" purpose="SHIPMENT" readonly />
      </div>
    </article>
    </template>

    <el-dialog v-model="confirmOpen" title="核对发货资料" width="min(460px, 92vw)" :close-on-click-modal="false">
      <p>流水号 <strong>{{ order?.serialNo }}</strong> 发货后，业务员将跟进客户收货情况。</p>
      <dl class="confirmation">
        <div><dt>快递公司</dt><dd>{{ carriers[draft.carrier] }}</dd></div>
        <div><dt>运单号</dt><dd>{{ draft.trackingNo.trim() }}</dd></div>
        <div><dt>实发件数</dt><dd>{{ draft.shippedQuantity }} 件</dd></div>
        <div><dt>收件人</dt><dd>{{ draft.recipient }}</dd></div>
        <div><dt>收件地址</dt><dd>{{ draft.address }}</dd></div>
      </dl>
      <p v-if="shipReason" class="action-reason">{{ shipReason }}</p>
      <template #footer>
        <el-button @click="confirmOpen = false">返回检查</el-button>
        <el-button type="primary" :disabled="!!shipReason" @click="shipOrder">确认发货</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.shipping { --ink:#153d31; --line:#d4e1d9; --accent:#175e4a; max-width:980px; margin-inline:auto; padding:14px clamp(8px, 2vw, 24px) 32px; color:var(--ink); }
.heading, .search, .payment, .submit { display:flex; align-items:center; gap:8px; }
.heading { justify-content:space-between; flex-wrap:wrap; margin-bottom:12px; }
.heading h1 { margin:0; font-size:24px; color:var(--ink); }
.scopes { display:flex; gap:4px; }
.shipping button, .shipping input, .shipping select { font:inherit; }
.shipping button, .shipping input:not([type=radio]), .shipping select { min-height:44px; border:1px solid var(--line); border-radius:6px; }
.shipping button { padding:5px 12px; background:#fff; color:var(--ink); cursor:pointer; }
.scopes button[aria-pressed=true], .submit button:not(.review-artwork) { border-color:var(--accent); background:var(--accent); color:white; font-weight:650; }
.shipping button:disabled { opacity:.55; cursor:default; }
.shipping :is(button,input,select):focus-visible { outline:2px solid #33856d; outline-offset:2px; }
.shipping input:not([type=radio]), .shipping select { min-width:0; padding:6px 9px; background:#fff; color:var(--ink); }
.search { margin-bottom:12px; }
.search input { flex:1; min-width:0; }
.secondary { flex:none; }
.shipping:has(.floor-queue) { max-width:1460px; }
.shipping .floor-queue .alert, .missing-steps { color:#ae2a19 }
.missing-steps { margin:0; font-size:13px }
.feedback, .empty { margin:0 0 10px; border-radius:6px; padding:9px 12px; background:#f2f7f3; }
.feedback.error { color:#8b281c; background:#faeee9; }
.feedback.success { color:#17513c; background:#e8f4eb; }
.sheet { min-width:0; border:1px solid var(--line); border-top:3px solid var(--accent); border-radius:8px; background:#fff; }
.order-meta { display:flex; align-items:center; justify-content:space-between; gap:8px 20px; flex-wrap:wrap; padding:12px 14px; border-bottom:1px solid var(--line); background:#f4f8f5; }
.order-meta span, dt { color:#4b645b; font-size:13px; }
.ship-identity { display:flex; gap:4px 8px; align-items:center; flex-wrap:wrap; min-width:0; overflow-wrap:anywhere; font-size:13px }
.ship-identity h2 { font-size:18px; margin:0 }
.ship-identity span { width:100%; color:#4f6662 }
.order-meta h2 { margin:0; font-size:22px; line-height:1.25; overflow-wrap:anywhere; }
.order-meta dl { display:flex; gap:16px; flex-wrap:wrap; }
dl, dd { margin:0; }
dd { color:var(--ink, #153d31); overflow-wrap:anywhere; }
.body { display:grid; grid-template-columns:minmax(0, 1fr); gap:16px; padding:14px; }
.payment { min-height:54px; justify-content:space-between; flex-wrap:wrap; padding:7px 9px; border-block:1px solid var(--line); background:#f6f8f5; }
.payment span { display:block; font-size:13px; }
.shipping-fields { min-inline-size:0; margin:0; padding:0; border:0; }
.shipping-fields > legend { margin-bottom:6px; font-weight:700; }
.quantities { margin:0 0 8px; color:#34574f; font-size:13px; }
.tracking, .receipt { display:grid; gap:8px; }
.tracking { grid-template-columns:minmax(0, 1fr) minmax(0, 1.25fr); }
.tracking label { min-width:0; display:grid; gap:4px; font-size:14px; }
.destination { grid-column:1 / -1; }
.destination textarea { min-width:0; border:1px solid var(--line); border-radius:6px; padding:6px 9px; font:inherit; resize:vertical; }
.submit .review-artwork { color:var(--accent); border-color:var(--accent); }
.submit { justify-content:flex-end; flex-wrap:wrap; }
.submit .action-reason { flex:1 1 240px; text-align:right; }
.submit button { flex:none; }
@media (max-width:540px) {
  .submit .action-reason { flex-basis:100%; text-align:left; }
  .submit button { flex:1 1 auto; }
}
.receipt { grid-template-columns:repeat(2, minmax(0, 1fr)); gap:9px 16px; }
.confirmation { display:grid; gap:10px; }
@media (max-width:900px) {
  .heading, .search { margin-bottom:8px }
  .shipping :deep(.handoff-search button) { min-height:44px }
  .body { gap:10px; padding:9px }
  .tracking { grid-template-columns:minmax(0, 1.2fr) minmax(0, 1fr) }
  .payment { padding:4px 6px; font-size:14px }
  .payment button { padding:4px 8px }
  .submit button:only-of-type { width:100%; }
}
</style>
