<script setup>
import MobileOrderArt from '../components/MobileOrderArt.vue'
import { useListDate } from '../use-mobile'
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { api } from '../api'
import { formatMinute } from '../format-minute'
import { useSession } from '../session'

const listDate=useListDate()

const rows = ref([])
const loading = ref(false)
const error = ref('')
const session = useSession()
const typeNames = { QUANTITY:'数量差异', PAYMENT:'货款核对' }
let request

async function load() {
  if (loading.value) return
  request = new AbortController()
  const { signal } = request
  loading.value = true
  error.value = ''
  try {
    const { data } = await api('/mes/shipping/reminders', { signal })
    if (!signal.aborted) {
      rows.value = data || []
      const latest = Number(rows.value[0]?.reminderId || 0)
      if (session.user?.userId != null) {
        const key = 'forgeflow-shipping-reminders-seen:' + session.user.userId
        if (latest > Number(localStorage.getItem(key) || 0)) {
          localStorage.setItem(key, String(latest))
          window.dispatchEvent(new Event('shipping-reminders-seen'))
        }
      }
    }
  } catch (failure) {
    if (!signal.aborted) error.value = failure.message
  } finally {
    if (!signal.aborted) loading.value = false
  }
}

onMounted(load)
onBeforeUnmount(() => request?.abort())
</script>

<template>
  <section class="reminders" :aria-busy="loading">
    <header>
      <h1>出货提醒</h1>
      <button type="button" :disabled="loading" @click="load">{{ loading ? '刷新中…' : '刷新' }}</button>
    </header>
    <small v-if="loading" class="action-reason" role="status">正在读取出货提醒，请等待刷新完成。</small>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="!loading && !rows.length && !error" class="empty">暂无出货提醒</p>
    <ul v-if="rows.length">
      <li v-for="item in rows" :key="item.reminderId || [item.workorderId, item.type, item.createdAt].join(':')">
        <MobileOrderArt :order-id="item.workorderId" :serial-no="item.serialNo || item.orderNo" :orders="rows" />
        <div class="reminder-info">
          <div class="meta">
            <strong class="reminder-serial">{{ item.serialNo || item.workorderId || '—' }}</strong>
            <span class="reminder-type" :class="{ difference:item.type === 'QUANTITY' }">{{ typeNames[item.type] || '出货提醒' }}</span>
            <time :title="formatMinute(item.createdAt)">{{ listDate(formatMinute(item.createdAt)) }}</time>
          </div>
          <p>{{ item.message }}</p>
        </div>
        <router-link v-if="session.can('mes:pro:workorder:list') && item.workorderId"
          :aria-label="'查看流水号 ' + (item.serialNo || item.workorderId)"
          :to="{ name:'order', params:{ id:item.workorderId } }">查看</router-link>
      </li>
    </ul>
  </section>
</template>

<style scoped>
.reminders { max-width:850px; margin-inline:auto; padding:14px clamp(8px, 2vw, 24px) 30px; color:#153d31; }
header, .meta { display:flex; align-items:center; justify-content:space-between; gap:8px; flex-wrap:wrap; }
h1 { margin:0; font-size:24px; }
button { min-height:44px; padding:6px 14px; border:1px solid #cdded3; border-radius:6px; background:#fff; color:#175e4a; font:inherit; cursor:pointer; }
button:disabled { opacity:.55; }
button:focus-visible, a:focus-visible { outline:2px solid #33856d; outline-offset:2px; }
ul { margin:12px 0 0; padding:0; border:1px solid #d4e1d9; border-radius:8px; background:#fff; list-style:none; }
li { display:flex; align-items:center; gap:8px; padding:8px 14px; overflow-wrap:anywhere; }
li + li { border-top:1px solid #d4e1d9; }
.reminder-info { flex:1; display:grid; grid-template-columns:minmax(300px, 34%) minmax(0,1fr); align-items:center; gap:12px; min-width:0 }
.meta { justify-content:flex-start; gap:3px 6px }
.reminder-serial { font-size:18px; color:#173b35 }
.reminder-type { border-radius:4px; padding:1px 4px; font-size:12px; font-weight:650; color:#495562; background:#ebedf0 }
.difference { color:#ae2a19; background:#ffebe7 }
time { color:#4a675e; font-size:13px }
a { display:inline-flex; align-items:center; justify-content:center; min-width:44px; min-height:44px; color:#006b59; font-weight:650; font-size:14px; text-decoration:none }
li p { margin:0; font-size:14px }
.empty, .error { padding:9px 12px; border-radius:6px; background:#f2f7f3; }
.error { color:#8b281c; background:#faeee9; }
@media(max-width:900px) {
  li { padding:9px 8px; min-height:79px }
  .reminder-info { grid-template-columns:minmax(0,1fr); gap:3px }
  li p { font-size:13px; line-height:1.4 }
}
</style>
