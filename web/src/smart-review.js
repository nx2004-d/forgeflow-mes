import { createApp } from 'vue'
import SmartReview from './components/SmartReview.vue'

let active = false

// A single native modal can sit above either an Element Plus or a native workshop dialog.
export function reviewBatch({ stage, rows, warnings = [], action }) {
  if (active || !rows?.length || !action) return Promise.resolve(false)
  const url = location.href
  const token = sessionStorage.getItem('forgeflow-v3-token')
  const host = document.createElement('div')
  document.body.append(host)
  active = true
  return new Promise(resolve => {
    const app = createApp(SmartReview, { stage, rows, warnings, action, onFinish:finish })
    function cancel() { finish(false) }
    function finish(confirmed) {
      if (!host.isConnected) return
      window.removeEventListener('popstate', cancel)
      window.removeEventListener('pagehide', cancel)
      app.unmount()
      host.remove()
      active = false
      resolve(confirmed && location.href === url && token === sessionStorage.getItem('forgeflow-v3-token'))
    }
    window.addEventListener('popstate', cancel)
    window.addEventListener('pagehide', cancel)
    app.mount(host)
  })
}
