import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test.use({viewport:{width:390,height:844},serviceWorkers:'block'})

const arrival = (id, sample = false) => ({
  stageCode:sample?'FORGEFLOW-N026':'FORGEFLOW-N025',stageName:sample?'上色样品品检':'合金胚子品检',
  workorderId:String(id),serialNo:String(420000+id),stageId:String(500+id),attemptNo:1,kind:'HANDOFF'
})
const order = item => ({
  routed:true,workorderId:+item.workorderId,serialNo:+item.serialNo,productName:'模拟工单',quantity:30,
  currentStageId:+item.stageId,code:item.stageCode,state:'WAIT_RECEIVE',attemptNo:1,flowStatus:'ACTIVE',canWork:true,
  stages:[{stageId:+item.stageId,code:item.stageCode,name:item.stageName,attemptNo:1,status:'WAIT_RECEIVE'}],logs:[]
})
async function setup(page, arrivals, rows) {
  await backend(page)
  const ok = (r,data) => r.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{
    code:200,user:{userId:17},roles:['route_inspector'],permissions:['mes:route:inspect','badge:flow:receive']
  }}))
  await page.route('**/prod-api/mes/production-arrivals*',r=>ok(r,{
    cursor:'5',arrivals:new URL(r.request().url()).searchParams.has('after')?[]:arrivals
  }))
  await page.route('**/prod-api/mes/quality/center*',r=>ok(r,{manager:false,rows:[],total:0,pageSize:30}))
  await page.route('**/prod-api/mes/plating/assigned-receipts',r=>ok(r,{rows:[]}))
  await page.route('**/prod-api/mes/routes/config',r=>ok(r,{canReview:false,canManage:false,canCreate:false}))
  await page.route('**/prod-api/mes/routes/orders*',r=>ok(r,rows))
  await page.route('**/prod-api/mes/routes/orders/*',r=>{
    const item = rows.find(row=>r.request().url().endsWith('/'+row.workorderId))
    return item ? ok(r,item) : r.fulfill({status:403,json:{code:403,msg:'无权限'}})
  })
  await login(page,'/quality')
  await expect(page.locator('.arrival-toast')).toBeVisible()
}
const open = (page,title) => page.locator('.arrival-toast-item').filter({hasText:title}).getByRole('button',{name:'查看待办'}).click()

test('刻模同组 101 单保留列表入口，查询失败不已读，打开一单只确认一单',async({page})=>{
  await backend(page,{roles:['mould_intake'],permissions:['mes:mould:intake']})
  const arrivals=Array.from({length:101},(_,i)=>({...arrival(i+1),stageCode:'FORGEFLOW-N002',stageName:'刻模'}))
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/production-arrivals*',r=>ok(r,{cursor:'101',arrivals}))
  await page.route('**/prod-api/mes/mould-intake/pending*',r=>ok(r,{rows:[],total:0}))
  let attempts=0
  await page.route('**/prod-api/mes/mould-intake/lookup*',r=>{
    if (++attempts===1) return r.fulfill({json:{code:409,msg:'模拟定位失败'}})
    const serialNo=new URL(r.request().url()).searchParams.get('serialNo')
    const item=arrivals.find(row=>row.serialNo===serialNo)
    return ok(r,{...item,orderNo:'WO-'+serialNo,mode:'REPORT',flowVersion:2,slots:[],legacyPhotos:[]})
  })
  await login(page,'/mould-intake')
  const badge=page.locator('.arrival-badge summary')
  await open(page,'刻模')
  await expect(page.getByText('模拟定位失败')).toBeVisible()
  await expect(badge).toContainText('新增 101 单')
  await expect(page.locator('.arrival-selection button[aria-pressed]')).toHaveCount(100)
  await page.locator('.arrival-selection').getByRole('button',{name:'420001',exact:true}).click()
  await expect(page.locator('.detail-back')).toBeVisible()
  await expect(badge).toContainText('新增 100 单')
  await page.locator('.detail-back').click()
  await page.locator('.arrival-selection').getByRole('button',{name:'420002',exact:true}).click()
  await expect(badge).toContainText('新增 99 单')
  await badge.click()
  await expect(page.locator('.arrival-details').getByRole('button',{name:'420101',exact:true})).toBeVisible()
  await expect(page.locator('.arrival-details').getByRole('button',{name:'420001',exact:true})).toHaveCount(0)
})

