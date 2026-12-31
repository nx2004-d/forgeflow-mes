import { stageFile, stagedFiles, removeStaged } from './artwork-store'
import { assertSameProgressImage } from './progress-image-upload'

// Separate staging scope: a pending progress photo must never become a design attachment.
export function progressImageJournal(user, scope, storage = { stageFile, stagedFiles, removeStaged }) {
  const key = 'progress-image:' + scope
  const records = async () => await storage.stagedFiles(user, key)
  const requests = rows => rows.filter(row => !row.receiptFor && !row.submittedFor)
  const confirmed = (rows, operationId) => rows.find(row => row.receiptFor === operationId)
  const read = async () => {
    const rows = await records(), latest = requests(rows).at(-1)
    return latest && !confirmed(rows, latest.operationId) ? latest : null
  }
  return {
    read,
    async history() {
      const rows = await records()
      return requests(rows).map(record => ({
        ...record,
        outcome: confirmed(rows, record.operationId)?.receipt || null,
        state: confirmed(rows, record.operationId) ? 'CONFIRMED' : record.localOnly && !rows.some(row => row.submittedFor === record.operationId) ? 'LOCAL_ONLY' : 'UNKNOWN'
      }))
    },
    async prepare(file, metadata = {}) {
      const pending = await read()
      await assertSameProgressImage(file, pending)
      if (pending) return pending
      const record = await storage.stageFile(user, key, file, '', metadata)
      return record
    },
    async replace(file, expected) {
      const pending = await read()
      if (expected ? pending?.operationId !== expected.operationId : pending !== null) throw new Error('原照片记录已变化，请重新打开后核对。')
      // Keep the original record, UUID and File. Replacement never revokes a submitted request.
      const history = requests(await records())
      return await storage.stageFile(user, key, file, '', { replacementOf: pending?.operationId || history.at(-1)?.operationId || null, localOnly: true })
    },
    async markSubmitted(record) {
      if (!record) throw new Error('照片记录缺失，未提交。')
      const rows = await records()
      if (confirmed(rows, record.operationId)) throw new Error('此请求已有确认回执，请查看原结果。')
      if (!rows.some(row => row.submittedFor === record.operationId)) {
        await storage.stageFile(user, key, record.file, '', { submittedFor: record.operationId })
      }
    },
    async confirm(record, receipt) {
      if (!record || !receipt) throw new Error('缺少原请求或确认回执，记录已保留。')
      const rows = await records(), saved = confirmed(rows, record.operationId)
      if (saved) return saved.receipt
      await storage.stageFile(user, key, record.file, '', { receiptFor: record.operationId, receipt })
      return receipt
    },
    async clear(record) { if (record) await storage.removeStaged(record) }
  }
}
