import { ref } from 'vue'

// Only editable scalar fields belong here. Photos and pending requests have their own journals.
export function smartDraft(userId, scope, version) {
  const key = 'forgeflow-prefill:' + userId + ':' + scope
  const stamp = JSON.stringify(version)
  const failed = ref(false)
  return {
    get warning() { return failed.value ? '未能保存本批草稿，请勿刷新或离开页面。' : '' },
    read() {
      if (!userId || !scope) return null
      try {
        const item = JSON.parse(sessionStorage.getItem(key))
        return item?.fields && typeof item.fields === 'object'
          ? { fields:item.fields, changed:item.stamp !== stamp } : null
      } catch { return null }
    },
    save(fields) {
      if (!userId || !scope) return false
      try {
        sessionStorage.setItem(key, JSON.stringify({ stamp, fields }))
        failed.value = false
        return true
      } catch {
        failed.value = true
        try { sessionStorage.removeItem(key) } catch { /* storage disabled */ }
        return false
      }
    },
    clear() {
      try { sessionStorage.removeItem(key) } catch { /* storage disabled */ }
    }
  }
}
