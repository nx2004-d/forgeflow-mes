import { expect, test } from '@playwright/test'
import { login } from './fixtures'

// 手机上的「返回」必须回到原来的现场：
// 相机/相册会把页面切到后台，回来时浏览器可能整页重载，
// 那时筛选、页码、列表位置、正在看的任务和详情里的位置都不能丢。
test.use({ viewport: { width: 390, height: 844 } })

const PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==',
  'base64'
)

const ROWS = 26

function boardRow(index) {
  return {
    kind: 'PRODUCTION',
    key: 'production:' + index,
    id: index,
    serialNo: '4900' + String(index).padStart(2, '0'),
    orderNo: 'WO-COLOR-' + index,
    status: 'WAIT_INSPECT',
    quantity: 100,
    artworkCount: 0
  }
}

function detailOf(id) {
  return {
    id,
    serialNo: '4900' + String(id).padStart(2, '0'),
    orderNo: 'WO-COLOR-' + id,
    quantity: 100,
    receivedQty: 100,
    status: 'WAIT_INSPECT',
    canOperate: true,
    assignmentSummary: { total: 100, assigned: 100, remain: 0, phase: 'FULL', assignedFull: true },
    stepFlags: { canReceive: false, canAssign: false, canEditAssign: false, canProgress: true, canInspect: false, canReport: false, locked: false },
    assignments: [{ id: 1, worker_name: '甲师傅', quantity: 100, actor_name: 'demo_color', created_at: '2026-12-09 09:00:00' }],
    inspectionProgress: [],
    // 一条带照片的质检记录，用来验证照片放大这一层的返回
    inspections: [{
      inspection_id: 11, assignment_id: 1, worker_name: '甲师傅',
      passed_qty: 98, rejected_qty: 2, rework_qty: 0, reason: '色差',
      actor_name: 'demo_color', created_at: '2026-12-09 10:00:00',
      photos: [{ id: 9, originalName: 'inspect.png', contentUrl: '/photos/9/content' }]
    }],
    reports: [],
    // 节点多几行，详情才够长，能测「详情内部的滚动位置」
    progress: [
      { workshopCode: 'FORGEFLOW-N011', workshopName: '上色过程', available: true, completed: false, uploadable: true, photos: [] },
      { workshopCode: 'FORGEFLOW-N013', workshopName: '上色打样过程', available: true, completed: false, uploadable: true, photos: [] },
      { workshopCode: 'FORGEFLOW-N014', workshopName: '上色打样样品', available: true, completed: false, uploadable: false, photos: [] }
    ],
    stages: []
  }
}

async function mobileFixture(page) {
  const seen = { boardStatus: [] }
  await page.route('**/prod-api/**', route => {
    const url = new URL(route.request().url())
    const path = url.pathname
    const json = data => route.fulfill({ json: data })
    if (path.endsWith('/captchaImage')) return json({ code: 200, captchaEnabled: false })
    if (path.endsWith('/login')) return json({ code: 200, token: 'fixture-token' })
    if (path.endsWith('/getInfo')) return json({ code: 200, user: { userId: 7, userName: 'demo_color', nickName: '上色员' }, roles: ['coloring_operator'], permissions: ['mes:coloring:work'] })
    if (path.endsWith('/getRouters')) return json({ code: 200, data: [] })
    if (path.endsWith('/task-board')) {
      seen.boardStatus.push(url.searchParams.get('status'))
      const pageNum = Number(url.searchParams.get('pageNum'))
      const pageSize = Number(url.searchParams.get('pageSize'))
      const rows = Array.from({ length: ROWS }, (_, i) => boardRow(i + 1))
        .slice((pageNum - 1) * pageSize, pageNum * pageSize)
      return json({ code: 200, data: { rows, total: ROWS, pageNum, pageSize } })
    }
    if (/\/jobs\/\d+$/.test(path)) return json({ code: 200, data: detailOf(Number(path.split('/').pop())) })
    if (/\/photos\/\d+\/content$/.test(path)) return route.fulfill({ status: 200, headers: { 'content-type': 'image/png' }, body: PNG })
    return json({ code: 200, data: {} })
  })
  return seen
}

const detailIsOpen = page => page.evaluate(() => !!document.querySelector('dialog.coloring-detail[open]'))

