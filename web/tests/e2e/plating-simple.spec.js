import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test.skip(process.env.VITE_ENABLE_PLATING_MOBILE !== 'true', '仅在开启电镀移动端时运行')
test.use({ viewport:{ width:390, height:844 }, serviceWorkers:'block' })

const picture = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
const apiRoot = '/prod-api/mes/plating'
const button = (scope, name) => scope.getByRole('button', { name, exact:true })
const tab = (page, name) => page.locator('.plm-tabs button').filter({ hasText:name })
const action = (page, task) => page.locator('.plm-line').filter({ hasText:task.serialNo }).locator('button.plm-act')

function order(workorderId, lane, quantity) {
  return {
    workorderId, serialNo:String(470000 + workorderId), orderNo:'TEST-PLATE-' + workorderId,
    stageId:workorderId + 100, stageVersion:2, attemptNo:1, stageKey:'BEFORE',
    batchKind:'BULK', batchNo:1, sourceBatch:'TEST-' + workorderId, platingColor:'亮镍',
    supplierName:'测试电镀厂', orderQuantity:120, lane, key:lane + '-' + workorderId, quantity
  }
}
const receive = order(1, 'RECEIVE', 120)
const send = { ...order(2, 'SEND', 120), supplierName:null, remainingQuantity:120 }
const lot = { reviewVersion:'r1', dispatchNo:'D-41', dispatchId:41, dispatchLineId:51, sentQuantity:120 }
const returned = { ...order(3, 'RETURN', 10), ...lot, returnedQuantity:110 }
const inspect = { ...order(4, 'INSPECTION', 30), ...lot, dispatchId:42, dispatchLineId:52,
  returnId:62, returnLineId:72, photoCount:0 }
const handoff = { ...inspect, key:'HANDOFF-95', lane:'HANDOFF', inspectionId:95, quantity:27,
  qualifiedQuantity:30, nextStageId:114, nextStageName:'上色过程', nextStageCode:'FORGEFLOW-N011',
  receivers:[{userId:8,nickName:'测试甲'},{userId:9,nickName:'测试乙'}] }

async function openBoard(page, tasks, permission='mes:plating:manage',role='plating_operator',path='/plating',resume) {
  await backend(page, { permissions:[permission] })
  if (resume) await page.route('**/prod-api/mes/quality/checks/71/resume',r=>r.fulfill(resume))
  await page.route('**/prod-api/getInfo', route => route.fulfill({json:{
    code:200,user:{userId:7,userName:'fixture'},roles:[role],permissions:[permission]
  }}))
  await page.route('**/prod-api/mes/plating/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice(apiRoot.length)
    const ok = data => route.fulfill({ json:{ code:200, data } })
    if (path === '/mobile/tasks') {
      const { lane='ALL', search='', pageNum='1', pageSize='20' } = Object.fromEntries(url.searchParams)
      const matches = tasks.filter(t => [t.serialNo,t.orderNo,t.sourceBatch,t.supplierName]
        .some(value => value?.toLowerCase().includes(search.toLowerCase())))
      const rows = matches.filter(t => lane === 'ALL' || t.lane === lane)
      const start = (+pageNum - 1) * +pageSize
      return ok({ rows:rows.slice(start,start + +pageSize), total:rows.length, allTotal:matches.length,
        pendingCount:0, pageNum:+pageNum, pageSize:+pageSize })
    }
    if (path.endsWith('/artworks')) return route.fulfill({json:{code:200,data:[{artworkId:1}]}})
    if (path.endsWith('/artwork') || path === '/returns/62/photos/82/content') return route.fulfill({ contentType:'image/png', body:picture })
    if (path.startsWith('/mobile/orders/')) {
      const rows = tasks.filter(t => path === '/mobile/orders/' + t.workorderId)
      const records=rows.filter(row=>row.photoCount).map(row=>({returnId:row.returnId,returnLineId:row.returnLineId,photoId:82}))
      return ok({ rows, batches:[], records })
    }
    if (request.method() === 'POST') {
      if (path === '/returns/62/handoffs') {
        const sent = request.postDataJSON().lines[0].quantity
        tasks = tasks.map(t=>t.key===handoff.key ? {...t,quantity:t.quantity-sent} : t).filter(t=>t.quantity)
        return ok({handoffId:87})
      }
      if (path === '/returns/62/photos') return ok({ photoId:82 })
      if (path === '/returns/62/inspect') {
        const { replateQuantity, qualifiedQuantity } = request.postDataJSON().lines[0]
        tasks = replateQuantity ? [{ ...inspect, lane:'REPLATE', key:'REPLATE-72', quantity:replateQuantity }] : []
        if(qualifiedQuantity)tasks.push({...handoff,qualifiedQuantity,quantity:qualifiedQuantity})
        return ok({})
      }
      if (path === '/mobile/intake-dispatch') {
        const {quantity,sentQuantity,supplierName} = request.postDataJSON()
        const remainingQuantity = quantity-sentQuantity
        const lane = remainingQuantity ? 'SEND' : 'RETURN'
        tasks = [{ ...tasks[0], key:lane+'-1', lane, quantity:remainingQuantity || sentQuantity,
          supplierName, sentQuantity, remainingQuantity, stageVersion:3 }]
        return ok({lane,acceptedQuantity:quantity,sentQuantity,remainingQuantity,dispatchNo:'TEST-QUICK'})
      }
      if (path === '/mobile/intake') {
        const { decision, reason } = request.postDataJSON()
        const lane = decision === 'HOLD' ? 'HOLD' : 'SEND'
        tasks = [{ ...receive, key:lane + '-1', lane, holdReason:reason, canRelease:false }]
        return ok({ lane, stageVersion:3 })
      }
      if (path === '/dispatches' || path === '/dispatches/41/returns' || path === '/returns/62/replate-dispatches') {
        tasks = []
        return ok({})
      }
    }
    throw new Error('未模拟的电镀请求 ' + request.method() + ' ' + path)
  })
  await page.route('**/*', route => new URL(route.request().url()).hostname === '127.0.0.1'
    ? route.fallback() : route.abort())
  await login(page,path)
  if (!path.includes('resumeCheck')) await expect(page.locator('.plm-line').first()).toBeVisible()
}

