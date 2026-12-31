<script setup>
import { computed, ref, watch } from 'vue'
import PrintingReturn from './PrintingReturn.vue'
import { isExecutionOrder } from '../order-execution'
import { api } from '../api'
import { operationJournal } from '../operations'
import { printingCodes, printingSteps } from '../printing'
import { useSession } from '../session'
import { stageHandoffEnabled } from '../feature-flags'

const props = defineProps({ orderId:[Number,String], refreshKey:Number, assignment:Object, stageCode:String, sampleHint:String, busy:Boolean, busyReason:String })
const emit = defineEmits(['changed','stage'])
const session = useSession()
const journal = computed(() => operationJournal(sessionStorage, session.user?.userId, 'printing-movement:' + props.orderId))
const snapshot = ref(null), pending = ref(null), choice = ref(null), quantity = ref('')
const loading = ref(false), sending = ref(false), loadError = ref(''), error = ref(''), notice = ref('')
const waitReason = computed(() => {
  if (sending.value) return '正在提交印刷记录，请等提交完成。'
  if (loading.value) return '正在更新工序进度，请稍候。'
  return props.busy ? props.busyReason || '正在处理订单，请等处理完成。' : ''
})
defineExpose({ editing:computed(() => Boolean(choice.value || sending.value)) })
let request = 0

const positiveId = value => /^[1-9]\d{0,18}$/.test(String(value))
const dedicated = computed(() => isExecutionOrder(snapshot.value?.order))
const current = computed(() => snapshot.value?.order?.currentStage)
const code = computed(() => current.value?.workshopCodeSnapshot || (!snapshot.value && (props.assignment?.stageCode || props.stageCode)))
const route = computed(() => snapshot.value?.order?.stages || [])
const nextStage = computed(() => route.value.find(stage => stage.seqNo > current.value?.seqNo && stage.stageStatus!=='SKIPPED'))
const states = { BLOCKED:'未到', WAIT_RECEIVE:'待接收', IN_PROGRESS:'进行中', DONE:'已完成',
  REWORK_HOLD:'待复核', SKIPPED:'已跳过', CANCELED:'已取消' }
const steps = computed(() => printingSteps.map(step => {
  const active = code.value === step.code
  const stage = active ? current.value || props.assignment : route.value.find(row => row.workshopCodeSnapshot === step.code)
  return { ...step, active, done:stage?.stageStatus === 'DONE',
    status:states[stage?.stageStatus] || (route.value.length ? '未安排' : '待核对') }
}))
const showProgress = computed(() => printingCodes.includes(code.value) || route.value.some(stage => printingCodes.includes(stage.workshopCodeSnapshot)))
const sendingOut = computed(() => code.value === 'FORGEFLOW-N016')
const isReturn = computed(() => code.value === 'FORGEFLOW-N017')
const block = computed(() => snapshot.value?.printingBlockReason || '')
const returned = computed(() => snapshot.value?.printingMovementReturned)
const sent = computed(() => snapshot.value?.printingMovementSent)
const remaining = computed(() => snapshot.value?.printingMovementRemaining)
const limit = computed(() => snapshot.value?.printingMovementLimit)
const allowed = computed(() => {
  const data = snapshot.value
  const stage = data?.order?.currentStage
  const code = stage?.workshopCodeSnapshot
  const version = data?.expectedVersion ?? data?.order?.version
  if (dedicated.value || data?.printingMovementRequired !== true || !['FORGEFLOW-N016','FORGEFLOW-N017'].includes(code)
    || !positiveId(stage?.stageId) || !Number.isSafeInteger(version) || version < 0) return []
  const actions = Array.isArray(data.allowedActions) ? data.allowedActions : []
  const options = []
  const context = { stageId:stage.stageId, stageName:stage.workshopNameSnapshot, version }
  if (block.value) return []
  if (actions.includes('RECEIVE_START')) options.push({ ...context, path:'receive-start', label:'接收并开始' })
  if (actions.includes('COMPLETE')) {
    const maximum = isReturn.value ? remaining.value : limit.value
    const label = sendingOut.value ? '登记实际送出' : maximum === 0 ? '确认回厂放行' : '登记实际回厂'
    options.push({ ...context, path:'complete', label, needsQuantity:maximum !== 0,
      remaining:Number.isSafeInteger(maximum) ? maximum : null })
  }
  return options
})
const reviewReturn = computed(() => isReturn.value && !!snapshot.value?.printingReview &&
  allowed.value.some(item => item.path === 'complete'))
