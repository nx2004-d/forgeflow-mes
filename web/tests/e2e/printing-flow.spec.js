import { test, expect } from '@playwright/test'
import { login } from './fixtures'

const order = { workorderId:401, serialNo:'480401', orderNo:'PRINT-FIXTURE-401', designNo:'481215A01', personName:'甲' }
const stages = ['印刷样品','去印刷','印刷回','包装品检'].map((name,index) => ({
  stageId:index+15, seqNo:index+1, attemptNo:1, workshopNameSnapshot:name,
  workshopCodeSnapshot:'FORGEFLOW-N0'+[15,16,17,20][index]
}))
const button = (page,name) => page.getByRole('button',{name,exact:true})
const orderCard = page => page.getByRole('list',{name:'印刷订单'}).locator('li[data-serial="480401"]')

async function fixture(page, initial={}) {
  const state = { step:0, status:'WAIT_RECEIVE', version:0, assigned:true, sent:0, returned:0,
    block:'', calls:[], unexpected:[], errors:[], ...initial }
  const current = () => ({ ...stages[state.step],stageStatus:state.status })
  const task = () => ({ ...order, id:300, assignmentId:50, type:'SAMPLE', color:'金', targetQty:3,
    version:0, status:state.step ? 'DONE' : 'READY', completedQty:state.step ? 3 : 0, overallStatus:'OPEN',
    printingStage:current().workshopCodeSnapshot })
  const row = () => ({ ...order, personName:state.assigned ? '甲' : null, stageId:current().stageId, attemptNo:1,
    stageCode:current().workshopCodeSnapshot, stageStatus:state.status, sentQuantity:state.sent, returnedQuantity:state.returned,
    sampleAssigned:Number(state.assigned), needsDispatch:Number(!state.assigned) })
  page.on('pageerror',error => state.errors.push(error.message))
  await page.route('**/prod-api/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/prod-api'.length)
    const reply = data => route.fulfill({json:{code:200,data}})
    if (path==='/mes/coordination/summary') return reply({admin:false,pending:0})
    if (path==='/captchaImage') return route.fulfill({json:{code:200,captchaOnOff:false}})
    if (path==='/login') return route.fulfill({json:{code:200,token:'fixture-session'}})
    if (path==='/getInfo') return route.fulfill({json:{code:200,user:{userId:57,userName:'printer'},
      roles:['printing_operator'],permissions:['mes:printing:work']}})
    if (path==='/getRouters' || path==='/mes/printing/people') return reply([])
    if (path==='/mes/production-arrivals') return reply({cursor:'1',arrivals:state.arrivals || []})
    if (path==='/mes/printing/dispatch-queue/my-orders') {
      if (state.queueGate) await state.queueGate
      if (state.queueError) return route.fulfill({json:{code:500,msg:'待办读取失败'}})
      return reply(state.step<3 ? [row()] : [])
    }
    if (path==='/mes/printing/archive') {
      const rows=state.canUploadArchive ? [{designNo:order.designNo, personName:'乙', personKnown:true,
        orders:[{workorderId:order.workorderId,serialNo:order.serialNo}]}] : []
      return reply({rows,page:1,pageSize:25,total:rows.length})
    }
    if (path==='/mes/printing/tasks') {
      if (url.searchParams.get('status')==='ALL' && state.lookupGate) {
        await state.lookupGate
        return reply({rows:[{...task(),workorderId:402,serialNo:'480402'}],page:1,pageSize:20,total:1})
      }
      const rows=state.assigned && state.step<3 ? [task()] : []
      return reply({rows,page:1,pageSize:20,total:rows.length})
    }
    if (/^\/mes\/printing\/orders\/(401|402)\/artwork$/.test(path)) {
      return route.fulfill({status:404,json:{code:404,msg:'开单图稿待核对'}})
    }
    if (path==='/mes/printing/orders/401/photos') return reply([])
    if (path==='/mes/printing/orders/401/photos/workflow') {
      if (request.method()==='POST') state.selectedType=request.postDataJSON().productionType
      return reply({
        productionType:state.noPhoto ? state.selectedType : 'SAMPLE',tasks:[task()],
        evidenceTypes:state.noPhoto ? [] : ['SAMPLE'],hasSavedPhotos:!state.noPhoto,overallStatus:state.step?'DONE':'OPEN'
      })
    }
    if (/^\/mes\/(stage-handoffs|flow-trial)\/orders\/401$/.test(path)) return reply({enabled:true,orderId:401,stages:[]})
    if (path==='/badge/flow/orders/401/allowed-actions') return reply({
      order:{...order,templateVersion:state.templateVersion,version:state.version,currentStage:current(),flowStatus:'ACTIVE',stages:stages.map((stage,i)=>({
        ...stage,stageStatus:i<state.step?'DONE':i===state.step?state.status:'BLOCKED'
      }))},
      printingMovementRequired:state.step===1 || state.step===2,
      printingReview:state.step===2 ? {version:String(state.version).padStart(64,'0'),dispatchStage:16,dispatchAttempt:1} : undefined,
      printingMovementSent:state.sent,printingMovementReturned:state.returned,
      printingMovementLimit:state.step===1 ? 100 : undefined,
      printingMovementRemaining:state.step===2 ? state.sent-state.returned : undefined,
      printingBlockReason:state.block,allowedActions:state.block ? [] : [state.status==='WAIT_RECEIVE'?'RECEIVE_START':'COMPLETE']
    })
    if (request.method()==='POST') {
      const body=request.postDataJSON()
      state.calls.push({path,body})
      state.version++
      if (path==='/mes/printing/dispatch-queue/receive') {
        if (state.receiptGate) await state.receiptGate
        state.status='IN_PROGRESS'
        return reply({})
      }
      if (path==='/mes/printing/orders/401/photos/complete') {
        state.step=1
        state.status='WAIT_RECEIVE'
        return reply({overallStatus:'DONE',count:1})
      }
      if (path==='/badge/flow/stages/16/receive-start') state.status='IN_PROGRESS'
      else if (path==='/badge/flow/stages/16/complete') {
        state.sent=body.handoffQuantity
        state.step=2
      } else if (path==='/badge/flow/stages/17/complete') {
        state.returned+=body.handoffQuantity
        if (state.returned===state.sent) { state.step=3; state.status='WAIT_RECEIVE' }
      } else state.unexpected.push(path)
      return reply({workorderId:401,operationId:body.operationId,version:state.version})
    }
    state.unexpected.push(path)
    return route.fulfill({status:404,json:{code:404,msg:'未提供测试数据'}})
  })
  return state
}

