<script setup>
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { api } from '../api'

const props = defineProps({ userId:{ type:[String, Number], required:true } })
const unread = ref(false)
let latest = 0
let timer
let request
const seenKey = () => 'forgeflow-shipping-reminders-seen:' + props.userId
const updateBadge = () => { unread.value = latest > Number(localStorage.getItem(seenKey()) || 0) }

async function refresh() {
  if (request || document.visibilityState === 'hidden') return
  request = new AbortController()
  try {
    const { data } = await api('/mes/shipping/reminders/latest', { signal:request.signal })
    const reminderId = Number(data)
    if (Number.isSafeInteger(reminderId) && reminderId >= 0) latest = reminderId
    updateBadge()
  } catch {
    // The reminders page remains available while the status request is retried.
  } finally {
    request = undefined
  }
}

onMounted(() => {
  refresh()
  timer = setInterval(refresh, 60_000)
  window.addEventListener('shipping-reminders-seen', updateBadge)
  window.addEventListener('storage', updateBadge)
  document.addEventListener('visibilitychange', refresh)
})
onBeforeUnmount(() => {
  request?.abort()
  clearInterval(timer)
  window.removeEventListener('shipping-reminders-seen', updateBadge)
  window.removeEventListener('storage', updateBadge)
  document.removeEventListener('visibilitychange', refresh)
})
</script>

<template>
  <RouterLink v-if="unread" class="new-reminder" :to="{ name:'shipping-reminders' }">新出货提醒</RouterLink>
</template>

<style scoped>
.new-reminder { display:inline-flex; align-items:center; min-height:36px; padding:4px 10px; border-radius:6px;
  background:#fff0d6; color:#754500; font-weight:650; text-decoration:none; }
.new-reminder:focus-visible { outline:2px solid #754500; outline-offset:2px; }
</style>
