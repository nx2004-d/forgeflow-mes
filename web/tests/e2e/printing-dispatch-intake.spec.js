import { expect, test } from '@playwright/test'
import { login } from './fixtures'

const cards = 'ol.printing-list[aria-label="印刷订单"] > li.printing-order'
const card = (page, serial) => page.locator(`${cards}[data-serial="${serial}"]`)

async function mockIntake(page, { myOrders = [], tasks = [], currentPersonId, dispatchSerial = '480804' } = {}) {
  let dispatches = [
    { workorderId:'804', dataVersion:0, serialNo:'480804', designNo:'F804', personId:1, personName:'甲',
      productionTypes:['SAMPLE'], status:'READY' },
    { workorderId:801, dataVersion:0, serialNo:'480801', designNo:'481208F02', personId:1, personName:'甲',
      productionTypes:['SAMPLE','BULK'], status:'READY' },
    { workorderId:802, dataVersion:2, serialNo:'480802', designNo:'481209E01', personId:3, personName:'丙',
      productionTypes:[], status:'CONFIRM', reason:'待确认生产类型' },
    { workorderId:803, serialNo:'480803', designNo:'481203N02', personId:4, personName:'丁',
      productionTypes:[], status:'OWNER_CONFLICT', reason:'派送人员不一致' }
  ]
  let queue = [
    { workorderId:804, serialNo:dispatchSerial, designNo:'F804', stageId:104, attemptNo:2 },
    { workorderId:805, serialNo:'480805', designNo:'F805', stageId:105, attemptNo:1 }
  ]
  const state = { submissions:[], assignments:[], queueReads:0 }
  await page.route('**/prod-api/**', route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/prod-api'.length)
    const reply = data => route.fulfill({json:{code:200,data}})
    if (path==='/captchaImage') return route.fulfill({json:{code:200,captchaEnabled:false}})
    if (path==='/login') return route.fulfill({json:{code:200,token:'admin-test-session'}})
    if (path==='/getInfo') return route.fulfill({json:{
      code:200,user:{userId:8,userName:'fixture'},roles:['printing_manager'],permissions:['mes:printing:manage']
    }})
    if (path==='/getRouters' || path==='/mes/printing/people') return reply([])
    if (path==='/mes/production-arrivals') return reply({cursor:'1',arrivals:[
      {kind:'PRINTING_DISPATCH',workorderId:'804',serialNo:'480804',stageId:'104',stageCode:'FORGEFLOW-N015',stageName:'印刷'}
    ]})
    if (path==='/mes/printing/dispatch-queue/my-orders') return reply(myOrders)
    if (path==='/mes/printing/dispatch-queue') {
      if (request.method()==='GET') {
        state.queueReads++
        return reply({rows:queue,people:[{id:1,name:'甲'}]})
      }
      const body = request.postDataJSON()
      state.assignments.push(body)
      if (body.personId===currentPersonId) {
        const assigned = queue.find(row => row.workorderId===body.workorderId)
        myOrders.push({...assigned,stageCode:'FORGEFLOW-N015',stageStatus:'WAIT_RECEIVE',personName:'甲',personIds:String(body.personId)})
      }
      queue = queue.filter(row => row.workorderId!==body.workorderId)
      dispatches = dispatches.filter(row => String(row.workorderId)!==String(body.workorderId))
      return reply({})
    }
    if (path==='/mes/printing/tasks') {
      const status = url.searchParams.get('status')
      const rows = tasks.filter(row => status==='ALL' || row.overallStatus===status)
      return reply({rows,total:rows.length,page:1,pageSize:20})
    }
    if (path==='/mes/printing/archive') return reply({rows:[],total:0,page:1,pageSize:20})
    if (path==='/mes/printing/dispatch-tasks' && request.method()==='GET') return reply({rows:dispatches})
    if (path==='/mes/printing/dispatch-tasks' && request.method()==='POST') {
      const body = request.postDataJSON()
      state.submissions.push(body)
      const dispatch = dispatches.find(row => row.workorderId===body.workorderId)
      if (state.staleSelection) {
        Object.assign(dispatch, state.staleSelection)
        state.staleSelection = null
        return route.fulfill({json:{code:409,msg:'派送资料已变化，请重新核对'}})
      }
      dispatches = dispatches.filter(row => row.workorderId!==body.workorderId)
      return reply({createdCount:dispatch.productionTypes.length || 1})
    }
    return route.fulfill({status:404,json:{code:404,msg:'Mock endpoint not found'}})
  })
  return state
}

