import { test, expect } from '@playwright/test'

const token = 'a123456789abcdef'.repeat(2)
const link = '/public/track/' + token
const endpoint = '/prod-api/badge/public/orders/' + token
const order = {
  orderNo:'MO-TEST-1209', title:'Sample pins', publicStatus:'In production', quantity:100,
  unitName:'pcs', etaDate:'2027-01-05', lastUpdated:'2026-12-26 10:00:00',
  customerName:'private', contactEmail:'private', internalStatus:'private', logisticsNo:'private',
  batches:[{ batchNo:'LOT-27', currentStep:'Coloring', steps:[{ stepName:'Forming', status:'DONE' }, { stepName:'Coloring', status:'IN_PROGRESS' }] }]
}

test.use({ locale:'en-US', viewport:{ width:360, height:760 }, hasTouch:true })

for (const signedIn of [false, true]) {
  test(`公开进度链接只取指定订单且不携带员工身份 · ${signedIn ? '已有会话' : '访客'}`, async ({page}) => {
    if (signedIn) await page.addInitScript(() => sessionStorage.setItem('forgeflow-v3-token','test-session'))
    const requests = []
    await page.route('**/prod-api/**', route => {
      const request = route.request()
      requests.push([request.method(),new URL(request.url()).pathname,request.headers().authorization])
      return route.fulfill({json:{code:200,data:order}})
    })
    await page.goto(link)
    await expect(page.locator('main')).toContainText(order.orderNo)
    await expect(page.locator('main')).not.toContainText('private')
    await expect(page.locator('main')).toContainText('LOT-27')
    await expect(page.locator('h2')).toContainText('Coloring')
    await expect(page.locator('li')).toHaveCount(2)
    await expect(page.locator('li').first()).toContainText('Completed')
    await expect(page.locator('button, form, input, a')).toHaveCount(0)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    expect(requests).toEqual([['GET',endpoint,undefined]])
    expect(await page.evaluate(() => sessionStorage.getItem('forgeflow-v3-token'))).toBe(signedIn?'test-session':null)
    if (signedIn) {
      await page.evaluate(() => dispatchEvent(new Event('forgeflow-session-expired')))
      await expect(page).toHaveURL(link)
      await expect(page.locator('main')).toContainText(order.orderNo)
    }
  })
}
test('过期或撤回的链接不展示订单字段，不跳到员工登录页', async ({page}) => {
  await page.route('**/prod-api/**', route => route.fulfill({json:{code:404,msg:'private',data:order}}))
  await page.goto(link)
  await expect(page.locator('h1')).toHaveText('Order link unavailable')
  await expect(page.locator('main')).not.toContainText(/private|MO-TEST/)
  await expect(page).toHaveURL(link)
})
test('残缺或多段链接不会提交查询或带入登录参数', async ({page}) => {
  const requests = []
  await page.route('**/prod-api/**', route => { requests.push(route.request().url()); return route.abort() })
  for (const path of ['/public/track/', '/public/track/wrong', link + '/extra']) {
    await page.goto(path)
    await expect(page.locator('h1')).toHaveText('Order link unavailable')
    await expect(page).toHaveURL(path)
  }
  expect(requests).toEqual([])
})
test('中断后可以手动重试，未投产时保留空态', async ({page}) => {
  let calls = 0
  await page.route('**/prod-api/**', route => ++calls===1 ? route.abort() :
    route.fulfill({json:{code:200,data:{...order,batches:[],publicStatus:'Preparing'}}}))
  await page.goto(link)
  await page.getByRole('button',{name:'Try again'}).tap()
  await expect(page.locator('main')).toContainText('Production steps will appear here')
  expect(calls).toBe(2)
})
test('从缓存回到页面会重新复核链接，失效后不能看到旧内容', async ({page}) => {
  let calls = 0
  await page.route('**/prod-api/**', route => route.fulfill({json:++calls===1?{code:200,data:order}:{code:404}}))
  await page.goto(link)
  await expect(page.locator('main')).toContainText(order.orderNo)
  await page.evaluate(() => dispatchEvent(new PageTransitionEvent('pagehide',{persisted:true})))
  await expect(page.locator('main')).not.toContainText(order.orderNo)
  await page.evaluate(() => dispatchEvent(new PageTransitionEvent('pageshow',{persisted:true})))
  await expect(page.locator('h1')).toHaveText('Order link unavailable')
  await expect(page.locator('main')).not.toContainText(order.orderNo)
  expect(calls).toBe(2)
})
