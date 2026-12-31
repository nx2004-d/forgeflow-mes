<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { stageHandoffEnabled, stageHandoffEndpoint, stageHandoffTrial } from '../feature-flags'
import { formatMinute } from '../format-minute'
import { operationJournal } from '../operations'
import { useSession } from '../session'
import StageHandoffButtons from './StageHandoffButtons.vue'

const props = defineProps({
  orderId: [String,Number],
  stages: { type:Array, default:() => [] },
  stageIds: Array,
  workshopCodes: Array,
  summary: Object,
  dialogContainer: Object,
  stageActions: Boolean,
  grouped: Boolean,
  groupName: { type:String, default:'上色' },
  approvalOnly: Boolean,
  showUnavailable: Boolean
})
const emit = defineEmits(['changed'])
const session = useSession()
const endpoint = computed(() => `${stageHandoffEndpoint}/${props.orderId}`)
const journal = computed(() => operationJournal(sessionStorage, session.user?.userId,
  `${stageHandoffTrial ? 'stage-handoff-trial' : 'stage-handoff'}:${props.orderId}`))
const context = ref(null), active = ref(null), form = ref(null)
const loading = ref(false), submitting = ref(false), pending = ref(null)
const signedExpanded = ref(false)
const loadError = ref(''), actionError = ref(''), notice = ref('')
const retryablePending = computed(() => pending.value && (!props.approvalOnly || pending.value.url.endsWith('/approve-exception')))
let loadSequence = 0
let orderSequence = 0

const effectiveContext = computed(() => context.value || props.summary)
const routeStages = computed(() => effectiveContext.value?.stages || props.stages)
const actualStageIds = computed(() => new Set(routeStages.value.filter(stage => stage.stageStatus !== 'SKIPPED').map(stage => String(stage.stageId))))
const firstStage = computed(() => routeStages.value.some(stage => typeof stage.isFirstStage === 'boolean')
  ? routeStages.value.find(stage => stage.isFirstStage)
  : [...routeStages.value].sort((a,b) => a.seqNo - b.seqNo).find(stage => isActual(stage.stageId)))
const stagesById = computed(() => new Map(routeStages.value.map(stage => [String(stage.stageId), stage])))
const visibleStages = computed(() => routeStages.value.filter(stage => isActual(stage.stageId) &&
  (!props.stageIds || props.stageIds.some(id => String(id) === String(stage.stageId))) &&
  (!props.workshopCodes || props.workshopCodes.includes(stage.workshopCode))))
const activeStage = computed(() => stagesById.value.get(String(active.value?.stageId)))
const isActual = stageId => actualStageIds.value.has(String(stageId))
const isFirst = stageId => String(stageId) === String(firstStage.value?.stageId)
const hasOrder = computed(() => /^[1-9]\d*$/.test(String(props.orderId || '')))
const enabled = computed(() => stageHandoffEnabled && hasOrder.value && effectiveContext.value?.enabled === true)
const actionStages = computed(() => enabled.value
  ? visibleStages.value.filter(stage => canShow(stage, 'receive') || canShow(stage, 'makeup')) : [])
const receiveStages = computed(() => actionStages.value.filter(stage => canShow(stage, 'receive')))
const makeupStages = computed(() => actionStages.value.filter(stage => canShow(stage, 'makeup')))
const makeupTotal = computed(() => makeupStages.value.reduce((sum, stage) => sum + (actionCount(stage) || 0), 0))
const picking = computed(() => props.grouped && ['receive','makeup'].includes(active.value?.kind) && !active.value.stageId)
const firstReceipt = computed(() => props.grouped && active.value?.kind === 'receive' && !!activeStage.value && isFirst(active.value.stageId))
const firstRequest = computed(() => context.value?.firstStageRequest)
const receipts = computed(() => {
  const side = active.value?.kind === 'makeup' ? 'sourceStageId' : 'targetStageId'
  return (context.value?.exceptionReceipts || []).filter(receipt => String(receipt[side]) === String(active.value?.stageId))
})
const deliveries = computed(() => {
  if (props.approvalOnly) return []
  const rows = [...(context.value?.signedDeliveries || []),
    ...(context.value?.historicalPrintingStarts || []).map(row => ({ ...row, historicalStart:true }))]
  if (!props.stageIds && !props.workshopCodes) return rows
  const scope = new Set(visibleStages.value.map(stage => String(stage.stageId)))
  return rows.filter(row => scope.has(String(row.sourceStageId)) || scope.has(String(row.targetStageId)))
})
const corrections = computed(() => context.value?.corrections || [])
const activeCorrection = computed(() => corrections.value.find(item => String(item.correctionId) === String(active.value?.correctionId)))
const correctionSides = computed(() => [
  { key:'UPSTREAM', label:'上游', allowed:activeCorrection.value?.canConfirmUpstream },
  { key:'DOWNSTREAM', label:'下游', allowed:activeCorrection.value?.canConfirmDownstream }
].filter(side => side.allowed))
const actionTitle = { receive:'异常收货', makeup:'补报审批', requestCorrection:'申请更正', confirmCorrection:'更正确认' }
const statusText = { PENDING:'待确认', APPROVED:'已通过', REJECTED:'未通过', APPLIED:'已生效', VOIDED:'已转出' }
const numberActions = new Set(['exception-receive','request-correction'])
const unitLabel = record => record?.unit === 'SET' ? '套' : '件'

