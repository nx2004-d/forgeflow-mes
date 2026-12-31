import { describe, expect, it } from 'vitest'
import { boxIssue, boxBalance } from '../../src/box-trace.js'

const state = {
  batches: [{ id: 3, remaining: 10 }, { id: 4, remaining: 20 }],
  receipts: [{ id: 9, remaining: 12 }], history: [{ boxNo: 'A' }]
}
const line = { batchId: 3, handoffLineId: 9, quantity: 8 }
const other = { ...line, batchId: 4 }
const issue = (...rows) => boxIssue(state, null, 'b', rows, '')
describe('逐箱来源', () => {
  it('跨包装批合箱，分别检查总放行量与共用实收量', () => {
    expect(issue(line, { ...other, quantity: 4 })).toBe('')
    expect(issue(line, other)).toContain('上游签收合计超出余量 4')
    expect(issue(line, line)).toContain('包装批次合计超出余量 6')
    expect(issue({ ...line, quantity: 0.2 })).toContain('正整数')
  })
  it('必须显式选择来源待核对，失效签收不能继续使用', () => {
    expect(issue(line, { ...other, handoffLineId: null })).toBe('')
    expect(issue({ ...line, handoffLineId: '' })).toContain('重新选择')
    expect(issue({ ...line, handoffLineId: 7 })).toContain('重新选择')
  })
  it('更正时归还本箱，保留其他箱占用，核对原因及出货锁定', () => {
    const previous = { lines: [line] }
    const updated = [{ ...line, quantity: 18 }]
    expect(boxIssue(state, null, 'a', [line], '')).toContain('已使用')
    expect(boxIssue(state, previous, 'a', updated, '')).toContain('原因')
    expect(boxIssue(state, previous, 'a', updated, '换箱')).toBe('')
    expect(boxBalance(state.batches, 'batchId', previous.lines, updated).get(3)).toBe(0)
    expect(boxIssue({ ...state, blockedReason: '已出货' }, previous, 'a', updated, '换箱')).toBe('已出货')
  })
})