test('从车间返镀只打开原单关联批次，不混入同单的合格派单或另一次回厂',async({page})=>{
  await openBoard(page,[handoff,
    {...inspect,lane:'REPLATE',key:'REPLATE-72',quantity:3},
    {...inspect,lane:'REINSPECTION',key:'REINSPECTION-79',returnLineId:79,quantity:2},
    {...inspect,lane:'REPLATE',key:'REPLATE-89',returnLineId:89,quantity:16}
  ],'mes:plating:manage','plating_manager','/plating?batch=470004&replateOrder=4&returnLines=72,79')
  await expect(page.getByText('关联返镀 2 批')).toBeVisible()
  await expect(page.locator('.plm-line')).toHaveCount(2)
  await expect(page.locator('.plm-line').first()).toContainText('3 件')
  await expect(page.locator('.plm-line').last()).toContainText('2 件')
  await expect(page.getByText('待派 27 件')).toHaveCount(0)
})

for (const changed of [false,true]) {
test(changed?'续办弹窗打开后批次已变化，冲突时禁止再次提交':'主管续办准确打开原质检单，核实原批次及照片后由本人确认提交',async({page})=>{
  const requests=[]
  page.on('request',req=>{if(req.method()==='POST' && req.url().endsWith('/inspect'))requests.push(req)})
  const resume={json:{code:200,data:{
    id:71,orderId:4,serialNo:'470004',stageId:105,attemptNo:1,batchKey:'RETURN-72-10',quantity:30,passed:27,rejected:3,
    source:{replateQuantity:3,defectQuantity:0,remark:'原批镀层色差'}
  }}}
  const tasks=[{...inspect,returnLineId:73,key:'INSPECTION-73'},{...inspect,photoCount:1,returnedQuantity:40,inspectedQuantity:10}]
  await openBoard(page,tasks,'mes:plating:manage','plating_manager','/plating?batch=470004&resumeCheck=71',resume)
  if(changed)await page.route('**/prod-api/mes/plating/returns/62/inspect',r=>r.fulfill({status:409,json:{code:409,msg:'原批次已处理'}}))
  const sheet=page.getByRole('dialog',{name:'质检'})
  await expect(sheet).toContainText('实检 30 件，合格 27 件，不合格 3 件')
  await expect(sheet).toContainText('原批镀层色差')
  await expect(sheet).toContainText('R-72')
  await expect(sheet.getByAltText('本批镀层凭证预览')).toBeVisible()
  const confirm=button(sheet,'确认续交原质检单')
  await expect(confirm).toBeDisabled()
  await sheet.getByRole('checkbox').check()
  await expect(confirm).toBeEnabled()
  expect(requests).toHaveLength(0)
  await confirm.click()
  await page.locator('.smart-review .commit').click()
  if(changed){
    await expect(sheet.getByRole('alert')).toContainText('原批次已处理')
    await expect(confirm).toBeDisabled()
    await expect(sheet.getByRole('link',{name:'返回质量中心核对原单'})).toHaveAttribute('href','/quality')
  }else await expect(page.locator('.plm')).toContainText('27 件')
  expect(requests).toHaveLength(1)
  expect(requests[0].postDataJSON().lines).toEqual([{reviewVersion:'r1',returnLineId:72,quantity:30,qualifiedQuantity:27,replateQuantity:3,defectQuantity:0,remark:'原批镀层色差',resumeCheckId:71}])
})
}

