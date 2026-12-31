<script setup>
import { computed, ref, watch } from 'vue'
import { api } from '../api'
import { operationJournal } from '../operations'
import { useSession } from '../session'

const props = defineProps({ order:{type:Object, required:true} })
const emit = defineEmits(['received'])
const session = useSession()
const journal = computed(() => operationJournal(sessionStorage, session.user?.userId,
  'mould-receipt:' + props.order.workorderId + ':' + props.order.attemptNo))
const receivedSets = ref(''), appearancePassed = ref(true), reason = ref('')
const pending = ref(null), busy = ref(false), error = ref('')
const receipt = computed(() => props.order.mouldReceipt)

watch(journal, value => {
  pending.value = value.read()
  receivedSets.value = pending.value?.body.receivedSets ?? props.order.mouldCount ?? 1
  appearancePassed.value = pending.value?.body.appearancePassed ?? true
  reason.value = pending.value?.body.reason ?? ''
  error.value = ''
}, { immediate:true })

async function submit() {
  if (busy.value || (!pending.value && !props.order.canReceiveMould)) return
  const currentJournal = journal.value
  error.value = ''
  try {
    if (!pending.value) {
      const sets = String(receivedSets.value).trim()
      if (!/^[1-9][0-9]*$/.test(sets) || Number(sets) > 2147483647) {
        error.value = '请输入实收模具套数，须为正整数。'
        return
      }
      const description = reason.value.trim()
      if (!appearancePassed.value && !description) {
        error.value = '请填写退回刻模的原因。'
        return
      }
      pending.value = currentJournal.prepare('/mes/stamping/orders/' + props.order.workorderId + '/mould-receipt', {
        attemptNo:props.order.attemptNo, receivedSets:Number(sets), appearancePassed:appearancePassed.value,
        reason:appearancePassed.value ? '' : description
      })
    }
    busy.value = true
    const { data } = await currentJournal.send(api)
    emit('received', data)
  } catch (failure) {
    if (journal.value === currentJournal) error.value = failure.message
  } finally {
    if (journal.value === currentJournal) pending.value = currentJournal.read()
    busy.value = false
  }
}
</script>

<template>
  <section v-if="receipt || order.mouldReceiptLegacy || order.canReceiveMould || pending"
    class="mould-receipt" aria-label="模具移交">
    <h2>模具移交</h2>
    <div v-if="receipt" class="mould-receipt-summary">
      <strong>实收 {{ receipt.receivedSets }} 套</strong>
      <span>{{ receipt.appearancePassed ? '外观合格' : '外观不合格' }}</span>
      <span v-if="receipt.receivedAt">{{ receipt.receivedAt }}</span>
      <p v-if="receipt.reason">{{ receipt.reason }}</p>
    </div>
    <p v-else-if="order.mouldReceiptLegacy">本轮已登记件数品检，可查看或继续原品检记录。</p>
    <form v-if="order.canReceiveMould || pending" class="mould-receipt-form" @submit.prevent="submit">
      <div class="mould-receipt-fields">
        <label>实收模具套数
          <input v-model="receivedSets" type="text" inputmode="numeric" maxlength="10"
            :disabled="busy || Boolean(pending)" />
        </label>
        <label>模具外观
          <select v-model="appearancePassed" :disabled="busy || Boolean(pending)">
            <option :value="true">合格</option>
            <option :value="false">不合格</option>
          </select>
        </label>
      </div>
      <label v-if="!appearancePassed">退回原因
        <textarea v-model="reason" rows="2" maxlength="500" :disabled="busy || Boolean(pending)" />
      </label>
      <button type="submit" :disabled="busy">
        {{ pending ? '重试原接收操作' : appearancePassed ? '确认模具接收' : '退回刻模' }}
      </button>
      <small v-if="busy || pending" class="action-reason" role="status">
        {{ busy ? '正在提交模具交接，请稍候。' : '接收结果待确认，暂不能修改，请重试原接收操作。' }}
      </small>
    </form>
    <p v-if="error" class="mould-receipt-error" role="alert">{{ error }}</p>
  </section>
</template>

<style scoped>
.mould-receipt { display:grid; gap:8px; padding:12px; border:1px solid #d8e6dd; border-radius:8px; background:#f8fbf9; }
.mould-receipt h2, .mould-receipt p { margin:0; }
.mould-receipt h2 { font-size:16px; }
.mould-receipt-summary { display:flex; align-items:baseline; flex-wrap:wrap; gap:6px 12px; }
.mould-receipt-summary p { flex-basis:100%; overflow-wrap:anywhere; }
.mould-receipt-form, .mould-receipt label { display:grid; gap:8px; }
.mould-receipt-fields { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; }
.mould-receipt input, .mould-receipt select, .mould-receipt textarea, .mould-receipt button {
  min-width:0; min-height:42px; border:1px solid #b7c8bb; border-radius:6px; padding:6px 8px;
  color:inherit; background:#fff; font:inherit; box-sizing:border-box;
}
.mould-receipt button { justify-self:start; padding-inline:14px; color:#fff; background:#1b5f4d; border-color:#1b5f4d; }
.mould-receipt button:disabled { opacity:.65; }
.mould-receipt-error { color:#8c3529; }
</style>