const guidance = computed(() => {
  if (dedicated.value) return '新版订单请按有效图稿和本批交接记录办理。此处仅查看进度。'
  if (block.value) return block.value
  if (code.value === 'FORGEFLOW-N015') return props.sampleHint || '请在印刷订单中核对派送、收料和本轮样品报工。'
  if (allowed.value[0]?.path === 'receive-start') return '先核对流水号和实物，确认到手后接收，再登记实际' + (sendingOut.value ? '送出' : '回厂') + '件数。'
  if (isReturn.value || sendingOut.value) {
    if (!allowed.value.length) return '暂时不能办理，请印刷负责人核对工序权限、上道交接和待审批记录。'
    if (sendingOut.value) return '清点后填写实际送出的总件数。确认后转到' + (nextStage.value?.workshopNameSnapshot || '下一道') + '。'
    if (remaining.value === 0) return '已全部回厂，确认放行即可，不用再填件数。'
    return '每次只填新回厂的件数，分批到货可分次登记，回齐后自动转到' + (nextStage.value?.workshopNameSnapshot || '下一道') + '。'
  }
  const name = current.value?.workshopNameSnapshot
  if (steps.value.some(step => step.done) && steps.value.every(step => step.done || ['未安排','已跳过'].includes(step.status)))
    return name ? '印刷已完成，已转到' + name + '。' : '印刷已完成，请查看工单进度。'
  if (props.assignment?.stageCode === 'FORGEFLOW-N015') return '样品已提前收料。请核对交接审批，上道确认后再报完工。'
  return name ? '当前在' + name + '。请上道经手人完成交接，收到实物后再办理。' : '请印刷负责人核对工单进度和实际路线。'
})
const quantityError = computed(() => {
  if (!choice.value?.needsQuantity) return ''
  const amount = Number(quantity.value)
  if (!Number.isSafeInteger(amount) || amount < 1 || amount > 2147483647) return '请填写大于 0 的整件数。'
  if (choice.value.remaining != null && amount > choice.value.remaining)
    return '多填了 ' + (amount - choice.value.remaining) + ' 件，请核对本批实物。'
  if(sendingOut.value && snapshot.value?.partialBatchPrinting && amount !== choice.value.remaining)
    return `部分返工批次须一次送出本批全部 ${choice.value.remaining} 件。`
  return ''
})

async function load() {
  if (!positiveId(props.orderId)) return
  const orderId = props.orderId
  const sequence = ++request
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await api(`/badge/flow/orders/${orderId}/allowed-actions`)
    if (sequence !== request) return
    if (String(data?.order?.workorderId) !== String(orderId)) throw new Error('未能核对印刷工单，请重试。')
    if (choice.value && (choice.value.version !== data.order.version || choice.value.stageId !== data.order.currentStage?.stageId)) {
      choice.value = null
      error.value = '工序或可操作数量已变化，请重新核对。'
    }
    snapshot.value = data
    if (dedicated.value) choice.value = pending.value = null
    else if (!sending.value) pending.value = journal.value.read()
    emit('stage',current.value,route.value,block.value)
  } catch (failure) {
    if (sequence !== request) return
    snapshot.value = null
    if (failure.code === 403 || failure.code === 404) {
      if (code.value && code.value !== 'FORGEFLOW-N015')
        loadError.value = '无法核对当前工序，请印刷负责人核对工单和部门权限。'
    } else loadError.value = failure.message
  } finally {
    if (sequence === request) loading.value = false
  }
}

watch(() => props.orderId, () => {
  snapshot.value = choice.value = null
  pending.value = null
  error.value = notice.value = ''
  void load()
}, { immediate:true })
watch(() => props.refreshKey, load)

function open(action) {
  choice.value = action
  quantity.value = ''
  error.value = notice.value = ''
}

