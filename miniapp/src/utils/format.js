const statusMap = {
  FINISHED: { label: '已完成', className: 'status-finished' },
  APPROVING: { label: '进行中', className: 'status-progress' },
  REWORK: { label: '返工', className: 'status-rework' },
}

const orderStatusMap = {
  PENDING: { label: '待生产', className: 'status-confirmed' },
  IN_PROGRESS: { label: '生产中', className: 'status-progress' },
  SHIPPED: { label: '已发货', className: 'status-finished' },
  CLOSED: { label: '已关单', className: 'status-finished' },
  WAIT_CLOSE: { label: '待关单', className: 'status-progress' },
  SAMPLE_HOLD: { label: '待样品确认', className: 'status-progress' },
  ON_HOLD: { label: '已暂停', className: 'status-rework' },
  PENDING_REVIEW: { label: '生产资料待核', className: 'status-neutral' },
  PREPARE: { label: '待准备', className: 'status-neutral' },
  HISTORICAL_UNACTIVATED: { label: '历史订单未启用', className: 'status-neutral' },
  DRAFT: { label: '草稿', className: 'status-neutral' },
  CONFIRMED: { label: '已确认', className: 'status-confirmed' },
  FINISHED: { label: '已完成', className: 'status-finished' },
  CANCELED: { label: '已取消', className: 'status-neutral' },
}

const departmentStatusMap = {
  WAIT_RECEIVE: { label: '待接收', className: 'status-confirmed' },
  BLOCKED: { label: '未轮到', className: 'status-neutral' },
  SKIPPED: { label: '已跳过', className: 'status-neutral' },
  REWORK_HOLD: { label: '返工待审批', className: 'status-rework' },
  ROUTE_HOLD: { label: '路线待核对', className: 'status-neutral' },
  HISTORICAL_UNKNOWN: { label: '历史状态待核', className: 'status-neutral' },
  NOT_STARTED: { label: '未开始', className: 'status-neutral' },
  IN_PROGRESS: { label: '进行中', className: 'status-progress' },
  REWORK: { label: '返工', className: 'status-rework' },
  DONE: { label: '已完成', className: 'status-finished' },
}

export function feedbackStatus(status) {
  return statusMap[status] || { label: status || '未知', className: 'status-progress' }
}

export function orderStatus(status) {
  if (status && typeof status === 'object') {
    const order = status
    status = order.productionStatus || order.status
    if (order.flowStatus === 'CANCELED' || order.status === 'CANCELED') status = 'CANCELED'
    else if (['SHIPPED', 'CLOSED'].includes(order.flowStatus)) status = order.flowStatus
    else if (status !== 'FINISHED' && orderStatusMap[order.flowStatus]) status = order.flowStatus
  }
  return orderStatusMap[status] || { label: status || '未知', className: 'status-neutral' }
}

export function departmentStatus(status) {
  return departmentStatusMap[status] || { label: status || '未知', className: 'status-neutral' }
}

export function hasRework(order) {
  if (order && order.reworkOccurred) return true
  const progress = (order && order.departmentProgress) || {}
  return Object.values(progress).some((item) => item && item.status === 'REWORK')
}

export function isOverdue(order) {
  if (!order || !order.dueDate || [order.status, order.flowStatus, order.productionStatus]
    .some((status) => ['FINISHED', 'CANCELED', 'SHIPPED', 'CLOSED'].includes(status))) {
    return false
  }
  if (typeof order.overdue === 'boolean') return order.overdue
  // Older servers have no flag. Compare factory dates, never device-local midnight.
  const due = String(order.dueDate).slice(0, 10)
  if (!/^\d{4}-\d{2}-\d{2}$/.test(due)) return false
  const date = new Date(due + 'T00:00:00Z')
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === due
    && due < new Date(Date.now() + 8 * 3600000).toISOString().slice(0, 10)
}

export function progressDepartments(order, departments) {
  if (!order) return []
  const progress = order.departmentProgress || {}
  if (order.flowStatus) {
    return Object.values(progress).filter(Boolean).sort((a, b) => a.seqNo - b.seqNo)
      .map((item) => ({ ...item, rowKey: item.stageId }))
  }
  return departments.map((department) => ({
    status: 'NOT_STARTED', ...department, ...progress[String(department.departmentId)], rowKey: department.departmentId,
  }))
}

export function formatDateTime(value) {
  if (!value) return '-'
  return String(value).replace('T', ' ').replace(/\.0+$/, '')
}

export function formatDate(value) {
  if (!value) return '-'
  return String(value).slice(0, 10)
}

export function formatQuantity(value, unitName, missing = '-') {
  if (value === null || value === undefined || value === '') return missing
  const number = Number(value)
  const text = Number.isFinite(number)
    ? number.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
    : String(value)
  return unitName ? `${text} ${unitName}` : text
}
