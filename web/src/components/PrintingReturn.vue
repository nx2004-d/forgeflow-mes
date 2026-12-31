<script setup>
import { computed, ref, watch } from 'vue'
import { useSession } from '../session'
import { smartDraft } from '../smart-draft'
import { reviewBatch } from '../smart-review'

const props = defineProps({ data:Object, busy:Boolean })
const emit = defineEmits(['submit'])
const session = useSession()
const source = computed(() => props.data.printingReview)
const stage = computed(() => props.data.order.currentStage)
const remaining = computed(() => props.data.printingMovementRemaining)
const quantity = ref(''), note = ref(''), changed = ref(false), reviewing = ref(false)
const batch = computed(() => [source.value.batchCode, source.value.assignmentId && '派单 #' + source.value.assignmentId, source.value.assignmentBatch, '去印刷工序 #' + source.value.dispatchStage +
  ' · 第 ' + source.value.dispatchAttempt + ' 轮', '回厂第 ' + stage.value.attemptNo + ' 轮'].filter(Boolean).join(' · '))
const detail = computed(() => [source.value.designNo, source.value.positionName, source.value.colors?.join('、'), source.value.craft, source.value.instructions].filter(Boolean).join(' · '))
const invalid = computed(() => {
  if (!source.value.version || !Number.isSafeInteger(remaining.value) || remaining.value < 0) return '本轮实送记录待核对，请刷新。'
  if (changed.value) return '图稿、工序或应收数量已变化。请重新清点，核对后再提交。'
  if (!remaining.value) return ''
  if (!/^\d+$/.test(String(quantity.value)) || Number(quantity.value) < 1) return '请填写本批实收的整件数。'
  if (Number(quantity.value) > remaining.value) return '多填了 ' + (quantity.value - remaining.value) + ' 件，请核对本批实物。'
  return ''
})
let draft
watch(() => source.value.version, version => {
  draft = smartDraft(session.user.userId, ['print', props.data.order.workorderId, stage.value.stageId, stage.value.attemptNo].join(':'), version)
  const prior = draft.read()
  changed.value = !!prior?.changed
  quantity.value = prior?.fields.quantity ?? remaining.value
  note.value = prior ? '已恢复本批草稿，请重新核对。' : ''
}, { immediate:true })
function save() {
  if (!changed.value && !draft.save({quantity:quantity.value})) note.value = '浏览器无法保留草稿，请勿刷新。'
}
async function submit() {
  if (invalid.value || props.busy || reviewing.value) return
  const {order, printingReview:review} = props.data
  const actual = remaining.value ? Number(quantity.value) : 0, left = remaining.value - actual
  const warnings = []
  if (left > 0) warnings.push('少收 ' + left + ' 件，本次仅登记实收，余量继续待回厂。')
  if (review.multipleOriginals) warnings.push('有多份原稿，请返回订单核实版本。')
  if (props.data.partialBatchPrinting || stage.value.attemptNo > 1) warnings.push('返工批次，仅更新本轮记录。')
  reviewing.value = true
  const confirmed = await reviewBatch({
    stage:'印刷回厂', warnings,
    rows:[{ serialNo:review.serialNo || order.serialNo, batch:batch.value, expected:remaining.value,
      actual:remaining.value ? actual : undefined, detail:detail.value + (left ? '' : ' · 回齐后按原质检和放行规则流转'),
      imageUrl:review.artworkId ? (session.can('mes:order:artwork:read')
        ? '/mes/orders/' + review.artworkOrderId + '/artworks/' + review.artworkId + '/content'
        : '/mes/printing/orders/' + order.workorderId + '/artwork') : '' }],
    action:remaining.value ? '确认提交本批 ' + actual + ' 件' : '确认本批已回齐并放行'
  })
  reviewing.value = false
  if (!confirmed || props.busy || source.value.version !== review.version || invalid.value) return
  const fields = { expectedVersion:order.version, reviewVersion:review.version }
  if (remaining.value) fields.handoffQuantity = actual
  emit('submit', fields, draft.clear)
}
</script>

<template>
  <section class="print-return" aria-label="本批印刷实收">
    <strong>{{ batch }}</strong>
    <p v-if="detail">{{ detail }}</p>
    <p><template v-if="remaining">按本轮未回量预填，清点后可修改。</template>实送 {{ data.printingMovementSent }} − 已回 {{ data.printingMovementReturned }} ＝ 应收 {{ remaining }} 件</p>
    <label v-if="remaining">本次实收（件）<input v-model="quantity" type="number" inputmode="numeric"
      min="1" :max="remaining" :disabled="busy || reviewing" @input="save" @keydown.enter.prevent></label>
    <small v-if="note">{{ note }}</small>
    <small v-if="invalid || busy" class="action-reason" role="alert">{{ invalid || '正在核对工单，请稍候。' }}</small>
    <button v-if="changed" type="button" :disabled="busy" @click="changed=false; save()">已重新核对本批</button>
    <button v-else type="button" class="send" :disabled="busy || reviewing || !!invalid" @click="submit">
      {{ remaining ? '登记实际回厂' : '确认回厂放行' }}
    </button>
  </section>
</template>

<style scoped>
.print-return { display:grid; gap:6px; border:1px solid #bedbcd; background:#f4faf7; padding:12px; border-radius:10px; margin:10px 0; color:#194837; overflow-wrap:anywhere; }
p { margin:0; font-size:14px; }
label { display:flex; align-items:center; gap:10px; }
input { min-width:0; width:90px; flex:1; border:1px solid #9db9ab; border-radius:6px; padding:6px 10px; min-height:44px; font-size:20px; }
.print-return button { min-height:46px; background:#146246; border:none; color:white; border-radius:7px; font:inherit; font-weight:700; }
button:disabled { opacity:.55; }
</style>