for (const kind of ['merged','pinned','pinned without a serial number']) {
  test(`a ${kind} card keeps bulk photos accessible while the sample is awaiting dispatch`,
    ({page}) => checkBulkPhotos(page,kind))
}

async function checkBulkPhotos(page,kind) {
  const serialNo = kind==='pinned without a serial number' ? null : '480804'
  const order = {workorderId:804,serialNo,designNo:'F804'}
  const task = {...order,id:804,assignmentId:804,personId:1,personName:'甲',color:'Red',
    type:'BULK',status:'READY',overallStatus:'OPEN'}
  const state = await mockIntake(page,{
    myOrders:[
      {...order,stageId:104,attemptNo:2,stageCode:'FORGEFLOW-N015',stageStatus:'WAIT_RECEIVE',
        sampleAssigned:0,needsDispatch:1},
      {...order,stageId:204,stageCode:'FORGEFLOW-N016',stageStatus:'IN_PROGRESS'}
    ],
    dispatchSerial:serialNo, tasks:kind==='merged' ? [task] : []
  })
  await page.route('**/prod-api/mes/printing/orders/804/photos**', route => {
    const path = new URL(route.request().url()).pathname
    if (route.request().method()!=='GET') return route.abort()
    if (path.endsWith('/workflow')) return route.fulfill({json:{code:200,data:{
      productionType:'BULK',tasks:[task],hasSavedPhotos:true,evidenceTypes:['BULK'],overallStatus:'OPEN'
    }}})
    if (path.endsWith('/photos')) return route.fulfill({json:{code:200,data:[{id:91,productionType:'BULK'}]}})
    return route.fulfill({status:404})
  })
  await login(page,'/printing')
  const loaded = page.waitForResponse(response => response.url().includes('/mes/printing/tasks?')
    && new URL(response.url()).searchParams.get('status')==='ALL')
  await page.getByRole('button',{name:'全部状态',exact:true}).click()
  await loaded
  const merged = page.locator(cards).filter({hasText:'F804'})
  await expect(merged).toHaveCount(1)
  await expect(merged.getByRole('button',{name:'选人派送'})).toBeVisible()
  await merged.getByRole('button',{name:serialNo ? '#480804' : '查看订单'}).click()
  const detail = page.getByRole('region',{name:'印刷订单详情'})
  await expect(detail.getByRole('button',{name:'＋ 添加照片'})).toBeEnabled()
  await expect(detail.getByRole('button',{name:'预览第 1 张印刷照片'})).toBeVisible()
  await expect(detail.getByRole('link',{name:'去派送样品'})).toBeVisible()
  await expect(detail.getByRole('button',{name:'确认收料'})).toHaveCount(0)
  await expect(detail).toContainText('核实派送并确认收料后可以报工。')
  await expect(detail.locator('button:enabled').filter({hasText:/完工$/})).toHaveCount(0)
  expect(state.assignments).toEqual([])
  expect(state.submissions).toEqual([])
}