test('续办无权时不按流水号自动打开其他任务',async({page})=>{
  const resume={status:403,json:{code:403,msg:'请核对交接权限'}}
  await openBoard(page,[inspect],'mes:plating:manage','plating_manager','/plating?batch=470004&resumeCheck=71',resume)
  await expect(page.getByRole('alert')).toContainText('请核对交接权限')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await expect(page.getByRole('link',{name:'返回质量中心'})).toBeVisible()
})

for (const [role,permission] of [['plating_operator','mes:plating:work'],['plating_manager','mes:plating:manage']]) {
test(role+' 从更多进入质量中心，不显示生产路线也不读取未授权接口', async ({page}) => {
  const denied = []
  page.on('request', req => {
    if (/\/mes\/(routes\/|plating\/assigned-receipts)/.test(req.url())) denied.push(req.url())
  })
  await openBoard(page, [receive], permission, role)
  const ok = (route, data) => route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/quality/center**', route => ok(route, {
    manager:false, rows:[], total:0, pageSize:30, enabled:true, strict:false
  }))
  const menu = page.getByRole('dialog',{name:'更多'})
  await button(page,'更多').click()
  await expect(button(menu,'车间任务')).toBeVisible()
  await expect(button(menu,'生产路线')).toHaveCount(0)
  await expect(button(menu,'镀层凭证')).toHaveCount(permission==='mes:plating:manage' ? 1 : 0)
  await button(menu,'质量中心').click()
  await expect(page).toHaveURL('/quality')
  await expect(page.getByText('暂无待处理异常。',{exact:true})).toBeVisible()
  await expect(page.getByRole('link',{name:'生产路线'})).toHaveCount(0)
  await page.goBack()
  await expect(page.locator('.plm-line').first()).toBeVisible()
  await expect(menu).toHaveCount(0)
  await page.goto('/production-routes?scope=sample')
  await expect(page).toHaveURL('/plating')
  expect(denied).toEqual([])
})
}

test('移动电镀主管从更多进入镀层凭证并返回移动待办',async({page})=>{
  await openBoard(page,[receive],'mes:plating:manage','plating_manager')
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/plating/scope',route=>ok(route,{stageKeys:['BEFORE','AFTER']}))
  const reads=[]
  await page.route('**/prod-api/mes/coating/workbench?**',route=>{
    reads.push(new URL(route.request().url()).searchParams.get('pendingProof'))
    return ok(route,{rows:[],total:0})
  })
  await button(page,'更多').click()
  await button(page.getByRole('dialog',{name:'更多'}),'镀层凭证').click()
  await expect(page).toHaveURL(/lane=COAT_PROOF/)
  await expect(page.getByRole('heading',{name:'镀层凭证'})).toBeVisible()
  await expect.poll(()=>reads).toEqual(['true'])
  await button(page,'返回移动待办').click()
  await expect(page.locator('.plm-line').first()).toBeVisible()
  await button(page,'更多').click()
  await button(page.getByRole('dialog',{name:'更多'}),'镀层凭证').click()
  await expect.poll(()=>reads).toEqual(['true','true'])
})

async function openSheet(page, task) {
  const response = page.waitForResponse(res => new URL(res.url()).pathname === apiRoot + '/mobile/orders/' + task.workorderId)
  await action(page,task).click()
  await response
  const sheet = page.getByRole('dialog')
  await expect(sheet).toContainText(task.serialNo)
  await expect.poll(async () => Math.round(await sheet.evaluate(el => el.getBoundingClientRect().bottom)))
    .toBe(page.viewportSize().height)
  return sheet
}

