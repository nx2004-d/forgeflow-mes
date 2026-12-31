import test from 'node:test'
import assert from 'node:assert/strict'
import { actionBody, actionProblem, initialLotForm, locateLot, lotInstructions, lotPhotoHint, lotStates, receiptMatches } from '../../web/src/lot-actions.js'
import { extractOrderNo } from '../src/utils/scan.js'
import { lotJournal, lotUrl } from '../src/utils/lot-journal.js'
import { clearSession, saveSession } from '../src/utils/auth.js'
const lot={lotId:15,stageId:905,attemptNo:3,code:'FORGEFLOW-N005',state:'WAIT_CHECK',actions:['CHECK'],quantity:600}
const order={workorderId:45,stageId:901,attemptNo:1,version:7,revision:2,phase:'BULK',lots:[lot]}
const form={quantity:'600',passed:'580',rejected:'20',photoId:14,reason:'边缘划痕'}
const op='10519fac-84b7-49db-8642-701aead80391'
const storage=()=>{const values=new Map();return {getStorageSync:k=>values.get(k),setStorageSync:(k,v)=>values.set(k,v),removeStorageSync:k=>values.delete(k)}}
const valid={data:{workorderId:45,stageId:905,version:8,lotId:17,operationId:op,action:'CHECK'}}

test('冲压领取带出模具套数，补产不重复收模，实收和计划分开',()=>{
  const start={...order,code:'FORGEFLOW-N005',actions:['CLAIM'],required:1000}
  const draft=initialLotForm(start,start,'CLAIM')
  assert.equal(draft.receivedSets,1)
  assert.equal(initialLotForm({...start,mouldCount:2},start,'CLAIM').receivedSets,2)
  const request={...actionBody(start,start,'CLAIM',{...draft,quantity:1100}),operationId:op}
  const result={...request,workorderId:45,version:8}
  assert.equal(request.receivedSets,1)
  assert.equal(receiptMatches(start,request,result),true)
  assert.equal(receiptMatches(start,request,{...result,receivedSets:2}),false)
  assert.equal(initialLotForm(start,{...lot,state:'MAKEUP'},'CLAIM').receivedSets,undefined)
  assert.equal(initialLotForm(start,lot,'CHECK').quantity,600)
})

test('T21 T23 T26 T28 仅显示核定要求，印刷用色和上色分开，包装只提示终照',()=>{
  assert.equal(lotStates.PACKED,'包装终检已放行')
  assert.deepEqual(lotInstructions({}),[])
  const rows=lotInstructions({instructions:{colorNote:'钢蓝 201',printColorNote:'白 103',notes:' 保留换行\n背面不涂 ',
    platingFactory:'   ',printMethod:null,colorOwner:'上色丙',operatorPhone:'非生产字段',confirmation:'FINAL'}})
  const values=Object.fromEntries(rows.map(({label,text})=>[label,text]))
  assert.deepEqual(values,{'上色人员':'上色丙','上色颜色与色号':'钢蓝 201','印刷颜色与色号':'白 103','注意事项':'保留换行\n背面不涂','样品确认':'最终统一确认'})
  const print={...lot,code:'FORGEFLOW-N017'}
  assert.match(lotPhotoHint(order,print),/本批专检照片/)
  assert.equal(lotPhotoHint(order,{...print,actions:[]}), '')
  assert.equal(lotPhotoHint(order,{...print,canRead:false}), '')
  assert.match(lotPhotoHint(order,{...lot,code:'FORGEFLOW-N020'}),/最终成品照片/)
  assert.equal(lotPhotoHint(order,{...lot,code:'FORGEFLOW-N009'}), '')
  assert.match(lotPhotoHint({...order,phase:'SAMPLE'},{...lot,code:'FORGEFLOW-N009'}),/本批专检照片/)
})

test('T09 订单码和流水号仅定位单一可见工单，重复候选、不同流水号与旧码不跳转',async()=>{
  const calls=[]
  const get=async(path,query)=>{
    calls.push([path,query])
    return {data:[{workorderId:45,serialNo:'000123'}]}
  }
  assert.equal(await locateLot(get,extractOrderNo('https://mes.example.test/scan/upload?orderNo=WO-45')),45)
  assert.equal(await locateLot(get,extractOrderNo('000123')),45)
  assert.equal(await locateLot(get,extractOrderNo('/scan/upload?serialNo=000123')),45)
  assert.deepEqual(calls,[['/mes/routes/lots',{orderNo:'WO-45'}],['/mes/routes/lots',{search:'000123'}],['/mes/routes/lots',{search:'000123'}]])
  assert.equal(await locateLot(get,'888888'),null)
  for(const data of [[],[order,order],[{workorderId:'../5'}]]){
    assert.equal(await locateLot(async()=>({data}),'WO-45'),null)
  }
  assert.equal(extractOrderNo('/scan/upload?orderNo=WO-45&orderNo=WO-46'),'')
})

