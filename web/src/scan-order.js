import { actionChoices, actionLabels, lotStates } from './lot-actions.js'

export function scanTarget(raw) {
  if (typeof raw !== 'string' || raw.length > 1024) return null
  let value = raw.trim(), serial = /^\d+$/.test(value)
  if (/^(?:https?:\/\/|\/scan\/upload\?)/i.test(value)) {
    let url
    try { url = new URL(value, 'https://forgeflow.invalid') } catch { return null }
    if (url.pathname !== '/scan/upload' || url.username || url.password || url.hash) return null
    const entries = [...url.searchParams].filter(([key]) => /^(?:orderNo|serialNo|code|orderCode)$/i.test(key))
    if (entries.length !== 1 || !['orderNo','serialNo'].includes(entries[0][0])) return null
    serial = entries[0][0] === 'serialNo'
    value = entries[0][1].trim()
  }
  if (serial) return /^\d{1,18}$/.test(value) && /[1-9]/.test(value) ? { serialNo:value } : null
  return /^[\p{L}\p{Nd}][\p{L}\p{Nd}._/-]{0,127}$/u.test(value) ? { orderNo:value } : null
}

function matches(row, target) {
  if (!row || (row.payload && row.orderNo && row.payload !== row.orderNo)) throw new Error(mismatch)
  if (target.orderNo) return (row.payload || row.orderNo) === target.orderNo
  const serial = row.serialNo
  return (typeof serial === 'string' || Number.isSafeInteger(serial)) &&
    String(serial).replace(/^0+/, '') === target.serialNo.replace(/^0+/, '')
}

const mismatch = '查到多个结果或编号不一致，请核对实物标签后重新查询。'
export function exactLot(data, target) {
  if (Array.isArray(data) && !data.length) return null
  const row = data?.[0]
  if (!Array.isArray(data) || data.length !== 1 || !row || !matches(row, target) ||
      !/^[1-9]\d*$/.test(row.workorderId) || !Number.isSafeInteger(Number(row.workorderId))) throw new Error(mismatch)
  return row
}

export async function lookupLot(get, target) {
  const query = target.serialNo ? {search:target.serialNo} : target
  const {data} = await get('/mes/routes/lots', query)
  return exactLot(data, target)
}

export function coloringScanMatch(data, target) {
  if (!Array.isArray(data?.rows) || data.rows.length !== Number(data.total)) throw new Error(mismatch)
  const rows = data.rows.filter(row => matches(row, target))
  if (rows.length > 1) throw new Error(mismatch)
  return rows[0] || null
}

export function scanError(error) {
  const message = error.message || ''
  if (error.code === 403) return '无权限查看本单，请联系主管核对岗位。' + message
  if (error.code === 404) return '订单不存在或不在可见范围，请核对编号。' + message
  if (error.code === 0) return '网络中断，未提交任何操作。恢复后请重新查询。'
  return message || '识别失败，请重新拍照或手动查询。'
}

export function scanSummary(order) {
  const lots = (order.lots || []).filter(row => row.canRead !== false)
  const actions = [...new Set([order, ...lots, ...(order.issues || [])].flatMap(row => actionChoices(row, order)))]
  const done = ['CLOSED','SHIPPED','WAIT_CLOSE','CANCELED'].includes(order.flowStatus)
  const next = actions.map(key => actionLabels[key]).join('、')
  let reason = ''
  if (done) reason = '已处理，生产已结束。请核对历史记录。'
  else if (!next) {
    reason = lots[0]?.reason || order.reason || '请联系主管核对派单和岗位。'
    if (!lots.length && /等待前序|等待上道/.test(reason)) reason = '未到本工序或尚未分派。' + reason
  }
  return {
    next:done ? '' : next, reason,
    batches:lots.map(row => ({
      id:row.lotId, label:row.batchNo || 'B' + row.lotId, stage:row.name,
      quantity:row.quantity, state:lotStates[row.state] || row.state
    }))
  }
}
