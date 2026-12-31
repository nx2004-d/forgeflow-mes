import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('no-change notices are consistent, dismissible and send no save request',async({page})=>{
 const state=await backend(page);await login(page,'/orders/100')
 const check=async(name)=>{
  await page.getByRole('button',{name,exact:true}).click()
  const notice=page.locator('.save-notice').filter({hasText:'没有需要保存的修改'})
  await expect(notice).toBeVisible();await expect(notice.getByRole('button',{name:'关闭提示'})).toBeVisible()
  await notice.getByRole('button',{name:'关闭提示'}).click();await expect(notice).toHaveCount(0)
  await page.setViewportSize({width:390,height:840})
  await page.getByRole('button',{name,exact:true}).click();await expect(notice).toBeVisible()
  expect(await notice.evaluate(e=>{const r=e.getBoundingClientRect();return r.left>=0&&r.right<=innerWidth})).toBe(true)
  await notice.getByRole('button',{name:'关闭提示'}).click()
  await page.setViewportSize({width:1280,height:720})
 }
 await check('保存生产单');await page.getByRole('tab',{name:'订单资料'}).click();await check('保存业务资料');await check('保存财务资料')
 expect(state.requests.filter(r=>r.method==='PATCH')).toHaveLength(0)
})
