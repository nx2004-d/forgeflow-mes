import { expect, test } from '@playwright/test'
import { shipmentData } from './shipping-photos'
import { backend, login } from './fixtures.js'

async function shipping(page, { missing = false, broken = false, blocked = false, multiple = false } = {}) {
  await backend(page)
  const contentUrl = '/mes/shipping/orders/80/artworks/9'
  const order = {
    workorderId:80, serialNo:'480015', attemptNo:1, quantity:120,
    designNo:'TEST-80', paymentStatus:'UNKNOWN', paymentReminded:true,
    canShip:!blocked, version:8, qualifiedQuantity:120, boxedQuantity:120, stageStatus:blocked ? 'BLOCKED' : 'WAIT_RECEIVE',
    artworks:missing ? [] : [{ artworkId:9, contentUrl }]
  }
  if (multiple) order.artworks.push({ artworkId:10, contentUrl:'/mes/shipping/orders/80/artworks/10' })
  await page.route('**/prod-api/mes/shipping/orders?**', route => route.fulfill({ json:{ code:200, data:[order] } }))
  await page.route('**/prod-api/mes/stage-handoffs/orders/80', route => route.fulfill({ json:{ code:200, data:{ enabled:false } } }))
  await page.route('**/prod-api/mes/shipping/orders/80/artworks/**', route => route.fulfill({
    contentType:'image/png',
    body:broken ? 'broken' : Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
  }))
  await login(page, '/shipping')
  const submit = page.getByRole('button', { name:'登记发货', exact:true })
  const reason = page.locator('.shipping .submit .action-reason')
  await expect(submit).toBeDisabled()
  return { submit, reason }
}

for (const width of [320, 390, 1280]) {
  test('出货未核对图稿时直接说明下一步，资料齐全后可发货 ' + width, async ({ page }) => {
    await page.setViewportSize({ width, height:850 })
    const { submit, reason } = await shipping(page)
    await expect(reason).toContainText('快递公司')
    await expect(page.getByLabel('实发件数')).toHaveValue('120')
    await page.getByLabel('快递公司').selectOption('FEDEX')
    await shipmentData(page,80,120)
    await expect(reason).toBeVisible()
    await expect(reason).toContainText('确认使用这张图稿')
    await expect(reason).not.toContainText(/快递公司|数量|货款|运单号/)
    await expect(reason).toHaveCSS('color', 'rgb(180, 35, 24)')
    await expect(reason).toHaveCSS('font-size', '12px')
    await expect(submit).toHaveAccessibleDescription(/确认使用这张图稿/)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    await page.getByRole('button', { name:width === 1280 ? '查看图稿 1' : '去核对图稿' }).click()
    await page.getByRole('button', { name:'确认使用这张图稿' }).click()
    await expect(page.getByRole('button', { name:'去核对图稿' })).toHaveCount(0)
    await expect(submit).toBeEnabled()
    await expect(reason).toHaveCount(0)
    for (const count of [119,120.5,121]) {
      await page.getByLabel('实发件数').fill(String(count))
      await expect(submit).toBeDisabled()
      await expect(reason).toContainText('实发须为 120 件')
    }
    await page.getByLabel('实发件数').fill('120')
    await expect(submit).toBeEnabled()
    await expect(reason).toHaveCount(0)
    await submit.click()
    await expect(page.getByRole('dialog', { name:'核对发货资料' })).toBeVisible()
  })
}

test('订单缺图时说明由谁补图', async ({ page }) => {
  const { reason } = await shipping(page, { missing:true })
  await expect(reason).toContainText('管理员')
  await expect(reason).not.toContainText('确认使用这张图稿')
})

test('包装未完时明确请包装负责人处理，不把尚未开放的图稿当成缺图', async ({ page }) => {
  const { reason } = await shipping(page, { blocked:true, missing:true })
  await expect(reason).toContainText('包装负责人')
  await expect(page.locator('.shipping')).not.toContainText('补图')
})

test('多张图稿只定位选择区，明确确认后才允许提交', async ({ page }) => {
  const { submit } = await shipping(page, { multiple:true })
  await page.getByLabel('快递公司').selectOption('UPS')
  await shipmentData(page,80,120)
  await page.getByRole('button', { name:'去核对图稿' }).click()
  await expect(page.getByRole('button', { name:'查看图稿 1' })).toBeFocused()
  await page.getByRole('button', { name:'查看图稿 2' }).click()
  await page.getByRole('button', { name:'关闭', exact:true }).click()
  await expect(submit).toBeDisabled()
  await page.getByRole('button', { name:'查看图稿 2' }).click()
  await page.getByRole('button', { name:'确认使用这张图稿' }).click()
  await expect(submit).toBeEnabled()
})

test('未知发货结果冻结登记，刷新后只能以原操作号重试', async ({ page }) => {
  const { submit, reason } = await shipping(page)
  const requests = []
  await page.route('**/prod-api/mes/shipping/orders/80/ship', route => {
    requests.push(route.request().postDataJSON())
    return requests.length === 1 ? route.abort('connectionreset') : route.fulfill({ json:{ code:200,data:{workorderId:80,shipment:requests[0]} } })
  })
  await page.getByLabel('快递公司').selectOption('FEDEX')
  await shipmentData(page,80,120)
  await page.getByRole('button', { name:'去核对图稿' }).click()
  await page.getByRole('button', { name:'确认使用这张图稿' }).click()
  await submit.click()
  await page.getByRole('button', { name:'确认发货', exact:true }).click()
  await expect(reason).toContainText('重试本次发货')
  await page.reload()
  await expect(page.getByLabel('快递公司')).toBeDisabled()
  await expect(reason).toContainText('结果待确认')
  await page.getByRole('button', { name:'重试本次发货' }).click()
  await expect(page.getByText('流水号 480015 已发货 120 件，待客户确认。', { exact:true })).toBeVisible()
  expect(requests).toHaveLength(2)
  expect(requests[0]).toMatchObject({ carrier:'FEDEX', trackingNo:'TEST-123', shippedQuantity:120, expectedVersion:8, photoId:61, artworkId:9, operationId:expect.any(String) })
  expect(requests[1]).toEqual(requests[0])
})

test('图稿列表更新为空时不再保留等待中的灰色预览按钮', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/orders?*', route => route.fulfill({
    json:{ code:200, data:{ rows:[{ workorderId:100, serialNo:'100001', artworkCount:1 }], total:1 } }
  }))
  await page.route('**/prod-api/mes/orders/100/artworks', route => route.fulfill({ json:{ code:200, data:[] } }))
  await login(page, '/orders')
  await expect(page.getByText('无图稿', { exact:true })).toBeVisible()
  await expect(page.getByRole('button', { name:/预览图稿/ })).toHaveCount(0)
  await expect(page.locator('.page-boundary')).toContainText('只有一页')
})

test('原图损坏时提示重试并保持禁用', async ({ page }) => {
  await shipping(page, { broken:true })
  await page.getByRole('button', { name:'查看图稿 1' }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('button', { name:'确认使用这张图稿' })).toBeDisabled()
  await expect(dialog.getByRole('button',{name:'重新加载'})).toBeVisible()
  await expect(dialog.getByRole('button',{name:'确认使用这张图稿'})).toBeDisabled()
})
