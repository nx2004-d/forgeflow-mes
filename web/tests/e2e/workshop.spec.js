import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const button=(page,name)=>page.getByRole('button',{name,exact:true})
const tab=(page,title)=>page.locator('.ws-tabs button').filter({hasText:title})
const task={kind:'STAGE',orderId:15,orderNo:'WO-15',serialNo:'001115',stageId:6,attemptNo:2,
  code:'FORGEFLOW-N025',refId:6,stageName:'合金胚子品检',quantity:50,ownerId:9,owner:'甲班',waitingMinutes:1501}
const issue={...task,kind:'RECHECK',refId:51,quantity:3,inspected:50,sourceBatch:'A-12'}
async function open(page,{employee=false,conflict=false,timeout=false,width=390}={}) {
  await page.setViewportSize({width,height:840})
  await backend(page,employee?{permissions:['mes:route:inspect','badge:flow:receive']}:{})
  const requests=[],sent=[]
  let changed=false
  await page.route('**/prod-api/mes/workshop/**',async route=>{
    const request=route.request(),url=new URL(request.url())
    const query=Object.fromEntries(url.searchParams)
    requests.push({path:url.pathname,...query})
    const reply=data=>route.fulfill({json:{code:200,data}})
    if(url.pathname.endsWith('/orders/15'))return reply({orderNo:'WO-15',serialNo:'001115',quantity:50,
      currentStageId:6,stages:[{stageId:6,attemptNo:2,name:task.stageName,step:2}],
      packaging:[{stageId:6,attemptNo:2,batchKey:'M-01',approved:true,quantity:47,releaseKind:'INITIAL'},
        {stageId:6,attemptNo:2,batchKey:'M-01',approved:true,quantity:3,releaseKind:'RECHECK'}],
      shipped:[{stageId:6,attemptNo:2,quantity:49}],
      dispatches:[{stageId:6,attemptNo:2,dispatchLineId:'17',batchKey:'A',quantity:50}],
      returns:[{dispatchLineId:'17',returnLineId:'81',quantity:50,replate:0},
        {dispatchLineId:'17',returnLineId:'82',sourceReturnLineId:'81',quantity:3,replate:1}],
      platingInspections:[{returnLineId:'82',inspectionId:'61',qualified:3,replate:0,defects:0}],
      receipts:[{inspectionId:'61',returnLineId:'82',handoffId:15,receiver:'乙班',quantity:3,received:3,receivedAt:'09:00'}],
      shifts:[{stageId:6,fromPerson:'甲班',toPerson:'乙班',actor:'主管',remark:'值班轮换'}],
      checks:[{stageId:6,id:51,attemptNo:2,status:'REPAIRED',quantity:50,rejected:3,reason:'划痕'}]})
    if(url.pathname.endsWith('/shift/STAGE/6')) {
      if(request.method()==='GET')return reply({...task,revision:1,candidates:[{userId:10,nickName:'乙班'}]})
      sent.push(request.postDataJSON())
      if(timeout&&sent.length===1)return route.abort()
      changed=true
      if(conflict)return route.fulfill({json:{code:409,msg:'工序轮次已变化，请刷新核实'}})
      return reply({})
    }
    const rows=query.lane==='ISSUE'?[issue]:query.lane==='SHIFT'&&changed?[]:[task]
    return reply({rows,page:1,total:rows.length,pageSize:25,counts:{WAIT:1,WORK:0,SEND:0,ISSUE:1,LATE:1,DUE:0,SHIFT:changed?0:1,TRACK:1},
      today:'2026-12-16',asOf:'2026-12-16 14:00:00',packed:{orders:2,pieces:50,unknown:1},
      shipped:{orders:1,pieces:47},quality:{inspected:50,rejected:3,unverified:query.day?3:0},
      backlog:[{code:task.code,name:task.stageName,orders:1,stalled:1}]})
  })
  await login(page,'/workshop')
  await expect(page.locator('.ws-item')).toBeVisible()
  if (!employee) {
    await expect(page.locator('.ws-dashboard')).toBeHidden()
    await page.locator('.ws-summary > summary').click()
    await expect(page.locator('.ws-dashboard')).toBeVisible()
  }
  return {requests,sent}
}
const routeRequest={stageId:6,type:'ROUTE_REQUEST',actor:'示例人员己',atTime:'2026-12-19 13:49:00',remark:'申请返工至上色过程，色差'}
test('手机工作台的日历在搜索与查询之间，按到岗日期筛并保留搜索词',async({page})=>{
  await page.clock.setFixedTime(new Date('2026-12-24T04:00:00Z'))
  const {requests}=await open(page,{employee:true,width:320})
  const search=page.getByRole('searchbox',{name:'按流水号或工单号查询'})
  const calendar=button(page,'到岗日期')
  const query=button(page,'查询')
  await expect(calendar).toBeVisible()
  const [left,middle,right]=await Promise.all([search.boundingBox(),calendar.boundingBox(),query.boundingBox()])
  expect(left.x+left.width).toBeLessThan(middle.x)
  expect(middle.x+middle.width).toBeLessThan(right.x)
  await expect(calendar).toHaveText('')
  await expect(button(page,'清除日期')).toHaveCount(0)
  expect(requests.at(-1).dateFrom).toBeUndefined()
  await search.fill('001115')
  await calendar.click()
  const dialog=page.getByRole('dialog',{name:'到岗日期'})
  await dialog.getByRole('button',{name:'2026-12-24',exact:true}).click()
  await dialog.getByRole('button',{name:'2026-12-22',exact:true}).click()
  const before=requests.length
  await dialog.getByRole('button',{name:'应用日期',exact:true}).click()
  await expect.poll(()=>requests.length).toBe(before+1)
  expect(requests.at(-1)).toMatchObject({search:'001115',dateFrom:'2026-12-22',dateTo:'2026-12-24',page:'1'})
  await expect(page.locator('.date-range-summary')).toContainText('到岗 12/22–12/24')
  await expect(calendar).toHaveClass(/is-active/)
  await button(page,'清除日期').click()
  await expect.poll(()=>requests.at(-1).dateFrom).toBeUndefined()
  expect(requests.at(-1)).toMatchObject({search:'001115',page:'1'})
  await expect(search).toHaveValue('001115')
  await expect(calendar).not.toHaveClass(/is-active/)
})
test('主管清单以开单日期筛选，日报和我的任务日期独立，并可恢复',async({page})=>{
  await page.clock.setFixedTime(new Date('2026-12-24T04:00:00Z'))
  const {requests}=await open(page)
  await page.getByLabel('选择日报日期').fill('2026-12-12')
  await expect.poll(()=>requests.at(-1).day).toBe('2026-12-12')
  await button(page,'开单日期').click()
  let dialog=page.getByRole('dialog',{name:'开单日期'})
  await dialog.getByRole('button',{name:'昨天',exact:true}).click()
  await dialog.getByRole('button',{name:'应用日期',exact:true}).click()
  await expect.poll(()=>requests.at(-1).dateFrom).toBe('2026-12-23')
  expect(requests.at(-1)).toMatchObject({day:'2026-12-12',dateTo:'2026-12-23'})
  await button(page,'我的任务').click()
  await expect(button(page,'到岗日期')).toBeEnabled()
  expect(requests.at(-1).path).toContain('/tasks')
  expect(requests.at(-1).dateFrom).toBeUndefined()
  await button(page,'到岗日期').click()
  dialog=page.getByRole('dialog',{name:'到岗日期'})
  await dialog.getByRole('button',{name:'近7天',exact:true}).click()
  await dialog.getByRole('button',{name:'应用日期',exact:true}).click()
  await expect.poll(()=>requests.at(-1).dateFrom).toBe('2026-12-18')
  await page.reload()
  await expect(button(page,'到岗日期')).toBeEnabled()
  await expect(page.locator('.date-range-summary')).toContainText('到岗 12/18–12/24')
  await button(page,'主管看板').click()
  await expect(button(page,'开单日期')).toBeEnabled()
  expect(requests.at(-1)).toMatchObject({dateFrom:'2026-12-23',dateTo:'2026-12-23'})
  await expect(page.locator('.date-range-summary')).toContainText('开单 12/23')
})
test('生产统筹的开单日期只筛工单列表，从第一页查询并可一键清除',async({page})=>{
  await page.clock.setFixedTime(new Date('2026-12-24T04:00:00Z'))
  await page.setViewportSize({width:360,height:840})
  await backend(page)
  await page.route('**/prod-api/getInfo',route=>route.fulfill({json:{
    code:200,user:{userId:1,userName:'fixture',nickName:'测试管理员'},roles:['admin'],permissions:['*:*:*']
  }}))
  const queries=[]
  await page.route('**/prod-api/mes/operations/orders?*',route=>{
    queries.push(Object.fromEntries(new URL(route.request().url()).searchParams))
    return route.fulfill({json:{code:200,data:{rows:[],total:0,summary:{active:3}}}})
  })
  await login(page,'/operations')
  await expect(page.getByRole('heading',{name:'生产统筹'})).toBeVisible()
  const input=page.getByRole('searchbox',{name:'搜索工单'})
  await input.fill('001115')
  await button(page,'开单日期').click()
  const dialog=page.getByRole('dialog',{name:'开单日期'})
  await dialog.getByRole('button',{name:'今天',exact:true}).click()
  await dialog.getByRole('button',{name:'应用日期',exact:true}).click()
  await expect.poll(()=>queries.at(-1)).toMatchObject({search:'001115',page:'1',dateFrom:'2026-12-24',dateTo:'2026-12-24'})
  await expect(page.locator('.ops-kpis').getByText('3',{exact:true})).toBeVisible()
  await expect(page.locator('.date-range-summary')).toContainText('开单 12/24')
  await button(page,'清除日期').click()
  await expect.poll(()=>queries.at(-1).dateFrom).toBeUndefined()
  await expect(input).toHaveValue('001115')
})
async function openRouteTrace(page,events,details={}){
  await open(page,{width:360})
  await page.route('**/prod-api/mes/workshop/orders/15',route=>route.fulfill({json:{code:200,data:{
    orderNo:'WO-15',serialNo:'001115',quantity:50,flowStatus:'ON_HOLD',currentStageId:6,canSeePhotos:true,
    createdAt:'2026-12-17 09:20:00',dueDate:'2026-12-24',
    stages:[{stageId:5,name:'上色过程',step:1,status:'DONE'},
      {stageId:6,name:'上色样品品检',step:2,status:'ROUTE_HOLD'}],
    events,...details
  }}}))
  await page.locator('.ws-bars button').click()
  await button(page,'查看全程').click()
}
test('T19 手机全程单列改样时冻结的大货和旧版批准记录',async({page})=>{
  await openRouteTrace(page,[],{
    quantity:1000,execution:{phase:'SAMPLE',revision:2,sampleRound:2,designNo:'D15',artworkId:19},
    balances:[{lotId:17,state:'WAIT_CHECK',name:'上色样品品检',quantity:5,roundNo:2}],
    heldBulk:[{lotId:11,state:'PASS',name:'胚检',quantity:400},{lotId:12,state:'WORKING',name:'冲压',quantity:600}],
    samples:[{stageId:6,sampleRound:1,revision:1,name:'上色样品品检',quantity:5,status:'RELEASED',clerk:'开单甲'}]
  })
  const trace=page.locator('.physical-trace')
  await expect(trace).toContainText('样品 · 第 2 轮 · 第 2 版')
  await expect(trace).toContainText('B17 · 上色样品品检 · 5 件')
  await expect(trace).toContainText('大货暂停，待样品重新放行')
  await expect(trace).toContainText('B11 · 胚检 · 合格 · 400 件')
  await expect(trace).toContainText('B12 · 冲压 · 生产中 · 600 件')
  await trace.locator('summary').click()
  await expect(trace.locator('details p')).toContainText('第 1 版 · 第 1 轮 · 上色样品品检 5 件 · 已放行')
  await expect(trace).not.toContainText('实际装箱')
})
test('T28 T33 手机全程区分包装终检、实际分箱、实发、备用和售后责任',async({page})=>{
  await openRouteTrace(page,[],{
    quantity:1000,flowStatus:'SHIPPED',execution:{phase:'BULK',revision:3,designNo:'D15',artworkId:19,sourceSerial:'001100'},
    balances:[{lotId:31,state:'PACKED',name:'包装品检',quantity:1020,roundNo:1,parentId:30}],
    boxes:[{boxNo:'A-01',quantity:600,revision:2},{boxNo:'A-02',quantity:400,revision:1}],
    shipped:[{stageId:6,recordedQuantity:1000,spareQuantity:20}],
    serviceCases:[{atTime:'2026-12-23 16:05:00',batchRef:'B30',resolved:false,judged:true,responsibility:'电镀'}]
  })
  const trace=page.locator('.physical-trace')
  for(const fact of ['续自 001100','1,020 件','包装终检已放行','实际装箱 1,000 件','实发 1,000 件','备用 20 件',
    '箱号 A-01 · 第 2 版 · 600 件','箱号 A-02 · 第 1 版 · 400 件','B30 · 待解决 电镀'])await expect(trace).toContainText(fact)
  expect(await trace.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBeTruthy()
})
test('订单全程显示返工申请人、可审批人员姓名和原始原因',async({page})=>{
  const reviewerNames=['示例人员甲','示例人员乙','示例人员丙','示例人员丁','示例人员戊']
  await openRouteTrace(page,[{...routeRequest,reviewerNames}])
  const entry=page.locator('.ws-log article').filter({hasText:'提交路线申请'})
  await expect(entry).toContainText('申请人 示例人员己　2026-12-19 13:49')
  await expect(entry).toContainText('可审批人员')
  await expect(entry.locator('.ws-reviewers strong')).toHaveText(reviewerNames)
  await expect(entry).not.toContainText(/路线主管|授权审批人|申请人除外/)
  await expect(entry).toContainText('申请返工至上色过程，色差')
  for(const width of [360,1440]){
    await page.setViewportSize({width,height:840})
    await expect(entry).toBeVisible()
    expect(await entry.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBeTruthy()
  }
})
test('订单全程只为待审且无人可审的申请提示核对权限',async({page})=>{
  await openRouteTrace(page,[
    {...routeRequest,atTime:'2026-12-19 11:20:00'},
    {stageId:6,type:'ROUTE_REJECT',actor:'示例人员乙',atTime:'2026-12-19 11:30:00'},
    {...routeRequest,reviewerNames:[]}
  ])
  const entries=page.locator('.ws-log article')
  await expect(entries.nth(0)).toContainText('申请人 示例人员己')
  await expect(entries.nth(0)).not.toContainText('可审批人员')
  await expect(entries.nth(1)).toContainText('驳回路线申请')
  await expect(entries.nth(1)).toContainText('示例人员乙')
  await expect(entries.nth(1)).not.toContainText('申请人')
  await expect(entries.nth(2)).toContainText('暂无可审批人员，请联系管理员核对路线审批权限。')
})
test('手机订单全程按回厂记录核对返镀签收',async({page})=>{
  await open(page,{width:360})
  await page.locator('.ws-bars button').click()
  await button(page,'查看全程').click()
  const panel=page.locator('.batch-trace')
  await panel.locator('summary').first().click()
  await panel.getByText('A · 外发明细 17').click()
  await expect(panel.getByText('返镀来源 回厂 81')).toBeVisible()
  await expect(panel.getByText(/H-15.*实收 3 件/)).toBeVisible()
  await expect(panel.getByText('包装通过 50 件')).toBeVisible()
  await expect(panel.getByText('包装批次 M-01 · 3 件 · 复检放行')).toBeVisible()
  await expect(panel.getByText(/出货比包装通过少 1 件/)).toBeVisible()
  expect(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBeTruthy()
})
test('主管日报与当前待办分离，按部门追溯工序，调整停留预警',async({page})=>{
  const {requests}=await open(page,{width:1440})
  await expect(page.locator('.ws-daily')).toContainText('6.00%')
  await expect(page.locator('.ws-daily')).toContainText('1 单件数待核对')
  await page.getByLabel('选择日报日期').fill('2026-12-15')
  await expect(page.locator('.ws-daily')).toContainText('3 件来源待核对')
  await expect(page.locator('.ws-daily')).not.toContainText('6.00%')
  await page.locator('.ws-bars button').click()
  await expect(page.locator('.ws-note').filter({hasText:'正在查看'})).toContainText(task.stageName)
  await button(page,'查看全程').click()
  await expect(page.locator('.ws-trace')).toContainText('甲班 → 乙班')
  await expect(page.locator('.ws-trace')).toContainText('不合格 3 件')
  expect(requests.some(q=>q.department===task.code&&q.lane==='TRACK')).toBeTruthy()
  await page.keyboard.press('Escape')
  await tab(page,'停留超时').click()
  await page.getByLabel('预警小时数').fill('0')
  await expect(button(page,'应用')).toBeDisabled()
  await page.getByLabel('预警小时数').fill('12')
  await button(page,'应用').click()
  await expect.poll(()=>requests.at(-1).hours).toBe('12')
  await expect(page.locator('.ws-item')).toContainText('1 天 1 小时')
})
test('专岗手机只读本岗任务，异常直达对应质检批次',async({page})=>{
  const {requests}=await open(page,{employee:true,width:320})
  await expect(page.locator('.ws-tabs button')).toHaveCount(4)
  await expect(button(page,'主管看板')).toHaveCount(0)
  await expect(button(page,'查看全程')).toHaveCount(0)
  await expect(page.locator('.ws-item a')).toHaveAttribute('href',/arrivalSteps=6\.2/)
  await tab(page,'异常处理').click()
  await expect(page.locator('.ws-item')).toContainText('返工待复检')
  await expect(page.getByRole('group',{name:'生产异常筛选'})).toHaveCount(0)
  await expect(page.locator('.ws-item a')).toHaveAttribute('href',/checkId=51/)
  expect(requests.every(q=>q.path.endsWith('/tasks'))).toBeTruthy()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBeTruthy()
})
test('主管完整异常清单可按类型、工序和返工状态组合筛选',async({page})=>{
  await open(page,{width:320})
  const requests=[]
  const rework={...issue,kind:'ROUTE',orderId:24,refId:3,serialNo:'100017',
    code:'FORGEFLOW-N011',stageName:'上色过程',reworkStatus:'IN_PROGRESS'}
  await page.route('**/prod-api/mes/workshop/overview?*',route=>{
    const q=Object.fromEntries(new URL(route.request().url()).searchParams)
    requests.push(q)
    const all=[issue,rework]
    const rows=q.lane==='ISSUE'?all.filter(row=>(!q.issueType||row.kind===q.issueType)&&
      (!q.issueStage||row.code===q.issueStage)&&(!q.reworkStatus||row.reworkStatus===q.reworkStatus)):[task]
    return route.fulfill({json:{code:200,data:{rows,total:rows.length,page:1,pageSize:25,
      counts:{ISSUE:rows.length,LATE:0,DUE:0,SHIFT:0,TRACK:1},issueStages:[{code:issue.code,name:issue.stageName},{code:rework.code,name:rework.stageName}],
      today:'2026-12-16',asOf:'2026-12-16 14:00:00',packed:{orders:2,pieces:50},shipped:{orders:1,pieces:47},
      quality:{inspected:50,rejected:3},backlog:[]}}})
  })
  await button(page,'刷新').click()
  await expect(page.locator('.ws-item')).toHaveCount(2)
  const filters=page.getByRole('group',{name:'生产异常筛选'})
  await filters.getByLabel('返工状态').selectOption('IN_PROGRESS')
  await expect(page.locator('.ws-item')).toHaveCount(1)
  await expect(filters.getByLabel('异常类型')).toHaveValue('ROUTE')
  await expect(page.locator('.ws-item')).toContainText('100017')
  await expect(page.getByRole('link',{name:'查看返工'})).toHaveAttribute('href',/requestId=3/)
  await filters.getByLabel('当前工序').selectOption('FORGEFLOW-N025')
  await expect(page.locator('.ws-empty')).toContainText('调整筛选条件')
  expect(requests.at(-1)).toMatchObject({lane:'ISSUE',issueType:'ROUTE',issueStage:'FORGEFLOW-N025',reworkStatus:'IN_PROGRESS',page:'1'})
  await filters.getByLabel('异常类型').selectOption('RECHECK')
  await expect(filters.getByLabel('返工状态')).toHaveValue('')
  await expect(page.locator('.ws-item')).toContainText('001115')
  await button(page,'清空').click()
  await expect(page.locator('.ws-item')).toHaveCount(2)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBeTruthy()
  await tab(page,'停留超时').click()
  await expect(filters).toHaveCount(0)
  await expect(page.locator('.ws-item')).toHaveCount(1)
  expect(requests.at(-1)).toMatchObject({lane:'LATE',page:'1'})
  expect(requests.at(-1)).not.toHaveProperty('issueType')
  await tab(page,'异常中心').click()
  await expect(page.locator('.ws-item')).toHaveCount(2)
  await expect(filters.getByLabel('当前工序')).toHaveValue('')
})
for (const conflict of [true,false]) test(conflict?'交接冲突关闭旧表单并保留原因':'交接超时原样重送，只确认一次',async({page})=>{
  const {sent}=await open(page,{conflict,timeout:!conflict})
  await tab(page,'交接班').click()
  await button(page,'指定接手人').click()
  const form=page.locator('.ws-shift')
  await expect(button(page,'确认交接')).toBeDisabled()
  await form.locator('select').selectOption({label:'乙班 · 10'})
  await form.locator('textarea').fill('下班轮换')
  await button(page,'确认交接').click()
  if(conflict){
    await expect(page.getByRole('alert').filter({hasText:'工序轮次已变化'})).toBeVisible()
    expect(sent.length).toBe(1)
  }else{
    await button(page,'重试原交接').click()
    await expect(page.locator('.ws-success')).toContainText('交接已记录')
    expect(sent.length).toBe(2)
    expect(sent[1]).toEqual(sent[0])
  }
  await expect(form).toHaveCount(0)
  await expect(page.locator('.ws-item')).toHaveCount(0)
  expect(sent[0]).toMatchObject({toUser:10,ownerId:9,attemptNo:2,revision:1,reason:'下班轮换'})
  expect(sent[0].operationId).toBeTruthy()
})
