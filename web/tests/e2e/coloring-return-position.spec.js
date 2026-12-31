import { expect, test } from '@playwright/test'
import { login } from './fixtures'

// 手机视口：从详情返回列表必须停在原处。
// 以前扫码、手动录入进来的详情不记列表位置，一返回就落到列表顶部，
// 手机上看着像被踢回主列表。
test.use({ viewport: { width: 390, height: 844 } })

const ROWS = 32

function boardRow(index) {
  return {
    kind: 'PRODUCTION',
    key: 'production:' + index,
    id: index,
    serialNo: '4900' + String(index).padStart(2, '0'),
    orderNo: 'WO-COLOR-' + index,
    model: '351218E01',
    currentStep: 'INSPECT',
    todo: '待质检',
    status: 'WAIT_INSPECT',
    quantity: 100,
    artworkCount: 0
  }
}

const detail = {
  id: 1,
  serialNo: '490001',
  orderNo: 'WO-COLOR-1',
  quantity: 100,
  receivedQty: 100,
  status: 'WAIT_INSPECT',
  currentStep: 'INSPECT',
  canOperate: true,
  assignmentSummary: { total: 100, assigned: 100, remain: 0, phase: 'FULL', assignedFull: true },
  stepFlags: { canReceive: false, canAssign: false, canEditAssign: false, canProgress: false, canInspect: false, canReport: false, locked: false },
  assignments: [{ id: 1, worker_name: '甲师傅', quantity: 100, actor_name: 'demo_color', created_at: '2026-12-09 09:00:00' }],
  inspectionProgress: [],
  inspections: [],
  reports: [],
  progress: [],
  stages: []
}

async function boardFixture(page) {
  await page.route('**/prod-api/**', route => {
    const path = new URL(route.request().url()).pathname
    const json = data => route.fulfill({ json: data })
    if (path.endsWith('/captchaImage')) return json({ code: 200, captchaEnabled: false })
    if (path.endsWith('/login')) return json({ code: 200, token: 'fixture-token' })
    if (path.endsWith('/getInfo')) return json({ code: 200, user: { userId: 7, userName: 'demo_color', nickName: '上色员' }, roles: ['coloring_operator'], permissions: ['mes:coloring:work'] })
    if (path.endsWith('/getRouters')) return json({ code: 200, data: [] })
    if (path.endsWith('/task-board')) {
      const rows = Array.from({ length: ROWS }, (_, i) => boardRow(i + 1))
      return json({ code: 200, data: { rows, total: ROWS, pageNum: 1, pageSize: 40 } })
    }
    if (path.endsWith('/scan')) return json({ code: 200, data: { job: { id: 1, serialNo: '490001', quantity: 100 } } })
    if (/\/jobs\/\d+$/.test(path)) return json({ code: 200, data: detail })
    return json({ code: 200, data: {} })
  })
}

const scrollY = page => page.evaluate(() => Math.round(window.scrollY))

test('a narrow coloring row keeps the artwork, serial and inspection shortcut together', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 460 })
  await boardFixture(page)
  await login(page, '/coloring')
  const row = page.locator('.task-card').first()
  await expect(row.locator('.task-state')).toHaveText('待质检')
  await expect(row.locator('.task-model')).toHaveText('351218E01')
  await expect(row.locator('.task-quantity')).toHaveText('100件')
  const shortcut = row.getByRole('button', { name: '490001 质检', exact: true })
  const art = await row.locator('.art-tile').boundingBox()
  const serial = await row.locator('.task-serial').boundingBox()
  const action = await shortcut.boundingBox()
  expect(art).toMatchObject({ width: 60, height: 60 })
  expect(art.x + art.width).toBeLessThan(serial.x)
  expect(serial.x + serial.width).toBeLessThan(action.x)
  expect(action.width).toBeGreaterThanOrEqual(44)
  expect(action.height).toBeGreaterThanOrEqual(44)
  expect(action.x + action.width).toBeLessThanOrEqual(320)
  expect(await row.evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await shortcut.click()
  await expect(page.getByRole('heading', { name: '质检', exact: true })).toBeInViewport()
  await expect.poll(() => page.locator('.detail-content').evaluate(el => el.scrollTop)).toBeGreaterThan(0)
})

test('returning from a card keeps the list where it was', async ({ page }) => {
  await boardFixture(page)
  await login(page, '/coloring')

  const cards = page.locator('.task-card')
  await expect(cards).toHaveCount(ROWS)
  const firstRow = await cards.evaluateAll(nodes => {
    const top = nodes[0].getBoundingClientRect().top
    return nodes.filter(node => node.getBoundingClientRect().top === top).length
  })
  expect(firstRow).toBe(1)
  // 点开较靠后的任务，保证从详情返回时有滚动位置可以验证。
  const card = page.getByRole('button', { name: '490028', exact: true })
  await card.scrollIntoViewIfNeeded()
  const before = await scrollY(page)
  expect(before).toBeGreaterThan(0)

  await card.click()
  await expect(page.locator('dialog.coloring-detail[open]')).toBeVisible()
  await page.getByRole('button', { name: /返回列表/ }).click()

  await expect(page.locator('dialog.coloring-detail[open]')).toHaveCount(0)
  // 两帧之后（位置补正确认）再比对，允许 1px 的取整误差。
  await page.waitForTimeout(150)
  expect(Math.abs((await scrollY(page)) - before)).toBeLessThanOrEqual(1)
  await expect(card).toBeInViewport()
  // 刚返回的卡片描边，位置被内容撑开也能一眼找到。
  await expect(card).toHaveClass(/just-returned/)
})

test('returning from a manually entered order keeps the list where it was', async ({ page }) => {
  await boardFixture(page)
  await login(page, '/coloring')

  await expect(page.locator('.intake-row')).toHaveCount(0)
  await expect(page.locator('.task-card')).toHaveCount(ROWS)
  const boardTop = () => page.locator('.task-board').evaluate(el => el.offsetTop)
  const top = await boardTop()
  await page.getByRole('button', { name: '扫码录入' }).click()
  await page.getByRole('dialog', { name: '扫码方式' }).getByRole('button', { name: '实时扫码' }).click()
  await expect(page.locator('#coloring-scan-panel')).toBeVisible()
  const input = page.locator('.intake-row input')
  await input.fill('WO-COLOR-1')
  await page.evaluate(() => window.scrollTo(0, 320))
  const before = await scrollY(page)
  expect(before).toBeGreaterThan(0)
  await page.evaluate(() => document.querySelector('.intake-row button').click())

  await expect(page.locator('dialog.coloring-detail[open]')).toBeVisible()
  await page.getByRole('button', { name: /返回列表/ }).click()

  await expect(page.locator('dialog.coloring-detail[open]')).toHaveCount(0)
  await expect(page.locator('.intake-row')).toHaveCount(0)
  expect(await boardTop()).toBe(top)
  await page.waitForTimeout(150)
  expect(Math.abs((await scrollY(page)) - before)).toBeLessThanOrEqual(1)
})