const title = computed(() => actionTitle[active.value?.kind] || '')
const lockReason = computed(() => {
  if (submitting.value) return '正在保存交接记录，请等待结果，勿重复提交。'
  if (!pending.value) return ''
  return retryablePending.value ? '上次交接操作结果待确认，请先点“重试原提交”。'
    : '上次交接操作结果待确认，请回原工序工作台重试原提交。'
})
const submitReason = computed(() => {
  const item = form.value
  if (!item || lockReason.value) return lockReason.value
  if (props.approvalOnly && item.action !== 'approve-exception') return '这里仅可审批补报，请回原工序工作台办理。'
  if (item.minimumSourceQuantity) {
    const sent = Number(item.sourceQuantity)
    if (item.sourceQuantity === '' || item.sourceQuantity == null || !Number.isSafeInteger(sent) || sent < 0 || sent > 2147483647)
      return '请按凭证填写实际送出件数，至少 ' + item.minimumSourceQuantity + ' 件，须为整数。'
    if (sent < item.minimumSourceQuantity)
      return '送出少了 ' + (item.minimumSourceQuantity - sent) + ' 件，请先和收货人核对各批数量。'
  }
  if (item.action === 'request-first-stage') return item.reason.trim() ? '' : '请填写漏报开工的原因，再提交首道补报。'
  if (!numberActions.has(item.action)) return ''
  const quantity = Number(item.quantity)
  const correction = item.action === 'request-correction'
  const missing = []
  if (!Number.isSafeInteger(quantity) || quantity <= 0) missing.push((correction ? '更正后数量' : '实收件数') + '（正整数）')
  if (!item.reference.trim()) missing.push(correction ? '更正后批次或凭证' : '凭证或包件标识')
  if (!item.reason.trim()) missing.push('原因')
  if (missing.length) return '请填写' + missing.join('、') + '。'
  if (!correction) return ''
  const original = active.value.delivery
  const serial = item.targetSerialNo.trim()
  if (serial && !/^[1-9]\d{0,18}$/.test(serial)) return '请填写首位非 0 的完整流水号，或清空该选填项。'
  if (quantity === Number(original.quantity) && item.reference.trim() === (original.reference || '') && !serial)
    return original.nativeType ? '更正内容与原记录相同，请修改数量或凭证。' : '更正内容与原记录相同，请修改数量、凭证或目标流水号。'
  return ''
})

function stageName(stageId) {
  return stagesById.value.get(String(stageId))?.workshopName
    || props.stages.find(stage => String(stage.stageId) === String(stageId))?.workshopNameSnapshot || '—'
}

function status(record) { return statusText[record.status] || '待核对' }

function actionCount(stage) {
  const count = Number(stage?.makeupPendingCount)
  return Number.isSafeInteger(count) && count > 0 ? count : null
}

function canShow(stage, kind) {
  if (!stage || !isActual(stage.stageId)) return false
  if (kind === 'receive') {
    if (props.approvalOnly) return false
    if (isFirst(stage.stageId)) return props.grouped && (stage.canRequestFirstStage || stage.canViewMakeup)
    return stage.canViewExceptionReceive ?? stage.canExceptionReceive ?? stageHandoffTrial
  }
  return stage.canViewMakeup ?? Boolean(stage.canRequestFirstStage || actionCount(stage) || stageHandoffTrial)
}

