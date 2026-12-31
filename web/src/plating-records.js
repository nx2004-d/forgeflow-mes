const batchKindLabels = { BULK:'大货', SAMPLE:'样品' }
const eventLabels = {
  SENT:'登记外发', DISPATCH_CREATED:'创建外发单', RETURNED:'签收回货', REPLATE_SENT:'安排返镀',
  REPLATE_RETURNED:'签收返镀回货', INSPECTED:'记录质检', HANDOFF_CREATED:'发起交接',
  HANDOFF_LINE_RECEIVED:'确认实收', HANDOFF_REVIEW_REQUIRED:'交接待核对', HANDOFF_REVIEW_NOTED:'记录差额核对',
  HANDOFF_CONFIRMED:'保存交接状态', CORRECTION_PENDING:'申请更正', CORRECTION_APPLIED:'更正生效',
  CORRECTION_REJECTED:'更正未通过', ROUTE_CONFIRMED:'确认下一工序', SUPERVISOR_DECISION_RECORDED:'记录主管决定',
  SHORTAGE_RESOLVED:'处理首次未回', RETURN_PHOTO_UPLOADED:'上传回货凭证', REMAKE_DISPATCH_CREATED:'登记补做'
}

export const unassignedReceiptHint = '此交接未指定签收人。请主管核对交接编号、工序和实际收货人，由有权限的收货人本人核实数量后签收。'
export function cleanRows(list) { return Array.isArray(list) ? list : [] }
export function number(value) { const parsed = Number(value); return Number.isFinite(parsed) ? parsed : 0 }
export function batchKindLabel(value) { return batchKindLabels[value] || '—' }
export function handoffStatus(row) {
  if (row.rowType === 'READY') return row.routeIssue || row.lines?.every(line => line.routeIssue || !line.nextStageName && !row.nextStageName) ? '路线待确认' : '合格待交接'
  if (number(row.handoffReviewQuantity) > 0 || row.lines?.some(line => number(line.handoffReviewQuantity) > 0)) return '交接待核对'
  return row.status === 'CONFIRMED' ? '已确认' : '待接收方确认'
}
export function dateText(value) {
  return typeof value === 'string' ? value.replace('T',' ').slice(0,16) : ''
}
export function eventText(event) {
  const label = eventLabels[event.eventType] || '记录更新'
  if (event.remark) return label + ' · ' + event.remark
  try {
    const cause = typeof event.details === 'string' ? JSON.parse(event.details) : event.details
    if (cause?.oldValue != null && cause?.newValue != null) {
      return [label, '原值 ' + cause.oldValue + ' → ' + cause.newValue, cause.reason].filter(Boolean).join(' · ')
    }
    return [label, cause?.note || cause?.reason || cause?.remark].filter(Boolean).join(' · ')
  } catch {
    return label
  }
}
export function withReturnTotals(row) {
  const lines = cleanRows(row.lines)
  const keys = ['returnedQuantity', 'pendingReturnQuantity', 'pendingInspectionQuantity', 'handedOffQuantity', 'handoffReviewQuantity', 'pendingReplateQuantity']
  const totals = Object.fromEntries(keys.map(key => [
    key, row.totals?.[key] ?? lines.reduce((sum, line) => sum + number(line[key]), 0)
  ]))
  return { ...row, ...totals, firstPendingQuantity:row.totals?.firstPendingQuantity ?? totals.pendingReturnQuantity }
}
export function qty(value) { return number(value).toLocaleString('zh-CN') }