test('T14 小程序专检与网页采用同一批次、轮次、平衡校验与证据条件',()=>{
  const body=actionBody(order,lot,'CHECK',form)
  assert.equal(body.stageId,905)
  assert.equal(body.attemptNo,3)
  assert.equal(body.expectedVersion,7)
  assert.equal(body.lotId,15)
  assert.equal(body.passed,580)
  assert.ok(actionProblem(order,lot,'CHECK',{...form,photoId:null}))
  assert.ok(actionProblem(order,lot,'CHECK',{...form,rejected:'10'}))
  assert.ok(actionProblem(order,lot,'RECEIVE',{quantity:5}))
  assert.throws(()=>lotUrl('../other'))
})
test('T34 不确定结果隔离到本人本单，再次进入先查回执且不重复发送',async()=>{
  const cache=storage(), client=lotJournal(cache,7,45)
  const body=actionBody(order,lot,'CHECK',form)
  let count=0
  const post=async()=>{count++;throw Object.assign(new Error('中断'),{uncertain:true})}
  await assert.rejects(client.send({get:null,post},{...body,operationId:op}))
  assert.equal(lotJournal(cache,8,45).read(),null)
  assert.equal(lotJournal(cache,7,46).read(),null)
  const resumed=lotJournal(cache,7,45)
  await assert.rejects(resumed.send({post},{...body,quantity:580,operationId:'new'}))
  const get=async url=>{assert.equal(url,lotUrl(45)+'/receipts/'+op);return valid}
  assert.equal((await resumed.send({get,post})).version,8)
  assert.equal(count,1)
  assert.equal(client.read(),null)
})
test('T34 回执查无此笔才重试原内容；禁止串号，冲突后必须重读再确认',async()=>{
  const cache=storage(), journal=lotJournal(cache,7,45)
  const original={...actionBody(order,lot,'CHECK',form),operationId:op}
  await assert.rejects(journal.send({post:async()=>({data:{...valid.data,workorderId:99}})},original))
  assert.deepEqual(journal.read(),original)
  const get=async()=>{throw Object.assign(new Error('未找到'),{code:404})}
  await assert.rejects(journal.send({get,receiptOnly:true,post:async()=>assert.fail('已关单不可重发')}),/已关单/)
  assert.deepEqual(journal.read(),original)
  const post=async(url,body)=>{
    assert.deepEqual(body,original)
    assert.equal(url,lotUrl(45))
    throw Object.assign(new Error('版本冲突'),{code:409})
  }
  await assert.rejects(journal.send({get,post}),/版本冲突/)
  assert.equal(journal.read(),null)
})

test('已关单仅查询本人该工单的回执，查到才清空本地待核记录',async()=>{
  const cache=storage(), journal=lotJournal(cache,7,45)
  const body={...actionBody(order,lot,'CHECK',form),operationId:op}
  const readOnly={receiptOnly:true,post:async()=>assert.fail('禁止重发已关单操作')}
  await assert.rejects(journal.send(readOnly,body),/已关单/)
  assert.equal(journal.read(),null)
  cache.setStorageSync('forgeflow-mini-lots:7:45',body)
  for(const code of [401,403,404,500]){
    await assert.rejects(journal.send({...readOnly,get:async()=>{throw Object.assign(new Error('查询失败'),{code})}}),
      code===404 ? /未查到上次回执/ : /查询失败/)
    assert.deepEqual(journal.read(),body)
  }
  await assert.rejects(journal.send({...readOnly,get:async()=>({data:{...valid.data,stageId:906}})}),/回执不符/)
  assert.deepEqual(journal.read(),body)
  assert.deepEqual(await journal.send({...readOnly,get:async()=>valid}),valid.data)
  assert.equal(journal.read(),null)
})

test('T34 共享设备保留超时后本人回执和照片，换人或主动退出清理',()=>{
  const cache=new Map()
  globalThis.uni={getStorageSync:k=>cache.get(k),setStorageSync:(k,v)=>cache.set(k,v),removeStorageSync:k=>cache.delete(k),
    getStorageInfoSync:()=>({keys:Array.from(cache.keys())})}
  try{
    const login=userId=>saveSession({token:'synthetic',user:{userId},access:{canUseLots:true}})
    const keys=['forgeflow-mini-lots:7:45','forgeflow-mini-lot-photo:7:45:1:2:15:2:44']
    login(7)
    keys.forEach(k=>cache.set(k,{}))
    cache.set('other-key','untouched')
    clearSession()
    login(7)
    assert.ok(keys.every(k=>cache.has(k)))
    login(8)
    assert.ok(keys.every(k=>!cache.has(k)))
    cache.set('forgeflow-mini-lots:8:45',{})
    clearSession(true)
    assert.equal(cache.has('forgeflow-mini-lots:8:45'),false)
    assert.equal(cache.get('other-key'),'untouched')
  }finally{delete globalThis.uni}
})
