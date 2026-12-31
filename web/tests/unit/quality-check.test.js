import { describe, expect, it, vi } from 'vitest'
import { createClient } from '../../src/api'
import { operationJournal } from '../../src/operations'
import { qualityBody, qualityIssue, qualityPrompt, requestQualityCheck } from '../../src/quality-check'

const task = { ticket:'ticket-A', checkKey:'A', quantity:12, mode:'SELF', targets:[{ stageId:8, name:'上色' }] }
const gate = (key = 'A', ticket = 'ticket-' + key) => Response.json({code:460, data:{ ...task, checkKey:key, ticket }})
const ok = () => Response.json({code:200})
const token = () => 'fixture'
const client = (transport, checkQuality) => createClient({base:'/prod-api', token, transport, checkQuality})
const bad = {abnormal:true, rejected:2, reason:'色差', targetStageId:8, disposition:'REWORK', remark:'', file:new Blob(['fixture'])}

describe('质量门禁', () => {
  it('逐批确认，重放请求固定原始路径、正文和幂等键', async () => {
    const body = {operationId:'same',quantity:12}
    const requests = [gate(),gate('B'),ok()]
    const transport = vi.fn(async () => requests.shift())
    const check = vi.fn(async () => { body.quantity = 99; return {passed:true} })
    await client(transport, check)('/complete',{method:'POST',body,query:{q:'x'},headers:{'Idempotency-Key':'same'}})
    expect(check.mock.calls.map(([data]) => data.checkKey)).toEqual(['A','B'])
    expect(transport).toHaveBeenCalledTimes(3)
    for (const [url,req] of transport.mock.calls) {
      expect(url).toBe('/prod-api/complete?q=x')
      expect(req.body).toBe('{"operationId":"same","quantity":12}')
      expect(req.headers['Idempotency-Key']).toBe('same')
    }
  })
  it('上色请求保持原始附件和同名多值字段，质检等待不占用请求超时', async () => {
    const form = new FormData()
    form.append('operationId','fixed')
    form.append('batch','1')
    form.append('batch','2')
    form.append('file',new Blob(['pic']),'test.png')
    const transport = vi.fn().mockResolvedValueOnce(gate()).mockResolvedValueOnce(ok())
    const api = createClient({base:'/prod-api/api/coloring',token,transport,checkQuality:async()=>{
      form.set('operationId','new')
      await new Promise(resolve => setTimeout(resolve, 20))
      return {passed:true}
    }})
    await api('/report',{method:'POST',body:form,timeoutMs:5})
    const [url,{body,signal}] = transport.mock.calls[1]
    expect(url).toBe('/prod-api/api/coloring/report')
    expect(signal.aborted).toBe(false)
    expect(body.get('operationId')).toBe('fixed')
    expect(body.getAll('batch')).toEqual(['1','2'])
    expect(await body.get('file').text()).toBe('pic')
  })
  it.each([['A','fresh'],['B','ticket-A']])('拒绝重复门禁 %s %s',async(key,ticket)=>{
    const transport = vi.fn().mockResolvedValueOnce(gate()).mockResolvedValueOnce(gate(key,ticket))
    const check = vi.fn(async()=>({passed:true}))
    await expect(client(transport,check)('/complete')).rejects.toMatchObject({code:460,uncertain:false})
    expect(check).toHaveBeenCalledTimes(1)
  })
  it.each([null,{passed:false},{passed:'true'}])('取消、异常或不明确的结果不提交业务 %o',async result=>{
    const transport = vi.fn(async()=>gate())
    await expect(client(transport,async()=>result)('/complete')).rejects.toMatchObject({code:460,uncertain:false})
    expect(transport).toHaveBeenCalledTimes(1)
  })
  it('登录身份变化后禁止重放',async()=>{
    let session = 'first'
    const transport = vi.fn(async()=>gate())
    const api = createClient({base:'/api',token:()=>session,transport,checkQuality:async()=>{session='other';return {passed:true}}})
    await expect(api('/report')).rejects.toThrow(/登录/)
    expect(transport).toHaveBeenCalledTimes(1)
  })
  it('取消请求关闭当前弹窗，同时来的另一笔不能替换它',async()=>{
    const ctrl = new AbortController()
    const wait = requestQualityCheck(task,{signal:ctrl.signal,isCurrent:()=>true})
    expect(()=>requestQualityCheck(task,{isCurrent:()=>true})).toThrow(/先处理/)
    ctrl.abort()
    expect(await wait).toBeNull()
    expect(qualityPrompt.value).toBeNull()
  })
  it('质检保存接口自身返回门禁不会递归',async()=>{
    const check = vi.fn()
    await expect(client(async()=>gate(),check)('/mes/quality/checks',{method:'POST'})).rejects.toMatchObject({code:460})
    expect(check).not.toHaveBeenCalled()
  })
  it('首次请求超时保留原操作，重试遇到门禁后仍用相同的报工编号',async()=>{
    const map = new Map()
    const journal = operationJournal({getItem:k=>map.get(k),setItem:(k,v)=>map.set(k,v),removeItem:k=>map.delete(k)},1,'report',()=> 'report-id')
    const record = journal.prepare('/report',{quantity:12})
    const transport = vi.fn().mockImplementationOnce((_,{signal})=>new Promise((_,reject)=>{
      signal.addEventListener('abort',()=>reject(new Error('timeout')))
    })).mockResolvedValueOnce(gate()).mockResolvedValueOnce(ok())
    const check = vi.fn(async()=>({passed:true}))
    const api = client(transport,check)
    await expect(journal.send((url,opts)=>api(url,{...opts,timeoutMs:5}))).rejects.toMatchObject({uncertain:true})
    expect(check).not.toHaveBeenCalled()
    expect(journal.read()).toEqual(record)
    await journal.send(api)
    expect(journal.read()).toBeNull()
    expect(transport.mock.calls.map(([,req])=>req.body)).toEqual(Array(3).fill(JSON.stringify(record.body)))
  })
  it('门禁回滚后取消时清除操作，确认通过后若报工结果不明仍保留原操作',async()=>{
    const map = new Map()
    const journal = operationJournal({getItem:k=>map.get(k),setItem:(k,v)=>map.set(k,v),removeItem:k=>map.delete(k)},1,'report',()=> 'report-id')
    const record = journal.prepare('/report',{quantity:12})
    await expect(journal.send(client(async()=>gate(),async()=>null))).rejects.toMatchObject({code:460,uncertain:false})
    expect(journal.read()).toBeNull()
    journal.prepare('/report',{quantity:12})
    const transport = vi.fn().mockResolvedValueOnce(gate()).mockRejectedValueOnce(new Error('lost'))
    await expect(journal.send(client(transport,async()=>({passed:true})))).rejects.toMatchObject({uncertain:true})
    expect(journal.read()).toEqual(record)
  })
  it('旧账号的过期响应不会清理已切换的新账号',async()=>{
    let session = 'old'
    const expired = vi.fn()
    const api = createClient({base:'/api',token:()=>session,expired,transport:async()=>{
      session='new'
      return Response.json({code:401})
    }})
    await expect(api('/report')).rejects.toMatchObject({code:401})
    expect(expired).not.toHaveBeenCalled()
  })
})

