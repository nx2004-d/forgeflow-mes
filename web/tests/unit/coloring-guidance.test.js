import { describe, expect, it } from 'vitest'
import { coloringReceiptSummary, hasPlatingTask, platingGuidance } from '../../src/coloring-guidance'

const pending = { platingPending: true, platingOrderQuantity: 120, assignmentSummary: { total: 80 } }
const blockers = (...kinds) => kinds.map(kind => ({ kind, quantity: 2 }))

describe('上色分批收料提示', () => {
  it.each(['DISPATCH', 'RETURN', 'INSPECTION', 'REPLATE', 'REPLATE_RETURN', 'REINSPECTION', 'HANDOFF'])('待交接时统一显示已收和订单差额（%s）', kind => {
    const summary = coloringReceiptSummary({ ...pending, platingBlockers: blockers(kind) })
    expect(summary.title).toBe('已收 80/120 件')
    expect(summary.status).toBe('与订单相差 40 件')
    expect(summary.note).toContain('可先安排已收材料作业')
    expect(summary.receiptQuantity).toBe(0)
  })
  it('多工序待处理不会推断待交接数量，待签收量独立呈现', () => {
    const summary = coloringReceiptSummary({ ...pending, platingBlockers: blockers('RETURN', 'CONFIRM', 'INSPECTION') })
    expect(summary.status).toBe('与订单相差 40 件')
    expect(summary.receiptQuantity).toBe(2)
    expect(summary.hints.map(hint => hint.kind)).toEqual(['CONFIRM', 'INSPECTION', 'RETURN'])
  })
  it.each(['HANDOFF_REVIEW', 'DEFECT'])('交接异常需要主管核对（%s）', kind => {
    expect(coloringReceiptSummary({ ...pending, platingBlockers: blockers(kind) }).status).toBe('工序状态待主管核对')
  })
  it('全部或超量已收但仍不能推进时提示主管核对，不显示具体前序工序', () => {
    for (const total of [120, 121]) {
      const summary = coloringReceiptSummary({ ...pending, assignmentSummary: {total}, upstreamPendingStage:{workshopName:'冲压品检'} })
      expect(summary.status).toBe('工序状态待主管核对')
      expect(JSON.stringify(summary)).not.toContain('冲压品检')
    }
  })
  it('齐套按服务端标记判断，认可已核准的少交情形', () => {
    expect(coloringReceiptSummary({ ...pending, platingPending: false })).toBeNull()
  })
  it('列表使用已收件数，不依赖详情分工摘要', () => {
    expect(coloringReceiptSummary({platingPending:true, orderQuantity:120, receivedQty:80}).title).toBe('已收 80/120 件')
  })
  it('尚无实收时提示收料，缺少数量时不推断具体缺口', () => {
    expect(coloringReceiptSummary({ ...pending, assignmentSummary:{total:0} }).note).toContain('收到材料后')
    const summary = coloringReceiptSummary({platingPending:true, platingOrderQuantity:120, platingBlockers:[null,{kind:'CONFIRM',quantity:0}]})
    expect(summary.title).toBe('等待交接完成')
    expect(summary.receiptQuantity).toBe(0)
    expect(summary.hints).toEqual([])
  })
})

describe('上色交接卡点', () => {
  it.each([
    ['DISPATCH', '未外发'], ['RETURN', '未回货'], ['INSPECTION', '待质检'],
    ['REPLATE', '待返镀'], ['REPLATE_RETURN', '未回货'], ['REINSPECTION', '待复检'],
    ['HANDOFF', '待交接'], ['CONFIRM', '待签收'], ['HANDOFF_REVIEW', ''], ['DEFECT', '不合格']
  ])('%s 说清具体工序、件数和负责的人', (kind, label) => {
    const [hint] = platingGuidance({ ...pending, platingBlockers: blockers(kind) })
    expect(hint.quantity).toBe(2)
    expect(hint.title).toContain('2 件' + label)
    if (kind === 'INSPECTION' || kind === 'REINSPECTION') expect(hint.next).toContain('电镀质检员')
    else expect(hint.next).toMatch(/电镀员|收料员|主管/)
  })

  it('同时卡在几步时分别显示，不合计不同阶段的数量', () => {
    const hints = platingGuidance({ ...pending, platingOrderQuantity: 122, platingBlockers: blockers('RETURN', 'CONFIRM') })
    expect(hints.map(hint => hint.title)).toEqual(['上色还有 2 件待签收', '电镀还有 2 件未回货'])
  })

  it('电镀入口只指向有权查看的真实待办', () => {
    expect(hasPlatingTask(blockers('UNKNOWN', 'DEFECT', 'HANDOFF_REVIEW', 'HANDOFF', 'CONFIRM'), true)).toBe(false)
    expect(hasPlatingTask(blockers('INSPECTION', 'REINSPECTION', 'REPLATE'), false)).toBe(false)
    expect(hasPlatingTask(blockers('INSPECTION'), true)).toBe(true)
    expect(hasPlatingTask(blockers('REPLATE', 'RETURN'), false)).toBe(true)
    expect(hasPlatingTask(blockers('DISPATCH', 'REPLATE_RETURN'), false)).toBe(true)
  })

  it('交接完成后忽略过期原因', () => {
    expect(platingGuidance({ ...pending, platingPending: false, platingBlockers: blockers('INSPECTION') })).toEqual([])
  })

  it('明细不足时只展示整单和实收，不能推断少货或待质检', () => {
    const invalid = [null, ...blockers('OTHER'), { kind: 'INSPECTION', quantity: -1 }, { kind: 'CONFIRM', quantity: 0 }]
    const job = { ...pending, assignmentSummary: { total: 118 }, platingBlockers: invalid }
    expect(platingGuidance(job)).toEqual([])
    expect(coloringReceiptSummary(job)).toMatchObject({ title: '已收 118/120 件', hints: [], receiptQuantity: 0 })
    expect(coloringReceiptSummary({ ...job, platingOrderQuantity: 110 })).toMatchObject({
      title: '已收 118/110 件', status: '工序状态待主管核对', hints: []
    })
  })
})