async function submit(page, sheet, path) {
  const sent = page.waitForRequest(r => r.method() === 'POST' && new URL(r.url()).pathname === apiRoot + path)
  await sheet.locator('.plate-submit').click()
  if (path.endsWith('/returns') || path.endsWith('/inspect')) await page.locator('.smart-review .commit').click()
  const request = await sent
  const body = request.postDataJSON()
  expect(body.operationId).toBeTruthy()
  expect(request.headers()['idempotency-key']).toBe(body.operationId)
  await expect(sheet).toBeHidden()
  return body
}

test('首页列出五步和数量，搜索流水号或订单号可跨步定位', async ({ page }) => {
  await openBoard(page, [inspect,returned,receive,send])
  await expect(page.locator('.plm-tabs button')).toHaveText([/接收\s*1/, /外发\s*1/, /回货\s*1/, /质检\s*1/, /派单\s*0/])
  await expect(page.getByRole('button',{ name:/异常处理|送返镀|返镀回货|复检|看原因|暂扣放行/ })).toHaveCount(0)
  await expect(action(page,receive)).toBeVisible()
  const search = page.getByLabel('流水号或订单号')
  await search.fill(returned.serialNo)
  await expect(page.locator('.plm-line')).toHaveCount(1)
  await expect(action(page,returned)).toHaveText('回货')
  await search.fill(send.orderNo.toLowerCase())
  await search.press('Enter')
  await expect(action(page,send)).toHaveText('外发')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await search.clear()
  await expect(action(page,receive)).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
})

test('接收可直接整批确认，退出问题选择后清除暂扣原因', async ({ page }) => {
  await openBoard(page, [receive])
  const sheet = await openSheet(page,receive)
  await expect(button(sheet,'件数不对')).toBeHidden()
  await button(sheet,'实物不符').click()
  await button(sheet,'颜色不对').click()
  await button(sheet,'返回').click()
  await button(sheet,'仅接收').click()
  await expect(button(sheet,'确认接收 120 件')).toBeEnabled()
  expect(await submit(page,sheet,'/mobile/intake')).toMatchObject({
    workorderId:1, stageId:101, stageVersion:2, sourceBatch:'TEST-1', quantity:120, decision:'ACCEPT', reason:''
  })
})

test('普通工人无质检权限，点选原因后整批暂扣，只能看原因', async ({ page }) => {
  await openBoard(page, [receive], 'mes:plating:work')
  await expect(page.locator('.plm-tabs button')).toHaveText([/接收/,/外发/,/回货/,/派单/])
  const sheet = await openSheet(page,receive)
  await button(sheet,'实物不符').click()
  await expect(button(sheet,'暂扣，交主管')).toBeDisabled()
  await button(sheet,'其他').click()
  await sheet.locator('#plate-reason').fill('   ')
  await expect(button(sheet,'暂扣，交主管')).toBeDisabled()
  await button(sheet,'件数不对').click()
  expect(await submit(page,sheet,'/mobile/intake')).toMatchObject({ decision:'HOLD', quantity:120, reason:'件数不对' })
  await expect(action(page,receive)).toHaveText('看原因')
  await action(page,receive).click()
  await expect(page.locator('.plm-detail')).toContainText('件数不对')
  await expect(button(page,'等待主管放行')).toBeDisabled()
  await expect(page.getByRole('button',{ name:/确认放行|去放行|暂扣放行|^外发$/ })).toHaveCount(0)
})

