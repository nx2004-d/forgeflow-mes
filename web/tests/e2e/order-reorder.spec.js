import { fillIdentity } from './fixtures'
import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const completedRow = { workorderId: 100, serialNo: '100001', orderNo: 'WO-1', displayStatus: 'CLOSED', flowStatus: 'CLOSED', status: 'FINISHED', productName: '已完成产品', businessOrderType: '新订' }
const activeRow = { workorderId: 101, serialNo: '100002', orderNo: 'WO-2', displayStatus: 'ACTIVE', flowStatus: 'ACTIVE', status: 'ACTIVE', productName: '生产中产品', businessOrderType: '新订' }
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')

test('completed filter offers reorder only on completed rows and opens the create page', async ({ page }) => {
  await backend(page)
  const queries = []
  await page.route('**/prod-api/mes/orders?*', route => {
    queries.push(new URL(route.request().url()).searchParams.get('displayStatus'))
    return route.fulfill({ json: { code: 200, data: { rows: [completedRow, activeRow], total: 2 } } })
  })
  await page.route('**/prod-api/mes/orders/100/reorder-draft', route => route.fulfill({ json: { code: 200, data: { source: { workorderId: 100, serialNo: '100001', orderNo: 'WO-1' }, sheet: {}, routeSpec: null, artworks: [] } } }))
  await login(page, '/orders')
  await page.getByRole('columnheader').filter({ has: page.getByRole('combobox', { name: '状态筛选' }) }).locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: '已完成', exact: true }).click()
  await expect.poll(() => queries.at(-1)).toBe('COMPLETED')
  await expect(page.getByRole('button', { name: '续订', exact: true })).toHaveCount(1)
  await page.getByRole('button', { name: '续订', exact: true }).click()
  await expect(page).toHaveURL(/\/orders\/new\?from=100$/)
})

test('reorder prefills base info and route, keeps quantity and due date blank, and copies artwork only when chosen', async ({ page }) => {
  const state = await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: {
    canCreate: true, departments: [{ workshopId: 211, name: '制模' }], presets: [],
    templates: [{ id: 1, version: 1, name: '烤漆-压模-不印刷', craft: '烤漆', method: '压模', print: false, enabled: true, extras: [] }]
  } } }))
  await page.route('**/prod-api/mes/orders/100/reorder-draft', route => route.fulfill({ json: { code: 200, data: {
    source: { workorderId: 100, serialNo: '100001', orderNo: 'WO-1', designNo: 'D-1', productName: '产品A' },
    sheet: { designNo: 'D-1', clientCode: 'C-1', productName: '产品A', businessOrderType: '新订', processRequirements: '烤漆', materialDescription: '铜', platingRequirements: '金', productionInstructions: '按原样', quantity: '999', requestDate: '2026-01-01', orderDate: '2026-01-02' },
    routeSpec: { craft: '烤漆', material: '铜', print: false, reuse: false, manual: true, extras: [] },
    artworks: [{ artworkId: 1, originalName: 'art.png', mimeType: 'image/png', caption: '' }], canCopyArtworks: true
  } } }))
  await page.route('**/prod-api/mes/orders/100/artworks/1/content**', route => route.fulfill({ body: png, contentType: 'image/png' }))
  await page.route('**/prod-api/mes/orders/100/artworks', route => route.request().method() === 'POST' ? route.fulfill({ json: { code: 200, data: { artworkId: 1 } } }) : route.fallback())
  await login(page, '/orders/new?from=100')
  await expect(page.locator('.reorder-card')).toContainText('100001')
  await expect(page.getByText('未找到相同图号和客户的订单，可继续创建。')).toBeVisible()
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('产品A')
  await expect(page.getByLabel('图号', { exact: true })).toHaveValue('D-1')
  await expect(page.getByLabel('客户', { exact: true })).toHaveValue('C-1')
  await expect(page.getByLabel('类型', { exact: true })).toHaveValue('续订')
  const extras = page.getByRole('button', { name: /展开生产单补充项/ })
  await expect(extras).toContainText('已填 4 项 · 工艺、电镀、材料、说明')
  await extras.click()
  await expect(page.getByLabel('电镀要求', { exact: true })).toHaveValue('金')
  await expect(page.getByLabel('说明', { exact: true })).toHaveValue('按原样')
  await page.getByRole('button', { name: /收起生产单补充项/ }).click()
  await expect(page.getByLabel('数量', { exact: true })).toHaveValue('')
  await expect(page.getByLabel('交期', { exact: true })).toHaveValue('')
  await expect(page.getByLabel('下单', { exact: true })).toHaveValue(/^\d{4}-\d{2}-\d{2}$/)
  await expect(page.locator('.rt-path')).toContainText('黑白稿')
  await expect(page.locator('.rt-path')).toContainText('出货')
  await expect(page.locator('.reorder-art-card')).toContainText('art.png')
  const checkbox = page.getByRole('checkbox', { name: /复制原图稿到新单/ })
  await expect(checkbox).not.toBeChecked()
  const uploadCard = page.locator('.create-aside .artwork-card:not(.reorder-art-card)')
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(0)
  await checkbox.check()
  await expect(uploadCard.getByRole('img', { name: 'art.png' })).toBeVisible()
  await page.getByLabel('数量', { exact: true }).fill('30')
  await fillIdentity(page,'100002')
  await page.getByRole('group',{name:'印刷',exact:true}).getByRole('button',{name:'不需要',exact:true}).click()
  await page.getByRole('button', { name: '确认创建', exact: true }).click()
  await expect(page).toHaveURL(/\/orders\/100\?tab=sheet/)
  expect(state.createBodies).toHaveLength(1)
  const body = state.createBodies[0]
  expect(body.reorderSourceId).toBe(100)
  expect(body.productionSheet.productName).toBe('产品A')
  expect(body.productionSheet.businessOrderType).toBe('续订')
  expect(body.productionSheet).toMatchObject({
    processRequirements: '烤漆', materialDescription: '铜', platingRequirements: '金', productionInstructions: '按原样'
  })
  expect(body.productionSheet.quantity).toBe('30')
  expect(body.productionSheet.requestDate).toBeNull()
  expect(body.productionSheet).not.toHaveProperty('clientName')
  expect(body.productionSheet).not.toHaveProperty('deliveryNote')
  expect(body.orderInfo).toEqual({})
  expect(body.execution).toMatchObject({craft:'烤漆',material:'铜',print:false})
  expect(body.routeSpec).toBeUndefined()
})

