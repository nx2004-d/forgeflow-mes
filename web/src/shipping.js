export const carriers = { FEDEX:'FedEx', UPS:'UPS' }
export function customerStatus(status) {
  return ({ PENDING:'已发货，待客户确认', CLOSED:'业务员已关单', AFTER_SALES:'售后处理中',
    LEGACY:'历史关单，客户确认记录待核' })[status] || '客户确认状态待核'
}

export function initialShippedQuantity(order) {
  if (order?.canShip !== true || order.stageStatus === 'BLOCKED' || !Number.isSafeInteger(order.version)) return ''
  const boxed = Number(order.boxedQuantity)
  const qualified = Number(order.qualifiedQuantity)
  return Number.isSafeInteger(boxed) && boxed > 0 && boxed === Number(order.quantity)
    && Number.isSafeInteger(qualified) && qualified >= boxed ? boxed : ''
}

export function shipmentIssue(order, draft) {
  if (!order || order.stageStatus === 'BLOCKED' || order.canShip === false) {
    return order?.blockedReason || '包装品检尚未完成。请包装负责人核对交接、完成品检和装箱后重新查询。'
  }
  if (order.canShip !== true || !Number.isSafeInteger(order.version)) return '发货状态待核，请刷新订单。'
  const quantity = Number(order.quantity)
  if (!Number.isSafeInteger(quantity) || quantity <= 0) return '订购量待核，请开单员核实后刷新订单。'
  const steps = []
  for (const [name, count] of [['终检合格',order.qualifiedQuantity],['装箱',order.boxedQuantity]]) {
    if (count == null || !Number.isSafeInteger(Number(count)) || Number(count) < 0) steps.push(name + '数待核，请包装负责人核实。')
    else if (count < quantity) steps.push(name + '还差 ' + (quantity - count) + ' 件，请包装负责人核对后补齐。')
    else if (name === '装箱' && count > quantity) steps.push('装箱多出 ' + (count - quantity) + ' 件，请包装负责人核对留厂备用数量。')
  }
  if (!order.artworks?.length) steps.push('订单缺少图稿，请联系管理员补图后重新查询。')
  else if (!order.artworks.some(item => String(item.artworkId) === String(draft.artworkId)))
    steps.push('图稿未核对，请打开原图，核对后点“确认使用这张图稿”。')
  if (!Object.hasOwn(carriers, draft.carrier)) steps.push('请选择快递公司。')
  if (!draft.trackingNo?.trim()) steps.push('请填写运单号。')
  if (!Number.isSafeInteger(draft.shippedQuantity) || draft.shippedQuantity !== quantity)
    steps.push('请核对数量，实发须为 ' + quantity + ' 件，余量留厂备用。')
  if (!draft.recipient?.trim()) steps.push('请填写收件人。')
  if (!draft.address?.trim()) steps.push('请填写收件地址。')
  if (!/^[1-9]\d*$/.test(String(draft.photoId))) steps.push('请上传本次发货照片。')
  return steps.join('')
}

export function finalPhotoRequired(order, row) {
  if (!row || !(order?.remainingExpected > 0)) return false
  if (row.readyToRelease > 0) return !order.remainingInitial && row.readyToRelease >= order.remainingExpected
  const inspected = Number(row.expected)
  const released = Number(row.actual ?? inspected) - (row.photoPass ? 0 : Number(row.rejected || 0))
  return row.quantityPass === true && row.photoPass != null && (row.photoPass || (!row.whole && row.rejected > 0))
    && inspected >= (order.remainingInitial ?? order.remainingExpected) && released >= order.remainingExpected
}
