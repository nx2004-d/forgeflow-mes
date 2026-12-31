import { pendingFileRequest } from './artwork-store'
import { coloringRetryKey } from './coloring-retry'

export function coloringSubmission(user, jobId, kind, resumeCheckId) {
  const inspection = kind === 'inspection'
  const path = inspection ? 'inspections' : 'progress/photos'
  const base = '/jobs/'+jobId+'/'+path
  const storage = pendingFileRequest(user,'coloring:'+jobId+':'+kind)
  const oldKey = inspection && coloringRetryKey({ userId:user, jobId, path,
    scope:resumeCheckId ? 'resume-'+resumeCheckId : 'submit' })
  return {
    async read() {
      const saved = await storage.read()
      if (saved) return saved
      const operationId = oldKey && sessionStorage.getItem(oldKey)
      return operationId ? {operationId,legacy:true} : null
    },
    prepare:storage.prepare,
    clear(record) {
      if (record.legacy) sessionStorage.removeItem(oldKey)
      else return storage.clear(record.operationId)
    },
    async submit(client, record, lookup) {
      const {operationId, items, photoEntries, file, workshopCode, replacedPhotoId} = record
      if (lookup) return (await client(base+'/receipt/'+encodeURIComponent(operationId))).data
      const form = new FormData()
      form.append('operationId', operationId)
      if (inspection) {
        form.append('items', JSON.stringify(items))
        if (record.reviewVersion != null) form.append('reviewVersion',record.reviewVersion)
        if (record.resumeCheckId) form.append('resumeCheckId',record.resumeCheckId)
        for (const entry of photoEntries) form.append('photos',entry.file,entry.file.name)
        form.append('photoOwners',JSON.stringify(photoEntries.map(entry=>entry.assignmentId)))
      } else {
        if (!replacedPhotoId) form.append('workshopCode',workshopCode)
        form.append('file',file,file.name)
      }
      const url = replacedPhotoId ? base+'/'+encodeURIComponent(replacedPhotoId)+'/replace' : base
      return (await client(url, { method:'POST', body:form })).data
    }
  }
}

export function inspectionReceipt(data, request) {
  const fields = ['passedQty','rejectedQty','reworkQty']
  if (!fields.every(k=>Number.isSafeInteger(data?.[k]) && data[k]>=0) || !Array.isArray(data.items))
    throw new Error('质检回执缺少实记数量或人员明细，请查询原回执。')
  const expected = request.items
  const byId = new Map(data.items.map(row=>[String(row.assignmentId),row]))
  const matches = !expected || (expected.length===data.items.length && expected.every(row=>
    fields.every(k=>byId.get(String(row.assignmentId))?.[k]===row[k])) &&
    fields.every(k=>data[k]===expected.reduce((sum,row)=>sum+row[k],0)))
  const message = '实记合格 '+data.passedQty+' 件，不合格 '+data.rejectedQty+' 件，待返工 '+data.reworkQty+' 件。'
  return { matches, message }
}
