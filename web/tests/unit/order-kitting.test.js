import { describe, it, expect } from 'vitest'
import { quantity, state, start, problem } from '../../src/order-kitting'

describe('工单齐套', () => {
  const item = { id:'7', revision:1, material:'铜板', materialCode:'A1', unit:'片', requiredQty:'10.0000', ledgerQty:'100', owner:'仓管' }
  it('台账不能替代本单实测，零实测表示缺料', () => {
    expect(state(item)).toBe('待实测')
    expect(state({...item,confirmedQty:'0',shortage:'10.0000'})).toBe('缺 10片')
    expect(state({...item,confirmedQty:'10',shortage:'0'})).toBe('数量已足')
    expect(state({...item,confirmedQty:'10',shortage:'0',substitutionStatus:'PENDING'})).toBe('替代待确认')
    expect(quantity(null)).toBe('未知')
    expect(quantity('100000000001.0500')).toBe('100000000001.05')
  })
  it('BOM 登记只带需求，必须补责任与依据', () => {
    const form = start('create',{...item,bomLineId:'12'})
    expect(form.bomLineId).toBe('12')
    expect(form).not.toHaveProperty('ledgerQty')
    expect(problem(form)).toContain('责任')
    form.owner = '仓管'
    expect(problem(form)).toContain('凭证')
    form.evidence = '单据123'
    expect(problem(form)).toBe('')
    form.requiredQty = '0'
    expect(problem(form)).toContain('需求量')
  })
  it('实物必须重测，实际成本留空表示未知', () => {
    const form = start('verify',{...item,confirmedQty:'3'})
    form.evidence = '盘点单ABC'
    expect(problem(form)).toContain('实测')
    form.confirmedQty = '0'
    expect(problem(form)).toBe('')
    form.actualCost = '1.234'
    expect(problem(form)).toContain('实际总额')
  })
  it('替代要求新旧批次，确认动作不能篡改审批内容', () => {
    const form = start('apply',item)
    Object.assign(form,{ substitute:'铁板', oldScope:'批次A', evidence:'审批单' })
    expect(problem(form)).toContain('批次')
    form.newScope = '批次B'
    expect(problem(form)).toBe('')
    expect(start('approve',{...item,...form})).toEqual({action:'approve',id:'7',revision:1,evidence:''})
  })
})
