import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('business and finance saves report no changes and successful updates',async({page})=>{
 const state=await backend(page);let finance={financeVersion:1,unitPrice:'5'},writes=0
 await page.route('**/prod-api/mes/orders/100/finance',route=>{
  if(route.request().method()==='PATCH'){writes++;finance={...finance,...route.request().postDataJSON().fields,financeVersion:finance.financeVersion+1};return route.fulfill({json:{code:200,data:{financeVersion:finance.financeVersion}}})}
  return route.fulfill({json:{code:200,data:finance}})
 })
 await login(page,'/orders/100?tab=info')
 const business=page.getByRole('button',{name:'保存业务资料'}), save=page.getByRole('button',{name:'保存财务资料'})
 await business.click();await expect(page.getByText('没有需要保存的修改',{exact:true})).toBeVisible()
 expect(state.requests.filter(r=>r.method==='PATCH'&&r.path==='/mes/orders/100')).toHaveLength(0)
 await page.getByLabel('PO#',{exact:true}).fill('PO-NEW');await business.click();await expect(page.getByText('业务资料已保存',{exact:true})).toBeVisible()
 await save.click();await expect(page.getByRole('status').filter({hasText:'没有需要保存的修改'})).toBeVisible();expect(writes).toBe(0)
 await page.getByLabel('单价',{exact:true}).fill('6');await save.click();await expect(page.getByText('财务资料已保存',{exact:true})).toBeVisible();expect(writes).toBe(1)
 await page.getByLabel('单价',{exact:true}).fill('7');await expect(page.getByText('财务资料已保存',{exact:true})).toHaveCount(0)
})
test('finance save success and subsequent read failure are distinguished',async({page})=>{
 await backend(page);let saved=false
 await page.route('**/prod-api/mes/orders/100/finance',route=>{
  if(route.request().method()==='PATCH'){saved=true;return route.fulfill({json:{code:200,data:{financeVersion:2}}})}
  if(saved)return route.fulfill({json:{code:500,msg:'读取失败'}})
  return route.fulfill({json:{code:200,data:{financeVersion:1,unitPrice:'5'}}})
 })
 await login(page,'/orders/100?tab=info');await page.getByLabel('单价',{exact:true}).fill('6');await page.getByRole('button',{name:'保存财务资料'}).click()
 await expect(page.getByText('财务资料已保存，但最新数据读取失败。')).toBeVisible()
})