async function move(page,label,amount,tooMany) {
  if (label==='登记实际回厂') {
    const panel=page.getByRole('region',{name:'本批印刷实收'})
    const input=panel.getByRole('spinbutton')
    await expect(input).toHaveValue(String(tooMany-1))
    await input.fill(String(tooMany))
    await expect(panel.getByRole('alert')).toContainText('多填了 1 件')
    await expect(button(panel,label)).toBeDisabled()
    await input.fill(String(amount))
    await button(panel,label).click()
    const check=page.getByRole('dialog',{name:/印刷回厂 · 提交前核对/})
    await expect(check).toContainText('480401')
    await check.getByRole('button',{name:/确认提交本批/}).press('Enter')
    await expect(check).toBeVisible()
    await button(check,'返回修改').click()
    await expect(input).toHaveValue(String(amount))
    await button(panel,label).click()
    await button(check,'确认提交本批 '+amount+' 件').click()
    return
  }
  await button(page,label).click()
  const dialog=page.getByRole('dialog',{name:label})
  const submit=button(dialog,'确认操作')
  if (tooMany) {
    await dialog.getByRole('spinbutton').fill(String(tooMany))
    await expect(dialog.getByRole('alert')).toContainText('多填了 1 件')
    await expect(submit).toBeDisabled()
  }
  if (amount) await dialog.getByRole('spinbutton').fill(String(amount))
  await submit.click()
  await expect(dialog).toHaveCount(0)
}