test('legacy backend fallback prefills from order detail, filters flow photos, and keeps reorderSourceId on create', async ({ page }) => {
  const state = await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: {
    canCreate: true, departments: [{ workshopId: 211, name: '制模' }], presets: [],
    templates: [{ id: 1, version: 1, name: '烤漆-压模-不印刷', craft: '烤漆', method: '压模', print: false, enabled: true, extras: [] }]
  } } }))
  await page.route('**/prod-api/mes/orders/100*', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/reorder-draft')) return route.fulfill({ status: 404, json: { status: 404, error: 'Not Found', path: '/mes/orders/100/reorder-draft' } })
    if (!url.pathname.endsWith('/orders/100') || route.request().method() !== 'GET') return route.fallback()
    return route.fulfill({ json: { code: 200, data: { workorderId: 100, serialNo: '621093', orderNo: 'HIST-1', status: 'FINISHED', flowStatus: 'CLOSED', legacy: false, dataVersion: 0,
      productionSheet: { designNo: 'D-LEGACY', productName: '皮带扣', businessOrderType: '新', clientCode: '543', processRequirements: '烤漆', materialDescription: '铜', quantity: 155, orderDate: '2026-11-26', requestDate: '2026-12-07' },
      orderInfo: {}, permissions: ['mes:pro:workorder:edit', 'mes:order:artwork:read', 'mes:order:artwork:upload'],
      artworks: [{ artworkId: 1, originalName: 'old.png', mimeType: 'image/png', caption: '' }, { artworkId: 2, originalName: 'flow.png', mimeType: 'image/png', caption: '进度识别照片' }] } } })
  })
  await page.route('**/prod-api/mes/orders/100/artworks/1/content**', route => route.fulfill({ body: png, contentType: 'image/png' }))
  await login(page, '/orders/new?from=100')
  await expect(page.locator('.reorder-card')).toContainText('621093')
  await expect(page.getByText('已从历史详情带入资料', { exact: false })).toBeVisible()
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('皮带扣')
  await expect(page.getByLabel('类型', { exact: true })).toHaveValue('续订')
  await expect(page.getByLabel('数量', { exact: true })).toHaveValue('')
  await expect(page.locator('.reorder-art-card')).toContainText('old.png')
  await expect(page.locator('.reorder-art-card')).not.toContainText('flow.png')
  await expect(page.locator('.rt-path')).toContainText('黑白稿')
  await expect(page.getByText('未找到相同图号和客户的订单，可继续创建。')).toBeVisible()
  await page.getByLabel('数量', { exact: true }).fill('20')
  await fillIdentity(page,'100002')
  await page.getByRole('group',{name:'印刷',exact:true}).getByRole('button',{name:'不需要',exact:true}).click()
  await page.getByRole('button', { name: '确认创建', exact: true }).click()
  await expect(page).toHaveURL(/\/orders\/100\?tab=sheet/)
  expect(state.createBodies).toHaveLength(1)
  const body = state.createBodies[0]
  expect(body.reorderSourceId).toBe(100)
  expect(body.productionSheet.businessOrderType).toBe('续订')
  expect(body.productionSheet.quantity).toBe('20')
  expect(body.productionSheet).not.toHaveProperty('clientName')
  expect(body.execution).toMatchObject({craft:'烤漆',material:'铜',print:false})
  expect(body.routeSpec).toBeUndefined()
})

