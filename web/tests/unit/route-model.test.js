import {describe,it,expect} from 'vitest'
import {matchSheet,matchTemplate,templateExtras,groups,returnTargets,quantityIssue,codeOf} from '../../src/route-model'

describe('production route selection',()=>{
  it('keeps non-target orders unchanged and flags unclear material or craft',()=>{
    const read=(processRequirements,materialDescription)=>matchSheet({processRequirements,materialDescription})
    expect(read('电镀','铜').relevant).toBe(false)
    expect(read('烤漆或仿珐琅','铁/铜')).toMatchObject({relevant:true,craft:'',material:''})
    expect(read('烤漆，不需要印刷','锌合金')).toMatchObject({craft:'烤漆',material:'锌合金',print:false})
    expect(read('不要烤漆','铜片')).toMatchObject({craft:'',material:''})
    expect(read('仿珐琅','铁片/镀铜').material).toBe('')
    expect(matchSheet({processRequirements:'烤漆',productionInstructions:'免uv印刷'}).print).toBe(false)
    expect(matchSheet({processRequirements:'烤漆 无需印刷',remark:'丝印'}).print).toBeNull()
    for (const noun of ['丝印','喷印','移印','数码印','uv']) expect(matchSheet({productionInstructions:noun}).print).toBe(true)
    expect(read('仿珐琅 + 印刷','铝')).toMatchObject({material:'铝',print:true})
  })
  it('selects by method and print, preserving extras when reusing a mould',()=>{
    const t={craft:'仿珐琅',method:'压模',print:true,enabled:true,extras:[{afterCode:codeOf('002'),name:'喷砂',workshopId:4}]}
    const spec={craft:t.craft,material:'铝',print:true,reuse:true}
    expect(matchTemplate([{...t,enabled:false},t],spec)).toBe(t)
    expect(matchTemplate([t],{...spec,material:'压合金'})).toBeUndefined()
    expect(templateExtras(t,true)[0].afterCode).toBe(codeOf('001'))
    expect(t.extras[0].afterCode).toBe(codeOf('002'))
    expect(groups(spec).map(g=>g.code)).toEqual(['001','005','026','009','017','021'].map(codeOf))
    expect(groups({craft:'烤漆',material:'锌合金'}).map(g=>g.code)).toEqual(['001','002','025','009','026','021'].map(codeOf))
  })
  it('only returns executed group starts',()=>{
    const stages=['001','002','008','009','011','013','014','026','020'].map((code,stageId)=>({stageId,code:codeOf(code),status:stageId===1?'SKIPPED':'DONE'}))
    expect(returnTargets({currentStageId:7,stages}).map(s=>s.stageId)).toEqual([0,2,4,7])
  })
  it('reports the real gap and department',()=>{
    expect(quantityIssue(800,{'累计外发':800,'累计实收':790,'合格':790})).toContain('累计实收少10 件')
    expect(quantityIssue(800,{'交接':801})).toContain('多1 件')
    expect(quantityIssue(800,{'交接':800})).toBe('')
  })
})
