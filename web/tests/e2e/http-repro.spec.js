import { fillIdentity } from './fixtures'
import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'
test('home opens creation and preserves draft and artwork in this browser context', async ({ page }) => {
  const errors=[]
  page.on('pageerror', e => errors.push(e.message))
  const state=await backend(page)
  await page.route('**/prod-api/mes/orders/100/artworks', route => route.fulfill({json:{code:200,data:{artworkId:1}}}))
  await login(page, '/')
  await page.getByRole('link',{name:'创建生产订单'}).click()
  await expect(page).toHaveURL(/\/orders\/new$/)
  await expect(page.getByRole('heading',{name:'创建订单',exact:true})).toBeVisible()
  await page.getByLabel('产品',{exact:true}).fill('HTTP test product')
  await page.getByLabel('插入图稿').setInputFiles({name:'fixture.png',mimeType:'image/png',buffer:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')})
  await expect(page.getByRole('img',{name:'fixture.png'})).toBeVisible()
  await page.reload()
  await expect(page.getByLabel('产品',{exact:true})).toHaveValue('HTTP test product')
  await expect(page.getByRole('img',{name:'fixture.png'})).toBeVisible()
  await fillIdentity(page);await page.getByRole('button',{name:'确认创建',exact:true}).click()
  await expect(page).toHaveURL(/orders\/100\?tab=sheet/)
  expect(state.createBodies).toHaveLength(1)
  expect(JSON.stringify(state.createBodies[0])).toMatch(/[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}/i)
  expect(errors).toEqual([])
})