test('one worker order follows receipt, sample, dispatch and partial returns to the real next stage',async ({page})=>{
  await page.setViewportSize({width:390,height:844})
  const state=await fixture(page)
  await login(page,'/printing')
  const steps=page.getByRole('group',{name:'按印刷工序查待办'})
  await expect(steps.getByRole('button')).toHaveCount(3)
  await expect(steps.getByRole('button',{name:/印刷样品/})).toContainText('1')
  await expect(orderCard(page)).toContainText('确认收料')
  await expect(orderCard(page)).toHaveCount(1)
  await button(page,'打开订单 480401').click()
  const detail=page.getByRole('region',{name:'印刷订单详情'})
  const active=detail.locator('[aria-current="step"]')
  await expect(active).toContainText('印刷样品')
  await expect(button(detail,'完工')).toBeDisabled()
  let releaseReceipt
  state.receiptGate=new Promise(resolve=>{releaseReceipt=resolve})
  await button(detail,'确认收料').click()
  try {
    await expect(detail.locator('.printing-movement .next-step')).toContainText('正在更新收料记录')
    await expect(detail.locator('.sheet-receive .action-reason')).toContainText('正在更新收料记录')
  } finally { releaseReceipt() }
  await expect(detail).toContainText('每项还差 3 件')
  await button(detail,'填写完成件数').click()
  await expect(detail.getByLabel('本次每项完成数量')).toBeFocused()
  await detail.getByLabel('本次每项完成数量').fill('3')
  await button(detail,'完工').click()
  await expect(active).toContainText('去印刷')
  await move(page,'接收并开始')
  await move(page,'登记实际送出',100,101)
  await expect(active).toContainText('印刷回')
  await move(page,'登记实际回厂',70,101)
  await expect(detail).toContainText('还差 30 件')
  await button(detail,'‹ 返回订单').click()
  await expect(button(page,'印刷待办')).toHaveAttribute('aria-pressed','true')
  await steps.getByRole('button',{name:/印刷回/}).click()
  await expect(orderCard(page)).toContainText('还差 30 件')
  await button(orderCard(page),'打开订单 480401').click()
  await move(page,'登记实际回厂',30,31)
  await expect(detail).toContainText('印刷已完成，已转到包装品检')
  await expect(detail).not.toContainText('大货照片')
  expect(state.calls.map(call=>call.path.split('/').at(-1))).toEqual(['receive','complete','receive-start','complete','complete','complete'])
  expect(state.calls.slice(3).map(call=>call.body.handoffQuantity)).toEqual([100,70,30])
  expect(state.errors).toEqual([])
  expect(state.unexpected).toEqual([])
})

test('an active return without a photo task is reachable from the arrival notice, and gaps are actionable',async ({page})=>{
  await page.setViewportSize({width:320,height:640})
  const state=await fixture(page,{step:2,status:'IN_PROGRESS',assigned:false,sent:40,returned:28,
    block:'异常实收还有 12 件待确认。请上一道人员在「补报审批」核对通过后再交出'})
  await login(page,'/printing?stage=FORGEFLOW-N017&arrivals=480401')
  await button(page,'本工序全部').click()
  await expect(page).toHaveURL(/\/printing$/)
  await expect(page.getByRole('button',{name:/印刷回/})).toHaveAttribute('aria-pressed','true')
  await expect(orderCard(page)).toContainText('还差 12 件')
  await button(orderCard(page),'打开订单 480401').click()
  const detail=page.getByRole('region',{name:'印刷订单详情'})
  await expect(detail).toContainText('送出 40 件')
  await expect(detail).toContainText('已回 28 件')
  await expect(detail).toContainText('12 件待确认')
  await expect(detail).toContainText('补报审批')
  await expect(button(detail,'登记实际回厂')).toHaveCount(0)
  await expect(detail.getByRole('heading',{name:'印刷照片'})).toHaveCount(0)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  expect(state.calls).toEqual([])
  expect(state.errors).toEqual([])
  expect(state.unexpected).toEqual([])
})

