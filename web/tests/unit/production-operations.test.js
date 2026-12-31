import { describe,it,expect } from 'vitest'
import { kitLabel,money,subtotal,planningIssue } from '../../src/production-operations'
describe('生产统筹',()=>{
  it('没有需求、未核对、缺料和已齐分开显示',()=>{
    expect(kitLabel({})).toBe('待建清单')
    expect(kitLabel({items:1,unknowns:1})).toBe('待核实')
    expect(kitLabel({items:1,missingBom:1})).toBe('待核实')
    expect(kitLabel({items:1,shortages:1})).toBe('缺料 1 项')
    expect(kitLabel({items:1,pending:1})).toBe('替代待审')
    expect(kitLabel({items:1})).toBe('清单已齐')
  })
  it('已登记成本分位相加，未知保留空值',()=>{
    expect(subtotal({})).toBeNull()
    expect(money(subtotal({knownMaterial:'0.01',extraCost:'99999999999999999.09'}))).toBe('99,999,999,999,999,999.10')
  })
  it('排产受件数、工序与可用分钟约束',()=>{
    const o={flowStatus:'ACTIVE',quantity:100},s={planned:60,status:'BLOCKED'},d={capacity:480,used:450}
    expect(planningIssue(o,s,d,30,40)).toBe('')
    expect(planningIssue(o,s,d,30,41)).toContain('超过')
    expect(planningIssue(o,s,d,31,40)).toContain('产能')
    expect(planningIssue(o,{...s,status:'SKIPPED'},d,30,40)).toBeTruthy()
    expect(planningIssue(null,null,d,30,0,true)).toBe('')
  })
})
