import { test, expect } from '@playwright/test'
import { backend, login, makeOrder } from './fixtures'

async function selectStatus(page, name) {
  await page.locator('.order-status-filter .el-select__wrapper').click()
  await page.getByRole('option', { name, exact: true }).click()
}

async function checkStatusStyle(container, mobile) {
  const overdue = container.getByText('逾期 3 天', { exact: true }).first()
  const active = container.getByText('生产中', { exact: true }).first()
  const typography = locator => locator.evaluate(el => {
    const s = getComputedStyle(el)
    return [s.fontFamily, s.fontSize, s.fontWeight, s.lineHeight, s.padding, s.borderRadius]
  })
  await expect(overdue).toBeVisible()
  await expect(active).toBeVisible()
  expect(await typography(overdue)).toEqual(await typography(active))
  await expect(overdue).toHaveCSS('color', 'rgb(186, 40, 28)')
  await expect(overdue).toHaveCSS('background-color', mobile ? 'rgb(255, 235, 233)' : 'rgba(0, 0, 0, 0)')
}

for (const board of [false, true]) {
  test((board ? '进度看板' : '生产订单') + '在桌面和手机按独立逾期状态筛选并保留其他条件', async ({page}) => {
    await backend(page, { permissions: [board ? 'badge:progress:board' : 'mes:pro:workorder:list'] })
    const source = makeOrder()
    const orders = [-3, 0, null, 2, -1].map((dueInDays, index) => ({
      ...source, workorderId: 100 + index, serialNo: String(626318 + index), dueInDays,
      currentStage: { workshopNameSnapshot:'上色', stageStatus:'IN_PROGRESS' },
      flowStatus: index === 4 ? 'WAIT_CLOSE' : 'ACTIVE'
    }))
    const queries = []
    const endpoint = board ? '/badge/flow/board' : '/mes/orders'
    await page.route('**/prod-api' + endpoint + '?*', route => {
      const query = Object.fromEntries(new URL(route.request().url()).searchParams)
      queries.push(query)
      const rows = orders.filter(row => !query.displayStatus ||
        query.displayStatus === (row.dueInDays < 0 ? 'OVERDUE' : row.flowStatus))
      return route.fulfill({ json: { code: 200, data: { rows, total: rows.length * 15 } } })
    })
    await login(page, board ? '/progress/board' : '/orders')
    const column = page.getByRole('columnheader').filter({ has: page.getByRole('combobox', {name:'状态筛选'}) })
    await expect(column).toHaveCount(1)
    const cells = page.locator('.el-table__row td:nth-child(2)')
    await expect(cells).toHaveText(['逾期 3 天', /生产中.*今日到期/, '生产中', '生产中', '逾期 1 天'])
    await checkStatusStyle(cells, false)
    await expect(page.locator('.el-table__row').first()).not.toContainText('生产中')
    if (board) await expect(page.locator('.el-table__row td:nth-child(3)').first()).toHaveText('上色')
    const keyword = board ? 'WO-FIXTURE' : 'PO-H218'
    await page.getByLabel(board ? '按流水号或工单号查询' : '搜索流水号或 PO').fill(keyword)
    await page.getByRole('button', {name:'开单日期'}).click()
    const calendar = page.getByRole('dialog', {name:'开单日期'})
    await calendar.getByRole('button', {name:'今天', exact:true}).click()
    await calendar.getByRole('button', {name:'应用日期'}).click()
    const dateKey = board ? 'dateFrom' : 'orderFrom'
    await expect.poll(() => queries.at(-1)?.[dateKey]).toBeTruthy()
    const criteria = { [dateKey]: queries.at(-1)[dateKey], [board ? 'search' : 'keyword']: keyword }
    await page.locator('.el-pagination .btn-next').click()
    await expect.poll(() => queries.at(-1)?.pageNum).toBe('2')
    await selectStatus(page, '逾期')
    await expect.poll(() => queries.at(-1)).toMatchObject({ ...criteria, displayStatus: 'OVERDUE', pageNum: '1' })
    await expect(cells).toHaveText(['逾期 3 天', '逾期 1 天'])
    await page.setViewportSize({width:320,height:760})
    const cards = page.locator(board ? '.board-list article' : '.order-line')
    await expect(cards).toHaveCount(2)
    await expect(cards.first()).toContainText('逾期 3 天')
    await expect(cards.first()).not.toContainText('生产中')
    if (board) {
      await expect(cards.first().locator('small').first()).toHaveText('上色')
    } else {
      await cards.first().locator('summary').click()
      await expect(cards.first().locator('dl')).toContainText('逾期 3 天')
    }
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
    await selectStatus(page, '生产中')
    await expect.poll(() => queries.at(-1)).toMatchObject({ ...criteria, displayStatus: 'ACTIVE' })
    await expect(cards).toHaveCount(3)
    await expect(cards.first()).toContainText('今日到期')
    await expect(cards.locator('.order-overdue')).toHaveCount(0)
    await selectStatus(page, '全部状态')
    await expect(cards).toHaveCount(5)
    await checkStatusStyle(cards.locator(board ? 'a:first-of-type' : '.identity'), true)
    expect(queries.at(-1)).not.toHaveProperty('displayStatus')
    expect(queries.at(-1)).toMatchObject(criteria)
  })

  test((board ? '进度看板' : '生产订单') + '筛选失败可重试，发货后刷新移出逾期列表', async ({page}) => {
    await backend(page, { permissions: [board ? 'badge:progress:board' : 'mes:pro:workorder:list'] })
    const order = { ...makeOrder(), flowStatus: 'WAIT_CLOSE', serialNo: '626318', dueInDays: -3 }
    let unavailable = true
    const endpoint = board ? '/badge/flow/board' : '/mes/orders'
    await page.route('**/prod-api' + endpoint + '?*', route => {
      const overdueOnly = new URL(route.request().url()).searchParams.get('displayStatus') === 'OVERDUE'
      if (overdueOnly && unavailable) {
        unavailable = false
        return route.fulfill({ json: { code: 500, msg: '查询失败，请重试' } })
      }
      const rows = overdueOnly && order.dueInDays === null ? [] : [order]
      return route.fulfill({ json: { code: 200, data: { rows, total: rows.length } } })
    })
    await login(page, board ? '/progress/board' : '/orders')
    const cells = page.locator('.el-table__row td:nth-child(2)')
    const query = page.getByRole('button', { name: '查询', exact: true })
    await expect(cells).toHaveText('逾期 3 天')
    await selectStatus(page, '逾期')
    await expect(page.getByText('查询失败，请重试')).toBeVisible()
    await expect(cells).toHaveCount(0)
    await query.click()
    await expect(cells).toHaveText('逾期 3 天')
    order.flowStatus = 'SHIPPED'
    order.dueInDays = null
    order.serialNo = '62004800000001'
    order.currentStage = null
    await query.click()
    await expect(cells).toHaveCount(0)
    await selectStatus(page, '全部状态')
    await expect(cells).toHaveText('已发货，待客户确认')
    if (board) {
      await page.setViewportSize({ width: 390, height: 844 })
      const card = page.locator('.board-list article')
      await expect(card).toContainText('62004800000001')
      await expect(card).not.toContainText('— · —')
      const shipped = card.locator('.board-state')
      await expect(shipped).toHaveText('已发货，待客户确认')
      expect(await shipped.evaluate(el => el.getClientRects().length)).toBe(1)
    }
  })
}