async function open(kind, stageId) {
  if (props.approvalOnly && kind !== 'makeup') return
  active.value = { kind, stageId }
  form.value = null
  actionError.value = ''
  notice.value = ''
  const target = active.value
  if (!context.value) await load()
  if (active.value !== target || !context.value?.enabled) return
  if (firstReceipt.value && activeStage.value.canRequestFirstStage) {
    begin('request-first-stage', { stageId, attemptNo:activeStage.value.attemptNo })
  } else if (kind === 'receive' && activeStage.value?.canExceptionReceive) {
    begin('exception-receive', { stageId, attemptNo:activeStage.value.attemptNo })
  }
}

function revealSigned() {
  signedExpanded.value = true
  if (!context.value && !loading.value) void load()
}

function openCorrection(delivery, correction = null) {
  if (props.approvalOnly) return
  active.value = { kind:correction ? 'confirmCorrection' : 'requestCorrection', delivery, correctionId:correction?.correctionId }
  actionError.value = ''
  notice.value = ''
  form.value = null
  if (!correction) begin('request-correction', { deliveryId:delivery.deliveryId }, delivery.quantity, delivery.reference || '')
}

function begin(action, identity, quantity = '', reference = '') {
  if (pending.value || submitting.value || (props.approvalOnly && action !== 'approve-exception')) return
  form.value = { action, identity, quantity, reference, targetSerialNo:'', sourceQuantity:'', minimumSourceQuantity:null, reason:'' }
  actionError.value = ''
}

function reviewReceipt(receipt, accepted) {
  begin('approve-exception', { stageId:active.value.stageId, receiptId:receipt.receiptId, accepted })
  if (form.value && accepted && receipt.requiresPrintingSourceQuantity === true)
    form.value.minimumSourceQuantity = Number(receipt.minimumSourceQuantity ?? receipt.quantity)
}

function close() {
  if (submitting.value) return
  active.value = null
  form.value = null
  actionError.value = ''
}

