import { dateText, number, qty } from './plating-records'

export const SOURCE_KINDS = ['STAMPING_BATCH', 'EXCEPTION', 'SYNTHETIC']

const sourceKindLabels = {
  STAMPING_BATCH: '冲压放行批次',
  EXCEPTION: '异常实收凭证',
  SYNTHETIC: '无冲压合成来源'
}

export function sourceKindLabel(kind) {
  return sourceKindLabels[kind] || ''
}

export function validBatchNo(value) {
  const parsed = Number(value)
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : 0
}

export function outboundBatchText(value, isRemake = false) {
  if (isRemake) return '补做批次'
  const batchNo = validBatchNo(value)
  return batchNo ? `第 ${batchNo} 批` : ''
}

export function outboundBatchMeta(batchNo, dispatchNo, isRemake = false) {
  return [
    outboundBatchText(batchNo, isRemake),
    dispatchNo ? '外发单 ' + dispatchNo : ''
  ].filter(Boolean).join(' · ')
}

export function defaultPlatingColor(order, source = null, current = '', edited = false) {
  const value = String(current ?? '')
  if (edited || value.trim()) return value
  return String(source?.platingRequirements ?? order?.platingRequirements ?? order?.platingColor ?? '').trim()
}

export function sourceOptionLabel(source) {
  if (!source || source.sourceBatch == null || source.sourceBatch === '') return ''
  const parts = [
    String(source.sourceBatch),
    sourceKindLabel(source.sourceKind),
    `已放行 ${qty(source.batchQuantity)} 件`,
    `剩余可外发 ${qty(source.remainingQuantity)} 件`
  ]
  const released = dateText(source.releasedAt)
  if (released) parts.push(`放行 ${released}`)
  return parts.filter(Boolean).join(' · ')
}

export function findSourceRow(rows, workorderId) {
  if (!Array.isArray(rows)) return null
  return rows.find(row => String(row?.workorderId ?? '') === String(workorderId ?? '')) || null
}

export function initialSourceSelection(row, currentBatch = '') {
  const outboundBatchNo = validBatchNo(row?.outboundBatchNo) || null
  if (!row) {
    return {
      sources: [], sourcesLoading: false, sourcesError: '未能读取该订单的可用来源，请重试。',
      sourceBatch: '', sourceKind: '', selectedRemaining: null, outboundBatchNo: null
    }
  }
  const sources = Array.isArray(row.sources)
    ? row.sources.filter(source => source && source.sourceBatch != null && source.sourceBatch !== '')
    : []
  let sourcesError = ''
  if (row.eligible === false) sourcesError = String(row.reason || '当前订单不可外发。')
  else if (!sources.length) sourcesError = String(row.reason || '当前订单没有可用来源批次。')
  const existing = sources.find(source => source.sourceBatch === currentBatch)
  const selected = sourcesError ? null : existing || (sources.length === 1 ? sources[0] : null)
  return {
    sources,
    sourcesLoading: false,
    sourcesError,
    sourceBatch: selected ? selected.sourceBatch : '',
    sourceKind: selected ? selected.sourceKind : '',
    selectedRemaining: selected ? number(selected.remainingQuantity) : null,
    outboundBatchNo
  }
}

export function selectedSource(line) {
  if (!line || !Array.isArray(line.sources) || typeof line.sourceBatch !== 'string') return null
  return line.sources.find(source => source.sourceBatch === line.sourceBatch) || null
}

export function syncSourceSelection(line) {
  const source = selectedSource(line)
  line.sourceKind = source ? source.sourceKind : ''
  line.selectedRemaining = source ? number(source.remainingQuantity) : null
  return source
}

export function sourceSelectionValid(line) {
  if (!line || line.sourcesLoading || line.sourcesError) return false
  if (!Array.isArray(line.sources) || !line.sources.length) return false
  return Boolean(selectedSource(line))
}

export function sourceQuantityValid(line) {
  const quantity = Number(line?.quantity)
  if (!Number.isSafeInteger(quantity) || quantity < 1) return false
  const source = selectedSource(line)
  return Boolean(source) && quantity <= number(source.remainingQuantity)
}

export function sourceLineValid(line) {
  return sourceSelectionValid(line) && sourceQuantityValid(line)
}

/** Keeps only the newest dispatch-sources request; closing the dialog or reopening discards stale replies. */
export function createSourceRequestGate() {
  let sequence = 0
  return {
    next() { sequence += 1; return sequence },
    current(value) { return value === sequence },
    invalidate() { sequence += 1 }
  }
}
