export const reworkStates = [
  ['PENDING','待审批'], ['WAIT_RETURN','待退回'], ['WAIT_RECEIVE','待签收'],
  ['IN_PROGRESS','返工中'], ['WAIT_REINSPECT','待复检'], ['DONE','已完成'], ['REJECTED','已驳回'], ['CANCELED','已取消']
]

export function canReviewRework(session) {
  const workbenchRoles = ['stamping_operator','stamping_alloy_operator','stamping_other_operator','packaging_qc_operator',
    'shipping_operator','coloring_operator','printing_operator','mould_intake','plating_operator','plating_manager']
  return session.roles.includes('route_department_review') || (session.can('badge:flow:rework:approve') &&
    (Number(session.user?.userId) === 1 || !session.roles.some(role => workbenchRoles.includes(role))))
}

export function reworkLabel(status) {
  return reworkStates.find(([key]) => key === status)?.[1] || '待核对'
}

export function reworkNext(row) {
  switch (row.status) {
    case 'PENDING': return row.canReview ? '请核对申请原因并审批。' : '等待授权主管处理申请。'
    case 'WAIT_RETURN': return `请${row.sourceName}核对实物并确认退回。`
    case 'WAIT_RECEIVE': return `等待${row.receiverName || row.targetName}确认收料。`
    case 'IN_PROGRESS': return `等待${row.currentStageName || row.targetName}完成本轮返工作业。`
    case 'WAIT_REINSPECT': return '返工作业已推进，等待原工序复检。'
    case 'DONE': return row.superseded && !row.completedAt ? '本轮返工已结束，订单已进入下一轮返工。' : '本轮返工已完成，订单恢复生产路线。'
    case 'REJECTED': return '返工申请已驳回，请原工序继续办理。'
    case 'CANCELED': return '订单已取消，本轮返工已终止。'
    default: return '请核对当前工序。'
  }
}
