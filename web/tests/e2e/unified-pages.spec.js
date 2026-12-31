import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
import fs from 'node:fs'
const dir=process.env.FORGEFLOW_UI_EVIDENCE

test('retired receipt status is absent from order filters',async({page})=>{
 await backend(page)
 const queries=[]
 await page.route('**/prod-api/mes/orders?*',route=>{
  const filter=new URL(route.request().url()).searchParams.get('displayStatus'); queries.push(filter)
  const rows=[{workorderId:1,serialNo:'100001',flowStatus:'ACTIVE',displayStatus:'ACTIVE'}].filter(row=>!filter||row.displayStatus===filter)
  return route.fulfill({json:{code:200,data:{rows,total:rows.length}}})
 })
 await login(page,'/orders')
 await expect(page.getByRole('cell',{name:'生产中',exact:true}).first()).toBeVisible()
 await page.getByRole('columnheader').filter({has:page.getByRole('combobox',{name:'状态筛选'})}).locator('.el-select__wrapper').click()
 await expect(page.getByRole('option',{name:'待接单',exact:true})).toHaveCount(0)
 await expect(page.getByRole('option',{name:'黑白稿',exact:true})).toHaveCount(0)
 await page.getByRole('option',{name:'生产中',exact:true}).click()
 await expect.poll(()=>queries.at(-1)).toBe('ACTIVE')
})

