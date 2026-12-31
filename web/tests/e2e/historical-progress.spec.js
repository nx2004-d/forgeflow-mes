import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

async function setup(page,{edit=true,conflict=false,missing=false}={}){
 const state=await backend(page),history={progressDate:'2026-01-07',progressDetail:'原始历史明细',version:0,artworkMissing:missing},writes=[]
 await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='GET')return route.fallback();return route.fulfill({json:{code:200,data:{workorderId:100,orderNo:'HIST-TEST',serialNo:null,legacy:true,productionSheet:{productName:'合成订单'},orderInfo:{remark:'合成备注'},historicalProgress:history,artworks:[],dataVersion:0,permissions:edit?['mes:pro:workorder:edit','mes:order:finance:read','mes:order:finance:edit','mes:order:artwork:upload']:[]}}})})
 await page.route('**/prod-api/mes/orders/100/historical-progress',route=>{const body=route.request().postDataJSON();writes.push(body);if(conflict){history.version=1;history.progressDetail='服务器更新';conflict=false;return route.fulfill({json:{code:409,msg:'版本冲突'}})}history.progressDate=body.progressDate;history.progressDetail=body.progressDetail;history.version++;return route.fulfill({json:{code:200,data:{historyVersion:history.version}}})})
 return {state,history,writes}
}
test('historical order keeps business permissions without retired fields',async({page})=>{
 await setup(page,{edit:false});await login(page,'/orders/100?tab=info');await expect(page.getByLabel('进度日期',{exact:true})).toHaveCount(0);await expect(page.getByLabel('进度明细',{exact:true})).toHaveCount(0);await expect(page.getByRole('button',{name:'保存业务资料'})).toHaveCount(0)
})
test('unactivated imported order permits authorized editing and flags missing original artwork',async({page})=>{
 await setup(page,{missing:true});await login(page,'/orders/100');await expect(page.getByText('原始来源没有生产图稿，请核对并补充。')).toBeVisible();await expect(page.getByLabel('产品',{exact:true})).toBeEnabled();await expect(page.getByRole('button',{name:'保存生产单'})).toBeVisible();await page.getByRole('tab',{name:'订单资料'}).click();await expect(page.getByLabel('PO#',{exact:true})).toBeEnabled();await expect(page.getByRole('button',{name:'保存财务资料'})).toBeVisible()
})

test('imported order progress points to source details without querying a flow or legacy orders',async({page})=>{
 const {state}=await setup(page);await login(page,'/orders/100');await page.getByRole('tab',{name:'生产进度'}).click()
 await expect(page.getByText('此历史导入订单尚未启用生产流转。')).toBeVisible()
 await expect(page.getByText('此订单未使用新版部门流转，原记录可从旧订单查询查看。')).toHaveCount(0)
 expect(state.requests.filter(r=>r.path.startsWith('/badge/flow/')||r.path.startsWith('/mes/pro/workorder/'))).toHaveLength(0)
 await page.getByRole('tab',{name:'订单资料'}).click();await expect(page.getByLabel('进度日期',{exact:true})).toHaveCount(0);await expect(page.getByLabel('进度明细',{exact:true})).toHaveCount(0)
})

test('ordinary legacy order retains its existing progress guidance',async({page})=>{
 await backend(page)
 await page.route('**/prod-api/mes/orders/100',route=>route.fulfill({json:{code:200,data:{workorderId:100,orderNo:'LEGACY-TEST',legacy:true,productionSheet:{productName:'合成旧订单'},orderInfo:{},artworks:[],permissions:[]}}}))
 await login(page,'/orders/100');await page.getByRole('tab',{name:'生产进度'}).click()
 await expect(page.getByText('此订单未使用新版部门流转，原记录可从旧订单查询查看。')).toBeVisible()
 await expect(page.getByText('此历史导入订单尚未启用生产流转。')).toHaveCount(0)
})
