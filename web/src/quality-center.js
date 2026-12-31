export function qualityRecordId(value) {
  if (typeof value !== 'string' || !/^[1-9]\d{0,18}$/.test(value) ||
      (value.length === 19 && value > '9223372036854775807')) throw Error('质检记录编号无效，请重新选择记录。')
  return value
}

export function coloringResume(query, check) {
  const id = qualityRecordId(query.resumeCheck)
  const validId = n => Number.isSafeInteger(n) && n > 0
  const rework = check?.source?.reworkQty
  if (check?.resumeStage !== 'FORGEFLOW-N014' || String(check.id) !== id ||
      ![check.jobId, check.assignmentId, check.orderId, check.quantity, check.rejected].every(validId) ||
      !Number.isSafeInteger(check.passed) || check.passed < 0 || check.quantity !== check.passed + check.rejected ||
      (rework != null && (!Number.isSafeInteger(rework) || rework < 0 || rework > check.rejected)) ||
      !/^ASSIGN-[1-9]\d*-\d+$/.test(check.batchKey) || check.batchKey.split('-')[1] !== String(check.assignmentId) ||
      query.serialNo !== String(check.serialNo || check.orderNo) ||
      (query.job !== undefined && query.job !== String(check.jobId))) {
    throw Error('原表与上色任务、分工或数量不符，请回质量中心重新核对。')
  }
  return check
}

export function coloringResumeRow(detail, check) {
  const rows = (detail.inspectionProgress || []).filter(row => row.assignment_id === check.assignmentId)
  const pending = detail.inspectionReceiptQuantity == null ? rows[0]?.remaining : detail.inspectionPendingQuantity
  if (detail.id !== check.jobId || detail.workorderId !== check.orderId || rows.length !== 1 ||
      !Number.isSafeInteger(pending) || pending < check.quantity) {
    throw Error('上色分工或待检数量已变化，请回质量中心重新核对。')
  }
  if (detail.canOperate !== true || detail.stepFlags?.canInspect !== true) {
    throw Error(detail.inspectionBlockedReason || '当前账号或工序暂不能办理该分工质检，请联系主管核对。')
  }
  return rows[0]
}

export function resumeLocation(row) {
  const search = row.serialNo || row.orderNo
  const resumeCheck = String(row.id)
  switch (row.resumeStage) {
    case 'FORGEFLOW-N009': return {path:'/plating', query:{batch:search,resumeCheck}}
    case 'FORGEFLOW-N020': return {path:'/packaging-qc', query:{search,resumeCheck}}
    case 'FORGEFLOW-N005': return {path:'/stamping-inspection', query:{search,resumeCheck}}
    case 'FORGEFLOW-N014': return {path:'/coloring', query:{serialNo:search,resumeCheck}}
  }
}

export function handoffCount(row) {
  return row.origin === 'PENDING' ? row.quantity : row.rejected
}

