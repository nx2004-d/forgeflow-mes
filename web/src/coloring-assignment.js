// 网页和小程序使用同一份派工依据。缺失的实收或分配数据不能补零。
export function assignmentCounts(summary) {
  const fields={}
  if (Number.isSafeInteger(summary?.assigned) && summary.assigned>=0) fields.expectedAssigned=summary.assigned
  if (Number.isSafeInteger(summary?.total) && summary.total>=0) fields.expectedReceived=summary.total
  return fields
}

export function assignmentSnapshot(job) {
  const summary=job.assignmentSummary || {}
  return JSON.stringify([
    job.id,job.status,job.quantity,job.receivedQty ?? job.received_qty,
    summary.total,summary.assigned,summary.remain,summary.phase,job.stepFlags?.canAssign,job.stepFlags?.canEditAssign,
    (job.assignments || []).map(a=>[a.id,a.worker_name ?? a.workerName,a.quantity,a.voided,a.updated_at]),
    job.inspectionPendingQuantity,
    (job.inspectionProgress || []).map(p=>[p.assignment_id,p.quantity,p.inspected,p.remaining])
  ])
}

function sameOperation(data,jobId,request) {
  return !!request.operationId && data?.operationId===request.operationId && String(data.jobId)===String(jobId)
}
export function checkAssignment(data,jobId,request) {
  if (!sameOperation(data,jobId,request) || data.workerName!==request.workerName || data.quantity!==request.quantity) {
    throw Object.assign(new Error('分工回执不一致，请核对分工记录。'),{uncertain:true})
  }
  return data.overAllocated || data.summary?.remain<0 ? '已超出总量，请核对分工记录。' : ''
}

// 只有原任务、原操作的成功查询可确认查无记录，权限变化和业务 404/409 均不代表未保存。
export function assignmentReceipt(data,jobId,request) {
  if (sameOperation(data,jobId,request)) {
    if (data.found===false) return null
    if (data.found===true && /^[1-9]\d*$/.test(String(data.id)) && typeof data.voided==='boolean' &&
        typeof data.workerName==='string' && data.workerName.trim() && Number.isSafeInteger(data.quantity) && data.quantity>0) {
      if (data.voided) return '原分工已作废，本次未新增。请核对分工记录。'
      if (data.workerName!==request.workerName || data.quantity!==request.quantity)
        return '原分工已修改为 '+data.workerName+' '+data.quantity+' 件，本次未新增。请核对分工记录。'
      return '原分工已记录 '+data.workerName+' '+data.quantity+' 件。'+checkAssignment(data,jobId,request)
    }
  }
  throw new Error('回执与本次分工不符，请核对原记录。')
}