test('core pages and detail tabs across viewport sizes',async({page})=>{
 await backend(page);await login(page,'/orders')
 for(const width of [1440,1280,768,390]){
  await page.setViewportSize({width,height:900})
  for(const [name,path] of [['orders','/orders'],['sheet','/orders/100?tab=sheet'],['info','/orders/100?tab=info'],['progress','/orders/100?tab=progress'],['print','/orders/100/print']]){
   await page.goto(path);await page.waitForTimeout(350)
   if(name==='print')await expect(page.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled()
   if(dir){fs.mkdirSync(dir,{recursive:true});await page.screenshot({path:`${dir}/${name}-${width}.png`,fullPage:true})}
   if(process.env.FORGEFLOW_CHECK_LAYOUT==='1')expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  }
 }
})

test('Excel fields are shown once, hidden values are not cleared on save',async({page})=>{
 const state=await backend(page);state.sheet={productName:'测试产品',designNo:'D1',clientName:'历史客户名称',deliveryNote:'历史交期说明',platingRequirements:'金'}
 let financePayload
 await page.route('**/prod-api/mes/orders/100/finance',async route=>{if(route.request().method()==='PATCH'){financePayload=route.request().postDataJSON();return route.fulfill({json:{code:200,data:{financeVersion:2}}})}return route.fulfill({json:{code:200,data:{financeVersion:1,unitPrice:'5',currencyCode:'USD',financeNote:'历史财务说明'}}})})
 await login(page,'/orders/100')
 await expect(page.locator('[data-testid=production-sheet]')).toHaveCount(1)
 expect(await page.locator('.excel-header td[data-field]:not([data-field=handwritten])').evaluateAll(cells=>cells.map(el=>el.dataset.field))).toEqual(['designNo','quantity','clientCode','orderDate','requestDate','productName','businessOrderType','processRequirements','backRequirements','polishingRequirements','platingRequirements','accessoryRequirements','packagingRequirements','sizeDescription','materialDescription','thicknessDescription'])
 await expect(page.getByLabel('说明',{exact:true})).toHaveCount(1)
 for(const label of ['客户名称（可留空）','交期补充说明','币种','财务补充说明'])await expect(page.getByLabel(label,{exact:true})).toHaveCount(0)
 await page.getByLabel('电镀要求',{exact:true}).fill('镍');await page.getByRole('button',{name:'保存生产单',exact:true}).click();await expect.poll(()=>state.dataVersion).toBe(1)
 const update=state.requests.find(r=>r.method==='PATCH'&&r.path==='/mes/orders/100').body
 expect(update.productionSheet).toEqual({platingRequirements:'镍'});expect(update.orderInfo).toEqual({});expect(state.sheet.clientName).toBe('历史客户名称');expect(state.sheet.deliveryNote).toBe('历史交期说明')
 await page.getByRole('tab',{name:'订单资料',exact:true}).click()
 for(const label of ['PO#','备注','单价','模费','打样','运费','金额','含样运金额','已付金额','付款交易号'])await expect(page.getByLabel(label,{exact:true})).toHaveCount(1)
 for(const label of ['币种','财务补充说明'])await expect(page.getByLabel(label,{exact:true})).toHaveCount(0)
 for(const label of ['进度日期','进度明细','工序'])await expect(page.getByLabel(label,{exact:true})).toHaveCount(0)
 await page.getByLabel('PO#',{exact:true}).fill('PO-NEW');await page.getByRole('button',{name:'保存业务资料'}).click();await expect.poll(()=>state.dataVersion).toBe(2)
 const info=state.requests.filter(r=>r.method==='PATCH'&&r.path==='/mes/orders/100').at(-1).body;expect(info.orderInfo).toEqual({purchaseOrderNo:'PO-NEW'});expect(info.productionSheet).toEqual({})
 await page.getByLabel('单价',{exact:true}).fill('6');await page.getByRole('button',{name:'保存财务资料'}).click();await expect.poll(()=>financePayload).toBeTruthy();expect(financePayload.fields).toEqual({unitPrice:'6'});expect(financePayload.fields).not.toHaveProperty('currencyCode');expect(financePayload.fields).not.toHaveProperty('financeNote')
})

test('order search, customer dictionary and dates survive sorting',async({page})=>{
 await page.clock.setFixedTime(new Date('2026-01-15T04:00:00Z'))
 await backend(page);const queries=[];await page.route('**/prod-api/mes/orders?*',route=>{queries.push(new URL(route.request().url()).searchParams);return route.fallback()});await login(page,'/orders')
 await page.getByLabel('搜索流水号或 PO').fill(' PO1 ')
 await page.getByRole('button',{name:'开单日期'}).click()
 const dialog=page.getByRole('dialog',{name:'开单日期'})
 await dialog.getByRole('button',{name:'今天',exact:true}).click()
 await dialog.getByRole('button',{name:'应用日期'}).click()
 await expect.poll(()=>queries.at(-1)?.get('orderFrom')).toMatch(/^\d{4}-\d{2}-\d{2}$/)
 const today=queries.at(-1).get('orderFrom')
 expect(today).toBe('2026-01-15')
 await page.getByRole('button',{name:'筛选',exact:true}).click()
 for (const name of ['图号','PO#','状态筛选']) await expect(page.locator('#order-advanced').getByLabel(name,{exact:true})).toHaveCount(0)
 await page.getByRole('combobox',{name:'客户',exact:true}).fill('测试')
 await page.getByRole('option',{name:/测试客户/}).click()
 await page.getByLabel('产品',{exact:true}).fill('徽章')
 await page.getByRole('button',{name:'搜索全部订单'}).click()
 await expect.poll(()=>queries.at(-1)?.get('productName')).toBe('徽章')
 for(const key of ['designNo','clientCode','purchaseOrderNo','serialNo'])expect(queries.at(-1).has(key)).toBe(false)
 const header=page.getByRole('columnheader',{name:'流水号'})
 for(const direction of ['asc','desc','asc']){
  await header.click();await expect.poll(()=>queries.at(-1)?.get('direction')).toBe(direction)
  expect(queries.at(-1).get('sort')).toBe('serialNo')
  expect(Object.fromEntries(queries.at(-1))).toMatchObject({keyword:'PO1',customerId:'108',orderFrom:today,orderTo:today,productName:'徽章'})
 }
 await page.getByRole('button',{name:'开单日期',exact:true}).click()
 await dialog.getByRole('button',{name:'2026-01-01',exact:true}).click()
 await dialog.getByRole('button',{name:'2026-01-15',exact:true}).click()
 await dialog.getByRole('button',{name:'应用日期',exact:true}).click()
 await expect.poll(()=>Object.fromEntries(queries.at(-1))).toMatchObject({
  keyword:'PO1',customerId:'108',productName:'徽章',orderFrom:'2026-01-01',orderTo:'2026-01-15',sort:'serialNo',direction:'asc'
 })
 await page.getByRole('link',{name:'100001'}).first().click();await expect(page).toHaveURL(/orders\/100/)
})

test('finance conflict keeps draft and never sends hidden fields',async({page})=>{
 await backend(page);const bodies=[];let version=1
 await page.route('**/prod-api/mes/orders/100/finance',route=>{if(route.request().method()==='PATCH'){bodies.push(route.request().postDataJSON());version=2;return route.fulfill({json:{code:409,msg:'版本冲突'}})}return route.fulfill({json:{code:200,data:{financeVersion:version,unitPrice:version===1?'5':'7',currencyCode:version===1?'USD':'CNY',financeNote:version===1?'历史说明':'新历史说明'}}})})
 await login(page,'/orders/100?tab=info');await page.getByLabel('单价',{exact:true}).fill('6');await page.getByRole('button',{name:'保存财务资料'}).click();await expect(page.getByText('财务版本已变化，草稿保留。请与服务器最新值比较后重新确认。')).toBeVisible();await expect(page.getByLabel('单价',{exact:true})).toHaveValue('6');await expect(page.getByText('服务器：7',{exact:true})).toBeVisible();expect(bodies[0].fields).toEqual({unitPrice:'6'});await page.getByRole('button',{name:'保存财务资料'}).click();await expect.poll(()=>bodies.length).toBe(2);expect(bodies[1].fields).toEqual({unitPrice:'6'})
})

test('saved artwork can be uploaded, previewed, downloaded and deleted',async({page})=>{
 const state=await backend(page),artworks=[];const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
 await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='GET')return route.fallback();return route.fulfill({json:{code:200,data:{workorderId:100,serialNo:'100001',orderNo:state.order.orderNo,qrPayload:state.order.qrPayload,flowStatus:'ACTIVE',dataVersion:0,legacy:false,productionSheet:{productName:'测试产品'},orderInfo:{},artworks,permissions:['mes:pro:workorder:edit','mes:order:artwork:read','mes:order:artwork:upload','mes:order:artwork:download','mes:order:artwork:remove','mes:order:print']}}})})
 await page.route('**/prod-api/mes/orders/100/artworks',route=>{artworks.push({artworkId:1,originalName:'art.png'});return route.fulfill({json:{code:200,data:{artworkId:1}}})})
 await page.route('**/prod-api/mes/orders/100/artworks/1/content**',route=>route.fulfill({body:png,contentType:'image/png'}))
 await page.route('**/prod-api/mes/orders/100/artworks/1',route=>{artworks.splice(0);return route.fulfill({json:{code:200,data:{}}})})
 await login(page,'/orders/100');await page.waitForTimeout(500);await page.locator('input[type=file]').setInputFiles({name:'art.png',mimeType:'image/png',buffer:png});await expect(page.getByRole('img',{name:'art.png'})).toBeVisible()
 await page.getByRole('button',{name:'放大',exact:true}).click();await expect(page.getByRole('dialog',{name:'订单图稿'})).toBeVisible();await page.getByRole('dialog',{name:'订单图稿'}).getByRole('button',{name:'关闭',exact:true}).click()
 const download=page.waitForEvent('download');await page.getByRole('button',{name:'下载原图'}).click();expect((await download).suggestedFilename()).toBe('art.png')
 await page.getByRole('button',{name:'删除',exact:true}).click();await page.getByRole('button',{name:'确定',exact:true}).click();await expect(page.getByRole('img',{name:'art.png'})).toHaveCount(0)
 const qrDownload=page.waitForEvent('download');await page.getByRole('button',{name:'下载二维码'}).click();expect((await qrDownload).suggestedFilename()).toContain('100001')
})

