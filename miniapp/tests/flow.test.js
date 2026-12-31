import test from 'node:test'
import assert from 'node:assert/strict'
import {operationJournal,prepareAction,resolveOrder,uuid} from '../src/utils/flow-core.js'
import {extractOrderNo} from '../src/utils/scan.js'
const storage=()=>{const m=new Map();return{getItem:k=>m.get(k),setItem:(k,v)=>m.set(k,v),removeItem:k=>m.delete(k)}}
const order=()=>({workorderId:100,version:3,currentStageId:2,currentStage:{stageId:2,seqNo:2},stages:[1,2,3].map(id=>({stageId:id,seqNo:id}))})
test('fixed HTTPS QR and plain order decode; reject foreign non-order strings',()=>{
 assert.equal(extractOrderNo('https://mes.example.test/scan/upload?orderNo=WO-100'),'WO-100')
 assert.equal(extractOrderNo(encodeURIComponent('https://mes.example.test/scan/upload?orderNo=WO-100')),'WO-100')
 assert.equal(extractOrderNo('WO-100'),'WO-100');assert.equal(extractOrderNo('https://unrelated.test/'),'')
})
test('T19 新版单即使收到旧动作也不能跳过专用工作台',()=>{
 assert.throws(()=>prepareAction({...order(),templateVersion:'explicit-v1'},['COMPLETE'],'COMPLETE'),/专用工作台/)
})
test('T32 通用操作和旧缓存均不能触发业务员关单',async()=>{
 assert.throws(()=>prepareAction(order(),['CLOSE'],'CLOSE'))
 const s=storage()
 s.setItem('forgeflow-mini-flow-operation:7:100',JSON.stringify({url:'/badge/flow/orders/100/close',body:{operationId:'old'}}))
 const j=operationJournal(s,7,100)
 assert.equal(j.read(),null)
 let called=false
 await assert.rejects(j.send(async()=>{called=true}))
 assert.equal(called,false)
})
test('production actions use protected endpoints and expectedVersion',()=>{
 for(const action of ['RECEIVE_START','COMPLETE','REQUEST_REWORK','RESOLVE_REWORK','CANCEL']){
  const r=prepareAction(order(),[action],action,'reason',1);assert.ok(r.url.startsWith('/badge/flow/'));assert.equal(r.body.expectedVersion,3)
 }
})
test('denied actions, missing reason and forward rework target reject',()=>{
 assert.throws(()=>prepareAction(order(),[],'COMPLETE'))
 assert.throws(()=>prepareAction(order(),['CANCEL'],'CANCEL'))
 assert.throws(()=>prepareAction(order(),['RESOLVE_REWORK'],'RESOLVE_REWORK','reason',3))
 assert.throws(()=>prepareAction({...order(),version:null},['COMPLETE'],'COMPLETE'))
})
test('network timeout retains identical UUID and body after reopening',async()=>{
 const s=storage(),j=operationJournal(s,7,100,()=> 'id-1')
 const first=j.prepare('/badge/flow/stages/2/complete',{expectedVersion:3})
 await assert.rejects(j.send(async()=>{throw Object.assign(new Error('timeout'),{uncertain:true})}))
 const reopened=operationJournal(s,7,100,()=> 'id-2')
 assert.deepEqual(reopened.prepare('/badge/flow/orders/100/cancel',{expectedVersion:4}),first)
 let sent;await reopened.send(async(url,body)=>{sent={url,body}})
 assert.deepEqual(sent,first);assert.equal(reopened.read(),null)
})
test('401 retains original request; other user cannot see it',async()=>{
 const s=storage(),j=operationJournal(s,7,100);j.prepare('/badge/flow/stages/2/complete',{expectedVersion:3})
 await assert.rejects(j.send(async()=>{throw Object.assign(new Error('expired'),{code:401})}))
 assert.ok(j.read());assert.equal(operationJournal(s,8,100).read(),null)
})
test('409 clears intent and requires explicit new UUID/version',async()=>{
 let id=0;const j=operationJournal(storage(),7,100,()=>String(++id))
 j.prepare('/badge/flow/stages/2/complete',{expectedVersion:3})
 await assert.rejects(j.send(async()=>{throw Object.assign(new Error('conflict'),{code:409})}))
 assert.equal(j.read(),null);const next=j.prepare('/badge/flow/stages/2/complete',{expectedVersion:4})
 assert.equal(next.body.operationId,'2');assert.equal(next.body.expectedVersion,4)
})
test('parallel clicks dispatch exactly once',async()=>{
 const j=operationJournal(storage(),7,100);j.prepare('/badge/flow/stages/2/complete',{expectedVersion:3})
 let release,calls=0;const first=j.send(()=>{calls++;return new Promise(r=>{release=r})})
 await assert.rejects(j.send(async()=>calls++));release({});await first;assert.equal(calls,1)
})
test('server error retains intent but definite 403 clears it',async()=>{
 const j=operationJournal(storage(),7,100);j.prepare('/badge/flow/stages/2/complete',{expectedVersion:3})
 await assert.rejects(j.send(async()=>{throw Object.assign(new Error('server'),{code:500,uncertain:true})}));assert.ok(j.read())
 await assert.rejects(j.send(async()=>{throw Object.assign(new Error('forbidden'),{code:403})}));assert.equal(j.read(),null)
})
test('only explicit 404 and matching legacy lookup permit legacy fallback',async()=>{
 for(const code of [401,403,409,500,0])await assert.rejects(resolveOrder(async()=>{throw Object.assign(new Error('denied'),{code})},'WO-100'))
 const missing=()=>{throw Object.assign(new Error('missing'),{code:404})}
 await assert.rejects(resolveOrder(missing,'OLD-100'))
 assert.equal((await resolveOrder(async path=>path==='/badge/mini/order'?{data:{orderNo:'OLD-100'}}:missing(),'OLD-100')).kind,'legacy')
 const result=await resolveOrder(async()=>({data:{order:order(),allowedActions:[]}}),'WO-100')
 assert.equal(result.kind,'flow');assert.equal(result.data.order.workorderId,100)
})
test('UUID format and independent requests',()=>{const ids=new Set(Array.from({length:1000},uuid));assert.equal(ids.size,1000);for(const id of ids)assert.match(id,/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)})
test('storage failure prevents sending a non-durable operation',()=>{
 const j=operationJournal({getItem:()=>null,setItem:()=>{throw new Error('quota')},removeItem:()=>{}},7,100)
 assert.throws(()=>j.prepare('/badge/flow/orders/100/cancel',{expectedVersion:3}),/quota/)
})
