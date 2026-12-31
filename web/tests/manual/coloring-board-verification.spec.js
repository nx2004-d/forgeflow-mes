import { expect, test } from '@playwright/test'
import fs from 'fs'
import path from 'path'
import { COLORING_ADMIN, COLORING_OPERATOR, requireAdmin, requireOperator } from './credentials'

const BASE = 'http://127.0.0.1:49082'

async function login(page, userName, password) {
  await page.goto(BASE + '/login')
  await page.getByLabel('账号').fill(userName)
  await page.getByLabel('密码').fill(password)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForTimeout(2500)
}

test('管理员看板显示上色三格照片', async ({ page }) => {
  const errors = []
  page.on('pageerror', e => errors.push('PAGEERROR ' + e.message))
  const missing = requireAdmin()
  test.skip(!!missing, missing)
  await login(page, COLORING_ADMIN.userName, COLORING_ADMIN.password)

  // 打开工单 TEST-SAMPLE-05 的进度页（workorder_id = 5）
  await page.goto(BASE + '/orders/5')
  await page.waitForTimeout(3500)
  console.log('=== 订单页 URL:', page.url())

  // 切到「进度」标签
  const progressTab = page.getByRole('tab', { name: '进度' }).first()
  if (await progressTab.count()) {
    await progressTab.click()
    await page.waitForTimeout(3000)
  }
  console.log('=== 进度标签存在:', await progressTab.count())

  const gallery = page.getByRole('button', { name: /查看全流程/ })
  console.log('=== 查看全流程按钮:', await gallery.count())
  if (await gallery.count()) {
    await gallery.click()
    await page.waitForTimeout(3500)
    const dialog = page.locator('.el-dialog').filter({ hasText: '全流程进度图' })
    console.log('=== 弹窗可见:', await dialog.isVisible())
    const cards = dialog.locator('.stage-photo-grid > li')
    console.log('=== 工序卡片数:', await cards.count())
    const imgs = await cards.locator('.stage-photo-image img').evaluateAll(
      els => els.map(e => ({ w: e.naturalWidth, h: e.naturalHeight })))
    console.log('=== 看板已加载图片数:', imgs.length, JSON.stringify(imgs))
    // 找出上色三格
    for (let i = 0; i < await cards.count(); i++) {
      const card = cards.nth(i)
      const text = (await card.innerText()).replace(/\s+/g, ' ').slice(0, 46)
      if (text.includes('上色')) {
        const has = await card.locator('.stage-photo-image img').count()
        console.log(`  上色相关格 [${i}]: ${text} | 有图:${has}`)
      }
    }
    await page.screenshot({ path: 'test-results/admin-board.png' })
  }
  console.log('=== 报错:', JSON.stringify(errors.slice(0, 5)))
})

test('照片替换与删除', async ({ page }) => {
  const errors = []
  page.on('pageerror', e => errors.push('PAGEERROR ' + e.message))
  const missing = requireOperator()
  test.skip(!!missing, missing)
  await login(page, COLORING_OPERATOR.userName, COLORING_OPERATOR.password)
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2000)
  const row = page.locator('tbody tr', { hasText: 'E2E-PHOTO-01' })
  await row.first().click()
  await page.waitForTimeout(3000)

  const dialog = page.locator('dialog.coloring-detail')
  const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAoAAAAKCAYAAACNMs+9AAAAFUlEQVR42mNk+M9Qz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC',
    'base64')
  const tmp = path.join('test-results', 'replace-test.png')
  fs.writeFileSync(tmp, png)

  // 先上传一张，验证替换与删除
  const uploadInput = dialog.locator('.progress-node input[type=file]').first()
  if (await uploadInput.count()) {
    await uploadInput.setInputFiles(tmp)
    await page.waitForTimeout(4000)
  }
  const before = await dialog.locator('.photo-frame img').count()
  console.log('=== 替换前图片数:', before)
  console.log('=== 替换按钮:', await dialog.getByRole('button', { name: '替换', exact: true }).count())
  console.log('=== 删除按钮:', await dialog.getByRole('button', { name: '删除', exact: true }).count())

  // 替换第一张
  const replaceInput = dialog.locator('.photo-tools input[type=file]').first()
  if (await replaceInput.count()) {
    await replaceInput.setInputFiles(tmp)
    await page.waitForTimeout(4000)
    console.log('=== 替换后图片数:', await dialog.locator('.photo-frame img').count())
    console.log('=== 替换提示:', (await dialog.locator('.feedback[role=status]').allTextContents()).join(' | ').slice(0, 60))
  }

  // 删除一张
  const delBtn = dialog.getByRole('button', { name: '删除', exact: true }).first()
  if (await delBtn.count()) {
    page.once('dialog', d => d.accept())
    await delBtn.click()
    await page.waitForTimeout(4000)
    console.log('=== 删除后图片数:', await dialog.locator('.photo-frame img').count())
    console.log('=== 删除提示:', (await dialog.locator('.feedback[role=status]').allTextContents()).join(' | ').slice(0, 60))
  }
  await page.screenshot({ path: 'test-results/photo-replace-delete.png' })
  console.log('=== 报错:', JSON.stringify(errors.slice(0, 5)))
})