test('an uncertain save retries the original payload and operation id',async({page})=>{
 const state=await backend(page),bodies=[]
 await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();bodies.push(route.request().postDataJSON());if(bodies.length===1)return route.abort('connectionreset');return route.fulfill({json:{code:200,data:{workorderId:100,dataVersion:1}}})})
 await login(page,'/orders/100');await page.getByLabel('产品',{exact:true}).fill('重试产品');await page.getByRole('button',{name:'保存生产单'}).click();await expect(page.getByRole('button',{name:'重试原保存请求'})).toBeVisible();await page.getByRole('button',{name:'重试原保存请求'}).click();await expect.poll(()=>bodies.length).toBe(2);expect(bodies[1]).toEqual(bodies[0]);expect(bodies[0].operationId).toBeTruthy()
})

test('legacy order remains read only and does not fabricate progress',async({page})=>{
 const state=await backend(page);await page.route('**/prod-api/mes/orders/100',route=>route.fulfill({json:{code:200,data:{workorderId:100,orderNo:'OLD-100',legacy:true,productionSheet:{productName:'旧订单'},orderInfo:{},permissions:['mes:pro:workorder:edit','mes:order:finance:read'],artworks:[],dataVersion:0}}}))
 await login(page,'/orders/100');await expect(page.getByText('旧订单保留原编号，当前页面只读。原业务资料和历史数据不变。')).toBeVisible();await expect(page.getByRole('button',{name:'保存生产单'})).toHaveCount(0);await page.getByRole('tab',{name:'订单资料'}).click();await expect(page.getByLabel('进度日期',{exact:true})).toHaveCount(0);await expect(page.getByRole('button',{name:'保存业务资料'})).toHaveCount(0);expect(state.requests.filter(r=>r.method==='PATCH')).toHaveLength(0)
})

