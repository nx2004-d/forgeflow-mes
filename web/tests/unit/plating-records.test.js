import { describe, expect, it } from 'vitest'
import { eventText, handoffStatus, withReturnTotals } from '../../src/plating-records'

describe('电镀回货与交接记录', () => {
  it('优先使用服务端汇总，包括零值，缺失字段再按明细相加', () => {
    const row = {
      totals: { returnedQuantity: 0, firstPendingQuantity: 0 },
      lines: [
        { returnedQuantity: 5, pendingReturnQuantity: '3', pendingReplateQuantity: 1 },
        { pendingReturnQuantity: 4, pendingReplateQuantity: '未知' }
      ]
    }
    expect(withReturnTotals(row)).toMatchObject({
      returnedQuantity: 0, pendingReturnQuantity: 7, pendingReplateQuantity: 1,
      firstPendingQuantity: 0, pendingInspectionQuantity: 0, handedOffQuantity: 0, handoffReviewQuantity: 0
    })
    expect(row).not.toHaveProperty('pendingReturnQuantity')
  })

  it('首次未回缺失时沿用待回数量，空明细默认为零', () => {
    expect(withReturnTotals({ totals: { pendingReturnQuantity: 8 } }).firstPendingQuantity).toBe(8)
    expect(withReturnTotals({ lines: null }).firstPendingQuantity).toBe(0)
  })

  it('待交接记录按订单和明细上的路线信息显示状态', () => {
    const ready = { rowType: 'READY', lines: [{}] }
    expect(handoffStatus(ready)).toBe('路线待确认')
    expect(handoffStatus({ ...ready, nextStageName: '上色' })).toBe('合格待交接')
    expect(handoffStatus({ ...ready, nextStageName: '上色', routeIssue: true })).toBe('路线待确认')
  })

  it('交接差额优先于已确认状态', () => {
    const confirmed = { status: 'CONFIRMED' }
    expect(handoffStatus({ ...confirmed, lines: [{ handoffReviewQuantity: '2' }] })).toBe('交接待核对')
    expect(handoffStatus(confirmed)).toBe('已确认')
    expect(handoffStatus({})).toBe('待接收方确认')
  })

  it('更正历史保留零值、原因和备注，损坏的详情沿用事件名', () => {
    const event = { eventType: 'CORRECTION_APPLIED', details: '{"oldValue":0,"newValue":2,"reason":"复点"}' }
    expect(eventText(event)).toBe('更正生效 · 原值 0 → 2 · 复点')
    expect(eventText({ ...event, remark: '已核对' })).toBe('更正生效 · 已核对')
    expect(eventText({ ...event, details: '{' })).toBe('更正生效')
  })
})