function confirm() {
  if (!choice.value || props.busy || pending.value || sending.value || loading.value || quantityError.value) return
  const action = choice.value
  if (!allowed.value.some(item => item.path === action.path && item.stageId === action.stageId && item.version === action.version)) {
    choice.value = null
    error.value = '当前工序已更新，请重新选择操作。'
    return
  }
  const body = { expectedVersion:action.version }
  if (action.needsQuantity) body.handoffQuantity = Number(quantity.value)
  try {
    pending.value = journal.value.prepare(`/badge/flow/stages/${action.stageId}/${action.path}`, body)
    void send()
  } catch {
    error.value = '无法保留本次操作，请检查浏览器存储后重试。'
  }
}

async function submitReturn(body, clear) {
  if (waitReason.value || pending.value || !reviewReturn.value || body.reviewVersion !== snapshot.value.printingReview.version) return
  try {
    pending.value = journal.value.prepare('/badge/flow/stages/' + current.value.stageId + '/complete', body)
    if (await send()) clear()
  } catch { error.value = '无法保留本次操作，请检查浏览器存储后重试。' }
}

async function send() {
  if (sending.value || !pending.value || dedicated.value || !snapshot.value) return
  const orderId = props.orderId
  const original = pending.value
  const store = journal.value
  sending.value = true
  error.value = notice.value = ''
  try {
    await store.send(api, response => {
      if (String(response.data?.workorderId) !== String(orderId) || response.data?.operationId !== original.body.operationId)
        throw new Error('操作结果待确认，请重试原操作。')
    })
    if (String(props.orderId) !== String(orderId)) return
    choice.value = null
    notice.value = '印刷工序操作已确认。'
    emit('changed')
    return true
  } catch (failure) {
    if (String(props.orderId) !== String(orderId)) return
    choice.value = null
    error.value = failure.message
    if (!store.read()) await load()
  } finally {
    pending.value = journal.value.read()
    sending.value = false
  }
}
</script>

<template>
  <section v-if="showProgress || pending || choice || loadError || error || notice" class="printing-movement" aria-label="印刷工序放行">
    <ol v-if="showProgress" class="step-track" aria-label="印刷进度">
      <li v-for="(step,index) in steps" :key="step.code" :aria-current="step.active ? 'step' : undefined" :class="{done:step.done}">
        <span>{{ step.done ? '✓' : index+1 }}</span>
        <strong>{{ step.label }}</strong>
        <small>{{ step.status }}</small>
      </li>
    </ol>
    <div v-if="showProgress && !pending && !loadError" class="next-step" :class="{blocked:block}" aria-live="polite">
      <small v-if="loading" class="action-reason" role="status">{{ waitReason }}</small>
      <template v-else>
        <p v-if="isReturn && sent>0 && returned!=null" class="movement-counts">送出 {{ sent }} 件　已回 {{ returned }} 件
          <b v-if="remaining>0">还差 {{ remaining }} 件</b><b v-else-if="remaining===0">已回齐</b>
        </p>
        <p v-else-if="sendingOut && limit>0" class="movement-counts">开单 {{ limit }} 件</p>
        <p :class="{ 'action-reason': block || ((isReturn || sendingOut) && !allowed.length) }">{{ guidance }}</p>
        <small v-if="block && !stageHandoffEnabled && block.includes('异常收货')" class="action-reason">请找印刷负责人核对交接凭证并办理补报。</small>
      </template>
    </div>
    <PrintingReturn v-if="reviewReturn && !pending" :data="snapshot" :busy="!!waitReason" @submit="submitReturn" />
    <div v-else-if="allowed.length && !pending" class="printing-movement-actions">
      <button v-for="action in allowed" :key="action.path" type="button"
        class="movement-primary" :disabled="busy || loading || sending" @click="open(action)">{{ action.label }}</button>
      <small v-if="!loading && waitReason" class="action-reason action-reason--row" role="status">{{ waitReason }}</small>
    </div>
    <p v-if="pending" role="status">上次印刷工序操作结果待确认。
      <button type="button" :disabled="sending" @click="send">重试原操作</button>
      <small v-if="sending" class="action-reason" role="status">{{ waitReason }}</small>
    </p>
    <p v-if="loadError" role="alert">{{ loadError }} <button type="button" @click="load">重试读取</button></p>
    <p v-if="error && !choice" role="alert">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <el-dialog v-if="choice" :model-value="true" :title="choice.label" append-to-body
      width="min(94vw, 460px)" :close-on-click-modal="false" :close-on-press-escape="!sending" :show-close="!sending"
      @update:model-value="value => { if (!value) choice = null }">
      <form novalidate @submit.prevent="confirm">
        <p v-if="choice.needsQuantity && choice.remaining!=null">
          {{ choice.stageName }} · {{ sendingOut ? '开单' : '还差' }} {{ choice.remaining }} 件
        </p>
        <label v-if="choice.needsQuantity" class="printing-movement-quantity">
          本次数量（件）
          <input v-model="quantity" type="number" inputmode="numeric" min="1" :max="choice.remaining ?? undefined" step="1" required :disabled="sending">
        </label>
        <p v-else>确定执行“{{ choice.label }}”？</p>
        <p v-if="choice.needsQuantity && sendingOut && choice.remaining!=null && !quantityError && Number(quantity)<choice.remaining" role="status">
          比开单少 {{ choice.remaining - Number(quantity) }} 件。确认后结束送出，请先核对实际送出总数。
        </p>
        <p v-else-if="choice.needsQuantity && isReturn && choice.remaining!=null && !quantityError" role="status">
          {{ Number(quantity) === choice.remaining ? '本次回齐，确认后转下一道。' : '本次登记后还差 ' + (choice.remaining-Number(quantity)) + ' 件。' }}
        </p>
        <p v-if="error" role="alert">{{ error }}</p>
        <div class="printing-movement-actions">
          <button class="movement-primary" type="submit" :disabled="busy || loading || sending || !!pending || !!quantityError">确认操作</button>
          <button type="button" :disabled="sending" @click="choice = null">返回</button>
          <small v-if="waitReason || pending || quantityError" class="action-reason action-reason--row"
            :role="quantity !== '' && quantityError ? 'alert' : 'status'">
            {{ waitReason || (pending ? '上次操作结果待确认，请返回后重试原操作。' : quantityError) }}
          </small>
        </div>
      </form>
    </el-dialog>
  </section>
