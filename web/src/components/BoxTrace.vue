<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { api } from '../api.js'
import { uuidV4 } from '../uuid.js'
import { boxIssue, boxBalance } from '../box-trace.js'

const props = defineProps({ orderId: { type: [Number, String], required: true } })
const emit = defineEmits(['changed'])
const path = '/mes/operations/boxes'
const state = ref(null)
const editor = ref(null)
const busy = ref(false)
const error = ref('')
const message = ref('')
const search = ref('')
const matches = ref(null)
const found = ref(null)
const previous = ref(null)
const boxNo = ref('')
const reason = ref('')
const lines = ref([])
const issue = computed(() => state.value && boxIssue(state.value, previous.value, boxNo.value, lines.value, reason.value))
const total = rows => rows.reduce((n, row) => n + Number(row.quantity || 0), 0)
const visible = computed(() => found.value?.history || state.value?.history || [])
let retry

function addLine() {
  lines.value.push({ batchId: null, handoffLineId: '', quantity: '' })
}
function edit(row = null) {
  previous.value = row
  boxNo.value = row?.boxNo || ''
  lines.value = (row?.lines || []).map(({ batchId, handoffLineId, quantity }) =>
    ({ batchId, handoffLineId: handoffLineId ?? null, quantity }))
  if (!lines.value.length) addLine()
  reason.value = ''
  error.value = message.value = ''
  found.value = matches.value = null
  if (row) nextTick(() => editor.value?.scrollIntoView({ block: 'start' }))
}
function available(sources, key) {
  return boxBalance(sources, key, previous.value?.lines || [], [])
}
const batches = computed(() => available(state.value.batches, 'batchId'))
const receipts = computed(() => available(state.value.receipts, 'handoffLineId'))

async function run(action) {
  if (busy.value) return
  busy.value = true
  error.value = message.value = ''
  try { await action() }
  catch (e) { error.value = e.message || '请求失败，请重试' }
  finally { busy.value = false }
}
function load() {
  run(async () => {
    state.value = (await api(path + '/' + props.orderId)).data
    edit()
  })
}
function lookup() {
  run(async () => {
    matches.value = found.value = null
    matches.value = (await api(path, { query: { boxNo: search.value.trim() } })).data
    if (matches.value.length === 1) await inspect(matches.value[0])
  })
}
async function inspect(match) {
  const { data } = await api(path + '/' + match.orderId)
  found.value = { ...match, blockedReason: data.blockedReason, shipments: data.shipments, history: data.history.filter(row => row.boxNo === match.boxNo) }
}
function save(voidBox = false) {
  if (voidBox && (!previous.value || !reason.value.trim() || !window.confirm('作废本箱并释放全部来源数量？原记录将保留。'))) return
  if (!voidBox && issue.value) return
  run(async () => {
    const body = { boxNo: boxNo.value.trim(), revision: previous.value?.revision || 0,
      reason: reason.value.trim(), lines: voidBox ? [] : lines.value }
    const key = JSON.stringify(body)
    if (retry?.key !== key) retry = { key, operationId: uuidV4() }
    body.operationId = retry.operationId
    state.value = (await api(path + '/' + props.orderId, { method: 'POST', body })).data
    retry = null
    edit()
    message.value = body.boxNo.toUpperCase() + (voidBox ? ' 已作废' : ' 已保存，请核对下方来源')
    emit('changed')
  })
}
onMounted(load)
</script>