test('reorder keeps the form locked while loading and does not save a blank draft before prefill', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: {
    canCreate: true, departments: [{ workshopId: 211, name: '制模' }], presets: [],
    templates: [{ id: 1, version: 1, name: '烤漆-压模-不印刷', craft: '烤漆', method: '压模', print: false, enabled: true, extras: [] }]
  } } }))
  let release, requested = false
  const gate = new Promise(resolve => { release = resolve })
  await page.route('**/prod-api/mes/orders/100/reorder-draft', async route => {
    requested = true
    await gate
    await route.fulfill({ json: { code: 200, data: {
      source: { workorderId: 100, serialNo: '100001', orderNo: 'WO-1', productName: '加载中产品' },
      sheet: { designNo: 'D-LOAD', clientCode: 'C-LOAD', productName: '加载中产品', businessOrderType: '新订', processRequirements: '烤漆', materialDescription: '铜' },
      routeSpec: { craft: '烤漆', material: '铜', print: false, reuse: false, manual: true, extras: [] }, artworks: []
    } } })
  })
  await login(page, '/orders/new?from=100')
  await expect.poll(() => requested).toBe(true)
  await expect(page.getByLabel('产品', { exact: true })).toBeDisabled()
  const draftKey = 'forgeflow-order-draft:7:reorder:100'
  expect(await page.evaluate(key => sessionStorage.getItem(key), draftKey)).toBeNull()
  release()
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('加载中产品')
  await expect(page.getByLabel('产品', { exact: true })).toBeEnabled()
  await expect.poll(() => page.evaluate(key => {
    const draft = JSON.parse(sessionStorage.getItem(key) || 'null')
    return draft && { productName: draft.sheet?.productName, reorderPrefilled: draft.reorderPrefilled }
  }, draftKey)).toEqual({ productName: '加载中产品', reorderPrefilled: true })
})

test('failed artwork copy rolls back partial files and can be retried after reload', async ({ page }) => {
  let failSecond = true
  await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: {
    canCreate: true, departments: [{ workshopId: 211, name: '制模' }], presets: [],
    templates: [{ id: 1, version: 1, name: '烤漆-压模-不印刷', craft: '烤漆', method: '压模', print: false, enabled: true, extras: [] }]
  } } }))
  await page.route('**/prod-api/mes/orders/100/reorder-draft', route => route.fulfill({ json: { code: 200, data: {
    source: { workorderId: 100, serialNo: '100001', orderNo: 'WO-1', productName: '产品A' },
    sheet: { designNo: 'D-COPY', clientCode: 'C-COPY', productName: '产品A', businessOrderType: '新订', processRequirements: '烤漆', materialDescription: '铜' },
    routeSpec: { craft: '烤漆', material: '铜', print: false, reuse: false, manual: true, extras: [] },
    artworks: [{ artworkId: 1, originalName: 'one.png', mimeType: 'image/png', caption: '' }, { artworkId: 2, originalName: 'two.png', mimeType: 'image/png', caption: '' }], canCopyArtworks: true
  } } }))
  await page.route('**/prod-api/mes/orders/100/artworks/**', route => {
    const url = new URL(route.request().url())
    const id = url.pathname.split('/').at(-2)
    if (id === '2' && !url.searchParams.get('thumbnail') && failSecond) return route.fulfill({ status: 500, json: { code: 500, msg: '原图稿读取失败' } })
    return route.fulfill({ body: png, contentType: 'image/png' })
  })
  await login(page, '/orders/new?from=100')
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('产品A')
  const checkbox = page.getByRole('checkbox', { name: /复制原图稿到新单/ })
  const uploadCard = page.locator('.create-aside .artwork-card:not(.reorder-art-card)')
  await checkbox.check()
  await expect(page.getByText('原图稿读取失败')).toBeVisible()
  await expect(checkbox).not.toBeChecked()
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(0)
  await page.reload()
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('产品A')
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(0)
  await expect(checkbox).not.toBeChecked()
  failSecond = false
  await checkbox.check()
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(2)
  await expect(checkbox).toBeChecked()
})