async function openTaskFromList(page, serial) {
  const card = page.getByRole('button', { name: serial, exact: true })
  await card.scrollIntoViewIfNeeded()
  const top = await page.evaluate(() => Math.round(window.scrollY))
  await card.click()
  await expect(page.locator('dialog.coloring-detail[open]')).toBeVisible()
  return { card, top }
}

test('a reload while reading a task restores the filter, the list and the detail', async ({ page }) => {
  const seen = await mobileFixture(page)
  await login(page, '/coloring')

  // 切到「待质检」细分，再打开中间那张卡
  await page.getByRole('button', { name: '未完成', exact: true }).click()
  await page.getByRole('menuitemradio', { name: '待质检' }).click()
  await expect(page.locator('.list-title span')).toContainText('待质检')

  const pager = page.getByRole('navigation', { name: '快捷翻页' })
  await pager.getByRole('button', { name: '下一页' }).click()
  await expect(pager).toContainText('2 / 3')
  const { top } = await openTaskFromList(page, '490024')
  await expect(page.locator('#coloring-batch-title')).toHaveText('490024')

  // 在详情里往下滚，模拟看到「质检」那一段
  await page.evaluate(() => { document.querySelector('.detail-content').scrollTop = 240 })
  await page.waitForTimeout(400)
  const detailTop = await page.evaluate(() => Math.round(document.querySelector('.detail-content').scrollTop))
  expect(detailTop).toBeGreaterThan(0)

  // 相机把页面切后台，浏览器整页重载
  await page.reload()
  await page.waitForLoadState('load')
  await page.waitForTimeout(900)

  // 筛选、页码、列表位置、正在看的任务、详情里的位置都接回来
  expect(seen.boardStatus.at(-1)).toBe('待质检')
  expect(await page.evaluate(() => Math.round(window.scrollY))).toBe(top)
  expect(await detailIsOpen(page)).toBe(true)
  await expect(page.locator('.quick-pagination')).toContainText('2 / 3')
  await expect(page.locator('#coloring-batch-title')).toHaveText('490024')
  expect(await page.evaluate(() => Math.round(document.querySelector('.detail-content').scrollTop))).toBe(detailTop)
})

test('a photo opened from the detail takes the back key, not the task', async ({ page }) => {
  await mobileFixture(page)
  await login(page, '/coloring')
  await openTaskFromList(page, '490001')

  await page.locator('.photo-frame').first().click()
  const viewer = page.locator('dialog.photo-viewer')
  await expect(viewer).toBeVisible()
  // 以前这个弹层从来没有 showModal()，实际是 display:none，点了等于没反应。
  expect(await viewer.evaluate(el => el.hasAttribute('open'))).toBe(true)

  await page.keyboard.press('Escape')
  await expect(viewer).toHaveCount(0)
  // 关掉的只是照片，任务详情还在原来的地方。
  expect(await detailIsOpen(page)).toBe(true)
})

test('cancelling the camera does not close the task detail', async ({ page }) => {
  await mobileFixture(page)
  await login(page, '/coloring')
  await openTaskFromList(page, '490001')

  // 点「拍照」调起选择器，随后选择器被取消
  const camera = page.locator('.upload-option.capture').first()
  await expect(camera).toBeVisible()
  const [chooser] = await Promise.all([
    page.waitForEvent('filechooser', {timeout:10000}),
    camera.click()
  ])
  expect(await chooser.element().getAttribute('capture')).toBe('environment')
  await chooser.setFiles([])
  expect(await chooser.element().evaluate(input=>input.files.length)).toBe(0)
  expect(await detailIsOpen(page)).toBe(true)

  // 个别安卓浏览器会把这次取消当成一次返回投递给页面
  await page.locator('dialog.coloring-detail').evaluate(el => el.dispatchEvent(new Event('cancel', { cancelable: true })))
  expect(await detailIsOpen(page)).toBe(true)

  // 缓冲期过后，返回键照常回列表
  await page.waitForTimeout(2400)
  await page.locator('dialog.coloring-detail').evaluate(el => el.dispatchEvent(new Event('cancel', { cancelable: true })))
  expect(await detailIsOpen(page)).toBe(false)
})
