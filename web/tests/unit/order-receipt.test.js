import { describe,it,expect,vi } from 'vitest'
import { operationJournal } from '../../src/operations'
function storage(){const data=new Map();return {getItem:k=>data.get(k)||null,setItem:(k,v)=>data.set(k,v),removeItem:k=>data.delete(k)}}
describe('order success receipt',()=>{
 it('keeps the exact request if saving the success receipt fails',async()=>{
  const store=storage(),log=operationJournal(store,'7','create',()=> 'stable-uuid'),client=vi.fn().mockResolvedValue({data:{workorderId:100}})
  log.prepare('/mes/orders',{productionSheet:{productName:'test'}},true)
  const request=log.read()
  await expect(log.send(client,()=>{throw new Error('receipt unavailable')})).rejects.toThrow('receipt unavailable')
  expect(log.read()).toEqual(request)
  await log.send(client,()=>{});expect(log.read()).toBeNull()
  expect(client.mock.calls[0][1].body).toEqual(client.mock.calls[1][1].body)
 })
})
