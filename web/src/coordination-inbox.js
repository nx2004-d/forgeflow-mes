import { onMounted, onBeforeUnmount, ref } from 'vue'
import { api } from './api'

// Only counters are polled. A form in progress is never replaced by the badge.
export function useCoordinationInbox() {
  const inbox = ref(null)
  let timer, request
  async function refresh() {
    if (document.hidden) return
    request?.abort()
    const current = request = new AbortController()
    try {
      const {data} = await api('/mes/coordination/summary',{signal:current.signal})
      if (!current.signal.aborted && typeof data?.admin === 'boolean') inbox.value = data
    } catch {
      if (!current.signal.aborted && inbox.value) inbox.value = {...inbox.value,unavailable:true}
    }
  }
  function tick() {
    if (document.hidden) return
    refresh()
    window.dispatchEvent(new Event('forgeflow-coordination-refresh'))
  }
  onMounted(()=>{
    refresh()
    timer = setInterval(tick,45000)
    document.addEventListener('visibilitychange',tick)
    window.addEventListener('forgeflow-coordination-changed',refresh)
  })
  onBeforeUnmount(()=>{
    clearInterval(timer)
    request?.abort()
    document.removeEventListener('visibilitychange',tick)
    window.removeEventListener('forgeflow-coordination-changed',refresh)
  })
  return inbox
}
