<script setup>
import { computed, nextTick, ref, watch } from 'vue'
import { ArrowLeft, ArrowRight, FullScreen, Minus, Picture, Plus } from '@element-plus/icons-vue'
import { useMobile } from '../use-mobile'
import '../styles/coloring-focus.css'

const props = defineProps({
  rows: Array, images: Object, status: String,
  busy: Boolean, viewing: Boolean, page: Number,
  action: Function, label: Function, canOpen: Function,
  receiptAssignedElsewhere: Function, reworkReceiverHint: Function, reworkStatus: Function
})
const emit = defineEmits(['open'])
const mobile = useMobile()
const key = defineModel('currentKey', { default: null })
const strip = ref(null)
const index = computed(() => Math.max(0, props.rows.findIndex(row => row.key === key.value)))
const job = computed(() => props.rows[index.value])
const art = computed(() => props.images[job.value?.key])
const quantity = computed(() => {
  const row = job.value
  if (row.platingPending) return ['订单数量',row.platingOrderQuantity ?? row.orderQuantity]
  if (row.kind === 'INTAKE' || row.status === 'WAIT_RECEIVE') return ['待收数量',row.quantity]
  if (row.receivedQty != null) return ['实收数量',row.receivedQty]
  return ['订单数量',row.orderQuantity ?? row.quantity]
})
const draft = ref(null)
const assignedElsewhere = computed(() => !!job.value && props.receiptAssignedElsewhere(job.value))
const checking = computed(() => job.value?.kind === 'PRODUCTION' && job.value.status === 'WAIT_RECEIVE'
  && !props.viewing && !assignedElsewhere.value && !job.value.platingPending && props.status !== '反馈' && job.value.quantity > 0)
watch(job, row => { draft.value = row?.quantity ?? null }, {immediate:true})
const invalid = computed(() => checking.value && (!Number.isSafeInteger(draft.value) || draft.value < 1))
const actionText = computed(() => {
  if (props.viewing || job.value.status === 'DONE') return '查看详情'
  if (checking.value) return '核对收料'
  if (job.value.kind === 'INTAKE') return '录入并核对收料'
  const text = props.action(job.value)
  return text === '收料' ? '核对收料' : text === '详情' ? '查看详情' : '进入' + text
})
watch(() => [props.page, props.status], () => { key.value = null })
watch(() => [job.value?.key,mobile.value], async () => {
  await nextTick()
  const active = strip.value?.querySelector('[aria-current="true"]')
  if (active) strip.value.scrollLeft = active.offsetLeft - (strip.value.clientWidth - active.offsetWidth) / 2
}, { immediate:true })
function move(delta) {
  key.value = props.rows[(index.value + delta + props.rows.length) % props.rows.length].key
}
// Both views share the same authorised, short-lived thumbnail URLs as the list.
watch(() => (mobile.value ? props.rows : [job.value]).map(row => props.images[row?.key]), cells => {
  for (const cell of cells) cell?.ensureThumbnail()
}, { immediate:true, flush:'post' })
</script>
<template>
  <section class="color-focus" aria-label="上色单笔操作">
    <div v-if="!mobile && rows.length>1" class="cf-toolbar">
      <div>
        <button type="button" aria-label="上一单" @click="move(-1)"><ArrowLeft/></button>
        <span>{{index+1}} / {{rows.length}}</span>
        <button type="button" aria-label="下一单" @click="move(1)"><ArrowRight/></button>
      </div>
    </div>
    <div v-if="mobile && job" ref="strip" class="cf-strip" aria-label="选择上色工单">
      <button v-for="row in rows" :key="row.key" :aria-current="row.key===job.key"
        :aria-label="'切换到'+(row.serialNo||row.orderNo)+' '+(row.batchNo||'')" type="button" @click="key=row.key">
        <img v-if="images[row.key]?.thumbnail" :src="images[row.key].thumbnail" alt="">
        <Picture v-else aria-hidden="true"/>
        <span>{{row.serialNo||row.orderNo||'—'}}</span>
      </button>
    </div>
    <div v-if="job" class="cf-work" :class="{'cf-no-art':!art?.thumbnail}">
      <button class="cf-image" v-if="art?.thumbnail" type="button" aria-label="放大当前上色图稿" @click="art.openPreview()">
        <img :src="art.thumbnail" :alt="job.styleName||'上色图稿'"><FullScreen/>
      </button>
      <button v-else-if="art?.thumbnailError" type="button" class="cf-image" @click="art.loadThumbnail()">重新读取图稿</button>
      <div v-else class="cf-image cf-blank"><Picture/>{{job.artworkCount>0?'图稿加载中':'暂无图稿'}}</div>
      <div class="cf-info">
        <div class="cf-title"><strong>{{job.rootSerialNo||job.serialNo||job.orderNo||'—'}}</strong>
          <span v-if="job.styleName||job.designNo||job.model">{{job.styleName||job.designNo||job.model}}</span>
        </div>
        <p v-if="job.batchCode" class="cf-meta">批次 {{job.batchCode}} · 操作流水号 {{job.serialNo}}</p>
        <p class="cf-meta">{{label(job)}}<template v-if="job.batchNo">　·　批次 {{job.batchNo}}</template></p>
        <div v-if="job.rework" class="cf-rework" aria-label="当前返工信息">
          <strong>{{job.batchCode?'批次返工':'整单返工'}} · 第{{ job.rework.round }}轮</strong>
          <span>{{ reworkStatus(job) }}<template v-if="job.rework.receiverName"> · {{ job.rework.receiverName }}</template></span>
          <small v-if="assignedElsewhere" class="action-reason">{{ reworkReceiverHint(job) }}</small>
        </div>
        <div class="cf-fact" v-if="quantity[1]!=null"><span>{{quantity[0]}}</span><b>{{Number(quantity[1]).toLocaleString('zh-CN')}} 件</b></div>
        <div class="cf-fact" v-if="job.assignedQty!=null && job.status!=='WAIT_RECEIVE'"><span>已分数量</span><b>{{job.assignedQty}} 件</b></div>
        <div v-if="checking" class="cf-fact">
          <span>实收数量</span>
          <div class="cf-counter">
            <button v-if="!mobile" type="button" aria-label="实收减少一件" @click="draft=Math.max(1,Number(draft)-1)"><Minus/></button>
            <input type="number" min="1" inputmode="numeric" aria-label="预填实收件数" v-model.number="draft">
            <button v-if="!mobile" type="button" aria-label="实收增加一件" @click="draft=Number(draft)+1"><Plus/></button>
          </div>件
        </div>
        <small v-if="invalid" class="action-reason">请输入大于零的整数件数，再核对收料。</small>
        <button v-if="canOpen(job)" type="button" class="cf-primary" :disabled="busy||invalid" aria-haspopup="dialog"
          :aria-label="'当前工单 · '+actionText" @click="emit('open',job,$event,true,checking ? draft : null)">{{actionText}}</button>
        <small v-else-if="!assignedElsewhere" class="action-reason">{{job.kind==='DESIGN'?'设计订单仅供查看，请在生产任务中操作。':'仅可查看，请上色管理员收料。'}}</small>
        <small v-if="busy" class="action-reason">正在更新任务，请稍后操作。</small>
      </div>
    </div>
  </section>
</template>