test('hidden sheet values changed on the server are never replayed after a conflict',async({page})=>{
 const state=await backend(page),bodies=[];state.sheet={productName:'测试产品',clientName:'旧名称',deliveryNote:'旧交期'}
 await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();bodies.push(route.request().postDataJSON());if(bodies.length===1){state.sheet.clientName='新名称';state.sheet.deliveryNote='新交期';state.dataVersion=1;return route.fulfill({json:{code:409,msg:'版本冲突'}})}return route.fulfill({json:{code:200,data:{dataVersion:2}}})})
 await login(page,'/orders/100');await page.getByLabel('产品',{exact:true}).fill('修改产品');await page.getByRole('button',{name:'保存生产单'}).click();await expect(page.getByText('资料版本已改变，服务器最新值已读取，当前草稿仍保留。请比较后重新确认保存。')).toBeVisible();await page.getByRole('button',{name:'保存生产单'}).click();await expect.poll(()=>bodies.length).toBe(2);expect(bodies[1].productionSheet).toEqual({productName:'修改产品'})
})

test('pagination requests the selected page without dropping filters',async({page})=>{
 await backend(page);const requests=[]
 await page.route('**/prod-api/mes/orders?*',route=>{
  requests.push(new URL(route.request().url()).searchParams)
  return route.fulfill({json:{code:200,data:{rows:[{workorderId:100,serialNo:'100001',productName:'测试'}],total:70}}})
 })
 await login(page,'/orders')
 await page.getByLabel('搜索流水号或 PO').fill('PO-A')
 await page.getByRole('button',{name:'查询',exact:true}).click()
 await expect.poll(()=>requests.at(-1)?.get('keyword')).toBe('PO-A')
 await page.locator('.el-pagination .btn-next').click()
 await expect.poll(()=>requests.at(-1)?.get('pageNum')).toBe('2')
 expect(requests.at(-1).get('keyword')).toBe('PO-A')
})

test('timeline maps event names and preserves unknown codes',async({page})=>{
 const state=await backend(page);state.events.push({eventId:2,eventType:'RECEIVED_STARTED',createdAt:'2026-10-24 10:00:00'},{eventId:3,eventType:'FUTURE_EVENT',createdAt:'2026-10-24 11:00:00'})
 state.events.push({eventId:4,eventType:'STAGE_SKIPPED',fromStatus:'WAIT_RECEIVE',toStatus:'SKIPPED',createdAt:'2026-10-24 11:30:00'})
 await login(page,'/orders/100?tab=progress');await expect(page.locator('.el-timeline').getByText('接收并开始',{exact:true})).toBeVisible();await expect(page.locator('.el-timeline').getByText('FUTURE_EVENT',{exact:true})).toBeVisible()
 await expect(page.locator('.el-timeline').getByText('跳过前序工序',{exact:true})).toBeVisible()
 await expect(page.locator('.el-timeline').getByText('待接收 → 已跳过',{exact:true})).toBeVisible()
})