<template>
  <section class="box-trace" aria-label="逐箱来源">
    <div class="bar"><h3>逐箱来源</h3><button type="button" :disabled="busy" @click="load">刷新工单</button></div>
    <p v-if="busy" class="action-reason" role="status">正在核对箱号和批次，请稍候。</p>
    <p v-if="error" class="warning" role="alert">{{ error }}</p>
    <p v-if="message" role="status">{{ message }}</p>
    <fieldset v-if="state" :disabled="busy">
      <form class="bar" @submit.prevent="lookup">
        <input v-model="search" maxlength="64" placeholder="输入完整箱号，跨工单查询" aria-label="反查箱号" required>
        <button>查箱</button>
        <button v-if="matches" type="button" @click="matches = found = null">返回本单</button>
      </form>
      <div v-if="matches" class="bar">
        <span v-if="!matches.length">未找到这个箱号，请核对后重试。</span>
        <button v-for="match in matches" :key="match.orderId" type="button" @click="run(() => inspect(match))">
          {{ match.boxNo }} · {{ match.serialNo || match.orderCode }}
        </button>
      </div>
      <template v-if="!matches || found">
        <strong v-if="found">反查结果 · {{ found.orderCode }} · {{ found.boxNo }}</strong>
        <p v-if="found?.blockedReason" class="warning">{{ found.blockedReason }}</p>
        <p v-if="!(found || state).shipments.length">本工单当前轮次未登记出货</p>
        <p v-for="sh in (found || state).shipments" :key="sh.trackingNo">
          工单已出货 · {{ sh.carrier }} {{ sh.trackingNo }} · {{ sh.shippedAt || sh.closedAt }} 北京时间
          <span v-if="sh.difference">{{ sh.quantityResult === 'SHORT' ? '少' : '多' }} {{ sh.difference }} 件</span>
        </p>
      </template>

      <template v-if="!matches">
        <p>只记录实物来源，不扣库存，不改变出货状态。拆箱时先更正原箱数量，再建新箱。</p>
        <p class="warning" v-if="state.blockedReason">{{ state.blockedReason }}</p>
        <p class="warning" v-else-if="!state.batches.length && !previous">暂无本轮放行批次，请包装品检人员先确认放行。</p>
        <form v-else ref="editor" @submit.prevent="save()">
          <label>{{ previous ? '更正第 ' + previous.revision + ' 版' : '新建箱号' }}
            <input v-model="boxNo" :readonly="!!previous" maxlength="64" placeholder="例如 A-01">
          </label>
          <article v-for="(line, index) in lines" :key="index">
            <label>包装放行批次
              <select v-model="line.batchId">
                <option :value="null" disabled>选择批次</option>
                <option v-for="b in state.batches" :key="b.id" :value="b.id">{{ b.label }} · 可分 {{ batches.get(b.id) }}/{{ b.quantity }}</option>
              </select>
            </label>
            <label>上游电镀签收
              <select v-model="line.handoffLineId">
                <option value="" disabled>请选择来源或待核对</option>
                <option :value="null">来源待核对</option>
                <option v-for="r in state.receipts" :key="r.id" :value="r.id">{{ r.label }} · 可分 {{ receipts.get(r.id) }}/{{ r.quantity }}</option>
              </select>
            </label>
            <div class="bar">
              <input v-model.number="line.quantity" type="number" min="1" step="1" inputmode="numeric" placeholder="件数" aria-label="分配件数">
              <button type="button" @click="lines.splice(index, 1)">移除</button>
            </div>
          </article>
          <button type="button" v-if="lines.length < 200" @click="addLine">＋ 添加来源合箱</button>
          <label v-if="previous">更正或作废原因<input v-model="reason" maxlength="300"></label>
          <p v-if="issue" class="warning action-reason">{{ issue }}</p>
          <div class="bar">
            <button class="primary" :disabled="!!issue">{{ previous ? '保存更正' : '保存本箱' }} · {{ total(lines) }} 件</button>
            <button v-if="previous?.lines.length" type="button" :disabled="!reason.trim()" @click="save(true)">作废本箱</button>
            <small v-if="previous?.lines.length && !reason.trim()" class="action-reason">作废前请填写更正或作废原因。</small>
            <button v-if="previous" type="button" @click="edit()">取消</button>
          </div>
        </form>
      </template>

      <template v-if="!matches || found">
        <h4>箱内明细与更正记录</h4>
        <p v-if="!visible.length">本单暂无装箱记录</p>
        <article v-for="row in visible" :key="row.id">
          <div class="bar">
            <strong>{{ row.boxNo }} · {{ row.lines.length ? total(row.lines) + ' 件' : '已作废' }}</strong>
            第 {{ row.revision }} 版 {{ row.active ? '当前' : '历史，已失效' }}
            <button v-if="!found && row.active && !state.blockedReason" type="button" @click="edit(row)">{{ row.lines.length ? '更正' : '重新分配' }}</button>
          </div>
          <p v-for="(line, i) in row.lines" :key="i">
            {{ line.quantity }} 件 · {{ line.batchLabel }} #{{ line.batchId }} ·
            <span :class="{ warning: !line.handoffLabel }">{{ line.handoffLabel || '来源待核对' }}</span>
            <span v-if="line.invalid" class="warning"> 来源失效或数量不足，请管理员核对原记录</span>
          </p>
          <small>{{ row.recorded }} UTC · 操作人 #{{ row.actor }} {{ row.reason }}</small>
        </article>
      </template>
    </fieldset>
  </section>
</template>

<style scoped>
.box-trace { color:#183747; overflow-wrap:anywhere; font-size:14px }
fieldset, form, article, label { display:grid; grid-template-columns:minmax(0,1fr); gap:8px; min-width:0; margin:0; padding:0; border:none }
fieldset { gap:12px }
article { border:1px solid #d9e4e8; padding:12px; border-radius:10px; background:#f8fbfc }
h3,h4,p { margin:4px 0 }
.bar { display:flex; align-items:center; flex-wrap:wrap; gap:8px }
.bar input { flex:1 1 140px }
button,input,select { box-sizing:border-box; min-height:40px; min-width:0; border:1px solid #b7c9d1; border-radius:8px; background:white; color:inherit; padding:8px; font:inherit }
label input,select { width:100% }
form { scroll-margin-top:80px }
.primary { color:white; background:#146459 }
button:disabled { opacity:.5 }
.warning { color:#ac301d; font-size:13px }
small { color:#536a79 }
</style>
