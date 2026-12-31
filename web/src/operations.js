import { uuidV4 } from './uuid'
// Retain the exact request on ambiguous transport/server failures, including page reload.
export function operationJournal(storage, user, scope, uuid = () => uuidV4()) {
  const key = 'forgeflow-v3-operation:' + user + ':' + scope
  const read = () => { try { return JSON.parse(storage.getItem(key) || 'null') } catch { return null } }
  const clear = () => storage.removeItem(key)
  return {
    read, clear,
    prepare(url, fields, create = false, method = 'POST') {
      const existing = read()
      if (existing) return existing
      const pending = { url, ...(method === 'POST' ? {} : { method }), body: { ...fields, [create ? 'createOperationId' : 'operationId']: uuid() } }
      storage.setItem(key, JSON.stringify(pending))
      return pending
    },
    async send(client, beforeClear) {
      const pending = read()
      if (!pending) throw new Error('没有待提交操作')
      let result
      try { result = await client(pending.url, { method:pending.method || 'POST', body:pending.body }) }
      catch (error) {
        if (!error.uncertain && error.code !== 401) clear()
        throw error
      }
      // Retain the original request until the caller has durably recorded success.
      if (beforeClear) beforeClear(result)
      clear()
      return result
    }
  }
}