test('production change reason appears only after explicit backend requirement',async({page})=>{
 await backend(page);const bodies=[]
 await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();const body=route.request().postDataJSON();bodies.push(body);if(!body.reason?.trim())return route.fulfill({json:{code:400,msg:'生产已开始，修改生产单必须填写原因'}});return route.fulfill({json:{code:200,data:{dataVersion:1}}})})
 await login(page,'/orders/100');await page.waitForTimeout(500);await expect(page.getByLabel('修改原因',{exact:true})).toHaveCount(0);await expect(page.getByText('修改生产单的原因',{exact:true})).toHaveCount(0)
 await page.getByLabel('产品',{exact:true}).fill('修改后产品');await page.getByRole('button',{name:'保存生产单'}).click();await expect.poll(()=>bodies.length).toBe(1);await expect(page.getByLabel('修改原因',{exact:true})).toBeVisible();await expect(page.getByLabel('产品',{exact:true})).toHaveValue('修改后产品');await page.getByRole('button',{name:'保存生产单'}).click();expect(bodies).toHaveLength(1);await expect(page.getByText('请填写修改生产单的原因',{exact:true})).toBeVisible()
 await page.getByLabel('修改原因',{exact:true}).fill('客户确认修订');await page.getByRole('button',{name:'保存生产单'}).click();await expect.poll(()=>bodies.length).toBe(2);expect(bodies[0].reason).toBeNull();expect(bodies[1].reason).toBe('客户确认修订');expect(bodies[1].productionSheet).toEqual(bodies[0].productionSheet);expect(bodies[1].expectedDataVersion).toBe(bodies[0].expectedDataVersion);await expect(page.getByLabel('修改原因',{exact:true})).toHaveCount(0)
})

test('unrelated server errors do not reveal reason or discard an uncertain operation',async({page})=>{
 await backend(page);const bodies=[];await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();bodies.push(route.request().postDataJSON());return route.fulfill({json:{code:500,msg:'系统暂不可用'}})})
 await login(page,'/orders/100');await page.getByLabel('产品',{exact:true}).fill('更改');await page.getByRole('button',{name:'保存生产单'}).click();await expect(page.getByRole('button',{name:'重试原保存请求'})).toBeVisible();await expect(page.getByLabel('修改原因',{exact:true})).toHaveCount(0);await page.getByRole('button',{name:'重试原保存请求'}).click();await expect.poll(()=>bodies.length).toBe(2);expect(bodies[1]).toEqual(bodies[0])
})

test('permission rejection never exposes a reason field or changes authorization',async({page})=>{
 await backend(page);await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();return route.fulfill({json:{code:403,msg:'没有生产单修改权限'}})})
 await login(page,'/orders/100');await page.waitForTimeout(500);await page.getByLabel('产品',{exact:true}).fill('变更');await page.getByRole('button',{name:'保存生产单'}).click();await expect(page.getByText('没有生产单修改权限',{exact:true})).toBeVisible();await expect(page.getByLabel('修改原因',{exact:true})).toHaveCount(0)
})

test('a required reason and draft survive a version conflict',async({page})=>{
 const state=await backend(page),bodies=[];await page.route('**/prod-api/mes/orders/100',route=>{if(route.request().method()!=='PATCH')return route.fallback();const body=route.request().postDataJSON();bodies.push(body);if(!body.reason)return route.fulfill({json:{code:400,msg:'生产已开始，修改生产单必须填写原因'}});state.dataVersion=1;return route.fulfill({json:{code:409,msg:'版本冲突'}})})
 await login(page,'/orders/100');await page.waitForTimeout(500);await page.getByLabel('产品',{exact:true}).fill('修改产品');await page.getByRole('button',{name:'保存生产单'}).click();await page.getByLabel('修改原因',{exact:true}).fill('工艺变更');await page.getByRole('button',{name:'保存生产单'}).click();await expect(page.getByText('资料版本已改变，服务器最新值已读取，当前草稿仍保留。请比较后重新确认保存。')).toBeVisible();await expect(page.getByLabel('修改原因',{exact:true})).toHaveValue('工艺变更');await expect(page.getByLabel('产品',{exact:true})).toHaveValue('修改产品');expect(bodies).toHaveLength(2)
})
