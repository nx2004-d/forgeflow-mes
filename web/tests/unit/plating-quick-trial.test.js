import { describe, expect, it } from 'vitest'
import { sampleLots, snapshot, commit, restore, findLots } from '../../trials/plating/model.js'

const lots = sampleLots('490001')
const [single, a, b] = lots
const send = { mode: 'all', supplier: '甲厂' }
const part = { ...send, mode: 'partial', qty: '15' }
const apply = (log, lot, form, version = log.length) => commit(lot, log, form, version, 1000)

describe('电镀试用 | 同一来源批次接收与外发', () => {
  it('整批只记一次，同时记录接收和外发，不能重发', () => {
    const initial = []
    const log = apply(initial, single, send)
    expect(initial).toHaveLength(0)
    expect(log).toMatchObject([{ source:single.source, accepted:40, sent:40, supplier:'甲厂' }])
    expect(snapshot(single, log)).toMatchObject({ remaining:0, accepted:40, sent:40 })
    expect(() => apply(log, single, send)).toThrow(/外发完/)
    expect(() => apply(log, single, send, 0)).toThrow(/变化/)
  })
  it('整收分发，继续外发仅登记剩余数量，锁定首次电镀厂', () => {
    const log = apply([], single, part)
    expect(snapshot(single, log)).toMatchObject({ accepted:40, sent:15, remaining:25 })
    expect(() => apply(log, single, { ...send, supplier:'乙厂' })).toThrow(/首次/)
    expect(() => apply(log, single, { ...part, qty:26 })).toThrow()
    expect(apply(log, single, send)[1]).toMatchObject({ accepted:0, sent:25, source:single.source })
    expect(() => apply(log, single, { mode:'receive' })).toThrow(/已接收/)
  })
  it('仅接收无需厂名，外发时才绑定', () => {
    const log = apply([], single, { mode:'receive', supplier:'未选' })
    expect(snapshot(single, log)).toMatchObject({ accepted:40, sent:0, remaining:40, supplier:'' })
    expect(apply(log, single, part)[1]).toMatchObject({ accepted:0, sent:15 })
    expect(() => apply(log, single, { mode:'hold', reason:'图案不对' })).toThrow()
  })
  it.each(['', '0', '-1', '1.5', '2e1', '40', '41', ' 1', 'NaN'])('拒绝无效部分外发量 %s', qty => {
    expect(() => apply([], single, { ...part, qty })).toThrow()
  })
  it('未选厂、空白、未知操作均不产生接收记录', () => {
    const log = []
    for (const invalid of [{ mode:'all' }, { ...send, supplier:'  ' }, { mode:'bypass' }]) {
      expect(() => apply(log, single, invalid)).toThrow()
    }
    expect(log).toEqual([])
  })
  it('实物异常只记暂扣，不能误点接收或外发', () => {
    expect(() => apply([], single, { mode:'hold', reason:' ' })).toThrow()
    const log = apply([], single, { mode:'hold', reason:'件数不对' })
    expect(snapshot(single, log)).toMatchObject({ hold:'件数不对', accepted:0, sent:0 })
    expect(() => apply(log, single, send)).toThrow(/暂扣/)
    expect(() => apply(log, single, { mode:'receive' })).toThrow()
  })
  it('多批须明确选择，分别扣减，同一单沿用首家电镀厂', () => {
    expect(findLots(lots, a.serial)).toEqual([a,b])
    expect(findLots(lots, b.source)).toEqual([b])
    expect(findLots(lots, '/plating?batch='+a.source)).toEqual([a])
    expect(findLots(lots, '/scan/upload?orderNo='+single.serial)).toEqual([single])
    expect(findLots(lots, '4900')).toEqual([])
    expect(findLots(lots, 'https://invalid.test/?next=490001')).toEqual([])
    const log = apply([], a, send)
    expect(snapshot(b, log)).toMatchObject({ accepted:0, sent:0, remaining:b.qty, supplier:'甲厂' })
    expect(snapshot(single, log).supplier).toBe('')
    expect(() => apply(log, b, { ...send, supplier:'乙厂' })).toThrow()
  })
  it('刷新恢复已核对的试用记录，拒绝损坏或重复的记录', () => {
    const log = apply(apply([], single, part), single, send)
    expect(restore(lots, JSON.stringify(log))).toEqual(log)
    expect(restore(lots, null)).toEqual([])
    expect(() => restore(lots, JSON.stringify([...log,...log]))).toThrow()
    expect(() => restore(lots, JSON.stringify([{...log[0],source:'unknown'}]))).toThrow()
    expect(() => restore(lots, 'invalid')).toThrow()
  })
})
