import { describe,expect,it,vi } from 'vitest'
import { budgetTypes,costDraft,costIssue,costJournal,costTypes,money } from '../../src/production-operations'

const order=()=>({id:15,costs:[{id:1,kind:'MACHINE',units:'2.1000',unitPrice:'0.0000'}],
  costVariance:{scopeVersion:'a'.repeat(64),budgetVersion:2,history:[
    {version:2,amounts:{MATERIAL:'0.00',MACHINE:'9999999999999999.99',OTHER:null}},
    {version:1,amounts:{OTHER:'12.00'}}
  ]}})
function storage(){
  const map=new Map()
  return {keys:()=>Array.from(map.keys()),getItem:key=>map.get(key),setItem:(key,v)=>map.set(key,v),removeItem:key=>map.delete(key)}
}

describe('生产统筹成本',()=>{
  it('负差异不到一元也保留负号，大额按分显示',()=>{
    expect(money('-0.01')).toBe('-0.01')
    expect(money('-19000000000000000.09')).toBe('-19,000,000,000,000,000.09')
    expect(money('0')).toBe('0.00')
    expect(money(null)).toBe('待核对')
  })
  it('一次填齐七键，零和未登记分开，预估不沿用上上版或过期范围',()=>{
    const o=order()
    const draft=costDraft(o,'costBudget')
    expect(Object.values(budgetTypes)).toEqual(['材料','人工','设备','外协','报废','返工','其他'])
    expect(Object.keys(draft.amounts)).toEqual(Object.keys(budgetTypes))
    expect(draft).toMatchObject({orderId:15,budgetVersion:2,amounts:{MATERIAL:'0.00',OTHER:'',LABOR:''}})
    expect(costIssue(draft,o)).toContain('依据')
    draft.note='整单核对'
    expect(costIssue(draft,o)).toBe('')
    for(const amount of ['-0.01','1e2','0.000','10000000000000000','1,000','NaN']){
      draft.amounts.REWORK=amount
      expect(costIssue(draft,o)).toContain('返工')
    }
    o.costVariance.history[0].stale=true
    expect(Object.values(costDraft(o,'costBudget').amounts).every(n=>n==='')).toBe(true)
    o.costVariance.budgetVersion++
    expect(costIssue(draft,o)).toContain('新版预估')
  })
  it('实际用量为正，单价可明确登记零，非材料类别可更正',()=>{
    const o=order(),entry=o.costs[0]
    const draft=costDraft(o,'cost',entry)
    expect(draft).toMatchObject({kind:'MACHINE',units:'2.1000',unitPrice:'0.0000',replacesId:1,note:''})
    expect(costIssue(draft,o)).toContain('更正原因')
    draft.note='返工工时'
    expect(costIssue({...draft,kind:'MATERIAL'},o)).toContain('齐套')
    for(const kind of Object.keys(costTypes))expect(costIssue({...draft,kind},o)).toBe('')
    for(const units of ['','0','0.0000','-1','1e3','1.12345','1000000000'])
      expect(costIssue({...draft,units},o)).toContain('用量')
    expect(costIssue({...draft,units:'0.0001',unitPrice:'999999999.9999'},o)).toBe('')
    for(const unitPrice of ['','-0.0001','1.00001','1000000000'])
      expect(costIssue({...draft,unitPrice},o)).toContain('单价')
    const cancel=costDraft(o,'voidCost',entry)
    expect(costIssue(cancel,o)).toContain('冲销原因')
    entry.voidAt='2026-12-30'
    expect(costIssue(draft,o)).toContain('原费用已变更')
    expect(costIssue(cancel,o)).toContain('原费用已变更')
    expect(costIssue(draft,{...o,id:16})).toContain('工单')
    o.costVariance.scopeVersion='b'.repeat(64)
    expect(costIssue(draft,o)).toContain('核算范围')
  })
  it('断网仅暂存操作号和摘要，同单同人原内容重试，跨单和替换金额不发送',async()=>{
    const store=storage(),journal=costJournal(store,1,15)
    const body={...costDraft(order(),'costBudget'),note:'敏感的调整依据'}
    const client=vi.fn().mockRejectedValueOnce({uncertain:true}).mockResolvedValue({code:200})
    await expect(journal.send(client,body)).rejects.toMatchObject({uncertain:true})
    expect(store.keys()).toHaveLength(1)
    const [key]=store.keys()
    expect(key).toMatch(/^forgeflow-v3-operation:costs:[a-f0-9]{64}$/)
    const raw=store.getItem(key)
    expect(JSON.parse(raw)).toEqual({url:'/mes/operations/record',body:{digest:expect.stringMatching(/^[a-f0-9]{64}$/),operationId:expect.any(String)}})
    expect(raw).not.toContain(body.note)
    expect(raw).not.toContain('9999999999999999.99')
    expect(costJournal(store,2,15).read()).toBeNull()
    expect(costJournal(store,1,16).read()).toBeNull()
    const restored=costJournal(store,1,15)
    await expect(restored.send(client,{...body,orderId:17})).rejects.toThrow('工单')
    await expect(restored.send(client,{...body,amounts:{...body.amounts,MATERIAL:''}})).rejects.toThrow('不一致')
    expect(client).toHaveBeenCalledTimes(1)
    await restored.send(client,body)
    expect(client.mock.calls[0]).toEqual(client.mock.calls[1])
    // Even a successful POST cannot release the ID without seeing its receipt.
    const receipt=restored.read().body.operationId
    expect(receipt).toEqual(client.mock.calls[0][1].body.operationId)
    const o=order()
    expect(restored.reconcile(o)).toBe(false)
    o.costVariance.history[0].operationId=receipt
    expect(restored.reconcile(o)).toBe(true)
    expect(restored.read()).toBeNull()
  })
  it('401 和未知失败保留待核操作号，明确拒绝后允许更正',async()=>{
    const journal=costJournal(storage(),1,15),draft=costDraft(order(),'costBudget')
    for(const error of [{code:401},{code:500},{code:403,uncertain:true},new Error('offline')]){
      await expect(journal.send(()=>Promise.reject(error),draft)).rejects.toBe(error)
      expect(journal.matches(draft)).toBe(true)
    }
    await expect(journal.send(()=>Promise.reject({code:409}),draft)).rejects.toMatchObject({code:409})
    expect(journal.read()).toBeNull()
  })
  it('上次页面的迟到响应不清除新请求，临时存储不可用不发送',async()=>{
    const store=storage(),journal=costJournal(store,1,15),draft=costDraft(order(),'costBudget')
    let complete
    const old=journal.send(()=>new Promise(resolve=>{complete=resolve}),draft)
    const next=costJournal(store,1,15)
    next.clear()
    const changed={...draft,note:'新请求'}
    await expect(next.send(()=>Promise.reject({uncertain:true}),changed)).rejects.toBeTruthy()
    complete({code:200})
    await old
    expect(next.matches(changed)).toBe(true)
    const client=vi.fn()
    store.setItem=()=>{throw new Error('Storage disabled')}
    next.clear()
    await expect(next.send(client,changed)).rejects.toThrow('尚未提交')
    expect(client).not.toHaveBeenCalled()
  })
  it.each(['budget','cost','void'])('刷新后按%s操作号核对已入账记录，不因其他人同金额自动确认',async kind=>{
    const store=storage(),journal=costJournal(store,1,15),o=order()
    const drafts={budget:costDraft(o,'costBudget'),cost:costDraft(o,'cost',o.costs[0]),void:costDraft(o,'voidCost',o.costs[0])}
    await expect(journal.send(()=>Promise.reject({uncertain:true}),drafts[kind])).rejects.toBeTruthy()
    expect(journal.reconcile(o)).toBe(false)
    const operationId=journal.read().body.operationId
    if(kind==='budget')o.costVariance.history[0].operationId=operationId
    else o.costs[0][kind==='cost'?'operationId':'voidOperationId']=operationId
    expect(journal.reconcile({...o,id:18})).toBe(false)
    expect(journal.reconcile(o)).toBe(true)
    expect(journal.read()).toBeNull()
  })
})
