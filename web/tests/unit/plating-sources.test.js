import { describe, expect, it } from 'vitest'
import {
  createSourceRequestGate, defaultPlatingColor, findSourceRow, initialSourceSelection, outboundBatchMeta,
  outboundBatchText, sourceKindLabel, sourceLineValid, sourceOptionLabel, sourceQuantityValid,
  sourceSelectionValid, syncSourceSelection
} from '../../src/plating-sources'

const stamping = {
  sourceBatch: 'ST-A', sourceKind: 'STAMPING_BATCH', sourceId: 71,
  batchQuantity: 40, remainingQuantity: 40, provisional: false, releasedAt: '2026-12-10T08:00:00'
}
const exception = {
  sourceBatch: 'BOX-1', sourceKind: 'EXCEPTION', sourceId: 92,
  batchQuantity: 25, remainingQuantity: 25, provisional: true, releasedAt: null
}
const synthetic = {
  sourceBatch: 'PL-8-1', sourceKind: 'SYNTHETIC', sourceId: null,
  batchQuantity: 30, remainingQuantity: 30, provisional: false, releasedAt: null
}

function row(sources, overrides = {}) {
  return {
    workorderId: 100, stageId: 8, attemptNo: 1, stageKey: 'BEFORE',
    stageCapacityQuantity: 40, sentQuantity: 0, remainingQuantity: 40,
    eligible: true, reason: '', outboundBatchNo: 1, sources, ...overrides
  }
}

