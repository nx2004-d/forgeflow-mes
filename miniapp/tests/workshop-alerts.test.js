import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import * as alerts from '../../web/src/workshop-alerts.js'
import {alertQuery,alertLink,formatSeconds} from '../../web/src/workshop-alerts.js'

test('T18 小程序提醒可按流水号查询本人当前事项或历史',()=>{
  assert.deepEqual(alertQuery({scope:'OPEN',search:'001245',notice:true}),{scope:'OPEN',search:'001245',notice:true,page:1})
  assert.deepEqual(alertQuery({scope:'HISTORY',notice:true,page:2}),{scope:'HISTORY',notice:true,page:2})
  assert.equal(formatSeconds(3673),'1小时1分13秒')
  assert.equal(formatSeconds(null),'—')
})
test('T41 小程序仅有批次入口时不跳转到未授权的来源',()=>{
  const see=name=>name==='lots'
  const alert={workorderId:45,serialNo:'001245',source:'LOT'}
  assert.deepEqual(alertLink(alert,see),{name:'lots',query:{id:45}})
  assert.equal(alertLink(alert,()=>false),null)
  for(const source of ['ORDER','CUSTOMER','SAMPLE','SETTINGS']){
    assert.equal(alertLink({...alert,source},see),null)
  }
})

test('T18 工作台只加载本人提醒，换用户后旧响应和跳转失效',async()=>{
  const script=readFileSync(new URL('../src/pages/alerts/index.vue',import.meta.url),'utf8')
    .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
  const user={userId:220},access={canViewAlerts:false,canUseLots:true}
  const calls=[],navigation=[]
  const row={workorderId:45,serialNo:'001245',name:'品检',source:'LOT',status:'WAITING',level:'DEPARTMENT',
    reason:'请核对差异',quantity:null,kind:'DIFFERENCE',waitSeconds:120}
  const result={data:{rows:[row],total:1,pageSize:30,serverTime:'2026-12-23 19:40:00'}}
  const deps={...alerts,getAccess:()=>access,getUser:()=>user,requireLogin:()=>true,uni:{navigateTo:({url})=>navigation.push(url)},
    get:async(path,query)=>{calls.push({path,query});return result}}
  const def=new Function(...Object.keys(deps),script)(...Object.values(deps))
  const vm={...def.data(),...def.methods}
  await def.onShow.call(vm)
  assert.equal(calls.length,0)
  access.canViewAlerts=true
  await def.onShow.call(vm)
  assert.deepEqual(calls,[{path:'/mes/workshop/alerts',query:{scope:'OPEN',notice:true,page:1}}])
  const item=vm.items[0]
  assert.equal(item.quantity,null)
  assert.equal(item.wait,'异常等待 2分')
  vm.showLot(item)
  assert.deepEqual(navigation,['/pages/lots/index?id=45'])
  const pending=vm.load('HISTORY')
  def.onHide.call(vm)
  user.userId=300
  await pending
  assert.deepEqual(vm.items,[])
  vm.showLot(item)
  assert.equal(navigation.length,1)
})
