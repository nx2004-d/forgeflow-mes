import test from 'node:test'
import assert from 'node:assert/strict'
import { simpleCheck } from '../src/utils/flow-core.js'
import { actionBody, actionProblem, initialLotForm } from '../../web/src/lot-actions.js'
import { artPoint } from '../../web/src/quality-artwork.js'

test('小程序不能用简易全部合格绕过图稿确认，批次专检按原稿位置提交',()=>{
  const artCheck={scope:'current',items:[{name:'尺寸',standard:'按核定图'}]}
  const challenge={ticket:'10000000-0000-4000-8000-000000000000',mode:'PEER',photoRequired:false,quantity:1,
    orderId:5,stageId:8,checkKey:'batch'}
  const batch={lotId:1,stageId:8,attemptNo:1,quantity:1,code:'FORGEFLOW-N020',actions:['CHECK'],artCheck}
  const order={workorderId:5,currentStageId:8,version:3,revision:1,lots:[batch]}
  assert.ok(simpleCheck(challenge,order,{}))
  assert.equal(simpleCheck({...challenge,artCheck},order,{}),null)
  const draft={...initialLotForm(order,batch,'CHECK'),passed:0,rejected:1,reason:'短边'}
  draft.artCheck.ready=true
  assert.match(actionProblem(order,batch,'CHECK',draft),/尺寸/)
  Object.assign(draft.artCheck.verdicts[0],{pass:false},artPoint({left:10,top:20,width:300,height:200},160,20))
  assert.match(actionProblem(order,batch,'CHECK',draft),/照片/)
  const payload=actionBody(order,batch,'CHECK',{...draft,photoId:9})
  assert.deepEqual(payload.artCheck,{scope:'current',verdicts:[{item:0,pass:false,x:5000,y:0,note:''}]})
})
