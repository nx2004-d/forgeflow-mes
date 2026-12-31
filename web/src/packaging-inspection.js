export function packagingRejected(review, actual) {
  if (review.photoPass || actual === 0) return 0
  if (review.whole) return actual
  const count = Number(review.rejected)
  if (!Number.isSafeInteger(count) || count < 1 || count > actual)
    throw new Error('请填写 1 到 ' + actual + ' 之间的不良件数，或选择整批不通过')
  return count
}

export function resumeInspection(order, record, pending=null) {
  if (!record?.batchKey || String(order.workorderId) !== String(record.orderId)
      || String(order.stageId) !== String(record.stageId) || order.attemptNo !== record.attemptNo
      || !Number.isSafeInteger(record.quantity) || !Number.isSafeInteger(record.rejected)
      || record.rejected < 1 || record.rejected > record.quantity)
    throw new Error('待续交批次与当前工序不一致，请在质量中心刷新核对。')
  const source = record.source || {}
  if (pending && (pending.batchNo !== record.batchKey || pending.attemptNo !== record.attemptNo
      || (pending.resumeCheckId != null && String(pending.resumeCheckId) !== String(record.id))
      || pending.actual !== record.quantity || pending.photoPass !== false
      || (pending.rejected ?? pending.actual) !== record.rejected
      || pending.expected !== source.expected || pending.quantityPass !== source.quantityPass))
    throw new Error('本机待确认的品检记录与原表不一致，请先回到工作台核对原记录。')
  const difference = source.expected == null ? 0 : record.quantity - source.expected
  return {
    batchNo:record.batchKey, expected:source.expected ?? '', photoPass:false,
    quantityPass:source.quantityPass ?? null, reason:pending?.reason ?? source.reason ?? '',
    pending:pending ? { ...pending, resumeCheckId:record.id } : null,
    variance:difference ? (difference > 0 ? 'excess' : 'shortage') : null,
    difference:Math.abs(difference) || '', whole:record.quantity === record.rejected,
    rejected:record.rejected, resume:{ id:record.id, actual:record.quantity, rejected:record.rejected, missing:source.expected == null }
  }
}
