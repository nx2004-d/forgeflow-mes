<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'
import { customerStatus } from '../shipping'
import { formatMinute } from '../format-minute'
import CustomerOrder from '../components/CustomerOrder.vue'

const search = ref(String(useRoute().query.search || ''))
const rows = ref([]), selected = ref(null), loading = ref(false), busy = ref(false)
const error = ref(''), notice = ref(''), history = ref(false)
const locked = computed(() => loading.value || busy.value)
const visible = computed(() => rows.value.filter(row => history.value === ['CLOSED','LEGACY'].includes(row.customerStatus)))
const current = computed(() => rows.value.find(row => row.workorderId === selected.value))
let request

async function load(keep = false) {
  if (busy.value) return
  request?.abort()
  const controller = request = new AbortController()
  loading.value = true
  error.value = ''
  if (!keep) notice.value = ''
  try {
    const { data } = await api('/mes/shipping/customers', {query:{search:search.value.trim()},signal:controller.signal})
    if (controller.signal.aborted) return
    if (!Array.isArray(data)) throw new Error('客户订单列表无法读取，请重试。')
    rows.value = data
    if (!keep || !current.value) {
      selected.value = null
      if (search.value && data.length && !visible.value.length) history.value = !history.value
      if (visible.value.length === 1) selected.value = visible.value[0].workorderId
    } else history.value = ['CLOSED','LEGACY'].includes(current.value.customerStatus)
  } catch (e) {
    if (!controller.signal.aborted) { error.value = e.message; rows.value = []; selected.value = null }
  } finally { if (!controller.signal.aborted) loading.value = false }
}
function selectScope(value) {
  if (locked.value) return
  history.value = value
  selected.value = null
  notice.value = ''
}
function refresh(message) {
  notice.value = message
  void load(true)
}
onMounted(() => load())
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="customers">
    <header>
      <h1>客户确认与售后</h1>
      <nav aria-label="客户订单范围">
        <button type="button" :disabled="locked" :aria-pressed="!history" @click="selectScope(false)">待跟进</button>
        <button type="button" :disabled="locked" :aria-pressed="history" @click="selectScope(true)">已关单</button>
      </nav>
      <small v-if="locked" class="action-reason" role="status">{{ loading ? '正在更新待办，请稍候。' : '正在提交，请等待结果。' }}</small>
    </header>
    <form @submit.prevent="load()">
      <input v-model="search" type="search" maxlength="80" aria-label="查找客户订单" placeholder="流水号或图号" :disabled="locked">
      <button :disabled="locked">查询</button>
      <small v-if="locked" class="action-reason">请等待本次操作完成。</small>
    </form>
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="notice">{{ notice }}</p>
    <template v-if="current">
      <button :disabled="locked" @click="selected = null">返回列表</button>
      <CustomerOrder :key="current.workorderId+':'+current.version" :order="current" :loading="loading" @busy="busy = $event" @refresh="refresh"/>
    </template>
    <p v-else-if="!loading && !error && !visible.length">{{ history ? '暂无已关闭订单' : '暂无待跟进的客户订单' }}</p>
    <div v-else class="queue">
      <button v-for="row in visible" :key="row.workorderId" :disabled="locked" @click="selected = row.workorderId">
        <strong>{{ row.serialNo }} · {{ row.designNo || '图号待核' }}</strong>
        <b :class="{attention:row.customerStatus === 'AFTER_SALES'}">{{ customerStatus(row.customerStatus) }}</b>
        <span>{{ formatMinute(row.shippedAt) }} 发出 · {{ row.shippedQuantity ?? '待核' }} 件</span>
        <span>{{ row.complaints?.length || 0 }} 条售后</span>
      </button>
    </div>
  </section>
</template>

<style scoped>
.customers { max-width:880px; margin:auto; padding:12px clamp(4px,2vw,20px) 36px; color:#153d31 }
header, form, nav { display:flex; gap:8px; flex-wrap:wrap; align-items:center }
header { justify-content:space-between; margin-bottom:12px }
h1 { margin:0; font-size:22px }
form { margin-bottom:12px }
input, button { font:inherit; min-width:0; min-height:42px; padding:7px 12px; border:1px solid #cbded4; color:inherit; background:white; border-radius:7px }
button { cursor:pointer }
input { flex:1 }
button[aria-pressed=true] { background:#175e4a; border-color:#175e4a; color:#fff }
.action-reason { width:100% }
[role=alert], .attention { color:#aa371c }
.notice { background:#e5f4ec; padding:10px; border-radius:6px }
.queue { display:grid; gap:8px }
.queue button { text-align:left; display:grid; grid-template-columns:minmax(0,1fr) auto; gap:6px; overflow-wrap:anywhere; padding:13px }
.queue span { font-size:13px; color:#51685d }
.queue b { font-size:14px }
.queue :is(b,span:last-child) { text-align:right }
@media(max-width:460px) { .queue button { grid-template-columns:1fr } .queue :is(b,span:last-child) { text-align:left } }
</style>