test('administrator builds report tasks only after verifying the dispatch and production type', async ({ page }) => {
  const state = await mockIntake(page)
  const { submissions, assignments } = state
  await page.setViewportSize({width:390,height:844})
  await login(page,'/printing')
  await expect(page.getByRole('button',{name:/待派送与建任务|选择派送人员/})).toHaveCount(0)
  const first = card(page,'480804'), second = card(page,'480805')
  await expect(second.getByText('#480805')).toBeVisible()
  await expect(first.getByText('#480804')).toBeVisible()
  await expect(page.getByRole('region',{name:'到站待派送'})).toHaveCount(0)
  expect(state.queueReads).toBeGreaterThan(0)
  await expect(page.getByText('旧单缺报工任务（3）')).toBeVisible()
  await expect(page.getByRole('button',{name:/建立任务/})).toHaveCount(0)
  await expect(page.getByText('暂无符合条件的印刷任务')).toHaveCount(0)
  const search = page.getByRole('searchbox',{name:'图号 / 流水号 / 色号'})
  await search.fill('#480805')
  await search.press('Enter')
  await expect(first).toHaveCount(0)
  await expect(second).toBeVisible()
  await expect(page.getByText(/找不到可上传/)).toHaveCount(0)
  await search.clear()
  await page.getByRole('button',{name:'已完成',exact:true}).click()
  await expect(first).toHaveCount(0)
  await page.getByRole('button',{name:'查看待办'}).click()
  await expect(page).toHaveURL(/\/printing\?arrivals=480804.*arrivalKind=PRINTING_DISPATCH/)
  await expect(first).toBeVisible()
  await expect(second).toHaveCount(0)
  const dispatch = first.getByRole('button',{name:'选人派送'})
  const dialog = page.getByRole('dialog',{name:/480804/})
  await dispatch.click()
  await expect(dialog.getByText('原派送人员 甲 · 样品')).toBeVisible()
  await dialog.getByRole('button',{name:'取消'}).click()
  await expect(dialog).toBeHidden()
  expect(assignments).toEqual([])
  await dispatch.click()
  await dialog.getByRole('button',{name:'派给甲'}).click()
  await expect(page.getByRole('status').filter({hasText:'已派给甲'})).toBeVisible()
  await expect(first).toHaveCount(0)
  expect(assignments).toEqual([{workorderId:804,stageId:104,attemptNo:2,personId:1}])
  await page.getByRole('link',{name:'全部待派送'}).click()
  await expect(page.getByRole('button',{name:/^待派送/})).toHaveAttribute('aria-pressed','true')
  await expect(second).toBeVisible()
  const intake = page.getByRole('region',{name:'印刷派送'})
  await intake.getByText('旧单缺报工任务（3）').click()
  await expect(intake.getByRole('button',{name:'建立任务 #480804'})).toHaveCount(0)
  const order = serial => intake.getByRole('listitem').filter({hasText:'#' + serial})
  const ready = order('480801')
  const unconfirmed = order('480802')
  const conflict = order('480803')
  await expect(ready.getByText('481208F02',{exact:true})).toBeVisible()
  await expect(ready).toContainText('派送人员 甲')
  await expect(ready).toContainText('样品、大货')
  await expect(unconfirmed).toContainText('派送人员 丙')
  await expect(unconfirmed).toContainText('待确认')
  await expect(unconfirmed.getByRole('button',{name:'建立任务 #480802'})).toBeDisabled()
  const reason = unconfirmed.locator('button + small.action-reason')
  await expect(reason).toHaveText('请选择样品或大货，再建立任务。')
  await expect(reason).toBeVisible()
  await expect(reason).toHaveCSS('color','rgb(180, 35, 24)')
  await expect(conflict).toContainText('派送人员不一致')
  await expect(conflict.getByRole('button')).toHaveCount(0)
  expect(submissions).toEqual([])

  await ready.getByRole('button',{name:'建立任务 #480801'}).click()
  await expect(intake.getByRole('status')).toHaveText('#480801 已建立 2 项报工任务')
  await expect(ready).toHaveCount(0)
  const readyRequest = {workorderId:801,personId:1,dataVersion:0,productionTypes:['SAMPLE','BULK']}
  expect(submissions).toEqual([readyRequest])

  await unconfirmed.getByLabel('#480802 生产类型').selectOption({label:'大货'})
  await expect(reason).toHaveCount(0)
  await unconfirmed.getByRole('button',{name:'建立任务 #480802'}).click()
  await expect(intake.getByRole('status')).toHaveText('#480802 已建立 1 项报工任务')
  await expect(unconfirmed).toHaveCount(0)
  await expect(conflict).toBeVisible()
  expect(submissions).toEqual([readyRequest,{workorderId:802,personId:3,dataVersion:2,productionTypes:[],productionType:'BULK'}])
})

