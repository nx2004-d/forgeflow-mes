import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

async function setup(page, flow, legacy) {
  await backend(page, { permissions:['mes:pro:workorder:list'] })
  const calls = []
  for (const [path, reply] of [['/badge/flow/resolve', flow], ['/mes/orders/resolve-legacy', legacy]]) {
    await page.route('**/prod-api' + path + '?*', route => {
      const request = route.request()
      calls.push({ path, query:[...new URL(request.url()).searchParams], auth:request.headers().authorization, method:request.method() })
      return route.fulfill({ json:reply })
    })
  }
  return calls
}

const missing = { code:404, msg:'新流程订单不存在' }
const found = { code:200, data:{ workorderId:100 } }
test('旧单扫码只在新流程不存在时按原工单编号精确定位', async ({ page }) => {
  const calls = await setup(page, missing, found)
  await login(page, '/scan/upload?orderNo=MO-OLD-123')
  await expect(page).toHaveURL(/\/orders\/100$/)
  expect(calls).toEqual(['/badge/flow/resolve','/mes/orders/resolve-legacy'].map(path => ({
    path, query:[['orderNo','MO-OLD-123']], auth:'Bearer fixture-token', method:'GET'
  })))
})

for (const code of [403, 500]) {
  test('新流程返回 ' + code + ' 时不查询旧单', async ({ page }) => {
    const calls = await setup(page, { code, msg:'流程查询未通过' }, found)
    await login(page, '/scan/upload?orderNo=MO-OLD-123')
    await expect(page.getByText('流程查询未通过')).toBeVisible()
    expect(calls.map(c => c.path)).toEqual(['/badge/flow/resolve'])
  })
}

for (const code of [403, 404]) {
  test('旧单缺少权限或无法唯一定位时停留在扫码页 ' + code, async ({ page }) => {
    const calls = await setup(page, missing, { code, msg:'旧单查询未通过' })
    await login(page, '/scan/upload?orderNo=MO-OLD-123')
    await expect(page.getByText('旧单查询未通过')).toBeVisible()
    await expect(page).toHaveURL(/\/scan\/upload\?orderNo=MO-OLD-123$/)
    expect(calls).toHaveLength(2)
  })
}

test('扫码保留新流程和流水号入口，不重复定位', async ({ page }) => {
  const calls = await setup(page, { code:200, data:{ order:found.data } }, found)
  await login(page, '/scan/upload?orderNo=WO-FIXTURE-100')
  await expect(page).toHaveURL(/\/orders\/100$/)
  await page.goto('/scan/upload?serialNo=100001')
  await expect(page).toHaveURL(/\/orders\/100$/)
  expect(calls.map(c => c.path)).toEqual(['/badge/flow/resolve'])
})
