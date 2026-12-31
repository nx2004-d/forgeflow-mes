import { expect, test } from '@playwright/test'
import { COLORING_ADMIN, COLORING_OPERATOR, requireAdmin, requireOperator } from './credentials'

const BASE = 'http://127.0.0.1:49082'

async function login(page, userName, password) {
  await page.goto(BASE + '/login')
  await page.getByLabel('账号').fill(userName)
  await page.getByLabel('密码').fill(password)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForTimeout(2000)
}

test('上色管理员实测', async ({ page }) => {
  const errors = []
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })
  page.on('pageerror', e => errors.push('PAGEERROR ' + e.message))

  const missing = requireOperator()
  test.skip(!!missing, missing)
  await login(page, COLORING_OPERATOR.userName, COLORING_OPERATOR.password)
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2000)

  console.log('=== URL:', page.url())
  console.log('=== H1:', await page.locator('h1').first().textContent().catch(() => 'none'))

  // 需求4：搜索栏 + 扫码按钮 + 七按钮筛选
  const tabs = await page.locator('.status-tab').allTextContents()
  console.log('=== 筛选按钮:', JSON.stringify(tabs))
  console.log('=== 搜索框存在:', await page.locator('.search-wrap input').count())
  console.log('=== 扫码按钮存在:', await page.locator('.scan-button').count())

  // 打开一条任务详情
  const rows = page.locator('tbody tr')
  console.log('=== 列表行数:', await rows.count())
  await rows.first().click()
  await page.waitForTimeout(2500)

  const dialog = page.locator('dialog.coloring-detail')
  console.log('=== 详情打开:', await dialog.isVisible())
  const headings = await page.locator('dialog.coloring-detail .step h3').allTextContents()
  console.log('=== 详情步骤:', JSON.stringify(headings))

  // 需求1：图片框
  console.log('=== 图片框数量:', await page.locator('dialog.coloring-detail .photo-frame').count())
  console.log('=== 图片数量:', await page.locator('dialog.coloring-detail .photo-frame img').count())
  const imgs = await page.locator('dialog.coloring-detail .photo-frame img').evaluateAll(
    els => els.map(e => ({ w: e.naturalWidth, h: e.naturalHeight, src: (e.src || '').slice(0, 60) })))
  console.log('=== 图片实际加载:', JSON.stringify(imgs))

  // 进度节点
  const nodes = await page.locator('dialog.coloring-detail .progress-node h4').allTextContents()
  console.log('=== 进度节点:', JSON.stringify(nodes))

  // 需求3：分工修改/作废按钮
  console.log('=== 分工条数:', await page.locator('dialog.coloring-detail .history li').count())
  console.log('=== 修改按钮:', await page.getByRole('button', { name: '修改', exact: true }).count())
  console.log('=== 作废按钮:', await page.getByRole('button', { name: '作废', exact: true }).count())

  // 需求5：报工区
  const reportBtn = page.getByRole('button', { name: '已完成', exact: true })
  console.log('=== 报工「已完成」按钮:', await reportBtn.count())

  // 截图
  await page.screenshot({ path: 'test-results/coloring-detail.png', fullPage: false })
  console.log('=== console errors:', JSON.stringify(errors.slice(0, 8)))
})

test('系统管理员可以扫码录入', async ({ page }) => {
  const errors = []
  page.on('pageerror', e => errors.push('PAGEERROR ' + e.message))
  const missing = requireAdmin()
  test.skip(!!missing, missing)
  await login(page, COLORING_ADMIN.userName, COLORING_ADMIN.password)
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2000)
  console.log('=== admin H1:', await page.locator('h1').first().textContent().catch(() => 'none'))
  await expect(page.getByRole('button', { name: '扫码录入' })).toBeVisible()
  console.log('=== admin 筛选按钮:', JSON.stringify(await page.locator('.status-tab').allTextContents()))
  const rows = page.locator('tbody tr')
  if (await rows.count()) {
    await rows.first().click()
    await page.waitForTimeout(2500)
    console.log('=== admin 图片框:', await page.locator('dialog.coloring-detail .photo-frame').count())
    console.log('=== admin 图片数:', await page.locator('dialog.coloring-detail .photo-frame img').count())
    console.log('=== admin 修改按钮:', await page.getByRole('button', { name: '修改', exact: true }).count())
    console.log('=== admin 上传输入:', await page.locator('dialog.coloring-detail input[type=file]').count())
    await page.screenshot({ path: 'test-results/coloring-admin.png' })
  }
  console.log('=== admin errors:', JSON.stringify(errors.slice(0, 5)))
})