test('a missing sample assignment gives the responsible role and a worker cannot receive on behalf of a manager',async ({page})=>{
  const state=await fixture(page,{assigned:false})
  await login(page,'/printing')
  await page.getByRole('button',{name:/印刷样品/}).click()
  await expect(orderCard(page)).toContainText('待派送')
  await expect(orderCard(page).getByRole('button',{name:'选人派送'})).toHaveCount(0)
  await button(orderCard(page),'打开订单 480401').click()
  await expect(page.getByText(/还没派送样品/)).toContainText('印刷负责人')
  await expect(button(page,'确认收料')).toHaveCount(0)
  await expect(page.getByRole('link',{name:'去派送样品'})).toHaveCount(0)
  expect(state.calls).toEqual([])
  state.assigned=true
  await button(page,'刷新进度').click()
  await button(page,'确认收料').click()
  await expect(button(page,'＋ 添加照片')).toBeEnabled()
  await expect(button(page,'完工')).toBeEnabled()
  await expect(page.getByText('正在核对本单报工记录…')).toHaveCount(0)
  expect(state.errors).toEqual([])
  expect(state.unexpected).toEqual([])
})

test('a failed receipt lookup cannot enable a new sample report from a saved photo',async ({page})=>{
  const state=await fixture(page,{queueError:true})
  await login(page,'/printing')
  await button(page,'打开订单 480401').click()
  await expect(page.getByRole('region',{name:'印刷订单详情'})).toContainText('还没核实本轮派送和收料')
  await expect(button(page,'完工')).toBeDisabled()
  state.queueError=false
  await button(page,'刷新待办').click()
  await expect(button(page,'完工')).toBeDisabled()
  await button(page,'确认收料').click()
  await expect(button(page,'完工')).toBeEnabled()
  expect(state.calls.map(call=>call.path)).toEqual(['/mes/printing/dispatch-queue/receive'])
})

test('one tap opens sample capture while unrelated arrival notices stay unread',async ({page})=>{
  const arrival={workorderId:'401',stageId:'15',serialNo:'480401',stageCode:'FORGEFLOW-N015',stageName:'印刷样品',
    attemptNo:1,kind:'PRINTING_ASSIGNED'}
  const state=await fixture(page,{noPhoto:true,status:'IN_PROGRESS',arrivals:[arrival,
    {...arrival,workorderId:'402',serialNo:'480402',stageId:'27',stageCode:'FORGEFLOW-N017',stageName:'印刷回',kind:'HANDOFF'}]})
  await login(page,'/printing')
  const toast=page.getByRole('region',{name:'新订单提醒'})
  await expect(toast).toContainText('印刷样品新增 1 单')
  await button(page,'打开订单 480401').click()
  await expect(toast).not.toContainText('印刷样品')
  await expect(toast).toContainText('印刷回新增 1 单')
  await button(page,'添加样品照片').click()
  await expect(button(page,'样品')).toHaveAttribute('aria-pressed','true')
  await expect(button(page,'拍照')).toBeEnabled()
  await expect(button(page,'从相册选多张')).toBeEnabled()
  await expect(button(page,'完工')).toBeDisabled()
  expect(state.selectedType).toBe('SAMPLE')
  expect(state.calls).toEqual([])
  expect(state.errors).toEqual([])
})