for (const [name, task, partial, path] of [
  ['外发', send, '只发一部分', '/dispatches'],
  ['回货', returned, '只回一部分', '/dispatches/41/returns']
]) {
  for (const full of [true,false]) {
    test(name + (full ? '可选整批余额' : '部分件数不得超出余额'), async ({ page }) => {
      await openBoard(page, [receive,task])
      await tab(page,name).click()
      const sheet = await openSheet(page,task)
      const count = sheet.locator('#plate-count')
      const confirm = sheet.locator('.plate-submit')
      if (task === send) await expect(count).toBeHidden()
      else await expect(count).toHaveValue(String(task.quantity))
      const quantity = full ? task.quantity : 7
      if (full) {
        await button(sheet,'全部 ' + task.quantity + ' 件').click()
        if (task === send) {
          await expect(confirm).toBeDisabled()
          await expect(sheet.locator('#plate-factories option')).toHaveAttribute('value','测试电镀厂')
          await sheet.locator('#plate-supplier').fill('测试一厂')
        }
      } else {
        if (task === send) await sheet.locator('#plate-supplier').fill('测试一厂')
        await button(sheet,partial).click()
        await count.fill(String(task.quantity + 1))
        await expect(confirm).toBeDisabled()
        await count.fill(String(quantity))
      }
      await expect(confirm).toHaveText('确认' + name + ' ' + quantity + ' 件')
      const body = await submit(page,sheet,path)
      if (task === send) expect(body.supplierName).toBe('测试一厂')
      expect(body.lines).toHaveLength(1)
      expect(body.lines[0]).toMatchObject({ quantity, sourceBatch:task.sourceBatch, platingColor:'亮镍',
        ...(task === send ? { stageId:102, workorderId:2 } : { dispatchLineId:51, supplierName:'测试电镀厂' }) })
    })
  }
}

test('派单按合格余量选择下一工序签收人，断线重试不改变原提交', async ({page},testInfo)=>{
  await page.setViewportSize({width:360,height:800})
  await openBoard(page,[receive,inspect,handoff])
  await tab(page,'派单').click()
  await expect(page.locator('.plm-summary')).toContainText('1 批待派 · 27 件')
  await expect(page.locator('.plm-line')).toHaveCount(1)
  await expect(page.locator('.plm-line')).toContainText('送往 上色过程')
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(360)
  await page.screenshot({path:testInfo.outputPath('handoff-list.png')})
  await page.getByLabel('流水号或订单号').fill('测试乙')
  const sheet=await openSheet(page,handoff)
  const qty=sheet.getByLabel('本次派单件数')
  const confirm=sheet.locator('.plate-submit')
  await expect(confirm).toBeDisabled()
  await button(sheet,'测试乙').click()
  await qty.fill('28')
  await expect(confirm).toBeDisabled()
  await qty.fill('13')
  await expect(sheet).toContainText('还剩 14 件待派')
  await page.screenshot({path:testInfo.outputPath('handoff-sheet.png')})
  const requests=[]
  await page.route('**/prod-api/mes/plating/returns/62/handoffs', route=>{
    requests.push(route.request().postDataJSON())
    return requests.length===1?route.abort('connectionreset'):route.fallback()
  })
  await confirm.click()
  await expect(confirm).toHaveText('重试原提交')
  await expect(qty).toBeDisabled()
  const body=await submit(page,sheet,'/returns/62/handoffs')
  expect(requests).toEqual([body,body])
  expect(body).toMatchObject({nextReceiverId:9,lines:[{inspectionId:95,quantity:13}]})
  await expect(page.locator('.plm-summary')).toContainText('1 批待派 · 14 件')
})

test('普通电镀人员可以派单，路线待核对时保留合格件并显示处理办法',async({page})=>{
  const blocked={...handoff,routeIssue:'请电镀主管核对下一工序',receivers:[]}
  await openBoard(page,[blocked],'mes:plating:work')
  await expect(tab(page,'派单')).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.plm-line')).toContainText(blocked.routeIssue)
  const sheet=await openSheet(page,blocked)
  await expect(sheet.getByRole('alert')).toContainText(blocked.routeIssue)
  await button(sheet,'知道了').click()
  await expect(sheet).toBeHidden()
})

