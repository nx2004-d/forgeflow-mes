import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('production save reports no changes and successful save',async({page})=>{
 const state=await backend(page);await login(page,'/orders/100')
 const button=page.getByRole('button',{name:'保存生产单',exact:true})
 await button.click();await expect(page.getByText('没有需要保存的修改',{exact:true})).toBeVisible();expect(state.requests.filter(r=>r.method==='PATCH'&&r.path==='/mes/orders/100')).toHaveLength(0)
 await page.getByLabel('产品',{exact:true}).fill('测试新产品');await button.click();await expect(page.getByText('生产单已保存',{exact:true})).toBeVisible();expect(state.dataVersion).toBe(1)
 await page.getByLabel('产品',{exact:true}).fill('再次修改');await expect(page.getByText('生产单已保存',{exact:true})).toHaveCount(0)
})
test('saved production sheet reports a later read failure separately',async({page})=>{
 await backend(page);let saved=false
 await page.route('**/prod-api/mes/orders/100',route=>{
  if(route.request().method()==='PATCH'){saved=true;return route.fulfill({json:{code:200,data:{dataVersion:1}}})}
  if(saved)return route.fulfill({json:{code:500,msg:'读取失败'}})
  return route.fallback()
 })
 await login(page,'/orders/100');await page.getByLabel('产品',{exact:true}).fill('测试新产品');await page.getByRole('button',{name:'保存生产单',exact:true}).click()
 await expect(page.getByText('生产单已保存，但最新数据读取失败。')).toBeVisible()
})
