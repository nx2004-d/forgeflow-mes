import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('order information uses compact finance rows and wider business notes',async({page})=>{
 await backend(page);await page.setViewportSize({width:1600,height:900});await login(page,'/orders/100?tab=info')
 const panel=page.locator('.order-info-layout')
 const finance=panel.locator('form').last()
 await expect(finance.locator('.el-form-item')).toHaveCount(8)
 const rowCount=()=>finance.locator('.el-form-item').evaluateAll(items=>new Set(items.map(i=>i.getBoundingClientRect().top)).size)
 expect(await rowCount()).toBe(2)
 const size=async label=>(await panel.getByLabel(label,{exact:true}).boundingBox()).width
 expect(await size('备注')).toBeGreaterThan(await size('PO#')*1.45)
 await page.setViewportSize({width:390,height:840})
 expect(await panel.evaluate(el=>el.scrollWidth-el.clientWidth)).toBe(0)
})
test('long business text scrolls without moving the fields or the buttons',async({page})=>{
 await backend(page)
 await page.route('**/prod-api/mes/orders/100',r=>r.fulfill({json:{code:200,data:{workorderId:100,productionSheet:{},orderInfo:{},historicalProgress:{},artworks:[],permissions:['mes:pro:workorder:edit']}}}))
 await login(page,'/orders/100?tab=info')
 const field=page.getByRole('textbox',{name:'备注',exact:true}),button=page.getByRole('button',{name:'保存业务资料',exact:true})
 for(const width of [1600,768,390]){
  await page.setViewportSize({width,height:900});await field.fill('')
  const before=await Promise.all([field.boundingBox(),button.boundingBox()]);expect(before[0].height).toBe(108)
  await field.fill('长文字换行验证\n'.repeat(30));expect(await field.evaluate(el=>el.scrollHeight>el.clientHeight)).toBe(true)
  expect(await Promise.all([field.boundingBox(),button.boundingBox()])).toEqual(before)
 }
})