test('质检先上传本批照片，存在不合格件才出现返镀入口', async ({ page }) => {
  await openBoard(page, [receive,inspect])
  await tab(page,'质检').click()
  const sheet = await openSheet(page,inspect)
  const confirm = sheet.locator('.plate-submit')
  await expect(confirm).toBeDisabled()
  await expect(sheet.locator('#plate-bad')).toBeHidden()
  await sheet.getByLabel('从相册选择').setInputFiles({ name:'test.png', mimeType:'image/png', buffer:picture })
  await button(sheet,'确认上传').click()
  await expect(confirm).toBeDisabled()
  await button(sheet,'无不合格（0 件）').click()
  await expect(confirm).toBeEnabled()
  await button(sheet,'有不合格的').click()
  await sheet.locator('#plate-bad').fill('31')
  await expect(confirm).toBeDisabled()
  await sheet.locator('#plate-bad').fill('3')
  await expect(confirm).toHaveText('确认结果')
  await expect(confirm).toBeDisabled()
  await sheet.getByLabel('不合格原因').fill('色差')
  const body = await submit(page,sheet,'/returns/62/inspect')
  expect(body.lines[0]).toMatchObject({ returnLineId:72, quantity:30, qualifiedQuantity:27, replateQuantity:3 })
  await expect(tab(page,'派单')).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.plm-summary')).toContainText('1 批待派 · 27 件')
  await expect(action(page,inspect)).toHaveText('派单')
  await tab(page,'质检').click()
  await expect(action(page,inspect)).toHaveText('送返镀')
  const replate = await openSheet(page,inspect)
  await button(replate,'全部 3 件').click()
  expect(await submit(page,replate,'/returns/62/replate-dispatches')).toMatchObject({
    returnLineId:72, targetType:'ORIGINAL_SUPPLIER', quantity:3
  })
})

test('整组到站按流水号定位全部新单，清除后可搜索第二页的待办', async ({ page }) => {
  const tasks = Array.from({length:105}, (_,index) => order(index+1,'RECEIVE',120))
  await openBoard(page,tasks)
  await page.goto('/plating?arrivals=470001,470104')
  await expect(page.locator('.plm-line')).toHaveCount(2)
  await expect(page.locator('.plm-info em')).toHaveCount(2)
  await expect(action(page,tasks[103])).toBeVisible()
  await button(page,'查看全部').click()
  await expect(tab(page,'接收')).toContainText('105')
  await page.getByLabel('流水号或订单号').fill(tasks[104].serialNo)
  await expect(action(page,tasks[104])).toBeVisible()
})

test('移动电镀提醒只确认当前页展示的批次，翻页才确认后续订单',async({page})=>{
  const tasks=Array.from({length:21},(_,i)=>order(i+1,'RECEIVE',10))
  await openBoard(page,tasks)
  const arrivals=tasks.map(row=>({serialNo:row.serialNo,workorderId:String(row.workorderId),stageId:String(row.stageId),
    stageCode:'FORGEFLOW-N008',stageName:'电镀前',kind:'HANDOFF',attemptNo:1}))
  await page.route('**/prod-api/mes/production-arrivals*',r=>r.fulfill({json:{code:200,data:{cursor:'21',arrivals}}}))
  await page.reload()
  await page.locator('.arrival-toast').getByRole('button',{name:'查看待办'}).click()
  await expect(page.locator('.plm-line')).toHaveCount(20)
  await expect(page.locator('.arrival-badge summary')).toContainText('新增 1 单')
  await button(page,'下一页').click()
  await expect(action(page,tasks[20])).toBeVisible()
  await expect(page.locator('.arrival-badge')).toHaveCount(0)
})

test('同一明细分两次返镀，卡片和弹窗区分返镀单号', async ({ page }) => {
  const tasks = [61,62].map(id=>({...returned,quantity:5,lane:'REPLATE_RETURN',key:'REPLATE_RETURN-'+id,
    returnLineId:73, replateDispatchId:id, sourceReturnLineId:73}))
  await openBoard(page,tasks)
  const selected = page.locator('.plm-line').filter({hasText:'返镀单 62'})
  await selected.locator('.plm-act').click()
  const sheet = page.getByRole('dialog')
  await expect(sheet).toContainText('返镀单 62')
  await button(sheet,'全部 5 件').click()
  const body = await submit(page,sheet,'/dispatches/41/returns')
  expect(body.lines[0]).toMatchObject({quantity:5,replateDispatchId:62,sourceReturnLineId:73})
})

test('切换步骤后，慢请求不能打开上一张单', async ({ page }) => {
  await openBoard(page,[receive,send])
  let resume
  const hold=new Promise(resolve=>{resume=resolve})
  const path=apiRoot+'/mobile/orders/'+receive.workorderId
  await page.route('**'+path,async route=>{await hold;await route.fallback()})
  const pending=page.waitForRequest(r=>r.url().endsWith(path))
  await action(page,receive).click()
  await pending
  await tab(page,'外发').click()
  const finished=page.waitForResponse(r=>r.url().endsWith(path))
  resume()
  await finished
  await expect(action(page,send)).toBeEnabled()
  await expect(page.getByRole('dialog')).toHaveCount(0)
})