describe('电镀来源批次选择', () => {
  it('来源类型与选项文案包含批次、类型、数量与放行时间', () => {
    expect(sourceKindLabel('STAMPING_BATCH')).toBe('冲压放行批次')
    expect(sourceKindLabel('EXCEPTION')).toBe('异常实收凭证')
    expect(sourceKindLabel('SYNTHETIC')).toBe('无冲压合成来源')
    expect(sourceKindLabel('UNKNOWN')).toBe('')
    expect(sourceOptionLabel(stamping)).toBe('ST-A · 冲压放行批次 · 已放行 40 件 · 剩余可外发 40 件 · 放行 2026-12-10 08:00')
    expect(sourceOptionLabel(exception)).toBe('BOX-1 · 异常实收凭证 · 已放行 25 件 · 剩余可外发 25 件')
    expect(sourceOptionLabel(null)).toBe('')
  })

  it('按订单编号匹配响应，兼容数字与字符串', () => {
    expect(findSourceRow([row([stamping], { workorderId: '100' })], 100)?.workorderId).toBe('100')
    expect(findSourceRow([row([stamping])], '100')?.workorderId).toBe(100)
    expect(findSourceRow([row([stamping])], 101)).toBeNull()
    expect(findSourceRow(null, 100)).toBeNull()
  })

  it('单候选自动带出且锁定，多候选默认空，零候选与不可发给出原因', () => {
    const single = initialSourceSelection(row([stamping]))
    expect(single).toMatchObject({
      sourceBatch: 'ST-A', sourceKind: 'STAMPING_BATCH', selectedRemaining: 40,
      sourcesError: '', outboundBatchNo: 1, sourcesLoading: false
    })
    expect(single.sources).toHaveLength(1)

    const multiple = initialSourceSelection(row([stamping, exception]))
    expect(multiple).toMatchObject({ sourceBatch: '', sourceKind: '', selectedRemaining: null, sourcesError: '' })
    expect(multiple.sources).toHaveLength(2)

    const kept = initialSourceSelection(row([stamping, exception]), 'BOX-1')
    expect(kept).toMatchObject({ sourceBatch: 'BOX-1', sourceKind: 'EXCEPTION', selectedRemaining: 25 })

    const empty = initialSourceSelection(row([], { eligible: false, reason: '当前没有可外发的来源批次（冲压未放行或已外发完）' }))
    expect(empty).toMatchObject({
      sources: [], sourcesError: '当前没有可外发的来源批次（冲压未放行或已外发完）',
      sourceBatch: '', sourceKind: '', selectedRemaining: null
    })

    const blocked = initialSourceSelection(row([stamping], { eligible: false, reason: '当前账号未分配到此电镀工序' }))
    expect(blocked.sourcesError).toBe('当前账号未分配到此电镀工序')
    expect(blocked.sourceBatch).toBe('')

    expect(initialSourceSelection(null).sourcesError).toBe('未能读取该订单的可用来源，请重试。')
  })

  it('切换来源后同步类型与剩余数量，未知来源清空', () => {
    const line = { ...row([stamping, synthetic]), sourceBatch: 'PL-8-1', quantity: '30' }
    expect(syncSourceSelection(line)).toMatchObject({ sourceKind: 'SYNTHETIC', remainingQuantity: 30 })
    expect(line).toMatchObject({ sourceKind: 'SYNTHETIC', selectedRemaining: 30 })

    line.sourceBatch = ''
    expect(syncSourceSelection(line)).toBeNull()
    expect(line).toMatchObject({ sourceKind: '', selectedRemaining: null })
  })

  it('校验来源已选择、加载完成且本次数量不超过来源剩余', () => {
    const line = { ...row([stamping]), sourceBatch: 'ST-A', quantity: '40' }
    expect(sourceSelectionValid(line)).toBe(true)
    expect(sourceQuantityValid(line)).toBe(true)
    expect(sourceLineValid(line)).toBe(true)

    expect(sourceSelectionValid({ ...line, sourceBatch: '' })).toBe(false)
    expect(sourceSelectionValid({ ...line, sourcesLoading: true })).toBe(false)
    expect(sourceSelectionValid({ ...line, sourcesError: '加载失败' })).toBe(false)
    expect(sourceSelectionValid({ ...line, sources: [] })).toBe(false)
    expect(sourceSelectionValid({ ...line, sourceBatch: 'ST-X' })).toBe(false)
    expect(sourceQuantityValid({ ...line, quantity: '41' })).toBe(false)
    expect(sourceQuantityValid({ ...line, quantity: '1.5' })).toBe(false)
    expect(sourceQuantityValid({ ...line, quantity: '0' })).toBe(false)
    expect(sourceQuantityValid({ ...line, sourceBatch: '' })).toBe(false)
  })

  it('过期响应按请求序号丢弃，重新打开弹窗会作废旧请求', () => {
    const gate = createSourceRequestGate()
    const first = gate.next()
    const second = gate.next()
    expect(gate.current(first)).toBe(false)
    expect(gate.current(second)).toBe(true)
    gate.invalidate()
    expect(gate.current(second)).toBe(false)
    expect(gate.current(gate.next())).toBe(true)
  })

  it('外发批次序号仅在正整数时显示，补做行显示补做批次', () => {
    expect(outboundBatchText(1)).toBe('第 1 批')
    expect(outboundBatchText('3')).toBe('第 3 批')
    expect(outboundBatchText(0)).toBe('')
    expect(outboundBatchText(undefined)).toBe('')
    expect(outboundBatchText(null)).toBe('')
    expect(outboundBatchText('abc')).toBe('')
    expect(outboundBatchText(1, true)).toBe('补做批次')
    expect(outboundBatchText(null, true)).toBe('补做批次')
    expect(outboundBatchText(2, false)).toBe('第 2 批')
  })

  it('外发电镀颜色默认优先订单电镀要求，已编辑或已清空时不覆盖', () => {
    expect(defaultPlatingColor({ platingRequirements: '古银' })).toBe('古银')
    expect(defaultPlatingColor({ platingColor: '金', platingRequirements: '古银' })).toBe('古银')
    expect(defaultPlatingColor({ platingColor: '金' })).toBe('金')
    expect(defaultPlatingColor({}, { platingRequirements: '亮镍' })).toBe('亮镍')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, { platingRequirements: '亮镍' })).toBe('亮镍')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, null, '金')).toBe('金')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, null, '  ')).toBe('古银')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, null, '', true)).toBe('')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, { platingRequirements: '亮镍' }, '', true)).toBe('')
    expect(defaultPlatingColor({ platingRequirements: '古银' }, null, '金', true)).toBe('金')
    expect(defaultPlatingColor({}, null, '', false)).toBe('')
    expect(defaultPlatingColor(null, null, '', false)).toBe('')
  })

  it('外发批次文案组合批次序号与外发单号', () => {
    expect(outboundBatchMeta(1, 'PL-001')).toBe('第 1 批 · 外发单 PL-001')
    expect(outboundBatchMeta(2, '')).toBe('第 2 批')
    expect(outboundBatchMeta(2, null)).toBe('第 2 批')
    expect(outboundBatchMeta(null, null, true)).toBe('补做批次')
    expect(outboundBatchMeta(1, 'PL-002', true)).toBe('补做批次 · 外发单 PL-002')
    expect(outboundBatchMeta(null, null)).toBe('')
    expect(outboundBatchMeta(0, 'PL-003')).toBe('外发单 PL-003')
  })
})
