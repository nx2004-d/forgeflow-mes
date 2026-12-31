import { describe,it,expect,vi } from 'vitest'
import { createClient,ApiError,safeReturn,hasPermission } from '../../src/api'
import { operationJournal } from '../../src/operations'
const memory=()=>{const m=new Map();return {getItem:k=>m.get(k)||null,setItem:(k,v)=>m.set(k,v),removeItem:k=>m.delete(k)}}
describe('authenticated API contract',()=>{
  it('sends Bearer only on authenticated requests and handles nested payload',async()=>{
    const transport=vi.fn().mockImplementation(async()=>new Response(JSON.stringify({code:200,data:{rows:[],total:0}})))
    const client=createClient({base:'/prod-api',token:()=> 'test-token',transport})
    expect((await client('/badge/flow/orders',{query:{pageSize:50}})).data.total).toBe(0)
    expect(transport.mock.calls[0][0]).toBe('/prod-api/badge/flow/orders?pageSize=50')
    expect(transport.mock.calls[0][1].headers.Authorization).toBe('Bearer test-token')
    await client('/login',{method:'POST',body:{username:'fixture'},anonymous:true})
    expect(transport.mock.calls[1][1].headers.Authorization).toBeUndefined()
  })
  it('recognizes business 409 inside HTTP 200',async()=>{
    const client=createClient({base:'/api',token:()=>'',transport:async()=>new Response('{"code":409,"msg":"版本冲突"}')})
    await expect(client('/action',{method:'POST',body:{}})).rejects.toMatchObject({code:409,uncertain:false})
  })
  it('expires a session on business 401',async()=>{
    const expired=vi.fn(),client=createClient({base:'/api',token:()=>'',expired,transport:async()=>new Response('{"code":401}')})
    await expect(client('/getInfo')).rejects.toMatchObject({code:401})
    expect(expired).toHaveBeenCalledOnce()
  })
  it('expires even when a proxy returns a non-JSON HTTP 401',async()=>{
    const expired=vi.fn(),client=createClient({base:'/api',token:()=>'',expired,transport:async()=>new Response('Unauthorized',{status:401})})
    await expect(client('/action',{method:'POST'})).rejects.toMatchObject({code:401,uncertain:false})
    expect(expired).toHaveBeenCalledOnce()
  })
  it('treats lost POST responses as uncertain',async()=>{
    const client=createClient({base:'/api',token:()=>'',transport:async()=>{throw new Error('disconnect')}})
    await expect(client('/action',{method:'POST'})).rejects.toMatchObject({uncertain:true})
  })
  it('rejects cross-origin API configuration',()=>{expect(()=>createClient({base:'https://untrusted.test',token:()=>''})).toThrow()})
  it('rejects external and backslash redirects',()=>{
    for(const value of ['//evil.test','https://evil.test','/\\evil.test','/login','/\nelse'])expect(safeReturn(value)).toBe('/')
    expect(safeReturn('/scan/upload?orderNo=WO1')).toBe('/scan/upload?orderNo=WO1')
  })
  it('does not treat board read as write authority',()=>{
    expect(hasPermission(['badge:progress:board'],'badge:flow:close')).toBe(false)
    expect(hasPermission(['*:*:*'],'badge:flow:close')).toBe(true)
  })
})
describe('durable operation journal',()=>{
  it('retains exact create UUID across timeout and reload',async()=>{
    const storage=memory(),first=operationJournal(storage,7,'create',()=> 'uuid-a')
    first.prepare('/badge/flow/orders',{},true)
    await expect(first.send(async()=>{throw new ApiError('timeout',0,true)})).rejects.toThrow()
    const next=operationJournal(storage,7,'create',()=> 'uuid-b')
    expect(next.prepare('/badge/flow/orders',{},true).body.createOperationId).toBe('uuid-a')
    const send=vi.fn().mockResolvedValue({code:200,data:{workorderId:10}})
    await next.send(send)
    expect(send.mock.calls[0][1].body.createOperationId).toBe('uuid-a')
    expect(next.read()).toBeNull()
  })
  it('never substitutes a different operation while an outcome is unknown',()=>{
    const journal=operationJournal(memory(),7,'order:1',()=> 'uuid')
    journal.prepare('/complete',{expectedVersion:4,remark:'original'})
    expect(journal.prepare('/cancel',{expectedVersion:9,remark:'changed'})).toEqual({url:'/complete',body:{expectedVersion:4,remark:'original',operationId:'uuid'}})
  })
  it('clears definitive conflict, allowing a fresh user intention',async()=>{
    const journal=operationJournal(memory(),7,'order:1',()=> 'uuid')
    journal.prepare('/complete',{expectedVersion:1})
    await expect(journal.send(async()=>{throw new ApiError('conflict',409)})).rejects.toThrow()
    expect(journal.read()).toBeNull()
  })
  it('keeps request on expired session for same-user retry',async()=>{
    const journal=operationJournal(memory(),7,'order:1',()=> 'uuid')
    journal.prepare('/close',{expectedVersion:8})
    await expect(journal.send(async()=>{throw new ApiError('login',401)})).rejects.toThrow()
    expect(journal.read().body.expectedVersion).toBe(8)
  })
  it('isolates pending requests by authenticated user and order',()=>{
    const storage=memory();operationJournal(storage,7,'order:1',()=> 'uuid').prepare('/close',{expectedVersion:8})
    expect(operationJournal(storage,8,'order:1').read()).toBeNull()
    expect(operationJournal(storage,7,'order:2').read()).toBeNull()
  })
})