test('choosing a card supersedes an older pending serial number lookup',async ({page})=>{
  let release
  const lookupGate=new Promise(resolve=>{release=resolve})
  const state=await fixture(page,{lookupGate})
  await login(page,'/printing')
  const search=page.getByRole('searchbox',{name:'图号 / 流水号 / 色号'})
  await search.fill('480402')
  const old=url=>url.includes('/mes/printing/tasks') && url.includes('status=ALL')
  const started=page.waitForRequest(req=>old(req.url()))
  await search.press('Enter')
  await started
  await search.clear()
  await button(page,'打开订单 480401').click()
  const response=page.waitForResponse(res=>old(res.url()))
  release()
  await (await response).finished()
  await expect(button(page,'确认收料')).toBeVisible()
  await expect(page.getByRole('region',{name:'印刷订单详情'})).toContainText('#480401')
  expect(state.unexpected).toEqual([])
})

test('T19 新版印刷单须按当前版本和批次核对，旧动作不可放行',async({page})=>{
  const state=await fixture(page,{step:1,status:'IN_PROGRESS',assigned:false,templateVersion:'explicit-v1'})
  await login(page,'/scan/upload?orderNo='+order.orderNo)
  await expect(page.getByRole('region',{name:'印刷订单详情'})).toContainText('新版订单请按有效图稿和本批交接记录办理')
  await expect(button(page,'登记实际送出')).toHaveCount(0)
  expect(state.calls).toEqual([])
})

test('cold QR entry waits for a movement-only order even when no reporting task is listed',async ({page})=>{
  let release
  const queueGate=new Promise(resolve=>{release=resolve})
  const state=await fixture(page,{step:1,status:'IN_PROGRESS',assigned:false,queueGate})
  await login(page,'/scan/upload?orderNo='+order.orderNo)
  await expect(page.getByText('正在查找印刷订单…')).toBeVisible()
  release()
  await expect(button(page,'登记实际送出')).toBeVisible()
  await expect(page.getByRole('region',{name:'印刷订单详情'})).toContainText('#480401')
  expect(state.calls).toEqual([])
  expect(state.unexpected).toEqual([])
})

test('an exact confirmed archive order keeps its upload entry alongside a movement without a task',async ({page})=>{
  const state=await fixture(page,{step:1,status:'IN_PROGRESS',assigned:false,canUploadArchive:true})
  await login(page,'/scan/upload?orderNo='+order.orderNo)
  await expect(button(page,'登记实际送出')).toBeEnabled()
  await button(page,'＋ 添加照片').click()
  await expect(button(page,'拍照')).toBeEnabled()
  await expect(button(page,'从相册选多张')).toBeEnabled()
  expect(state.calls).toEqual([])
  expect(state.unexpected).toEqual([])
})

test('a manager opens the same unassigned order in the live dispatch inbox and can return to the full list',async ({page})=>{
  const state=await fixture(page,{assigned:false})
  await page.route('**/prod-api/getInfo',route=>route.fulfill({json:{code:200,user:{userId:57,userName:'printer'},
    roles:['printing_manager'],permissions:['mes:printing:manage','mes:printing:work']}}))
  await page.route('**/prod-api/mes/printing/dispatch-tasks',route=>route.fulfill({json:{code:200,data:{rows:[]}}}))
  await page.route('**/prod-api/mes/printing/dispatch-queue',route=>route.fulfill({json:{code:200,data:{
    rows:[order,{...order,workorderId:402,serialNo:'480402'}],people:[{id:3,name:'乙'}]}}}))
  await login(page,'/printing')
  await page.getByRole('button',{name:/印刷样品/}).click()
  await expect(orderCard(page).getByRole('button',{name:'选人派送'})).toBeVisible()
  await button(orderCard(page),'#480401').click()
  await page.getByRole('link',{name:'去派送样品'}).click()
  const inbox=page.getByRole('list',{name:'印刷订单'})
  await expect(inbox.getByRole('button',{name:'选人派送'})).toHaveCount(1)
  await expect(inbox).toContainText('#480401')
  await expect(inbox).not.toContainText('#480402')
  await page.getByRole('link',{name:'全部待派送'}).click()
  await expect(inbox).toContainText('#480402')
  expect(state.calls).toEqual([])
  expect(state.errors).toEqual([])
  expect(state.unexpected).toEqual([])
})