test('同单多批到站成功核对后保留失效提醒，明确清除时不影响其他工单',async({page})=>{
  const state=await backend(page,{permissions:['mes:route:inspect']})
  const item={...arrival(1),stageCode:'FORGEFLOW-N005',stageName:'冲压',kind:'LOT_RECEIVE',lotId:'11'}
  const arrivals=[item,{...item,lotId:'12'},{...item,lotId:'13'},{...item,lotId:'13',attemptNo:2},
    {...item,workorderId:'2',lotId:'14',serialNo:'420002'}]
  const ok=(r,data)=>r.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/production-arrivals*',r=>ok(r,{cursor:'6',arrivals}))
  await page.route('**/prod-api/mes/routes/lots*',r=>ok(r,[]))
  await page.route('**/prod-api/mes/routes/orders/1/lots',r=>ok(r,{
    workorderId:1,serialNo:'420001',version:2,revision:1,phase:'BULK',actions:[],issues:[],steps:[],
    lots:[11,12,13].map(lotId=>({lotId,stageId:501,attemptNo:lotId===13?2:1,batchNo:'B-'+lotId,
      state:'WAIT_RECEIVE',quantity:3,actions:lotId===12?[]:['RECEIVE']}))
  }))
  await login(page,'/lots')
  await open(page,'冲压')
  const badge=page.locator('.arrival-badge summary')
  await expect(page.getByText(/本单有 2 条到站提醒/)).toBeVisible()
  await expect(badge).toContainText('新增 2 单')
  await page.getByRole('button',{name:'清除本单失效提醒'}).click()
  await expect(badge).toContainText('新增 1 单')
  await badge.click()
  await expect(page.locator('.arrival-details').getByRole('button',{name:'420002',exact:true})).toBeVisible()
  expect(state.requests.filter(r=>r.path.startsWith('/mes/') && r.method==='POST')).toEqual([])
})

test('样品品检原到站链接可以查看返工并等待实物确认',async({page})=>{
  const item=arrival(1,true), row=order(item)
  row.stages.unshift({stageId:100,code:'FORGEFLOW-N011',name:'上色过程',attemptNo:1,status:'DONE'})
  Object.assign(row,{flowStatus:'ON_HOLD',state:'ROUTE_HOLD',canWork:false,pending:{type:'REWORK',targetStageId:100,reason:'模拟返工'}})
  await setup(page,[item],[row])
  await open(page,item.stageName)
  await expect(page.getByText('待主管审批 · 返工')).toBeVisible()
  await expect(page.getByText(/申请从 上色样品品检 退回 上色过程/)).toBeVisible()
  await expect(page.getByText(/已处理、工序已变化|无法办理这道品检/)).toHaveCount(0)
  await expect(page.getByText('批准申请')).toHaveCount(0)
  Object.assign(row,{pending:null,returnStageId:100,canWork:true})
  await page.reload()
  await expect(page.getByRole('button',{name:'确认整单退回 上色过程'})).toBeDisabled()
  await page.getByLabel(/实际退回件数/).fill('30')
  await expect(page.getByRole('button',{name:'确认整单退回 上色过程'})).toBeEnabled()
})

for (const sample of [false,true]) {
  test((sample?'样品':'合金')+'单岗到站直达当前工单，不自动提交',async({page})=>{
    const item = arrival(1,sample), posts = []
    page.on('request',r=>{if(r.method()==='POST' && r.url().includes('/mes/'))posts.push(r.url())})
    await setup(page,[item],[order(item)])
    await open(page,item.stageName)
    await expect(page.locator('.rt-panel h2')).toContainText(item.serialNo)
    await expect(page.locator('.rt-position')).toContainText(item.stageName)
    await expect(page.locator('.arrival-toast,.arrival-badge')).toHaveCount(0)
    expect(posts).toEqual([])
  })
}

test('两岗同时到站，合金只列本次两单，再打开样品单，保留另一组未读',async({page})=>{
  const items = [arrival(1),arrival(2),arrival(3,true)]
  await setup(page,items,[...items,arrival(4)].map(order))
  await open(page,'合金胚子品检')
  await expect(page.locator('.rt-order strong')).toHaveText(['420001','420002'])
  await expect(page.locator('.arrival-toast-item')).toHaveCount(1)
  await expect(page.locator('.arrival-toast-item')).toContainText('上色样品品检')
  await open(page,'上色样品品检')
  await expect(page.locator('.rt-panel h2')).toContainText('420003')
  await expect(page.locator('.arrival-toast,.arrival-badge')).toHaveCount(0)
  await page.goBack()
  await expect(page.locator('.rt-order strong')).toHaveText(['420001','420002'])
  await page.locator('.rt-order').first().click()
  await expect(page.locator('.rt-panel h2')).toContainText('420001')
  await page.getByRole('button',{name:/返回工单列表/}).click()
  await expect(page.locator('.rt-order strong')).toHaveText(['420001','420002'])
})

for (const denied of [false,true]) {
  test((denied?'无权打开':'工单已处理')+'时保留提醒并给出可见原因',async({page})=>{
    const item = arrival(1)
    await setup(page,[item],denied ? [] : [{...order(item),state:'DONE'}])
    await open(page,item.stageName)
    await expect(page.locator('.rt-blocked')).toContainText(denied?'无权打开':'已处理')
    await expect(page.locator('.rt-panel')).toHaveCount(0)
    await expect(page.locator('.arrival-badge')).toContainText('新增 1 单')
  })
}

test('首次加载失败时未读保留，重按同一提醒可恢复',async({page})=>{
  const item=arrival(5)
  await setup(page,[item],[])
  await open(page,item.stageName)
  await expect(page.locator('.rt-blocked')).toContainText('无权打开')
  await page.route('**/prod-api/mes/routes/orders/5',r=>r.fulfill({json:{code:200,data:order(item)}}))
  await open(page,item.stageName)
  await expect(page.locator('.rt-panel h2')).toContainText('420005')
  await expect(page.locator('.arrival-toast,.arrival-badge')).toHaveCount(0)
})