async function load() {
  if (!stageHandoffEnabled || !hasOrder.value) return
  const sequence = ++loadSequence
  const orderId = props.orderId
  loading.value = true
  loadError.value = ''
  try {
    const { data } = await api(endpoint.value)
    if (String(data?.orderId) !== String(orderId) || !Array.isArray(data.stages)) {
      throw new Error('无法识别本订单的交接记录。')
    }
    if (sequence === loadSequence) context.value = data
  } catch (error) {
    if (sequence !== loadSequence) return
    if (error.code === 403) context.value = { enabled:false }
    else loadError.value = error.message
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

async function sendPending() {
  if (submitting.value || !retryablePending.value) return
  const currentJournal = journal.value, sequence = orderSequence, orderId = props.orderId
  submitting.value = true
  actionError.value = ''
  notice.value = ''
  try {
    const { data } = await currentJournal.send(api, result => {
      if (String(result.data?.orderId) !== String(orderId) || !Array.isArray(result.data.stages)) {
        throw new Error('操作结果尚未确认，请重试原提交。')
      }
    })
    if (sequence !== orderSequence) return
    loadSequence++
    loading.value = false
    context.value = data
    form.value = null
    notice.value = '操作已保存。'
    emit('changed')
  } catch (error) {
    if (sequence !== orderSequence) return
    actionError.value = error.message
    if (error.code === 409) {
      form.value = null
      await load()
    }
  } finally {
    if (sequence === orderSequence) {
      pending.value = currentJournal.read()
      submitting.value = false
    }
  }
}

function submit() {
  if (!form.value || submitReason.value) return
  const values = form.value
  const body = { ...values.identity }
  if (numberActions.has(values.action)) body.quantity = Number(values.quantity)
  if (values.minimumSourceQuantity) body.sourceQuantity = Number(values.sourceQuantity)
  if (values.reason.trim()) body.reason = values.reason.trim()
  if (values.reference.trim()) body.reference = values.reference.trim()
  if (values.targetSerialNo.trim()) body.targetSerialNo = values.targetSerialNo.trim()
  try {
    pending.value = journal.value.prepare(`${endpoint.value}/actions/${values.action}`, body)
    void sendPending()
  } catch {
    actionError.value = '无法保留本次操作，请检查浏览器存储后重试。'
  }
}

function refresh() { if (stageHandoffEnabled && !loading.value && !submitting.value) void load() }
defineExpose({ refresh, editing:computed(() => Boolean(active.value || submitting.value)) })
watch(() => props.orderId, () => {
  orderSequence++; loadSequence++
  context.value = active.value = form.value = null
  loading.value = submitting.value = signedExpanded.value = false
  loadError.value = actionError.value = notice.value = ''
  pending.value = stageHandoffEnabled && hasOrder.value ? journal.value.read() : null
  if (!props.summary || pending.value) refresh()
}, { immediate:true })
onBeforeUnmount(() => { orderSequence++; loadSequence++ })
</script>

<template>
  <p v-if="enabled && stageHandoffTrial && showUnavailable" class="handoff-trial-tag">工序交接试用</p>
  <slot :enabled="enabled" :is-actual="isActual" :is-first="isFirst" :can-show="canShow" :action-count="actionCount"
    :stages-by-id="stagesById" :visible-stages="visibleStages" :open="open" :reveal-signed="revealSigned" />
  <div v-if="stageActions && grouped && actionStages.length" class="handoff-grouped">
    <StageHandoffButtons :stage-name="groupName" :can-receive="receiveStages.length > 0"
      :can-makeup="makeupStages.length > 0" :count="makeupTotal" :disabled="submitting"
      @receive="open('receive')" @makeup="open('makeup')" />
  </div>
  <template v-else-if="stageActions">
    <div v-for="stage in actionStages" :key="stage.stageId" class="handoff-stage-actions">
      <strong>{{ stage.workshopName }}</strong>
      <StageHandoffButtons :stage-name="stage.workshopName" :can-receive="canShow(stage, 'receive')"
        :can-makeup="canShow(stage, 'makeup')" :count="actionCount(stage)"
        @receive="open('receive', stage.stageId)" @makeup="open('makeup', stage.stageId)" />
    </div>
    <p v-if="enabled && !actionStages.length && showUnavailable" class="handoff-status action-reason" role="status">本工单暂无可用的工序交接操作。请核对工单当前工序和本人的部门权限。</p>
  </template>
  <p v-if="showUnavailable && context && !enabled && !loadError" class="handoff-status" role="status">本单暂无可查看的交接记录。</p>
  <div v-if="loadError" class="handoff-status" role="alert">
    {{ loadError }} <button type="button" :disabled="loading" @click="load">重试读取交接记录</button>
    <small v-if="loading" class="action-reason">正在重新读取交接记录，请稍候。</small>
  </div>
  <div v-if="pending" class="handoff-status" role="status">
    <small class="action-reason">{{ lockReason }}</small>
    <button v-if="retryablePending" type="button" :disabled="submitting" @click="sendPending">重试原提交</button>
  </div>
  <p v-if="notice" class="handoff-status" role="status">{{ notice }}</p>
  <p v-if="actionError && !active" class="handoff-status handoff-error" role="alert">{{ actionError }}</p>

  <section v-if="enabled && deliveries.length" class="handoff-records" aria-label="已签收交接记录">
    <h3>已签收交接记录</h3>
    <article v-for="delivery in deliveries" :key="delivery.deliveryId" class="handoff-record">
      <div class="handoff-record-head">
        <strong>{{ stageName(delivery.sourceStageId) }} → {{ stageName(delivery.targetStageId) }}{{ delivery.status === 'VOIDED' ? ' · 已转出' : '' }}</strong>
        <button v-if="delivery.canRequestCorrection" type="button" :disabled="submitting || !!pending"
          @click="openCorrection(delivery)">更正</button>
      </div>
      <small v-if="delivery.canRequestCorrection && lockReason" class="action-reason">{{ lockReason }}</small>
      <p v-if="delivery.historicalStart">历史开工记录 · 原登记 {{ delivery.quantity }} 件，不计入实际回厂 · {{ formatMinute(delivery.signedAt) }}</p>
      <p v-else>实收 {{ delivery.quantity }} {{ unitLabel(delivery) }} · {{ formatMinute(delivery.signedAt) }}</p>
      <p v-if="delivery.reference">凭证 {{ delivery.reference }}</p>
      <div v-for="correction in corrections.filter(item => String(item.deliveryId) === String(delivery.deliveryId))"
        :key="correction.correctionId" class="handoff-correction">
        <p>更正至 {{ correction.quantity }} {{ unitLabel(delivery) }} · {{ status(correction) }}</p>
        <p v-if="correction.oldReference !== correction.newReference">批次或凭证 {{ correction.oldReference }} → {{ correction.newReference }}</p>
        <p>{{ correction.reason }}</p>
        <button type="button" @click="openCorrection(delivery,correction)">{{ correction.canConfirm ? '更正确认' : '查看更正' }}</button>
      </div>
    </article>
  </section>
  <p v-else-if="enabled && signedExpanded && context" class="handoff-status" role="status">当前没有本工序的已签收交接记录。</p>

  <el-dialog v-if="active" :model-value="true" :title="title" width="min(94vw, 530px)"
    :append-to="dialogContainer || 'body'" :append-to-body="!dialogContainer"
    :close-on-click-modal="false" :close-on-press-escape="!submitting" :show-close="!submitting"
    @update:model-value="value => { if (!value) close() }">
    <div class="handoff-dialog">
      <p v-if="loading" class="action-reason" role="status">正在读取本工序交接记录，请稍候。</p>
      <p v-if="loadError" class="handoff-error" role="alert">{{ loadError }} <button type="button" @click="load">重试读取</button></p>
      <div v-if="picking" class="handoff-picker">
        <p>{{ active.kind === 'receive' ? '哪道工序收货有问题？' : '要查看哪道工序的补报？' }}</p>
        <button v-for="stage in active.kind === 'receive' ? receiveStages : makeupStages" :key="stage.stageId"
          type="button" :disabled="loading || submitting" @click="open(active.kind, stage.stageId)">
          {{ stage.workshopName }}
          <small v-if="active.kind === 'makeup' && actionCount(stage)">{{ actionCount(stage) }} 条待审批</small>
          <span aria-hidden="true">›</span>
        </button>
      </div>
      <div v-if="active.stageId" class="handoff-record-head">
        <strong>{{ stageName(active.stageId) }}</strong>
        <button v-if="grouped" type="button" :disabled="submitting || !!pending" @click="open(active.kind)">重选工序</button>
      </div>
      <small v-if="grouped && active.stageId && lockReason" class="action-reason">{{ lockReason }}</small>
      <template v-if="firstReceipt || (active.kind === 'makeup' && active.stageId && isFirst(active.stageId))">
        <p v-if="firstReceipt && activeStage.canRequestFirstStage">这是第一道工序。漏报开工请填写原因，实收件数不变，审批后才能交出。</p>
        <p v-else-if="firstReceipt && !firstRequest" class="action-reason">{{ activeStage.stageStatus === 'DONE' ? '这道工序已完成，不能重复收货。需要更正时请核对原签收记录。' : '这是第一道工序，没有上道交货，当前不能发起补报。请核对工单进度和首道工序权限。' }}</p>
        <article v-if="firstRequest" class="handoff-record">
          <strong>首道工序补报 · {{ status(firstRequest) }}</strong>
          <p>{{ firstRequest.reason }}</p>
          <p v-if="firstRequest.reference">凭证 {{ firstRequest.reference }}</p>
          <div v-if="active.kind === 'makeup' && !approvalOnly && firstRequest.canApprove" class="handoff-dialog-actions">
            <button type="button" :disabled="submitting || !!pending" @click="begin('approve-first-stage',{ stageId:active.stageId, requestId:firstRequest.requestId, accepted:true })">通过</button>
            <button type="button" :disabled="submitting || !!pending" @click="begin('approve-first-stage',{ stageId:active.stageId, requestId:firstRequest.requestId, accepted:false })">不通过</button>
            <small v-if="lockReason" class="action-reason action-reason--row">{{ lockReason }}</small>
          </div>
        </article>
        <button v-if="!approvalOnly && activeStage?.canRequestFirstStage && !form" type="button" :disabled="submitting || !!pending"
          @click="begin('request-first-stage',{ stageId:active.stageId, attemptNo:activeStage.attemptNo })">发起补报</button>
        <small v-if="!approvalOnly && activeStage?.canRequestFirstStage && lockReason" class="action-reason">{{ lockReason }}</small>
      </template>

      <template v-if="!picking && !firstReceipt && (active.kind === 'receive' || active.kind === 'makeup')">
        <article v-for="receipt in receipts" :key="receipt.receiptId" class="handoff-record">
          <strong>异常收货 · 实收 {{ receipt.quantity }} 件 · {{ status(receipt) }}</strong>
          <p v-if="active.kind === 'makeup'">下游 {{ stageName(receipt.targetStageId) }}</p>
          <p>{{ receipt.reason }}</p>
          <p v-if="receipt.reference">凭证 {{ receipt.reference }}</p>
          <div v-if="active.kind === 'makeup' && receipt.canApprove" class="handoff-dialog-actions">
            <button type="button" :disabled="submitting || !!pending" @click="reviewReceipt(receipt,true)">通过</button>
            <button type="button" :disabled="submitting || !!pending" @click="reviewReceipt(receipt,false)">不通过</button>
            <small v-if="lockReason" class="action-reason action-reason--row">{{ lockReason }}</small>
          </div>
        </article>
        <p v-if="!receipts.length && !form && (active.kind === 'receive' || !isFirst(active.stageId) || !firstRequest && !activeStage?.canRequestFirstStage)">
          {{ active.kind === 'receive' ? '当前没有异常收货记录。' : '当前没有补报记录。' }}
        </p>
        <button v-if="active.kind === 'receive' && activeStage?.canExceptionReceive && !form" type="button"
          :disabled="submitting || !!pending" @click="begin('exception-receive',{ stageId:active.stageId, attemptNo:activeStage.attemptNo })">登记异常收货</button>
        <p v-else-if="active.kind === 'receive' && !activeStage?.canExceptionReceive && !loading" class="action-reason">
          当前不可登记异常收货。{{ activeStage?.stageStatus === 'DONE' ? '本工序已完成，请核对原签收记录，数量有误时申请更正。'
            : activeStage?.exceptionPendingCount ? '已有待审批的异常收货，请上道工序负责人查看“补报审批”。'
              : '请核对上道工序进度和已签收数量，再请主管确认收货权限。' }}
        </p>
      </template>

      <template v-else-if="active.delivery">
        <p><strong>{{ stageName(active.delivery.sourceStageId) }} → {{ stageName(active.delivery.targetStageId) }}</strong></p>
        <p v-if="active.delivery.historicalStart">历史开工记录 · 原登记 {{ active.delivery.quantity }} 件，不计入实际回厂</p>
        <p v-else>原签收 {{ active.delivery.quantity }} {{ unitLabel(active.delivery) }} · {{ formatMinute(active.delivery.signedAt) }}</p>
        <template v-if="activeCorrection">
          <p>申请更正至 {{ activeCorrection.quantity }} {{ unitLabel(active.delivery) }} · {{ status(activeCorrection) }}</p>
          <p v-if="activeCorrection.oldReference !== activeCorrection.newReference">批次或凭证 {{ activeCorrection.oldReference }} → {{ activeCorrection.newReference }}</p>
          <p v-if="activeCorrection.targetSerialNo">目标流水号 {{ activeCorrection.targetSerialNo }}</p>
          <p v-else-if="String(activeCorrection.targetWorkorderId || orderId) !== String(orderId)">目标工单 {{ activeCorrection.targetWorkorderId }}</p>
          <p>{{ activeCorrection.reason }}</p>
          <p>上游 {{ activeCorrection.upstreamConfirmed ? '已确认' : '待确认' }} · 下游 {{ activeCorrection.downstreamConfirmed ? '已确认' : '待确认' }}</p>
          <template v-if="!form">
            <div v-for="side in correctionSides" :key="side.key" class="handoff-dialog-actions" role="group" :aria-label="side.label + '确认'">
              <button type="button" :disabled="submitting || !!pending" @click="begin('confirm-correction',{ correctionId:activeCorrection.correctionId, side:side.key, accepted:true })">{{ side.label }}同意更正</button>
              <button type="button" :disabled="submitting || !!pending" @click="begin('confirm-correction',{ correctionId:activeCorrection.correctionId, side:side.key, accepted:false })">{{ side.label }}不同意</button>
              <small v-if="lockReason" class="action-reason action-reason--row">{{ lockReason }}</small>
            </div>
          </template>
        </template>
      </template>

      <form v-if="form && !pending" class="handoff-form" @submit.prevent="submit">
        <label v-if="numberActions.has(form.action)">
          {{ form.action === 'request-correction' ? '更正后数量（' + unitLabel(active.delivery) + '）' : '实收件数' }}
          <input v-model="form.quantity" type="number" min="1" step="1" inputmode="numeric" required>
        </label>
        <p v-else-if="form.action !== 'request-first-stage'">{{ form.identity.accepted ? '确认同意' : '确认不同意' }}</p>
        <label v-if="form.minimumSourceQuantity">实际送出件数
          <input v-model="form.sourceQuantity" type="number" :min="form.minimumSourceQuantity" max="2147483647" step="1" inputmode="numeric" required>
        </label>
        <p v-if="form.minimumSourceQuantity" role="status">
          已回厂和待确认共 {{ form.minimumSourceQuantity }} 件，请按凭证填写本轮送出总数。
        </p>
        <label v-if="numberActions.has(form.action)">
          {{ form.action === 'request-correction' ? '更正后批次或凭证' : '凭证或包件标识' }}
          <input v-model="form.reference" maxlength="120" required>
        </label>
        <label v-if="form.action === 'request-correction' && !active.delivery.nativeType">更正到流水号（选填）
          <input v-model="form.targetSerialNo" inputmode="numeric" pattern="[1-9][0-9]*" maxlength="19">
        </label>
        <label>{{ numberActions.has(form.action) || form.action === 'request-first-stage' ? '原因' : '原因（选填）' }}
          <textarea v-model="form.reason" maxlength="500" rows="2" :required="numberActions.has(form.action) || form.action === 'request-first-stage'"></textarea>
        </label>
        <small v-if="submitReason" class="action-reason" role="status">{{ submitReason }}</small>
        <div class="handoff-dialog-actions">
          <button type="submit" class="handoff-primary" :disabled="!!submitReason">{{ form.action==='exception-receive' ? '保存异常收货' : firstReceipt ? '提交首道补报' : '确认提交' }}</button>
          <button type="button" :disabled="submitting" @click="form = null">取消填写</button>
        </div>
      </form>
      <p v-if="pending" role="status"><small class="action-reason">{{ lockReason }}</small><button v-if="retryablePending" type="button" :disabled="submitting" @click="sendPending">重试原提交</button></p>
      <p v-if="notice" role="status">{{ notice }}</p>
      <p v-if="actionError" class="handoff-error" role="alert">{{ actionError }}</p>
    </div>
  </el-dialog>
</template>

<style scoped>
.handoff-grouped { margin-top:10px; }
.handoff-grouped :deep(.stage-handoff-buttons) { gap:10px; }
.handoff-grouped :deep(button) { flex:1; max-width:180px; min-height:44px; font-size:15px; }
.handoff-picker { display:grid; gap:10px; }
.handoff-dialog .handoff-picker button { display:flex; align-items:center; gap:8px; padding:10px 14px; min-height:50px; font-size:16px; font-weight:600; }
.handoff-picker span { margin-left:auto; font-size:21px; }
.handoff-picker small { font-size:13px; color:#985406; }
.handoff-records { display:grid; gap:8px; margin-top:14px; }
.handoff-stage-actions { display:flex; flex-wrap:wrap; align-items:center; gap:5px 8px; margin-top:8px; }
.handoff-trial-tag { display:table; margin:0 0 8px; padding:3px 7px; border-radius:5px; background:#e9f5ee; color:#176044; font-size:12px; font-weight:650; }
.handoff-records h3 { margin:0; color:#243e35; font-size:15px; }
.handoff-record { display:grid; gap:5px; border:1px solid #dfe8e3; border-radius:8px; padding:9px; background:#fafcfb; }
.handoff-record-head { display:flex; justify-content:space-between; align-items:center; gap:8px; }
.handoff-record p, .handoff-dialog p, .handoff-status { margin:0; overflow-wrap:anywhere; }
.handoff-correction { display:grid; justify-items:start; gap:5px; border-top:1px solid #dfe8e3; padding-top:6px; }
.handoff-status { margin-top:8px; color:#476057; font-size:13px; }
.handoff-error { color:#9b302a; }
.handoff-dialog { display:grid; gap:10px; }
.handoff-dialog-actions { display:flex; gap:6px; flex-wrap:wrap; }
.handoff-form { display:grid; gap:8px; }
.handoff-form label { display:grid; gap:4px; color:#213c32; font-weight:600; }
.handoff-form input, .handoff-form textarea { width:100%; min-height:42px; padding:6px 8px; border:1px solid #c7d7cc; border-radius:6px; font:inherit; }
:is(.handoff-record, .handoff-dialog, .handoff-status) button { min-height:40px; padding:4px 9px; border:1px solid #9dc3b1; border-radius:6px;
  background:#fff; color:#205d48; font:inherit; cursor:pointer; }
:is(.handoff-record, .handoff-dialog, .handoff-status) button:disabled { opacity:.55; cursor:default; }
.handoff-dialog button.handoff-primary { background:#165f4b; border-color:#165f4b; color:#fff; }
</style>
