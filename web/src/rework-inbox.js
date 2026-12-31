import { onMounted, onBeforeUnmount, ref } from 'vue'
import { api } from './api'

// Poll only a count and never replace an active approval form.
export function useReworkInbox(enabled) {
  const inbox = ref(null)
  let request, timer
  async function refresh() {
    if (!enabled() || document.hidden) return
    request?.abort()
    const current = request = new AbortController()
    try {
      const {data} = await api('/mes/routes/rework-workbench/counts',{signal:current.signal})
      if (current.signal.aborted) return
      if (!Number.isSafeInteger(Number(data?.pending)) || data?.pending == null) throw Error('待办数量无效')
      inbox.value = {pending:Number(data.pending), unavailable:false}
    } catch {
      if (!current.signal.aborted) inbox.value = {...inbox.value, unavailable:true}
    }
  }
  onMounted(() => {
    refresh()
    timer = setInterval(refresh,45000)
    document.addEventListener('visibilitychange',refresh)
    window.addEventListener('forgeflow-rework-changed',refresh)
    window.addEventListener('focus',refresh)
  })
  onBeforeUnmount(() => {
    clearInterval(timer)
    request?.abort()
    document.removeEventListener('visibilitychange',refresh)
    window.removeEventListener('forgeflow-rework-changed',refresh)
    window.removeEventListener('focus',refresh)
  })
  return {inbox, refresh}
}
