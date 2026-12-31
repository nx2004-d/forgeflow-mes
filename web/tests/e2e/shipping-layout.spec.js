import { test, expect } from '@playwright/test'
import { shipmentData } from './shipping-photos'
import { backend, login } from './fixtures'

test('shipping keeps selected artwork, shipment checks and responsive order list together', async ({ page }) => {
  const state = await backend(page,{permissions:['mes:shipping:work'],roles:['shipping_operator'],nickname:'测试发货员'})
  const order = {
    workorderId:100, serialNo:'100001', designNo:'TEST01', quantity:35, attemptNo:1,
    paymentStatus:'PAID', canShip:true, version:8, qualifiedQuantity:35, boxedQuantity:35, spareQuantity:0,
    boxes:[{boxNo:'BOX-100-A',quantity:35,revision:1}], stageStatus:'IN_PROGRESS',
    artworks:[{ artworkId:2, contentUrl:'/mes/shipping/orders/100/artworks/2' }]
  }
  let shipped
  await page.route('**/prod-api/mes/shipping/orders?**', route =>
    route.fulfill({ json:{ code:200, data:shipped ? [] : [order, {...order,workorderId:101,serialNo:"100002",artworks:[]}] } }))
  await page.route('**/prod-api/mes/shipping/orders/100/artworks/2**', route =>
    route.fulfill({contentType:'image/svg+xml', body:'<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"><circle cx="32" cy="32" r="28"/></svg>'}))
  await page.route('**/prod-api/mes/shipping/orders/100/ship', route => {
    shipped = route.request().postDataJSON()
    return route.fulfill({ json:{code:200,data:{workorderId:100,shipment:shipped}} })
  })
  await page.setViewportSize({ width:1366, height:768 })
  await login(page, '/shipping')
  const row = page.locator('.ship-row').filter({hasText:'100001'})
  const sheet = page.locator('.shipping .sheet')
  await expect(row).toContainText('100001')
  await expect(sheet).toHaveCount(0)
  expect((await row.boundingBox()).height).toBeLessThan(96)
  await page.setViewportSize({ width:320, height:700 })
  await expect(row.locator('img')).toBeVisible()
  await row.click()
  const quantity = sheet.getByLabel('实发件数')
  await expect(quantity).toHaveValue('35')
  await expect(sheet.locator('.missing-steps')).not.toContainText('核对数量')
  const submit = page.getByRole('button', { name:'登记发货' })
  await expect(submit).toBeDisabled()
  await sheet.locator('.thumb').click()
  await page.getByRole('button', { name:'确认使用这张图稿' }).click()
  await sheet.locator('select').selectOption('UPS')
  await quantity.fill('34')
  await expect(sheet.locator('.missing-steps')).toContainText('实发须为 35 件')
  await expect(row).toHaveCount(0)
  await page.getByRole('button',{name:'返回列表'}).click()
  await page.locator('.ship-row').filter({hasText:'100002'}).click()
  await expect(sheet.locator('select')).not.toHaveValue('UPS')
  await expect(quantity).toHaveValue('35')
  await page.getByRole('button',{name:'返回列表'}).click()
  await row.click()
  await expect(sheet.locator('select')).toHaveValue('UPS')
  await expect(quantity).toHaveValue('34')
  await shipmentData(page,100,35)
  await expect(page.getByText('重试读取交接记录')).toHaveCount(0)
  expect(state.requests.filter(row => row.path.startsWith('/mes/coordination/'))).toEqual([])
  await page.screenshot({path:test.info().outputPath('shipment-ready.png'),fullPage:true})
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await submit.click()
  expect(shipped).toBeUndefined()
  await page.getByRole('button', { name:'确认发货' }).click()
  await expect(row).toHaveCount(0)
  expect(shipped).toMatchObject({ artworkId:2, shippedQuantity:35, photoId:61, recipient:'合成收件人', address:'合成测试地址', trackingNo:'TEST-123', carrier:'UPS' })
})


test.describe('触屏出货',()=>{
  test.use({hasTouch:true,viewport:{width:360,height:760}})
  test('手机出货筛选到第二单，核图和浏览器返回都保留该单与筛选', async ({page}) => {
    await backend(page,{permissions:['mes:shipping:work'],roles:['shipping_operator']})
    const orders = [100,101].map(id => ({
      workorderId:id, serialNo:String(100000+id), quantity:35, attemptNo:1, canShip:true,
      stageStatus:'IN_PROGRESS', artworks:[{artworkId:2,contentUrl:`/mes/shipping/orders/${id}/artworks/2`}]
    }))
    const searches = []
    await page.route('**/prod-api/mes/shipping/orders?**',route => {
      const search = new URL(route.request().url()).searchParams.get('search') || ''
      searches.push(search)
      return route.fulfill({json:{code:200,data:orders.filter(row=>row.serialNo.includes(search))}})
    })
    await page.route('**/prod-api/mes/shipping/orders/*/artworks/**',route=>route.fulfill({
      contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"><circle cx="32" cy="32" r="28"/></svg>'
    }))
    await login(page,'/shipping')
    await expect(page.locator('.ship-row')).toHaveCount(2)
    const search = page.getByLabel('查找出货订单')
    const sheet = page.locator('.shipping .sheet')
    await search.fill('100101')
    await search.press('Enter')
    await expect(sheet).toContainText('100101')
    await sheet.locator('.thumb').click()
    await page.getByRole('button',{name:'确认使用这张图稿'}).click()
    await expect(sheet.locator('.thumb')).toContainText('已核对')
    await expect(search).toHaveValue('100101')
    await sheet.locator('.thumb').click()
    await expect(page.getByRole('dialog',{name:'订单图稿'})).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('dialog',{name:'订单图稿'})).toBeHidden()
    await expect(sheet).toContainText('100101')
    await expect(sheet.locator('.thumb')).toContainText('已核对')
    await expect(search).toHaveValue('100101')
    expect(searches).toEqual(['','100101'])
  })
})

test('cross-order shipping artwork confirmation belongs to the viewed order',async({page})=>{
 await backend(page)
 const orders=[100,101].map(id=>({workorderId:id,serialNo:String(100000+id),quantity:35,attemptNo:1,paymentStatus:'PAID',canShip:true, version:8, qualifiedQuantity:35, boxedQuantity:35,stageStatus:'IN_PROGRESS',artworks:[{artworkId:id+1,contentUrl:`/mes/shipping/orders/${id}/artworks/${id+1}`}]}))
 await page.route('**/prod-api/mes/shipping/orders?**',route=>route.fulfill({json:{code:200,data:orders}}))
 await page.route('**/prod-api/mes/shipping/orders/*/artworks/**',route=>route.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"><circle cx="32" cy="32" r="28"/></svg>'}))
 await login(page,'/shipping')
 await page.locator('.ship-row').filter({hasText:'100100'}).click()
 await page.locator('.shipping .sheet .thumb').click()
 const dialog=page.getByRole('dialog',{name:'订单图稿'})
 await expect(dialog.locator('h3')).toContainText('100100')
 await dialog.getByRole('button',{name:'下一张'}).click()
 await expect(dialog.locator('h3')).toContainText('100101')
 await dialog.getByRole('button',{name:'确认使用这张图稿'}).click()
 await expect(page.locator('.shipping .sheet')).toContainText('100101')
 await expect(page.locator('.shipping .sheet .thumb')).toContainText('已核对')
 await page.getByRole('button',{name:'返回列表'}).click()
 await page.locator('.ship-row').filter({hasText:'100100'}).click()
 await expect(page.locator('.shipping .sheet .thumb')).not.toContainText('已核对')
})