test('reload restores copied artwork checkbox state and shows failed source thumbnails', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: {
    canCreate: true, departments: [{ workshopId: 211, name: '制模' }], presets: [],
    templates: [{ id: 1, version: 1, name: '烤漆-压模-不印刷', craft: '烤漆', method: '压模', print: false, enabled: true, extras: [] }]
  } } }))
  await page.route('**/prod-api/mes/orders/100/reorder-draft', route => route.fulfill({ json: { code: 200, data: {
    source: { workorderId: 100, serialNo: '100001', orderNo: 'WO-1', productName: '产品A' },
    sheet: { designNo: 'D-RELOAD', clientCode: 'C-RELOAD', productName: '产品A', businessOrderType: '新订', processRequirements: '烤漆', materialDescription: '铜' },
    routeSpec: { craft: '烤漆', material: '铜', print: false, reuse: false, manual: true, extras: [] },
    artworks: [{ artworkId: 1, originalName: 'one.png', mimeType: 'image/png', caption: '' }, { artworkId: 2, originalName: 'two.png', mimeType: 'image/png', caption: '' }], canCopyArtworks: true
  } } }))
  await page.route('**/prod-api/mes/orders/100/artworks/**', route => {
    const url = new URL(route.request().url())
    const id = url.pathname.split('/').at(-2)
    if (id === '2' && url.searchParams.get('thumbnail')) return route.fulfill({ status: 404, json: { code: 404, msg: '缩略图不存在' } })
    return route.fulfill({ body: png, contentType: 'image/png' })
  })
  await login(page, '/orders/new?from=100')
  const artCard = page.locator('.reorder-art-card')
  await expect(artCard).toContainText('one.png')
  await expect(artCard).toContainText('two.png')
  await expect(artCard.getByRole('img', { name: 'one.png' })).toBeVisible()
  await expect(artCard.getByText('无法预览')).toBeVisible()
  const checkbox = page.getByRole('checkbox', { name: /复制原图稿到新单/ })
  const uploadCard = page.locator('.create-aside .artwork-card:not(.reorder-art-card)')
  await checkbox.check()
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(2)
  await expect(checkbox).toBeChecked()
  await page.reload()
  await expect(page.getByLabel('产品', { exact: true })).toHaveValue('产品A')
  await expect(artCard.getByRole('img', { name: 'one.png' })).toBeVisible()
  await expect(artCard.getByText('无法预览')).toBeVisible()
  await expect(uploadCard.locator('.artworks figure')).toHaveCount(2)
  await expect(checkbox).toBeChecked()
})

test('missing reorder source shows the error without claiming the backend lacks reorder support', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: { canCreate: true, departments: [], presets: [], templates: [] } } }))
  await page.route('**/prod-api/mes/orders/100*', route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/reorder-draft')) return route.fulfill({ status: 404, json: { status: 404, error: 'Not Found' } })
    if (url.pathname.endsWith('/orders/100') && route.request().method() === 'GET') return route.fulfill({ json: { code: 404, msg: '订单不存在' } })
    return route.fallback()
  })
  await login(page, '/orders/new?from=100')
  await expect(page.locator('.reorder-card')).toContainText('订单不存在')
  await expect(page.getByRole('button', { name: '确认创建', exact: true })).toBeDisabled()
  await expect(page.getByText('当前服务端尚未包含续订接口')).toHaveCount(0)
})
