import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import {extractOrderNo} from '../src/utils/scan.js'
import {lookupLot,scanError} from '../../web/src/scan-order.js'
const script=fs.readFileSync(new URL('../src/App.vue',import.meta.url),'utf8').match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
function harness(loggedIn){let pending='',resumed=0;const timers=[];const app=new Function('extractOrderNo','rememberOrder','resumeOrder','requireLogin','isLoggedIn','uni','setTimeout',script)(extractOrderNo,n=>pending=n,()=>{pending='';resumed++},()=>loggedIn,()=>loggedIn,{getStorageSync:()=>pending},fn=>timers.push(fn));return{app,flush(){timers.splice(0).forEach(fn=>fn())},consume(){pending=''},get resumed(){return resumed},get pending(){return pending}}}
test('authenticated external launch and warm entry resume the supplied order',()=>{const h=harness(true);const options={query:{q:encodeURIComponent('https://test.invalid/scan/upload?orderNo=MO202610240001')}};h.app.onLaunch(options);h.app.onShow(options);h.flush();assert.equal(h.resumed,1);h.app.onShow({query:{scene:'orderNo=MO202610240002'}});h.flush();assert.equal(h.resumed,2)})
test('login owns unauthenticated destination and consumes it only once',()=>{const h=harness(false);h.app.onShow({query:{orderNo:'MO202610240001'}});h.flush();assert.equal(h.resumed,0);assert.equal(h.pending,'MO202610240001');const ready=harness(true);ready.app.onShow({query:{orderNo:'MO202610240001'}});ready.consume();ready.flush();assert.equal(ready.resumed,0)})
test('ordinary reopen does not replay a previously viewed order',()=>{const h=harness(true);h.app.onLaunch({query:{orderNo:'MO202610240001'}});h.app.onShow({query:{}});h.flush();assert.equal(h.resumed,0)})

test('T09 流水号冷启动只传递一次，混合编号不跳转',()=>{
  const h=harness(true)
  const options={query:{serialNo:'000128'}}
  h.app.onLaunch(options)
  h.app.onShow(options)
  assert.equal(h.pending,'serialNo=000128')
  h.flush()
  h.app.onShow({query:{orderNo:'MO202610240001',serialNo:'000128'}})
  h.flush()
  assert.equal(h.resumed,1)
})

test('T09 小程序新单跳转核对，旧单或无批次权限沿用原解析',async()=>{
  const script=fs.readFileSync(new URL('../src/pages/flow/order.vue',import.meta.url),'utf8')
    .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
  for(const [canUseLots,match] of [[true,true],[true,false],[false,true]]){
    const calls=[]
    const deps={
      extractOrderNo,lookupLot,scanError,getToken:()=> 'fixture',label:String,actionSpecs:{},eventNames:{},
      rememberOrder:()=>{},getAccess:()=>({canUseLots}),
      get:async(path,params)=>{calls.push({path,params});return {data:match?[{workorderId:19,orderNo:'MO202610240001'}]:[]}},
      resolve:async code=>{calls.push(code);return {kind:'legacy'}},
      uni:{removeStorageSync:key=>calls.push(key),redirectTo:({url})=>calls.push(url)}
    }
    const page=new Function(...Object.keys(deps),script)(...Object.values(deps))
    const state=page.data()
    page.onLoad.call(state,{orderNo:'MO202610240001'})
    await page.methods.load.call(state)
    assert.equal(state.error,'')
    const lookup={path:'/mes/routes/lots',params:{orderNo:'MO202610240001'}}
    assert.deepEqual(calls,!canUseLots?['MO202610240001']:match
      ?[lookup,'forgeflow-mini-return-order','/pages/lots/index?id=19']:[lookup,'MO202610240001'])
    assert.deepEqual(state.allowed,[])
  }
})

test('工单页直达冷启动只读一次，后续扫码仍按新目标跳转',()=>{
  for(const query of [{orderNo:'OLD-100'},{serialNo:'000128'}]){
    const h=harness(true)
    const options={path:'pages/flow/order',query}
    h.app.onLaunch(options)
    h.app.onShow(options)
    h.flush()
    assert.equal(h.resumed,0)
    h.app.onShow({path:'pages/flow/order',query:{orderNo:'MO202610240002'}})
    h.flush()
    assert.equal(h.resumed,1)
  }
})

test('冷启动多候选、跨类型同号、无权或断网均不改查旧单',async()=>{
  const script=fs.readFileSync(new URL('../src/pages/flow/order.vue',import.meta.url),'utf8')
    .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
  const row={workorderId:12,orderNo:'000128',serialNo:'999999'}
  for (const [result,hint] of [[[row,row],/多个/], [[{...row,orderNo:'WO-A',serialNo:'000128'}],/不一致/],
      [403,/无权限/],[0,/网络中断/]]) {
    const calls=[]
    const deps={extractOrderNo,lookupLot,scanError,getToken:()=> 'fixture',label:String,actionSpecs:{},eventNames:{},
      rememberOrder:()=>{},getAccess:()=>({canUseLots:true}),
      get:async(path,params)=>{
        calls.push({path,params})
        if(typeof result==='number')throw Object.assign(new Error('fixture'),{code:result})
        return {data:result}
      },
      resolve:async()=>{calls.push('legacy')},
      uni:{redirectTo:()=>calls.push('redirect')}
    }
    const page=new Function(...Object.keys(deps),script)(...Object.values(deps))
    const state=page.data()
    page.onLoad.call(state,{orderNo:'000128'})
    await page.methods.load.call(state)
    assert.match(state.error,hint)
    assert.deepEqual(calls,[{path:'/mes/routes/lots',params:{orderNo:'000128'}}])
    assert.equal(state.order,null)
  }
})

test('共享手机切换账号后忽略迟到的扫码结果',async()=>{
  const script=fs.readFileSync(new URL('../src/pages/flow/order.vue',import.meta.url),'utf8')
    .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
  for(const result of [[],[{workorderId:12,orderNo:'WO-123'}]]){
    const calls=[]
    let token='first'
    const deps={extractOrderNo,lookupLot,scanError,label:String,actionSpecs:{},eventNames:{},rememberOrder:()=>{},
      getAccess:()=>({canUseLots:true}),getToken:()=>token,
      get:async()=>{token='next';return {data:result}},
      resolve:async()=>calls.push('legacy'),uni:{removeStorageSync:()=>calls.push('remove'),redirectTo:()=>calls.push('redirect')}}
    const page=new Function(...Object.keys(deps),script)(...Object.values(deps))
    const state=page.data()
    page.onLoad.call(state,{orderNo:'WO-123'})
    await page.methods.load.call(state)
    assert.deepEqual(calls,[])
    assert.equal(state.order,null)
    assert.match(state.error,/登录已变化/)
  }
})