test('逾期看板保留返工轮次和其他工序信息，首页仍显示生产中', async ({ page }) => {
  const { order } = await backend(page)
  order.dueInDays = -2
  order.serialNo = '626318'
  order.currentStage = { workshopNameSnapshot:'上色', stageStatus:'IN_PROGRESS', attemptNo:2 }
  await login(page, '/progress/board')
  const department = page.locator('.el-table__row td:nth-child(3)')
  await expect(department).toContainText('上色')
  await expect(department.locator('.muted')).toHaveText('返工第 2 轮')
  await page.setViewportSize({width:390,height:844})
  const mobileDepartment = page.locator('.board-list article small').first()
  await expect(mobileDepartment).toHaveText('上色 · 返工第 2 轮')
  order.currentStage.stageStatus = 'WAIT_RECEIVE'
  await page.getByRole('button', { name:'刷新看板' }).click()
  await expect(mobileDepartment).toHaveText('上色 · 待接收 · 返工第 2 轮')
  order.currentStage.stageStatus = 'IN_PROGRESS'
  await page.goto('/?view=personal')
  await expect(mobileDepartment).toHaveText('上色 · 生产中')
  await page.setViewportSize({width:1280,height:800})
  await expect(department.locator('.muted')).toHaveText('生产中')
  await expect(page.locator('.order-status-filter, .order-overdue')).toHaveCount(0)
})

test('客户字典加载失败后可重试，别名定位、清除客户保留关键词和状态', async ({ page }) => {
  await backend(page)
  const queries = []
  await page.route('**/prod-api/mes/orders?*', route => {
    queries.push(Object.fromEntries(new URL(route.request().url()).searchParams))
    return route.fulfill({json: {code: 200, data: {rows: [], total: 0}}})
  })
  let unavailable = true
  await page.route('**/prod-api/mes/order-dict/options', route => {
    if (unavailable) {
      unavailable = false
      return route.fulfill({json:{code:500,msg:'暂时无法读取'}})
    }
    const items = [
      { id:13, zh:'海上礼品', customerNumber:'C055', aliases:['南方定制'] },
      { id:14, zh:'海上礼品分公司', customerNumber:'C056' }
    ]
    return route.fulfill({json:{code:200,data:{categories:[{code:'customer', items}]}}})
  })
  await page.setViewportSize({width:390,height:844})
  await login(page,'/orders')
  await page.getByLabel('搜索流水号或 PO').fill('626318')
  await selectStatus(page,'逾期')
  await page.getByRole('button',{name:'筛选',exact:true}).click()
  await page.getByRole('button',{name:'重试加载客户'}).click()
  const picker = page.getByRole('combobox',{name:'客户',exact:true})
  await picker.fill('南方')
  await expect(page.getByRole('option',{name:/分公司/})).toHaveCount(0)
  await page.getByRole('option',{name:/海上礼品.*C055/}).click()
  const criteria = { keyword:'626318', displayStatus:'OVERDUE', pageNum:'1' }
  await expect.poll(() => queries.at(-1)).toMatchObject({ ...criteria, customerId:'13' })
  await page.getByRole('button',{name:'清除客户筛选'}).click()
  await expect.poll(() => queries.at(-1)).not.toHaveProperty('customerId')
  expect(queries.at(-1)).toMatchObject(criteria)
})
