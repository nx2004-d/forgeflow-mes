import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

for(const width of [1280,390]) test('统一看板、单订单路线和返回入口 '+width,async({page})=>{
 await page.setViewportSize({width,height:850})
 const state=await backend(page)
 await page.route('**/prod-api/badge/flow/board?*', r=>r.fulfill({json:{code:200,data:{rows:[{...state.order,serialNo:'100001'}],total:1}}}))
 await page.route('**/prod-api/mes/routes/config', r=>r.fulfill({json:{code:200,data:{canManage:true,canReview:true,templates:[],presets:[],departments:[]}}}))
 await page.route('**/prod-api/mes/routes/orders/100', r=>r.fulfill({json:{code:200,data:{routed:false,workorderId:100}}}))
 await login(page,'/progress/board')
 await expect(page.getByRole('link',{name:'路线待办与审批 ›'})).toBeVisible()
 await expect(page.locator('.sidebar').getByRole('link',{name:'生产路线',exact:true})).toHaveCount(0)
 await page.getByRole('link',{name:/^100001/}).click()
 await expect(page).toHaveURL(/orders\/100\?tab=progress&from=board/)
 await expect(page.getByRole('link',{name:'返回进度看板'})).toBeVisible()
 await page.getByRole('link',{name:'生产路线与变更申请'}).click()
 await expect(page).toHaveURL(/production-routes\?id=100&from=board/)
 await expect(page.getByText('此单沿用原有流程', {exact:false})).toBeVisible()
 await page.getByRole('link',{name:'返回本单生产进度'}).click()
 await expect(page).toHaveURL(/orders\/100\?tab=progress&from=board/)
 await page.getByRole('link',{name:'返回进度看板'}).click()
 await expect(page).toHaveURL(/progress\/board$/)
 expect(state.actionBodies).toHaveLength(0)
})

test('仅管理人员可以直接访问路线模板；模板页不读取订单队列',async({page})=>{
 await backend(page,{permissions:['mes:route:manage']})
 let queueReads=0,configReads=0
 await page.route('**/prod-api/mes/routes/config',r=>{configReads++;return r.fulfill({json:{code:200,data:{canManage:true,templates:[],presets:[],departments:[]}}})})
 await page.route('**/prod-api/mes/routes/orders?*',r=>{queueReads++;return r.fulfill({json:{code:200,data:[]}})})
 await login(page,'/route-templates')
 await expect(page.getByRole('button',{name:'新增模板'})).toBeVisible()
 await expect(page.getByRole('button',{name:'我的工单'})).toHaveCount(0)
 expect(configReads).toBeGreaterThan(0)
 expect(queueReads).toBe(0)
})

for(const allowed of [true,false]) test('看板按业务详情授权补查新版单流水号 '+allowed,async({page})=>{
  const permissions=['badge:progress:board']
  if(allowed)permissions.push('mes:pro:workorder:query')
  const state=await backend(page,{permissions,readonly:true})
  const rows=[{...state.order,templateVersion:'explicit-v1'},
    {...state.order,workorderId:101,templateVersion:'explicit-v1',serialNo:'100002'},
    {...state.order,workorderId:102,templateVersion:'legacy'}]
  await page.route('**/prod-api/badge/flow/board?*',r=>r.fulfill({json:{code:200,data:{rows,total:rows.length}}}))
  await page.route('**/prod-api/mes/orders/102',r=>r.fulfill({json:{code:200,data:{workorderId:102,serialNo:'100003'}}}))
  await login(page,'/progress/board')
  await expect(page.getByRole('link',{name:'100003'})).toBeVisible()
  await expect(page.getByRole('link',{name:'100002'})).toBeVisible()
  for(const width of [1280,360]){
    await page.setViewportSize({width,height:780})
    await expect(page.locator('.board-list')).toHaveCount(width===360?1:0)
    const row=page.getByRole('link',{name:allowed?'100001':'流水号暂不可用'})
    await expect(row).toBeVisible()
    await expect(row.getByText('订单号 WO-FIXTURE-100')).toHaveCount(allowed?0:1)
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  }
  expect(state.requests.filter(r=>r.path==='/mes/orders/100')).toHaveLength(allowed?1:0)
  expect(state.requests.filter(r=>r.path==='/mes/orders/101')).toHaveLength(0)
})

test('看板查看者不能访问模板管理也不能经旧链接打开模板',async({page})=>{
 await backend(page,{permissions:['badge:progress:board'],readonly:true})
 await page.route('**/prod-api/mes/routes/config',r=>r.fulfill({json:{code:200,data:{canManage:false,templates:[],presets:[],departments:[]}}}))
 await login(page,'/production-routes?scope=templates')
 await expect(page.getByText('当前账号没有路线模板管理权限。')).toBeVisible()
 await expect(page.getByRole('button',{name:'新增模板'})).toHaveCount(0)
 await page.goto('/route-templates')
 await expect(page.getByRole('button',{name:'新增模板'})).toHaveCount(0)
})
