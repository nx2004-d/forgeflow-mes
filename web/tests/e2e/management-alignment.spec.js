import {test,expect} from '@playwright/test'
import {backend,login,makeOrder} from './fixtures'
const makeRows=()=>[1,2,3,4,5].map((n)=>{const o=makeOrder();return {...o,workorderId:100+n,orderNo:'SYNTHETIC-'+n,flowStatus:n===4?'ON_HOLD':'ACTIVE',currentStage:{...o.stages[0],seqNo:n===5?2:1,stageStatus:n===5?'IN_PROGRESS':'WAIT_RECEIVE',attemptNo:n===2?2:1}}})
test('board and workbench show production status without the retired receipt status',async({page})=>{
 await backend(page,{readonly:true,permissions:['badge:progress:board']});const requests=[]
 for(const endpoint of ['board','my/queue'])await page.route('**/prod-api/badge/flow/'+endpoint+'?*',r=>r.fulfill({json:{code:200,data:{rows:makeRows(),total:5}}}))
 await page.route('**/prod-api/mes/orders/*',route=>{const id=Number(new URL(route.request().url()).pathname.split('/').at(-1));if(id===103)return route.fulfill({json:{code:403,msg:'无权查看'}});return route.fulfill({json:{code:200,data:{workorderId:id,serialNo:id===102?null:String(100000+id-100)}}})})
 await page.route('**/prod-api/badge/flow/orders/*/timeline',route=>{const id=Number(new URL(route.request().url()).pathname.split('/').at(-2));requests.push(id);if(id===103)return route.fulfill({json:{code:403,msg:'无权查看'}});const data=id===102?[{eventType:'RECEIVED_STARTED'}]:[];return route.fulfill({json:{code:200,data}})})
 await login(page,'/progress/board')
 const boardLink=id=>page.locator(`a[href="/orders/${id}?tab=progress&from=board"]`)
 for(const [i,label] of [[1,'生产中'],[2,'生产中'],[3,'生产中'],[4,'返工待审批'],[5,'生产中']])await expect(page.locator('tr').filter({has:boardLink(100+i)})).toContainText(label)
 await expect(page.getByRole('columnheader',{name:'流水号'})).toBeVisible();await expect(boardLink(101)).toHaveText('100001');await expect(boardLink(102)).toHaveText('暂无流水号');await expect(boardLink(103)).toHaveText('流水号暂不可用 订单号 SYNTHETIC-3');await expect(page.getByText('SYNTHETIC-1',{exact:true})).toHaveCount(0)
 expect(requests.sort()).toEqual([]);await expect(page.getByRole('button',{name:'接收并开始'})).toHaveCount(0)
 requests.length=0;await page.goto('/')
 for(const [i,label] of [[1,'生产中'],[2,'生产中'],[3,'生产中'],[4,'返工待审批'],[5,'生产中']])await expect(page.locator('tr').filter({has:page.locator('a[href="/orders/'+(100+i)+'"]')})).toContainText(label)
 await expect(page.locator('a[href="/orders/101"]')).toHaveText('100001');await expect(page.locator('a[href="/orders/103"]')).toHaveText('流水号暂不可用 订单号 SYNTHETIC-3')
 expect(requests.sort()).toEqual([])
})
test('management pages share headers and dialogs do not resize the page',async({page})=>{
 await backend(page);await login(page,'/')
 for(const [path,title] of [['/','生产工作台'],['/progress/board','生产进度看板'],['/departments','生产工序'],['/users','员工与部门'],['/roles','角色权限'],['/legacy-orders','旧订单只读查询']]){
  await page.goto(path);await expect(page.locator('header.topbar').getByRole('heading',{name:title,exact:true})).toBeVisible();await expect(page.locator('.management-page')).toBeVisible()
  await page.setViewportSize({width:390,height:840});expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);await page.setViewportSize({width:1280,height:650})
 }
 await page.goto('/departments');await page.getByRole('button',{name:'编辑工序',exact:true}).click();const dialog=page.getByRole('dialog');await expect(dialog).toBeVisible();await expect.poll(()=>page.evaluate(()=>getComputedStyle(document.body).overflow)).toBe('hidden');await dialog.getByRole('button',{name:'取消'}).click()
})
test('a temporarily unavailable department page can be reopened', async ({ page }) => {
 await backend(page)
 await login(page, '/')
 // A module preload and the subsequent import can issue separate requests.
 const departmentModule = '**/assets/Departments-*.js'
 await page.route(departmentModule, route => route.abort('connectionreset'))

 await page.getByRole('link', { name: '生产工序', exact: true }).click()
 await expect(page).toHaveURL('/')
 await expect(page.getByRole('heading', { name: '生产工作台' })).toBeVisible()
 const error = page.getByRole('alert').filter({ hasText: '页面暂时无法打开' })
 await expect(error).toBeInViewport()
 await page.unroute(departmentModule)

 await Promise.all([
  page.waitForRequest(request => request.isNavigationRequest() && new URL(request.url()).pathname === '/departments'),
  error.getByRole('button', { name: '重新打开页面' }).click()
 ])
 await expect(page).toHaveURL('/departments')
 await expect(page.getByRole('heading', { name: '生产工序' })).toBeVisible()
 await expect(error).toHaveCount(0)
})
test('serial numbers load progressively without hiding the queue',async({page})=>{
 await backend(page)
 await page.route('**/prod-api/mes/orders/100',async route=>{await new Promise(resolve=>setTimeout(resolve,1200));return route.fulfill({json:{code:200,data:{workorderId:100,serialNo:'100001'}}})})
 await login(page,'/');await expect(page.getByRole('columnheader',{name:'流水号'})).toBeVisible()
 const link=page.locator('a[href="/orders/100"]');await expect(link).toHaveText('流水号读取中');await expect(link).toHaveText('100001')
})
