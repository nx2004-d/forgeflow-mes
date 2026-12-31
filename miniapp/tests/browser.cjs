const {chromium}=require(process.env.PLAYWRIGHT_MODULE)
const assert=require('node:assert/strict')
const fs=require('node:fs')
let activePage
const path=require('node:path')
const fixture=process.env.FORGEFLOW_H5_BUILD
const base=fixture?'http://fixture.invalid:48080':'http://127.0.0.1:4173'
;(async()=>{
 const browser=await chromium.launch()
 const context=await browser.newContext({viewport:{width:390,height:844},serviceWorkers:'block'})
 if(fixture){
  // Serve a compiled H5 build from disk. No request may leave the browser.
  const root=fs.realpathSync(fixture)
  await context.route('**/*',async route=>{
   const url=new URL(route.request().url())
   if(url.origin!==base||route.request().method()!=='GET')return route.abort()
   const file=path.resolve(root,url.pathname==='/'?'index.html':'.'+url.pathname)
   if(!file.startsWith(root+path.sep)||!fs.existsSync(file)||!fs.statSync(file).isFile()||
      !fs.realpathSync(file).startsWith(root+path.sep))return route.abort()
   return route.fulfill({path:file})
  })
 }
 const page=await context.newPage();activePage=page;page.setDefaultTimeout(12000)
 const errors=[];page.on('pageerror',e=>{errors.push(e.message);console.error('PAGE ERROR',page.url(),e.stack)})
 await page.addInitScript(()=>window.addEventListener('unhandledrejection',event=>console.error('UNHANDLED REJECTION',JSON.stringify(event.reason))))
 page.on('console',msg=>{if(msg.type()==='error')console.error('BROWSER CONSOLE',msg.text())})
 let order={workorderId:100,orderNo:'WO-100',version:0,flowStatus:'ACTIVE',currentStageId:1,progressPercent:0,stages:[1,2].map(id=>({stageId:id,seqNo:id,workshopNameSnapshot:id===1?'制模':'包装',stageStatus:id===1?'WAIT_RECEIVE':'BLOCKED',attemptNo:1}))}
 let events=[],writes=[],loss=false,conflict=false,forbidden=false,oldReads=0
 const update=()=>{order.currentStage=order.stages.find(s=>s.stageId===order.currentStageId);order.progressPercent=order.stages.filter(s=>s.stageStatus==='DONE').length*50}
 update()
 const actions=()=>order.flowStatus==='WAIT_CLOSE'?['CLOSE']:order.flowStatus==='ON_HOLD'?['RESOLVE_REWORK']:['CLOSED','SHIPPED'].includes(order.flowStatus)?[]:order.currentStage.stageStatus==='WAIT_RECEIVE'?['RECEIVE_START','CANCEL']:['COMPLETE','REQUEST_REWORK','CANCEL']
 const profile={user:{userId:7,userName:'fixture',nickName:'测试员工'},departments:[{departmentId:1,departmentName:'制模'}],access:{canReport:true,manager:false}}
 const coloringJob={id:5,workOrderNo:'COLOR-5',status:'WAIT_REPORT',quantity:10,assignedQty:10,assignmentPhase:'FULL',
  assignments:[{id:8,worker_name:'测试员工',quantity:10,actor_name:'测试主管',created_at:'2026-10-24 11:30:00'}],
  assignmentSummary:{total:10,assigned:10,remain:0},stepFlags:{canAssign:false,canReport:true},
  inspections:[{inspection_id:23,passed_qty:10,rejected_qty:0}],inspectionPendingQuantity:0}
 const apiRoute=fixture?url=>url.origin===base&&/^\/(badge|mes|api)\//.test(url.pathname):'**/test-api/**'
 await page.route(apiRoute,async route=>{
  const req=route.request(),u=new URL(req.url()),p=u.pathname.replace('/test-api',''),body=req.method()==='POST'?req.postDataJSON():null
  const reply=data=>route.fulfill({json:{code:200,data}})
  if(p==='/badge/mini/auth/password')return reply({...profile,token:'fixture-token'})
  if(p==='/badge/mini/me')return reply(profile)
  if(p==='/badge/mini/recent')return reply({rows:[],total:0})
  if(p==='/badge/mini/report-departments')return reply(profile.departments)
  if(p==='/api/coloring/jobs')return reply({rows:[coloringJob],total:1})
  if(p==='/api/coloring/jobs/5')return reply(coloringJob)
  if(p==='/badge/flow/my/queue')return reply({rows:[order],total:1})
  if(p==='/badge/flow/resolve'){
   if(forbidden)return route.fulfill({json:{code:403,msg:'无权查看该订单'}})
   if(u.searchParams.get('orderNo')==='OLD-100')return route.fulfill({json:{code:404,msg:'旧订单'}})
   update();return reply({order,allowedActions:actions(),expectedVersion:order.version})
  }
  if(p.endsWith('/timeline'))return reply(events)
  if(p==='/badge/mini/order'){oldReads++;return reply({orderNo:'OLD-100',orderTitle:'历史订单',quantity:10,status:'CONFIRMED'})}
  if(req.method()==='POST'&&p.startsWith('/badge/flow/')){
   writes.push({p,body})
   if(conflict){conflict=false;order.version++;return route.fulfill({json:{code:409,msg:'冲突'}})}
   if(!events.some(e=>e.operationId===body.operationId)){
    assert.equal(body.expectedVersion,order.version)
    const action=p.split('/').pop(),stageId=order.currentStageId,attemptNo=order.currentStage.attemptNo,fromStatus=order.currentStage.stageStatus
    const eventTypes={'receive-start':'RECEIVED_STARTED',complete:'STAGE_COMPLETED','request-rework':'REWORK_REQUESTED','resolve-rework':'REWORK_APPROVED',close:'ORDER_CLOSED',cancel:'ORDER_CANCELED'}
    if(action==='receive-start'){order.currentStage.stageStatus='IN_PROGRESS';order.currentStage.receivedAt='2026-10-24 12:00:00'}
    if(action==='complete'){order.currentStage.stageStatus='DONE';order.currentStage.completedAt='2026-10-24 12:10:00';if(order.currentStageId===2)order.flowStatus='WAIT_CLOSE';else{order.currentStageId=2;order.stages[1].stageStatus='WAIT_RECEIVE'}update()}
    if(action==='request-rework')order.flowStatus='ON_HOLD'
    if(action==='resolve-rework'){order.flowStatus='ACTIVE';order.currentStage.stageStatus='WAIT_RECEIVE';order.currentStage.attemptNo++}
    if(action==='close')order.flowStatus='CLOSED'
    if(action==='cancel')order.flowStatus='CANCELED'
    order.version++;update();events.push({eventId:events.length+1,eventType:eventTypes[action],stageId,attemptNo,actorUserId:7,fromStatus,toStatus:order.currentStage.stageStatus,operationId:body.operationId,createdAt:'2026-10-24 12:10:00',remark:body.remark})
   }
   if(loss){loss=false;return route.abort('connectionreset')}
   return reply({version:order.version})
  }
  return route.fulfill({status:404,json:{code:404,msg:'fixture unmatched '+p}})
 })
 const buttonLabels=new Set(['使用员工账号登录','登录','我的部门任务 · 接单与完工','接收并开始','完成本部门','申请返工','审批返工','确认关单','取消订单','确认操作','重试原操作','打开旧订单报工'])
 const lookup=text=>buttonLabels.has(text)?page.getByText(text,{exact:true}).locator('xpath=ancestor-or-self::*[self::uni-button or self::button][1]'):page.getByText(text,{exact:true})
 const click=text=>lookup(text).click()
 const visible=text=>lookup(text).waitFor({state:'visible'})
 let navigation=0
 const go=async path=>{await page.goto(base+'/?testNavigation='+(++navigation)+'#/'+path)}
 const act=async text=>{await click(text);await click('确认操作')}
 fs.mkdirSync('test-results',{recursive:true})
 let passed=0
 const reason=text=>page.locator('.action-reason').filter({hasText:text})
 await go('pages/login/index');await click('使用员工账号登录');await visible('员工账号登录')
 await reason('账号和密码未填写').waitFor()
 const draftKeys=['forgeflow-mini-lots:8:347','forgeflow-mini-lot-photo:8:347:1','forgeflow-mini-lot-return:8:order','forgeflow-mini-lots:7:999']
 await page.evaluate(keys=>keys.forEach(key=>localStorage.setItem(key,'pending')),draftKeys)
 await page.locator('input').nth(0).fill('fixture')
 await reason('缺少密码').waitFor()
 await page.locator('input').nth(1).fill('fixture-only')
 await page.locator('.login-panel .action-reason').waitFor({state:'hidden'})
 await click('登录');await visible('我的部门任务 · 接单与完工')
 await reason('无管理权限').waitFor()
 assert.deepEqual(await page.evaluate(keys=>keys.map(key=>localStorage.getItem(key)),draftKeys),[null,null,null,'pending'])
 passed++;console.log('PASS login clears other users’ lot drafts and retains this user’s pending operation')
 await page.getByText('登录成功',{exact:true}).waitFor({state:'hidden'})
 await page.setViewportSize({width:320,height:720})
 assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true)
 await page.screenshot({path:'test-results/home-permission.png'})
 await page.setViewportSize({width:390,height:844})
 passed++;console.log('PASS login hints clear and home explains missing access')
 await click('我的部门任务 · 接单与完工');await visible('WO-100');await click('WO-100');await visible('接收并开始');passed++;console.log('PASS department queue and allowed actions')
 loss=true;await act('接收并开始');await visible('重试原操作');const first=writes[0];await page.reload();await visible('重试原操作');await click('重试原操作');await visible('完成本部门');assert.deepEqual(writes[1],first);passed++;console.log('PASS lost response survives reload and same UUID retry')
 conflict=true;await act('完成本部门');await visible('冲突。已刷新状态，请核对后重新选择。');const before=writes.length;assert.equal(before,3);await act('完成本部门');await visible('接收并开始');assert.notEqual(writes[3].body.operationId,writes[2].body.operationId);assert.equal(writes[3].body.expectedVersion,2);passed++;console.log('PASS conflict refresh and explicit reconfirm')
 await act('接收并开始');await visible('申请返工');await click('申请返工')
 const missingReason=reason('原因未填写')
 await missingReason.waitFor({state:'visible'})
 assert.equal(await missingReason.evaluate(el=>getComputedStyle(el).color),'rgb(180, 35, 24)')
 await page.locator('textarea').fill('检查返工')
 await missingReason.waitFor({state:'hidden'})
 await click('确认操作');await visible('审批返工');await click('审批返工');await page.locator('textarea').fill('批准重做');await click('确认操作');await visible('接收并开始');assert.equal(order.currentStage.attemptNo,2);passed++;console.log('PASS inline rework reason and repeat attempt')
 await act('接收并开始');await visible('完成本部门');await act('完成本部门')
 await visible('生产已完成，请发货人员核对包装和发货记录。')
 assert.equal(order.flowStatus,'WAIT_CLOSE')
 assert.equal(await lookup('确认关单').count(),0)
 const completedWrites=writes.length
 for(const [status,message] of [['SHIPPED','已发货，请由业务员核实客户收货及质量情况。'],['CLOSED','订单已关单，如需更正请联系订单负责人核对。']]){
   order.flowStatus=status;order.version++;await page.reload();await visible(message)
   assert.equal(await lookup('确认关单').count(),0)
 }
 assert.equal(writes.length,completedWrites)
 assert.equal(writes.some(row=>row.p.endsWith('/close')),false)
 passed++;console.log('PASS shipping and customer confirmation remain outside employee production actions')
 await page.getByText('操作已确认',{exact:true}).waitFor({state:'hidden'});await page.screenshot({path:'test-results/flow-mobile.png',fullPage:true});assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true)
 forbidden=true;await go('pages/flow/order?orderNo=WO-100');await visible('无权查看该订单');assert.equal(oldReads,0);passed++;console.log('PASS forbidden does not fall back')
 forbidden=false;await go('pages/flow/order?orderNo=OLD-100');await visible('打开旧订单报工');await click('打开旧订单报工');await visible('历史订单');assert.equal(oldReads,2);assert.equal(writes.some(w=>w.p.includes('/badge/mini/report')),false);passed++;console.log('PASS explicit legacy read compatibility')
 const quantity=page.locator('.quantity-field input')
 await quantity.fill('0')
 await reason('大于 0').waitFor()
 await page.screenshot({path:'test-results/report-quantity.png',fullPage:true})
 await quantity.fill('4')
 await reason('大于 0').waitFor({state:'hidden'})
 assert.equal(await page.locator('.submit-button[disabled]').count(),0)
 passed++;console.log('PASS quantity correction restores reporting without posting')
 await go('pages/workbench/index')
 await reason('缺少上色查询权限').waitFor()
 profile.access.coloringQuery=true
 await page.reload()
 await page.locator('.tool-row').filter({hasText:'上色作业'}).filter({hasText:'只读'}).click()
 await click('COLOR-5')
 await reason('请有上色操作权限的人员').waitFor()
 assert.equal(await reason('请上色质检员处理质检').count(),0)
 assert.equal(await page.locator('.detail .primary-button[disabled]').count(),1)
 await page.screenshot({path:'test-results/coloring-readonly.png',fullPage:true})
 profile.access.coloringOperate=true
 await go('pages/workbench/index')
 await page.locator('.tool-row').filter({hasText:'质检拍照'}).click()
 await reason('缺少工单号').waitFor()
 await page.locator('.coloring-page input').first().fill('COLOR-5')
 await reason('缺少工单号').waitFor({state:'hidden'})
 await click('COLOR-5')
 await visible('确认报工')
 assert.equal(await page.locator('.detail .primary-button[disabled]').count(),0)
 assert.equal(await reason('请有上色操作权限的人员').count(),0)
 assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true)
 passed++;console.log('PASS coloring access, read-only reporting and operator recovery')
 const openColorJob=()=>page.locator('.coloring-page .card').filter({hasText:'COLOR-5'}).click()
 coloringJob.canOperate=false
 await openColorJob()
 await reason('请有上色操作权限的人员').waitFor()
 assert.equal(await page.locator('.detail .primary-button[disabled]').count(),1)
 Object.assign(coloringJob,{canOperate:true,status:'WAIT_INSPECT',inspections:[],inspectionPendingQuantity:3,
  inspectionProgress:[{remaining:3},{remaining:3}],stepFlags:{canInspect:true,canReport:false,canAssign:false}})
 await openColorJob()
 await reason('还有 3 件待检，需按人质检').waitFor()
 assert.equal(await page.locator('.step .quiet-button[disabled]').filter({hasText:'确认质检'}).count(),1)
 assert.equal(await reason('6 件待检').count(),0)
 passed++;console.log('PASS coloring job permission and per-assignment inspection next step')
 profile.access.canUseLots=true
 await page.evaluate(()=>localStorage.clear());await go('pages/flow/order?orderNo=WO-100');await click('使用员工账号登录');await visible('员工账号登录');await page.locator('input').nth(0).fill('fixture');await page.locator('input').nth(1).fill('fixture-only');await click('登录');await visible('WO-100');passed++;console.log('PASS scanned destination survives login')

 // The compiled H5 page must store, recover and clear pending operations through uni-app.
 const hit=async text=>page.locator("uni-button").filter({hasText:new RegExp('^'+text+'$')}).click()
 const endpoint=(fixture?'':'/test-api')+'/mes/routes/orders/347/lots'
 let snapshot, outcome, action, postCount, getCount
 await page.route(url=>url.origin===base && (url.pathname===endpoint || url.pathname.startsWith(endpoint+'/receipts/')), async route=>{
   const req=route.request()
   const respond=data=>route.fulfill({json:{code:200,data}})
   if(req.method()==='POST'){
     const body=req.postDataJSON()
     assert.equal(body.action,action)
     assert.equal(body.stageId,31)
     assert.equal(body.expectedVersion,7)
     assert.equal(body.lotId,25)
     assert.equal(body.issueId,779)
     assert.equal(body.reason,'合成复核')
     assert.equal(body.quantity,undefined)
     assert.ok(body.operationId)
     ++postCount
     const accepted=action==='APPROVE', qty=accepted?95:90
     outcome={workorderId:347,serialNo:snapshot.serialNo,operationId:body.operationId,version:8,stageId:31,
        action,quantity:accepted?95:10,receivedQuantity:qty,differenceQuantity:100-qty,requestedQuantity:95,firstReceipt:true,
        time:'2026-12-26T15:00:00',lotId:25}
     snapshot={...snapshot,version:8,issues:[]}
     if(accepted)return route.abort('connectionreset')
     return respond(outcome)
   }
   if(new URL(req.url()).pathname===endpoint)return respond(snapshot)
   assert.ok(req.url().endsWith('/receipts/'+outcome.operationId))
   ++getCount
   return respond(outcome)
 })
 for(const who of ['REJECT','APPROVE']){
   postCount=getCount=0
   action=who
   const label=who==='APPROVE'?'批准':'驳回'
   const baseLot={stageId:31,attemptNo:1,lotId:25,code:'FORGEFLOW-N011',name:'上色'}
   snapshot={workorderId:347,serialNo:'930002347',designNo:'SYNTHETIC',revision:1,version:7,required:100,quantity:100,material:'无',phase:'BULK',
     actions:[],steps:[],lots:[{...baseLot,state:'DIFFERENCE',quantity:10,batchNo:'B25',canRead:true,actions:[]}],
     issues:[{...baseLot,issueId:779,kind:'CORRECT',firstReceipt:true,correctionMin:1,correctionMax:100,receivedQuantity:90,quantity:95,reason:'实物漏点 5 件',actions:['APPROVE','REJECT']}]}
   await go('pages/lots/index?id=347')
   await hit(label)
   const box=page.locator('.correction-review')
   await box.waitFor()
   const text=await box.innerText()
   for(const check of ['原计划 100 件','原实收 90 件','申请更正为 95 件','批准后还需补收 5 件','实物漏点 5 件'])assert.ok(text.includes(check),check)
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true)
   await page.locator('.editor textarea').fill('合成复核')
   await hit('确认'+label)
   if(who==='APPROVE'){
     await page.getByText('核对原操作',{exact:true}).waitFor()
     assert.ok(await page.evaluate(()=>localStorage.getItem('forgeflow-mini-lots:7:347')))
     await page.reload()
     await hit('核对原操作')
   }
   const msg=page.locator('.card.success')
   await msg.waitFor()
   const detail=await msg.innerText()
   assert.ok(detail.includes(who==='APPROVE'?'已批准更正，实收 95 件，待补 5 件':'已驳回更正，实收 90 件，待补 10 件'),detail)
   assert.equal(postCount,1)
   assert.equal(getCount,who==='APPROVE'?1:0)
   assert.equal(await page.evaluate(()=>localStorage.getItem('forgeflow-mini-lots:7:347')),null)
   passed++;console.log('PASS first receipt '+who+' confirms the original quantity and outstanding amount without resubmitting')
 }
 assert.deepEqual(errors,[])
 fs.writeFileSync('test-results/browser-summary.json',JSON.stringify({passed,failed:0,environment:'H5 Chromium with explicit mocked API; not WeChat device or real Java'},null,2))
 console.log('BROWSER TESTS: '+passed+' passed, 0 failed')
 await browser.close()
})().catch(async e=>{console.error(e);if(activePage){console.log('PAGE TEXT',await activePage.locator('body').innerText());await activePage.screenshot({path:'test-results/failure.png',fullPage:true})}process.exit(1)})
