import { defineStore } from 'pinia'
import { api, hasPermission } from './api'
import { clearShippingPhotos } from './artwork-store'

// An expired token can be renewed by the same operator. Only a logout or change of
// identity discards pending business requests, including the old close form.
async function switchShippingUser(userId) {
  const next = String(userId ?? '')
  const previous = sessionStorage.getItem('forgeflow-shipping-user')
  // Storage.key(i) order can change after a deletion. Snapshot the names first.
  for (const key of Object.keys(sessionStorage)) {
    if (key.startsWith('forgeflow-prefill:') && (!next || !key.startsWith('forgeflow-prefill:' + next + ':'))) sessionStorage.removeItem(key)
    const match = /^(?:forgeflow-shipping-(?:ship|close):([^:]+):|forgeflow-v3-operation:([^:]+):(?:customer|lots|alerts|costs):)/.exec(key)
    if (match && (match[1] || match[2]) !== next) sessionStorage.removeItem(key)
  }
  if (previous && previous !== next) await clearShippingPhotos(previous)
  if (next) sessionStorage.setItem('forgeflow-shipping-user', next)
  else sessionStorage.removeItem('forgeflow-shipping-user')
}

export const useSession = defineStore('session', {
  state: () => ({ token: sessionStorage.getItem('forgeflow-v3-token') || '', user: null, permissions: [], roles: [], menus: [], ready: false }),
  actions: {
    can(...permissions) { return hasPermission(this.permissions, ...permissions) },
    async load() {
      const [info, routes] = await Promise.all([api('/getInfo'), api('/getRouters')])
      await switchShippingUser(info.user?.userId)
      this.user = info.user; this.permissions = info.permissions || []; this.roles = info.roles || []; this.menus = routes.data || []; this.ready = true
    },
    async login(fields) {
      const result = await api('/login', { method:'POST', body:fields, anonymous:true })
      this.token = result.token; sessionStorage.setItem('forgeflow-v3-token', result.token)
      try { await this.load() } catch (error) { this.clear(); throw error }
    },
    clear() { sessionStorage.removeItem('forgeflow-v3-token'); this.$reset(); this.token = '' },
    async logout() {
      try { await api('/logout', { method:'POST' }) }
      finally { this.clear(); await switchShippingUser(null) }
    }
  }
})