test('stale preview refreshes the owner and clears the prior manual decision', async ({page}) => {
  const state = await mockIntake(page)
  state.staleSelection = {personId:6,personName:'己',dataVersion:3}
  await page.setViewportSize({width:390,height:844})
  await login(page,'/printing')
  const intake = page.getByRole('region',{name:'印刷派送'})
  await intake.getByText('旧单缺报工任务（3）').click()
  const row = intake.getByRole('listitem').filter({hasText:'#480802'})
  const select = row.getByLabel('#480802 生产类型')
  const submit = row.getByRole('button',{name:'建立任务 #480802'})
  await select.selectOption('BULK')
  await submit.click()
  await expect(intake.getByRole('alert')).toContainText('派送资料已变化')
  await expect(row).toContainText('派送人员 己')
  await expect(submit).toBeDisabled()
  expect(state.submissions).toHaveLength(1)
  await select.selectOption('SAMPLE')
  await submit.click()
  await expect(row).toHaveCount(0)
  expect(state.submissions).toEqual([
    {workorderId:802,personId:3,dataVersion:2,productionTypes:[],productionType:'BULK'},
    {workorderId:802,personId:6,dataVersion:3,productionTypes:[],productionType:'SAMPLE'}
  ])
})

test('printing cards combine dispatch, receipt and reporting once per order on mobile', async ({ page }) => {
  const order = id => ({workorderId:id,serialNo:'980'+id,designNo:'F'+id,personName:'甲'})
  const receipt = (id,stageId,attemptNo) => ({
    ...order(id),stageId,attemptNo,stageCode:'FORGEFLOW-N015',stageStatus:'WAIT_RECEIVE',personIds:'1'
  })
  const task = (id,overallStatus='OPEN') => ({
    ...order(id),id,assignmentId:id,personId:1,color:'Red',type:'SAMPLE',overallStatus,
    status:overallStatus==='OPEN' ? 'READY' : overallStatus
  })
  const { assignments } = await mockIntake(page,{
    currentPersonId:1,
    myOrders:[{...receipt('804',104,2),sampleAssigned:0,needsDispatch:1},receipt('806',106,1),
      {...order(804),stageId:204,stageCode:'FORGEFLOW-N016',stageStatus:'IN_PROGRESS'}],
    tasks:[task(804),task(807),task(808,'DONE'),task(809,'EXCEPTION')]
  })
  await page.setViewportSize({width:320,height:780})
  await login(page,'/printing')
  const tab = name => page.getByRole('button',{name,exact:true})
  const list = page.locator(cards)
  const pending = card(page,'480805')
  const dispatch = pending.getByRole('button',{name:'选人派送'})
  const receive = card(page,'480806').getByRole('button',{name:'确认收料'})
  const open = card(page,'480807').getByRole('button',{name:/打开订单/})
  await expect(tab('印刷待办')).toHaveAttribute('aria-pressed','true')
  await expect(list).toHaveCount(4)
  await expect(card(page,'480804')).toHaveCount(1)
  await expect(tab('印刷样品 3')).toBeVisible()
  await expect(tab('去印刷 1')).toBeVisible()
  await expect(pending).toContainText('待派送')
  for (const button of [dispatch,receive,open]) {
    await expect(button).toBeVisible()
    const {width,height} = await button.boundingBox()
    expect(Math.min(width,height)).toBeGreaterThanOrEqual(44)
  }
  const positions = await list.evaluateAll(items => items.map(item => {
    const {x,y} = item.getBoundingClientRect()
    return {x,y}
  }))
  expect(new Set(positions.map(p => p.x)).size).toBe(1)
  expect(new Set(positions.map(p => p.y)).size).toBe(4)
  const actionPositions = await Promise.all([dispatch,receive,open].map(button => button.boundingBox()))
  expect(new Set(actionPositions.map(p => p.x)).size).toBe(1)
  expect(actionPositions[0].x).toBeGreaterThan(220)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)

  const dispatchTab = page.getByRole('group',{name:'印刷状态'}).getByRole('button',{name:/待派送/})
  await expect(dispatchTab).toContainText('2')
  await dispatchTab.click()
  await expect(list).toHaveCount(2)
  await expect(list.getByRole('button',{name:'选人派送'})).toHaveCount(2)
  await expect(receive).toHaveCount(0)
  await expect(open).toHaveCount(0)
  await tab('去印刷 1').click()
  await expect(list).toHaveCount(1)
  await expect(card(page,'480804')).toContainText('登记送出')
  await expect(list.getByRole('button',{name:'选人派送'})).toHaveCount(0)
  await tab('返回订单列表').click()
  await tab('全部状态').click()
  await expect(list).toHaveCount(6)
  await expect(dispatch).toBeVisible()
  await expect(card(page,'480804')).toHaveCount(1)
  for (const [status,serial] of [['已完成','480808'],['有异常','480809']]) {
    await tab(status).click()
    await expect(list).toHaveCount(1)
    await expect(card(page,serial)).toBeVisible()
  }
  await tab('印刷待办').click()
  await dispatch.click()
  await page.getByRole('dialog',{name:/480805/}).getByRole('button',{name:'派给甲'}).click()
  await expect(pending.getByRole('button',{name:'确认收料'})).toBeVisible()
  await expect(dispatch).toHaveCount(0)
  await expect(list).toHaveCount(4)
  expect(assignments).toEqual([{workorderId:805,stageId:105,attemptNo:1,personId:1}])
})