describe('质检表单',()=>{
  it('合格时不带旧的异常字段，专检、复检与指定工序必须拍照',()=>{
    const passed = {...bad,abnormal:false,file:null}
    expect([...qualityBody(task,passed).keys()]).toEqual(['ticket','operationId','rejected'])
    for(const flag of [{mode:'SPECIAL'},{photoRequired:true},{recheck:true}])
      expect(qualityIssue({...task,...flag},passed)).toMatch(/照片/)
  })
  it('限制件数、可选责任工序、处理方式及备注',()=>{
    for (const delta of [{rejected:13},{rejected:0},{rejected:0.5},{targetStageId:89},{reason:'其他'},{reason:'未知'},{disposition:'PASS'},{file:null},{remark:'a'.repeat(301)}])
      expect(()=>qualityBody(task,{...bad,...delta})).toThrow()
    expect(qualityBody(task,{...bad, rejected:12}).get('rejected')).toBe('12')
  })
  it('专岗原质检不可更改已判不良件数或改为报废',()=>{
    const fixed={...task,existingRejected:2}
    for (const delta of [{abnormal:false},{rejected:1},{disposition:'SCRAP'}])
      expect(()=>qualityBody(fixed,{...bad,...delta})).toThrow(/不可修改/)
    expect(qualityBody(fixed,bad).get('targetStageId')).toBe('8')
    const linked = {...fixed,mode:'SPECIAL',sourcePhoto:true,photoRequired:false}
    expect(qualityIssue(linked,{...bad,file:null})).toBe('')
    expect(qualityIssue({...linked,recheck:true},{...bad,file:null})).toMatch(/照片/)
    expect(qualityIssue({...task,sourcePhoto:true},{...bad,file:null})).toMatch(/照片/)
  })
})