</template>

<style scoped>
.printing-movement { margin:0 12px 12px; line-height:1.55; font-size:14px; }
.step-track { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); list-style:none; padding:0; margin:0 0 10px; }
.step-track li { display:grid; justify-items:center; position:relative; gap:2px; color:#56675e; }
.step-track li:not(:last-child)::before { content:''; position:absolute; top:13px; left:calc(50% + 18px); width:calc(100% - 36px); border-top:2px solid #dfe7df; }
.step-track span { display:grid; place-items:center; width:28px; height:28px; border:1px solid #b6cec0; border-radius:50%; font-weight:700; }
.step-track small { font-size:12px; }
.step-track .done span { background:#e7f1e9; color:#16543c; }
.step-track li.done::before { border-color:#75a98b; }
.step-track [aria-current] { color:#104937; font-weight:700; }
.step-track [aria-current] span { background:#16543c; border-color:#16543c; color:white; }
.next-step { background:#edf5ef; color:#153c2e; padding:10px; border-radius:6px; overflow-wrap:anywhere; }
.next-step.blocked { background:#fff4e4; color:#814017; }
.movement-counts { display:flex; flex-wrap:wrap; justify-content:space-between; gap:4px; font-weight:700; font-variant-numeric:tabular-nums; }
.movement-counts b, [role=alert] { color:#983d1b; }
.printing-movement-actions { display:flex; flex-wrap:wrap; align-items:center; gap:6px; margin-top:8px; }
.printing-movement button, .printing-movement-actions button { min-height:44px; padding:5px 12px; border:1px solid #9dc3b1; border-radius:6px; background:#fff;
  color:#205d48; font:inherit; cursor:pointer; }
.printing-movement-actions button.movement-primary { flex:1; font-size:16px; font-weight:700; background:#16543c; border-color:#16543c; color:#fff; }
.printing-movement button:disabled, .printing-movement-actions button:disabled { cursor:default; opacity:.55; }
.printing-movement-quantity { display:grid; gap:6px; margin-block:10px; }
.printing-movement-quantity input { min-height:48px; min-width:0; padding:6px 8px; font:inherit; font-size:20px; }
</style>