test('详情刷新后显示同一批次的最新件数', async ({ page }) => {
  const task={...receive}
  await openBoard(page,[task])
  await page.locator('.plm-info').click()
  const main=page.locator('.plm-detail .plm-main')
  await expect(main).toContainText('120 件')
  task.quantity=64
  await page.locator('.plm-menu').click()
  await button(page,'刷新订单').click()
  await expect(main).toContainText('64 件')
})

test('小屏电镀工人能看清数量和操作按钮，临时收货按整批外发', async ({ page }) => {
  const task={...send,provisional:1,platingColor:'仿古铜挂油加保护',supplierName:'测试一厂'}
  await openBoard(page,[task],'mes:plating:work')
  await expect(page.locator('.mould-shell .plm')).toBeVisible()
  await tab(page,'外发').click()
  for (const width of [320,375,390,430]){
    await page.setViewportSize({width,height:738})
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    const box=await action(page,task).boundingBox()
    expect(box.x+box.width).toBeLessThanOrEqual(width)
    expect(box.height).toBeGreaterThanOrEqual(44)
  }
  const sheet=await openSheet(page,task)
  await expect(button(sheet,'只发一部分')).toBeDisabled()
  await expect(sheet.locator('#plate-supplier')).toHaveCount(0)
  await expect(button(sheet,'全部 120 件')).toHaveAttribute('aria-pressed','true')
  await expect(sheet.locator('.plate-submit')).toBeEnabled()
})


test('整批收发只提交一次，单号精确匹配带出原批次',async({page})=>{
  const task={...receive,quantity:40,supplierName:null}
  await openBoard(page,[task],'mes:plating:work')
  const search=page.getByLabel('流水号或订单号')
  await search.fill(task.serialNo)
  await search.press('Enter')
  const sheet=page.getByRole('dialog')
  await expect(sheet.locator('.plate-submit')).toBeDisabled()
  await expect(sheet.getByRole('alert')).toContainText('电镀厂')
  await sheet.getByLabel('电镀厂',{exact:true}).fill('合成厂')
  const posts=[]
  page.on('request',r=>{if(r.method()==='POST')posts.push(new URL(r.url()).pathname)})
  expect(await submit(page,sheet,'/mobile/intake-dispatch')).toMatchObject({
    quantity:40,sentQuantity:40,stageVersion:2,sourceBatch:task.sourceBatch,supplierName:'合成厂'})
  expect(posts).toEqual([apiRoot+'/mobile/intake-dispatch'])
  await expect(action(page,task)).toHaveText('回货')
})

test('部分外发整批接收，余数进入待外发且沿用原厂',async({page})=>{
  const task={...receive,quantity:40}
  await openBoard(page,[task])
  const sheet=await openSheet(page,task)
  await button(sheet,'部分外发').click()
  const input=sheet.getByPlaceholder('输入实际外发件数')
  for(const invalid of ['0','40','41','2.5']){
    await input.fill(invalid)
    await expect(sheet.locator('.plate-submit')).toBeDisabled()
  }
  await input.fill('15')
  await expect(sheet).toContainText('还剩 25 件待外发')
  expect(await submit(page,sheet,'/mobile/intake-dispatch')).toMatchObject({quantity:40,sentQuantity:15})
  await expect(action(page,task)).toHaveText('外发')
  const rest=await openSheet(page,task)
  await button(rest,'全部 25 件').click()
  expect((await submit(page,rest,'/dispatches')).lines[0]).toMatchObject({quantity:25,sourceBatch:task.sourceBatch,stageVersion:3})
})

test('多批同单搜索不代选，异常批次只能整批发送或仅接收',async({page})=>{
  const exception={...receive,provisional:1,quantity:35}
  await openBoard(page,[exception,{...receive,key:'other',sourceBatch:'OTHER',batchNo:2}])
  const search=page.getByLabel('流水号或订单号')
  await search.fill(receive.serialNo)
  await search.press('Enter')
  await expect(page.locator('.plm-line')).toHaveCount(2)
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await action(page,receive).first().click()
  const sheet=page.getByRole('dialog')
  await expect(button(sheet,'部分外发')).toHaveCount(0)
  await expect(button(sheet,'仅接收')).toBeEnabled()
  await expect(sheet).toContainText('异常实收')
})
