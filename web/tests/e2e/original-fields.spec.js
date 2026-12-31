import { fillIdentity } from './fixtures'
import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
import fs from 'node:fs'
const fields=[['图号','designNo','D-01'],['数量','quantity','30'],['客户','clientCode','CLIENT-01'],['下单','orderDate','2026-10-30'],['交期','requestDate','2026-11-20'],['产品','productName','TEST PRODUCT'],['类型','businessOrderType','新订'],['工艺','processRequirements','仿珐琅'],['背面','backRequirements','背字'],['抛光','polishingRequirements','中砂'],['电镀要求','platingRequirements','镍'],['配件','accessoryRequirements','蝴蝶帽'],['包装','packagingRequirements','袋装'],['尺寸','sizeDescription','35mm'],['材料','materialDescription','锌合金'],['厚度','thicknessDescription','2mm'],['说明','productionInstructions','测试说明']]
test('original sheet labels and values map exactly to create API',async({page})=>{
 const state=await backend(page)
 await page.route('**/prod-api/mes/routes/config',route=>route.fulfill({json:{code:200,data:{
  canCreate:true,departments:[],presets:[],
  templates:[{id:5,version:1,name:'仿珐琅合金',craft:'仿珐琅',method:'合金模',print:false,enabled:true,extras:[]}]
 }}}))
 await login(page,'/orders/new');const controls=page.locator('.sheet-field input,.sheet-field textarea');expect(await controls.count()).toBe(17)
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
 for(const [label,,value] of fields){const field=page.locator('.order-form-card').getByLabel(label,{exact:true});await expect(field).toHaveCount(1);await field.fill(value);if(['下单','交期'].includes(label))await field.press('Tab')}
 await expect(page.getByLabel('客户名称（可留空）',{exact:true})).toHaveCount(0);await expect(page.getByLabel('交期补充说明',{exact:true})).toHaveCount(0);await expect(page.getByLabel('首检',{exact:true})).toHaveCount(0);await expect(page.getByLabel('审单',{exact:true})).toHaveCount(0)
 await page.reload();for(const [label,,value] of fields)await expect(page.locator('.order-form-card').getByLabel(label,{exact:true})).toHaveValue(value)
 await expect(page.getByRole('status',{name:'相同订单查询'})).toHaveText('未找到相同图号和客户的订单，可继续创建。')
 await fillIdentity(page);await page.getByLabel('主工艺',{exact:true}).selectOption('仿珐琅');await page.getByLabel('制胚材料',{exact:true}).selectOption('锌合金')
 if(process.env.FORGEFLOW_FIELDS_SCREEN_DIR){await page.setViewportSize({width:1440,height:900});await page.screenshot({path:process.env.FORGEFLOW_FIELDS_SCREEN_DIR+'/desktop.png',fullPage:true});await page.setViewportSize({width:390,height:844});await page.screenshot({path:process.env.FORGEFLOW_FIELDS_SCREEN_DIR+'/mobile.png',fullPage:true})}
 await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page).toHaveURL(/orders\/100\?tab=sheet/);const payload=state.createBodies[0].productionSheet;expect(Object.keys(payload).sort()).toEqual(fields.map(x=>x[1]).sort());for(const [,key,value] of fields)expect(payload[key]).toBe(value);expect(payload).not.toHaveProperty('clientName');expect(payload).not.toHaveProperty('deliveryNote')
})
test('legacy draft extras are backed up before new submission and not silently discarded',async({page})=>{
 await page.addInitScript(()=>sessionStorage.setItem('forgeflow-order-draft:7',JSON.stringify({draftId:'old-draft-id',sheet:{productName:'旧草稿产品',clientCode:'C01',clientName:'保留名称',deliveryNote:'原交期说明'}})))
 const state=await backend(page);await login(page,'/orders/new');await expect(page.getByText('旧草稿含附加资料')).toBeVisible();await page.getByRole('button',{name:'确认创建',exact:true}).click();expect(state.createBodies).toHaveLength(0);const download=page.waitForEvent('download');await page.getByRole('button',{name:'下载旧资料并继续'}).click();const d=await download;const saved=JSON.parse(fs.readFileSync(await d.path(),'utf8'));await fillIdentity(page);expect(saved.extras.draft).toEqual({clientName:'保留名称',deliveryNote:'原交期说明'});await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page).toHaveURL(/orders\/100\?tab=sheet/);expect(state.createBodies[0].productionSheet).not.toHaveProperty('clientName');expect(state.createBodies[0].productionSheet).not.toHaveProperty('deliveryNote');const backup=await page.evaluate(()=>JSON.parse(localStorage.getItem('forgeflow-order-legacy:7:old-draft-id')));expect(backup.extras.draft).toEqual({clientName:'保留名称',deliveryNote:'原交期说明'})
})
test('previous in-flight order is replayed unchanged after backup',async({page})=>{
 const body={createOperationId:'8b620f25-e3aa-47ca-aeb6-2cc54fdc298d',productionSheet:{productName:'旧请求',clientCode:'C01',clientName:'旧名称',deliveryNote:'旧说明'},orderInfo:{}}
 await page.addInitScript(body=>{sessionStorage.setItem('forgeflow-order-draft:7',JSON.stringify({draftId:'old-request',sheet:body.productionSheet}));sessionStorage.setItem('forgeflow-v3-operation:7:create-v1',JSON.stringify({url:'/mes/orders',body}))},body)
 const state=await backend(page);await login(page,'/orders/new');await expect(page.getByText('此前已发出的旧请求包含附加资料，将按原样重试以避免重复建单。')).toBeVisible();const download=page.waitForEvent('download');await page.getByRole('button',{name:'下载旧资料并继续'}).click();await download;await page.getByRole('button',{name:'重试原建单请求'}).click();await expect(page).toHaveURL(/orders\/100\?tab=sheet/);expect(state.createBodies[0]).toEqual(body)
})

test('failed legacy backup blocks submission and keeps old draft',async({page})=>{
 await page.addInitScript(()=>{sessionStorage.setItem('forgeflow-order-draft:7',JSON.stringify({draftId:'blocked-backup',sheet:{productName:'旧草稿',clientName:'保留内容'}}));const original=Storage.prototype.setItem;Storage.prototype.setItem=function(k,v){if(k.startsWith('forgeflow-order-legacy:'))throw new Error('storage denied');return original.call(this,k,v)}})
 const state=await backend(page);await login(page,'/orders/new');await page.getByRole('button',{name:'下载旧资料并继续'}).click();await expect(page.getByText('无法备份旧草稿附加资料，请检查浏览器存储后重试。')).toBeVisible();await page.getByRole('button',{name:'确认创建',exact:true}).click();expect(state.createBodies).toHaveLength(0);const old=await page.evaluate(()=>JSON.parse(sessionStorage.getItem('forgeflow-order-draft:7')));expect(old.sheet.clientName).toBe('保留内容')
})
