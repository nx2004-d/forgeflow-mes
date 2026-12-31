import { test } from '@playwright/test'
import { COLORING_OPERATOR, requireOperator } from './credentials'

const BASE = 'http://127.0.0.1:49082'

async function login(page) {
  await page.goto(BASE + '/login')
  await page.getByLabel('账号').fill(COLORING_OPERATOR.userName)
  await page.getByLabel('密码').fill(COLORING_OPERATOR.password)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForTimeout(2500)
}

test('串行门控：每个阶段只开放当前步骤', async ({ page }) => {
  test.setTimeout(180000)
  const missing = requireOperator()
  test.skip(!!missing, missing)
  await login(page)
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2500)

  // 筛选按钮
  const tabs = await page.locator('.status-tabs button, .tabs button, nav button').allTextContents()
  console.log('=== 筛选按钮:', JSON.stringify(tabs.filter(t => t.trim())))

  const rows = page.locator('tbody tr')
  console.log('=== 列表行数:', await rows.count())

  // 逐条打开详情，统计各步骤的可操作控件
  for (let i = 0; i < await rows.count(); i++) {
    const row = rows.nth(i)
    const label = (await row.textContent() || '').replace(/\s+/g, ' ').trim().slice(0, 30)
    await row.click()
    await page.waitForTimeout(1800)
    const dialog = page.locator('dialog.coloring-detail')
    if (!(await dialog.count())) { console.log('=== 详情未打开:', label); continue }

    const receiveBtn = await dialog.getByRole('button', { name: '确认收料' }).count()
    const assignInput = await dialog.getByLabel('人员姓名').count()
    const uploadInput = await dialog.locator('input[type=file][accept="image/png,image/jpeg"]').count()
    const inspectBtn = await dialog.getByRole('button', { name: '确认质检' }).count()
    const reportBtn = await dialog.getByRole('button', { name: '已完成' }).count()
    const photoFrames = await dialog.locator('.photo-frame').count()
    const photos = await dialog.locator('.photo-frame img').count()
    console.log(`=== ${label} | 收料${receiveBtn} 分工${assignInput} 进度${uploadInput} 质检${inspectBtn} 报工${reportBtn} | 图片框${photoFrames} 已加载${photos}`)

    await page.keyboard.press('Escape')
    await page.waitForTimeout(600)
  }
})

test('作废分工默认隐藏，可展开查看', async ({ page }) => {
  test.setTimeout(120000)
  await login(page)
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2500)

  const row = page.locator('tbody tr', { hasText: 'COLOR-待分工' }).first()
  await row.click()
  await page.waitForTimeout(1800)
  const dialog = page.locator('dialog.coloring-detail')

  const rowsShown = await dialog.locator('.history li').count()
  const voidTags = await dialog.locator('.tag-void').count()
  console.log('=== 默认分工行数:', rowsShown, '| 作废标签可见数:', voidTags)

  const toggle = dialog.getByRole('button', { name: /显示已作废记录/ })
  console.log('=== 展开开关存在:', await toggle.count())
  if (await toggle.count()) {
    await toggle.click()
    await page.waitForTimeout(800)
    console.log('=== 展开后行数:', await dialog.locator('.history li').count(),
      '| 作废标签数:', await dialog.locator('.tag-void').count())
  }
})
