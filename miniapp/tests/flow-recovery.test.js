import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import * as core from '../src/utils/flow-core.js'
import {extractOrderNo} from '../src/utils/scan.js'
import {lookupLot,scanSummary,scanError} from '../../web/src/scan-order.js'

function page(path,deps){
 const script=fs.readFileSync(new URL('../src/pages/'+path+'.vue',import.meta.url),'utf8')
  .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
 const spec=Function(...Object.keys(deps),script)(...Object.values(deps))
 const view={...spec.data(),...spec.methods,onLoad:spec.onLoad}
 for(const [name,get] of Object.entries(spec.computed||{})) Object.defineProperty(view,name,{get})
 return view
}
const missing=()=>{throw Object.assign(new Error('未找到订单'),{code:404})}
function fixture({get,post,canUseLots=false}){
 const storage=new Map()
 const uni={setStorageSync:(key,value)=>storage.set(key,value),getStorageSync:key=>storage.get(key),
  removeStorageSync:key=>storage.delete(key),redirectTo:({url})=>uni.target=url,navigateTo:({url})=>uni.target=url,
  reLaunch:({url})=>uni.target=url,showToast(){}}
 const deps={...core,uni,get,post,extractOrderNo,lookupLot,scanSummary,scanError,getToken:()=> 'fixture-user',getAccess:()=>({canUseLots}),getUser:()=>({userId:1})}
 const script=fs.readFileSync(new URL('../src/utils/flow.js',import.meta.url),'utf8')
  .replace(/^import .*$/gm,'').replace(/^export \* .*$/gm,'').replace(/^export /gm,'')
 const flow=Function(...Object.keys(deps),script+'\nreturn {resolve,openOrder,rememberOrder,resumeOrder,journalFor,sendPending}')(...Object.values(deps))
 return {uni,resumeOrder:flow.resumeOrder,scan:page('scan/index',{...deps,...flow}),order:page('flow/order',{...deps,...flow})}
}
test('C09 流水号经过扫码和跳转仍是流水号，兼容前导零与有无批次权限',async()=>{
 for(const canUseLots of [true,false])for(const value of ['000128','128','900719925474099300','900719925474099301']){
  const record={workorderId:8,orderNo:'WO-DEMO',serialNo:value==='128'?128:value}
  const get=async(path,params)=>{
   if(path==='/mes/routes/lots'){assert.equal(params.search,value);return {data:[record]}}
   if(path==='/mes/orders/resolve'){assert.deepEqual(params,{serialNo:value.replace(/^0+/,'')});return {data:record}}
   if(path==='/badge/flow/resolve'){assert.deepEqual(params,{orderNo:'WO-DEMO'});return {data:{order:record}}}
   assert.match(path,/timeline$/)
   return {data:[]}
  }
  const {uni,scan,order}=fixture({get,canUseLots})
  scan.onLoad({})
  scan.number='https://mes.invalid/scan?serialNo='+value
  await scan.openManual()
  if(canUseLots){
   assert.equal(uni.target,undefined)
   assert.equal(scan.order.workorderId,8)
   scan.openLots()
   assert.equal(uni.target,'/pages/lots/index?id=8')
  }else assert.equal(uni.target,'/pages/flow/order?serialNo='+value)
  order.onLoad({serialNo:value})
  await order.load()
  assert.equal(order.error,'')
  assert.equal(order.legacy,false)
  if(canUseLots)assert.equal(uni.target,'/pages/lots/index?id=8')
  else assert.equal(order.order.workorderId,8)
 }
})
test('C09 旧订单查询拒绝已经丢失精度的数字流水号',async()=>{
 const get=async path=>{
  assert.equal(path,'/mes/orders/resolve')
  return {data:{workorderId:8,orderNo:'WO-DEMO',serialNo:Number('900719925474099301')}}
 }
 await assert.rejects(core.resolveOrder(get,'900719925474099300',true),/流水号与返回的订单不符/)
})
test('C09 数字订单号不误作流水号；查无编号时不显示旧单报工',async()=>{
 const get=async(path,query)=>{
  if(path==='/mes/routes/lots'){assert.deepEqual(query,{orderNo:'000128'});return {data:[]}}
  if(path==='/badge/flow/resolve')assert.equal(query.orderNo,'000128')
  missing()
 }
 const {uni,order,scan,resumeOrder}=fixture({get,canUseLots:true})
 scan.onLoad({orderNo:'000128'})
 await scan.openManual()
 assert.equal(uni.target,'/pages/flow/order?orderNo=000128')
 uni.target=''
 resumeOrder()
 assert.equal(uni.target,'/pages/flow/order?orderNo=000128')
 order.onLoad({orderNo:'000128'})
 await order.load()
 assert.match(order.error,/未找到订单/)
 assert.equal(order.legacy,false)
 assert.equal(extractOrderNo('serialNo=128&orderNo=WO-A',true),'')
 assert.equal(extractOrderNo('serialNo=000000',true),'')
 await assert.rejects(core.resolveOrder(missing,'128',true),/未找到订单/)
})
function oldOrder(code,settings,post){
 const stage={stageId:41,seqNo:2,stageStatus:'IN_PROGRESS',workshopCodeSnapshot:code,workshopNameSnapshot:'模拟工序'}
 const record={orderNo:'WO-DEMO',workorderId:8,templateVersion:'multi-v1',version:2,currentStage:stage,currentStageId:41,stages:[stage]}
 const get=async path=>({data:path.endsWith('resolve')?{order:record,allowedActions:['COMPLETE'],...settings}:[]})
 const {order}=fixture({get,post})
 order.onLoad({orderNo:record.orderNo})
 return order
}
test('C06 送印、分批回厂、回齐放行以及超量与部分返工校验',async()=>{
 for(const [code,settings,value,expected] of [
  ['FORGEFLOW-N016',{printingMovementLimit:100},'90',90],
  ['FORGEFLOW-N017',{printingMovementRemaining:30},'20',20],
  ['FORGEFLOW-N017',{printingMovementRemaining:0},'',undefined],
  ['FORGEFLOW-N017',{printingMovementRemaining:30},'31','多填了'],
  ['FORGEFLOW-N016',{printingMovementLimit:100,partialBatchPrinting:true},'90','一次送出'],
  ['FORGEFLOW-N016',{printingMovementLimit:0},'5','开单员'],
  ['FORGEFLOW-N017',{},'5','缺少本轮送出记录']
 ]){
  const calls=[]
  const view=oldOrder(code,{printingMovementRequired:true,...settings},async(path,data)=>calls.push({path,data}))
  await view.load()
  view.choose('COMPLETE')
  view.movementQuantity=value
  await view.confirm()
  if(typeof expected==='string'){
   assert.equal(calls.length,0)
   assert.ok(view.confirmReason.includes(expected))
  } else{
   assert.equal(calls.length,1)
   assert.equal(calls[0].data.handoffQuantity,expected)
   assert.equal(calls[0].data.expectedVersion,2)
  }
 }
})
test('C06 460 后须本人确认全部合格才续交，同一原操作和件数，拍照或专检转网页',async()=>{
 for(const photoRequired of [true,false]){
  const calls=[]
  const post=async(path,body,options)=>{
   calls.push({path,body})
   if(calls.length===1)throw Object.assign(new Error('请质检'),{code:460,data:{
    ticket:core.uuid(),checkKey:'SYNTH',mode:'SELF',quantity:20,orderId:8,stageId:41,photoRequired
   }})
   if(path==='/mes/quality/checks'){
    const form=await new Response(body,{headers:options.header}).formData()
    assert.equal(form.get('rejected'),'0')
    assert.ok(form.get('ticket'))
    return {data:{passed:true}}
   }
  }
  const view=oldOrder('FORGEFLOW-N017',{printingMovementRequired:true,printingMovementRemaining:20},post)
  await view.load()
  view.choose('COMPLETE')
  view.movementQuantity='20'
  await view.confirm()
  assert.equal(calls.length,1)
  if(photoRequired){
   assert.match(view.webGuidance,/生产进度/)
   assert.equal(view.progressPath,'/orders/8?tab=progress')
   assert.equal(view.pending,null)
  }else{
   assert.equal(view.challenge.mode,'自检')
   await view.passCheck()
   assert.equal(calls.length,3)
   assert.equal(calls[1].path,'/mes/quality/checks')
   assert.deepEqual(calls[0],calls[2])
  }
 }
})
test('C06 刷新后工序或版本变化，旧质检确认不能继续提交',async()=>{
 for(const changed of [{currentStageId:42},{version:3}]){
  let writes=0
  const view=oldOrder('FORGEFLOW-N017',{printingMovementRequired:true,printingMovementRemaining:20},async()=>{
   writes++
   throw Object.assign(new Error('模拟质检'),{code:460,data:{ticket:core.uuid(),checkKey:'SYNTH',
    mode:'SELF',quantity:20,orderId:8,stageId:41,photoRequired:false}})
  })
  await view.load()
  view.choose('COMPLETE')
  view.movementQuantity='20'
  await view.confirm()
  assert.ok(view.challenge)
  Object.assign(view.order,changed)
  await view.load()
  assert.equal(view.challenge,null)
  assert.ok(view.pending)
  await view.passCheck()
  assert.equal(writes,1)
 }
})