export function taskFor(row) {
  if (row.archived) return {
    label:'历史未结 · 已归档',
    hint:'第 ' + row.attemptNo + ' 轮记录，当前第 ' + row.currentAttemptNo + ' 轮。请主管核对原记录和实物，无需重复返工。'
  }
  if (row.paused) return { label:'流程暂停', hint:'请主管先核对路线申请，恢复工序后继续办理。' }
  if (row.origin === 'CANCELED') return { label:'已撤销', hint:'已保留原确认记录。本次不计入质检统计。' }
  if (row.origin === 'PENDING') return {
    label:'待完成提交', action:row.canResume && resumeLocation(row) ? 'RESUME' : row.canHandoff ? 'HANDOFF' : null,
    hint:'请原质检人' + (row.actor || '') + (row.assignee ? '或已授权的' + row.assignee : '') +
      '回原工作台按 ' + row.quantity + ' 件续交。数量有变请主管核实并撤销重办。'
  }
  if (row.lotStatus && row.remaining > 0 && ['PASS','CLOSED'].includes(row.status)) return {
    label:row.lotStatus, hint:'请电镀主管在电镀工作台核对剩余 ' + row.remaining + ' 件的返镀进度。'
  }
  if (row.status === 'PASS') return { label:row.lotStatus || '已通过' }
  if (row.status === 'CLOSED' && row.disposition === 'SCRAP') return {
    label:'报废已登记', hint:'质量待办已结案，未扣库存、未放行。请按实际补件或整单退回流程办理。'
  }
  if (row.status === 'CLOSED') return { label:row.lotStatus || '已关闭' }
  if (row.status === 'REPAIRED') return {
    label:'待复检', action:row.canRecheck ? 'RECHECK' : row.canHandoff ? 'HANDOFF' : null,
    hint:'请' + row.stageName + '原检验人' + (row.actor || '') + (row.assignee ? '或已授权的' + row.assignee : '') +
      '复检原不合格的 ' + row.rejected + ' 件。'
  }
  if (row.status === 'OPEN' && row.disposition === 'REWORK') return {
    label:'待返工', action:row.canRepair ? 'REPAIR' : null,
    hint:'请' + (row.targetName || '责任工序') + '完成返工，交回' + row.stageName + '复检。'
  }
  if (row.status === 'OPEN' && ['HOLD','SCRAP'].includes(row.disposition)) return {
    label:row.disposition === 'SCRAP' ? '申请报废' : '待主管确认',
    action:row.canDecide ? 'ASSIGN' : null,
    hint:row.disposition === 'SCRAP' ? '报废需按原流程办理，不会自动扣减件数。请主管回填批准单据或转为返工。' : '请主管核对实物，指定责任工序返工。'
  }
  return { label:'待核实' }
}

function availableActions(row, task) {
  const actions = task.action ? [task.action] : []
  if (!task.action) return actions
  if (row.canHandoff && task.action !== 'HANDOFF') actions.push('HANDOFF')
  if (row.canCancel && row.origin === 'PENDING') actions.push('CANCEL')
  if (row.canScrap && row.disposition === 'SCRAP') actions.push('SCRAP')
  return actions
}

export function taskGroups(rows, history) {
  const groups = history ? [{title:'质检记录',rows:[]}] : [{title:'需要我处理',rows:[]},{title:'其他待办',rows:[]}]
  for (const row of rows) {
    const task = taskFor(row)
    groups[history || task.action ? 0 : 1].rows.push({...row, task, choices:availableActions(row,task)})
  }
  return groups.filter(group => group.rows.length)
}

export function qualityAction(row, note, targetStageId, details = {}) {
  const task = taskFor(row), action = details.action || task.action
  if (!availableActions(row,task).includes(action) || ['RESUME','RECHECK'].includes(action))
    throw Error('该操作已不可用，请刷新待办。')
  const remark = note.trim()
  if (!remark || remark.length > 300) throw Error('请填写处理说明，最多 300 字。')
  if (action === 'REPAIR') return {action,remark}
  if (action === 'HANDOFF' || action === 'CANCEL') {
    const input = {action,remark}
    if (row.handoffId) input.previousHandoffId = row.handoffId
    if (action === 'CANCEL') return input
    if (!details.assigneeId) throw Error('请选择同岗接手人。')
    if (String(details.quantity) !== String(handoffCount(row))) throw Error('请核对本批件数。')
    return {...input, assigneeId:details.assigneeId, quantity:handoffCount(row)}
  }
  if (action === 'SCRAP') {
    const externalNo = details.externalNo?.trim(), approvedBy = details.approvedBy?.trim()
    if (!externalNo || !approvedBy || externalNo.length > 80 || approvedBy.length > 80)
      throw Error('请按原单据填写外部单号和批准人，最多各 80 字。')
    if (String(details.quantity) !== String(row.rejected)) throw Error('报废数量须与本次不良件数一致。')
    return {action,remark,externalNo,approvedBy,quantity:row.rejected}
  }
  if (!targetStageId || !row.targets?.some(s => s.stageId === targetStageId)) throw Error('请选择责任工序。')
  return {action,remark,targetStageId}
}

export function qualitySettings(data) {
  return {
    enabled:!!data.enabled,
    strict:!!data.strict,
    policies:data.policies.map(p => ({code:p.code, mode:p.mandatory ? 'SPECIAL' : p.mode}))
  }
}
