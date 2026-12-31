<script setup>
import { computed, nextTick, ref } from 'vue'
import { api } from '../api'
import { operationJournal } from '../operations'
import { useSession } from '../session'
import ShippingPhoto from './ShippingPhoto.vue'

const props = defineProps({ order:{type:Object,required:true}, wait:String })
const emit = defineEmits(['saved','busy'])
const journal = operationJournal(sessionStorage, useSession().user.userId, 'packaging-box:'+props.order.workorderId+':'+props.order.attemptNo)
const path = '/mes/packaging-qc/orders/' + props.order.workorderId
const pending = ref(journal.read()), photoId = ref(), error = ref(''), saving = ref(false)
const label = ref(null)
const problem = computed(() => saving.value ? '正在登记，请勿重复操作。' : props.wait ? props.wait
  : pending.value ? '' : !Number.isSafeInteger(props.order.version) ? '请重新查询订单，核对最新版本。'
    : props.order.canAddFinalPhoto ? photoId.value ? '' : props.order.lotBased ? '请包装员上传本单最终成品照片。' : '请包装员补传本单最终成品照片。'
      : props.order.canBox ? '' : props.order.boxBlockedReason || '请由包装品检人员核对终检放行记录。')
const action = computed(() => props.order.canAddFinalPhoto ? 'final-photo' : 'boxes')
async function save() {
  if (problem.value || saving.value) return
  error.value = ''
  saving.value = true
  emit('busy',true)
  try {
    const current = props.order
    if (!pending.value) journal.prepare(path+'/'+action.value, {
      attemptNo:current.attemptNo, version:current.version,
      ...(action.value === 'final-photo' ? {photoId:photoId.value} : {})
    })
    const record = journal.read()
    if (!['boxes','final-photo'].some(part => record?.url === path+'/'+part) || record.method)
      throw new Error('待确认记录与工单不符，请联系主管核对。')
    const {data} = await journal.send((url, options) => {
      if (url.endsWith('/final-photo')) {
        const { attemptNo, version, photoId } = options.body
        return api(url, {method:'POST', body:{ attemptNo, version, photoId }})
      }
      return api(url,options)
    }, response => {
      if (String(response?.data?.workorderId) !== String(current.workorderId)) throw new Error('结果未确认，请重试原操作。')
    })
    emit('saved', data, record.url.endsWith('/boxes') ? '已装箱，请核对箱号和件数。' : props.order.lotBased ? '最终成品照片已提交。' : '成品照片已补登。')
    photoId.value = null
  } catch (e) { error.value = e.message }
  finally {
    pending.value = journal.read()
    saving.value = false
    emit('busy',false)
  }
}
async function printBox(box) {
  label.value = box
  await nextTick()
  try { window.print() }
  finally { label.value = null }
}
</script>

<template>
  <section class="boxes" aria-label="本单装箱">
    <h3>本单装箱</h3>
    <p>终检合格 {{ order.qualifiedQuantity ?? '待核' }} · 已装 {{ order.boxedQuantity ?? '待核' }} · <span>留厂备用 {{ order.spareQuantity ?? '待核' }} 件</span></p>
    <ShippingPhoto v-if="order.finalPhotoId" :order-id="order.workorderId" :model-value="order.finalPhotoId" purpose="PACKAGING" readonly/>
    <ShippingPhoto v-else-if="order.canAddFinalPhoto && !pending" v-model="photoId" :order-id="order.workorderId" :version="order.version"
      :disabled="saving || !!wait" :disabled-reason="wait || problem" purpose="PACKAGING" />
    <div v-for="box in order.boxes" :key="box.boxNo" class="row">
      <strong>{{ box.boxNo }} · {{ box.quantity }} 件</strong>
      <button type="button" @click="printBox(box)">补打箱标</button>
    </div>
    <template v-if="pending || order.canBox || order.canAddFinalPhoto || !order.boxes?.length">
      <small v-if="problem || pending" class="action-reason" role="status">{{ problem || '原操作结果待确认，请重试查询。' }}</small>
      <button type="button" :disabled="!!problem" @click="save">
        {{ pending ? '重试原操作' : order.canAddFinalPhoto ? (order.lotBased?'提交最终成品照':'补登成品照片') : '按订购量装箱' }}
      </button>
    </template>
    <p v-if="error" role="alert">{{ error }}</p>
    <Teleport v-if="label" to="body">
      <article class="box-label-print">
        <h2>箱号 {{ label.boxNo }}</h2>
        <p>流水号 {{ order.serialNo }}</p>
        <p>本箱 {{ label.quantity }} 件 · 第 {{ label.revision }} 版</p>
      </article>
    </Teleport>
  </section>
</template>

<style scoped>
.boxes { display:grid; gap:8px; margin-top:10px; padding:12px; border:1px solid #d4e1d9; border-radius:7px; font-size:14px }
h3, p { margin:0 }
.boxes p span { white-space:nowrap }
.row { display:flex; gap:8px; align-items:center; justify-content:space-between; flex-wrap:wrap; overflow-wrap:anywhere }
button { min-height:42px; padding:7px 11px; color:#175e4a; background:#fff; border:1px solid #c5d9cf; border-radius:6px; font:inherit }
button:disabled { opacity:.55 }
[role=alert] { color:#a02719 }
.box-label-print { display:none }
@media print {
  :global(body:has(.box-label-print) > :not(.box-label-print)) { display:none !important }
  .box-label-print { display:block; color:#000; font-size:18pt; overflow-wrap:anywhere }
}
</style>
