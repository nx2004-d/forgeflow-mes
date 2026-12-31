<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { api } from '../api'

const route = useRoute()
const order = ref(null)
const state = ref('loading')
const zh = /^zh/i.test(navigator.language)
const t = (en, cn) => zh ? cn : en
const statuses = {
  'Finished':'已完成', 'Paused':'已暂停', 'Preparing':'准备中', 'In production':'生产中',
  'Waiting for production':'等待生产', 'Not started':'尚未开始'
}
const steps = {
  DONE:t('Completed','已完成'), IN_PROGRESS:t('In progress','进行中'),
  REWORK:t('In review','复核中'), NOT_STARTED:t('Not started','未开始')
}
const label = value => zh && Object.hasOwn(statuses, value) ? statuses[value] : value
let request

function clear() {
  request?.abort()
  order.value = null
  state.value = 'loading'
}
async function load() {
  clear()
  const token = route.params.token
  if (typeof token !== 'string' || !/^[a-f0-9]{32}$/i.test(token)) {
    state.value = 'unavailable'
    return
  }
  request = new AbortController()
  const { signal } = request
  try {
    const { data } = await api('/badge/public/orders/' + token, { anonymous:true, signal })
    if (signal.aborted) return
    if (!data?.orderNo || !data.publicStatus) {
      state.value = 'unavailable'
      return
    }
    order.value = data
    state.value = 'ready'
  } catch (error) {
    if (!signal.aborted) state.value = [401, 403, 404, 410].includes(error.code) ? 'unavailable' : 'error'
  }
}
function restore(event) {
  if (event.persisted) load()
}
watch(() => route.params.token, load, { immediate:true })
onMounted(() => {
  window.addEventListener('pagehide', clear)
  window.addEventListener('pageshow', restore)
})
onBeforeUnmount(() => {
  clear()
  window.removeEventListener('pagehide', clear)
  window.removeEventListener('pageshow', restore)
})
</script>

<template>
  <main class="tracking" :lang="zh ? 'zh-CN' : 'en'">
    <div class="sheet" aria-live="polite" :aria-busy="state === 'loading'">
      <header><b>FORGEFLOW</b><span>{{ t('Order progress','订单进度') }}</span></header>
      <section v-if="state === 'unavailable'">
        <h1>{{ t('Order link unavailable','进度链接已失效或无效') }}</h1>
        <p>{{ t('Please ask your order contact for a new link.','请联系订单对接人获取新链接。') }}</p>
      </section>
      <section v-else-if="state === 'error'">
        <h1>{{ t('Could not load progress','暂时无法读取进度') }}</h1>
        <p>{{ t('Check your connection and try again.','请检查网络后重试。') }}</p>
        <button @click="load">{{ t('Try again','重新加载') }}</button>
      </section>
      <section v-else-if="order">
        <p class="number">{{ t('Order','订单号') }} · {{ order.orderNo }}</p>
        <h1>{{ order.title || order.productName || order.orderNo }}</h1>
        <strong class="status">{{ label(order.publicStatus) }}</strong>
        <dl>
          <div v-if="order.productName && order.productName !== order.title">
            <dt>{{ t('Product','产品') }}</dt><dd>{{ order.productName }}</dd>
          </div>
          <div v-if="order.quantity != null">
            <dt>{{ t('Quantity','数量') }}</dt><dd>{{ order.quantity }} {{ order.unitName }}</dd>
          </div>
          <div v-if="order.etaDate || order.dueDate">
            <dt>{{ t('Estimated date','预计日期') }}</dt><dd>{{ order.etaDate || order.dueDate }}</dd>
          </div>
        </dl>
        <section v-for="(batch,i) in order.batches" :key="i" class="batch">
          <p v-if="batch.batchNo && batch.batchNo !== order.orderNo">{{ t('Batch','批次') }} · {{ batch.batchNo }}</p>
          <h2>{{ t('Current step','当前工序') }} · {{ label(batch.currentStep || 'Not started') }}</h2>
          <ol v-if="batch.steps?.length">
            <li v-for="(step,j) in batch.steps" :key="j" :class="{ done:step.status === 'DONE', active:step.status === 'IN_PROGRESS' }">
              <span>{{ step.stepName || t('Step','工序') + ' ' + (j+1) }}</span>
              <span>{{ Object.hasOwn(steps,step.status) ? steps[step.status] : '—' }}</span>
            </li>
          </ol>
        </section>
        <p v-if="!order.batches?.length">{{ t('Production steps will appear here when available.','有新的工序进度后，会在这里显示。') }}</p>
        <footer v-if="order.lastUpdated">{{ t('Last updated','最后更新') }} · {{ order.lastUpdated }}</footer>
      </section>
      <section v-else>{{ t('Loading order progress…','正在读取订单进度…') }}</section>
    </div>
  </main>
</template>

<style scoped>
.tracking{min-height:100vh;background:var(--mes-paper);color:var(--mes-ink);padding:clamp(18px,6vw,60px) 20px;overflow-wrap:anywhere}
.sheet{max-width:660px;margin:auto}
header,li{display:flex;align-items:center;justify-content:space-between;gap:12px}
header{padding-bottom:16px;border-bottom:2px solid var(--mes-ink);font-size:15px}
header b{font-size:23px;letter-spacing:.07em}
.sheet>section{margin-top:34px}
h1{font-size:clamp(26px,5vw,38px);line-height:1.2;margin:10px 0 16px}
h2{font-size:18px;margin:0 0 14px}
p,dt,footer{color:#526b63;line-height:1.6;font-size:14px}
.number,dd,footer{font-variant-numeric:tabular-nums}
.status{display:inline-block;color:#00563e;background:#ddefe6;padding:6px 12px;border-radius:6px}
dl{display:flex;flex-wrap:wrap;gap:20px 32px;margin:28px 0}
dd{margin:4px 0;font-size:17px;font-weight:600}
.batch,footer{border-top:1px solid #cbd8d2;padding-top:22px;margin-top:24px}
ol{list-style:none;padding:0;margin:0}
li{position:relative;min-height:46px;padding:8px 0 8px 26px;font-size:16px}
li:before{content:'';position:absolute;left:2px;width:10px;height:10px;border:2px solid #8da59c;border-radius:50%;box-sizing:border-box}
li.done:before,li.active:before{background:var(--mes-green);border-color:var(--mes-green)}
li.active:before{box-shadow:0 0 0 4px #c0e1d0}
li.active{font-weight:700;color:var(--mes-green)}
li span:last-child{font-size:14px;flex-shrink:0}
button{background:var(--mes-green);color:white;border:none;border-radius:8px;font-size:16px;padding:12px 22px;cursor:pointer}
</style>
