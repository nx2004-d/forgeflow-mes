import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

test('/departments keeps search and edit accessible on narrow screens and desktop', async ({ page }) => {
  await page.setViewportSize({ width:320, height:640 })
  const state = await backend(page)
  // Production steps load from page one before the form filters the full list locally.
  const firstPage = page.waitForRequest(req =>
    req.method() === 'GET' && new URL(req.url()).pathname === '/prod-api/mes/md/workshop/list')
  await login(page, '/departments')
  expect(new URL((await firstPage).url()).searchParams.get('pageNum')).toBe('1')

  const main = page.getByRole('main')
  const group = main.getByRole('combobox', { name:'生产环节筛选' })
  const row = main.getByRole('article')
  const box = main.getByRole('textbox', { name:'搜索工序', exact:true })
  await expect(group).toBeVisible()
  await expect(row.locator('strong')).toHaveText('制模')
  await box.fill('无此工序')
  await box.press('Enter')
  await expect(main.getByText('暂无匹配工序', { exact:true })).toBeVisible()
  await expect(row).toHaveCount(0)
  await box.fill('制模')
  await box.press('Enter')
  await expect(row.locator('strong')).toHaveText('制模')

  const action = row.getByRole('button', { name:'编辑工序', exact:true })
  await expect(action).toBeVisible()
  await expect(action).toBeInViewport()
  const bounds = await action.boundingBox()
  expect(bounds.x).toBeGreaterThan(160)
  expect(bounds.x + bounds.width).toBeLessThanOrEqual(320)
  const dialog = page.getByRole('dialog')
  const cancel = dialog.getByRole('button', { name:'取消', exact:true })
  await action.click()
  await expect(dialog).toBeVisible()
  await expect(dialog.getByLabel('工序名称', { exact:true })).toHaveValue('制模')
  await expect(cancel).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await cancel.click()
  await expect(dialog).toBeHidden()

  await page.setViewportSize({ width:1366, height:768 })
  await expect(group).toHaveCount(0)
  await expect(main.locator('aside[aria-label="生产环节"]')).toBeVisible()
  await expect(box).toHaveValue('制模')
  await expect(action).toBeVisible()
  await action.click()
  await expect(dialog.getByLabel('工序名称', { exact:true })).toHaveValue('制模')
  await expect(cancel).toBeInViewport()
  await cancel.click()
  await expect(dialog).toBeHidden()
  expect(state.requests.some(req => req.path === '/mes/md/workshop' && req.method === 'PUT')).toBe(false)
})

for (const [route, title, button, key, term] of [
  ['/users', '员工', '分配 / 编辑', 'userName', 'worker'],
  ['/roles', '生产员工', '编辑权限', 'roleName', '生产员工']
]) {
  test(route + ' keeps search and edit accessible on narrow screens and desktop', async ({ page }) => {
    await page.setViewportSize({ width:320, height:640 })
    await backend(page)
    await login(page, route)
    const row = page.locator('.directory-row')
    await expect(row.locator('strong')).toHaveText(title)
    const box = page.locator('.directory form input')
    const query = page.waitForRequest(req => new URL(req.url()).searchParams.get(key) === term)
    await box.fill(term)
    await box.press('Enter')
    expect(new URL((await query).url()).searchParams.get('pageNum')).toBe('1')
    const action = row.getByRole('button', { name:button, exact:true })
    expect((await action.boundingBox()).x).toBeGreaterThan(160)
    await action.click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toBeVisible()
    await expect(dialog.getByRole('button', { name:'返回' })).toBeInViewport()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await dialog.getByRole('button', { name:'返回' }).click()
    await page.setViewportSize({ width:1366, height:768 })
    await expect(row).toHaveCount(0)
    await expect(page.locator('.directory .el-table').getByRole('button', { name:button, exact:true })).toBeVisible()
    await expect(box).toHaveValue(term)
  })
}

test('protected accounts and roles never offer edit buttons on mobile', async ({ page }) => {
  await page.setViewportSize({ width:390, height:800 })
  await backend(page)
  for (const name of ['user','role']) {
    await page.route('**/prod-api/system/' + name + '/list*', r => r.fulfill({json:{
      code:200, rows:[{ roleId:1, userId:1, roleName:'内置角色', nickName:'内置用户', status:'0' }], total:1
    }}))
  }
  await login(page, '/users')
  for (const route of ['/users','/roles']) {
    await page.goto(route)
    await expect(page.locator('.directory-row')).toContainText('内置')
    await expect(page.locator('.directory-row button')).toHaveCount(0)
  }
})