test('a stale dispatch cannot hide a new receipt if the dispatch queue fails to refresh', async ({page}) => {
  const myOrders = []
  await mockIntake(page,{myOrders})
  await login(page,'/printing')
  const current = card(page,'480805')
  await expect(current.getByRole('button',{name:'选人派送'})).toBeVisible()
  myOrders.push({workorderId:805,serialNo:'480805',designNo:'F805',personName:'甲',stageId:105,
    attemptNo:1,stageCode:'FORGEFLOW-N015',stageStatus:'WAIT_RECEIVE',sampleAssigned:1})
  await page.route('**/prod-api/mes/printing/dispatch-queue',route =>
    route.fulfill({json:{code:503,msg:'派送列表暂不可用'}}))
  await page.getByRole('button',{name:'刷新进度'}).click()
  await expect(page.getByRole('alert')).toContainText('派送列表暂不可用')
  await expect(current.getByRole('button',{name:'确认收料'})).toBeVisible()
  await expect(page.getByRole('button',{name:'选人派送'})).toHaveCount(0)
  await expect(current).toHaveCount(1)
})

test('dispatch stays usable if reporting fails and does not use older assignment data', async ({page}) => {
  const state = await mockIntake(page)
  await page.route('**/prod-api/mes/printing/tasks?**',route =>
    route.fulfill({json:{code:503,msg:'报工列表暂不可用'}}))
  await login(page,'/printing')
  await expect(page.getByRole('alert')).toContainText('报工列表暂不可用')
  await expect(page.locator(cards)).toHaveCount(2)
  await card(page,'480804').getByRole('button',{name:'选人派送'}).click()
  const picker = page.getByRole('dialog',{name:/480804/})
  await expect(picker).toContainText('原派送人员 甲')
  await picker.getByRole('button',{name:'样品派给甲'}).click()
  await expect(card(page,'480804')).toHaveCount(0)
  expect(state.assignments).toEqual([{workorderId:804,stageId:104,attemptNo:2,personId:1}])
  expect(state.submissions).toEqual([])
})
