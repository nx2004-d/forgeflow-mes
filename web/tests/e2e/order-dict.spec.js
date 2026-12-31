import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const trigger = (page, label) => page.getByRole('button', { name: '打开' + label + '词典选项', exact: true })
const panel = page => page.locator('.dict-panel')
const escapeRe = text => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
const option = (page, text) => page.locator('.dict-panel .dict-option-zh').filter({ hasText: new RegExp('^' + escapeRe(text) + '$') })
const groupToggle = (page, heading) => page.locator('.dict-group-toggle').filter({ has: page.locator('.dict-group-title', { hasText: new RegExp('^' + escapeRe(heading) + '$') }) })
const routeConfig = templates => ({
  canCreate: true, departments: [], presets: [], templates
})
const routesMock = page => page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: routeConfig([
  { id: 1, version: 1, name: '烤漆路线', craft: '烤漆', method: '合金模', print: false, enabled: true, extras: [] },
  { id: 2, version: 1, name: '仿珐琅路线', craft: '仿珐琅', method: '合金模', print: false, enabled: true, extras: [] }
]) } }))

test('所有词典按钮嵌入填写框，桌面和手机均不遮挡文字', async ({ page }) => {
  await backend(page)
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  const controls = page.locator('.field-control.has-dictionary')
  await expect(controls).toHaveCount(13)
  for (const width of [1440, 390]) {
    await page.setViewportSize({ width, height: 900 })
    for (const control of await controls.all()) {
      const outer = await control.boundingBox()
      const input = await control.locator('input, textarea').boundingBox()
      const button = await control.locator('.dict-trigger').boundingBox()
      expect(button.x).toBeGreaterThanOrEqual(input.x + input.width - 1)
      expect(button.x + button.width).toBeLessThanOrEqual(outer.x + outer.width + 1)
      expect(button.y).toBeGreaterThanOrEqual(outer.y)
      expect(button.y + button.height).toBeLessThanOrEqual(outer.y + outer.height + 1)
    }
  }
  await trigger(page, '客户').click()
  await page.getByLabel('搜索选项').fill('508')
  await option(page, '测试客户').click()
  await expect(page.getByLabel('客户', { exact: true })).toHaveValue('测试客户')
})

test('管理员从系统管理进入开单词典，主菜单无独立入口', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/getInfo', route => route.fulfill({ json: { code: 200, user: { userId: 1, userName: 'fixture-admin' }, roles: ['admin'], permissions: ['*:*:*'] } }))
  await page.route('**/prod-api/mes/coordination/summary', route => route.fulfill({ json: { code: 200, data: { admin: true, pending: 0 } } }))
  await login(page, '/orders/new')
  const nav = page.getByRole('navigation', { name: '主导航' })
  await expect(nav.locator(':scope > a[href="/order-dict"]')).toHaveCount(0)
  await nav.getByRole('button', { name: '系统管理' }).click()
  await expect(page).toHaveURL(/\/system-management$/)
  await expect(page.locator('.system-entry-grid .system-entry')).toHaveCount(5)
  const card = page.locator('.system-entry-grid').getByRole('link', { name: /开单词典/ })
  await expect(card).toHaveAttribute('href', '/order-dict')
  await expect(nav.locator('.subnav').getByRole('link', { name: '开单词典' })).toBeVisible()
  await page.setViewportSize({ width: 390, height: 840 })
  await expect(card).toBeVisible()
  await card.click()
  await expect(page).toHaveURL(/\/order-dict$/)
  await expect(page.getByRole('heading', { name: '开单词典', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '菜单' }).click()
  await expect(nav.getByRole('button', { name: '系统管理' })).toHaveAttribute('aria-expanded', 'true')
  await expect(nav.locator('.subnav').getByRole('link', { name: '开单词典' })).toHaveClass(/router-link-exact-active/)
})

test('词典只读角色经系统管理访问且不获得其他管理权限', async ({ page }) => {
  await backend(page, { permissions: ['mes:order-dict:list'] })
  await page.route('**/prod-api/mes/order-dict/categories', route => route.fulfill({ json: { code: 200, data: [] } }))
  await page.route('**/prod-api/mes/order-dict/items**', route => route.fulfill({ json: { code: 200, data: { rows: [], total: 0 } } }))
  await login(page, '/')
  const nav = page.getByRole('navigation', { name: '主导航' })
  await expect(nav.getByRole('link', { name: '开单词典' })).toHaveCount(0)
  await nav.getByRole('link', { name: '系统管理' }).click()
  const cards = page.locator('.system-entry-grid .system-entry')
  await expect(cards).toHaveCount(1)
  await cards.filter({ hasText: '开单词典' }).click()
  await expect(page.getByRole('heading', { name: '开单词典', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '新增词条' })).toHaveCount(0)
  await page.goto('/staff-positions')
  await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
})

test('无词典权限时入口和直接访问均受限', async ({ page }) => {
  await backend(page, { permissions: ['mes:pro:workorder:list'] })
  await login(page, '/orders')
  const nav = page.getByRole('navigation', { name: '主导航' })
  await expect(nav.getByRole('link', { name: '系统管理' })).toHaveCount(0)
  await expect(nav.getByRole('link', { name: '开单词典' })).toHaveCount(0)
  await page.goto('/order-dict')
  await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
})

test('词典浮层替换、多选、尺寸方向与说明追加写入原字段', async ({ page }) => {
  await backend(page)
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await expect(page.locator('.sheet-field input,.sheet-field textarea')).toHaveCount(17)

  await trigger(page, '客户').click()
  await expect(page.getByRole('dialog', { name: '客户词典选项' })).toBeVisible()
  await expect(page.locator('.dict-panel .dict-group-toggle')).toHaveCount(0)
  await expect(option(page, '测试客户')).toBeVisible()
  await expect(option(page, '无编号客户')).toBeVisible()
  await expect(page.locator('.dict-customer-number')).toHaveText('508')
  await page.getByLabel('搜索选项').fill('870042')
  await option(page, '870042').click()
  await expect(page.getByLabel('客户', { exact: true })).toHaveValue('870042')
  await trigger(page, '客户').click()
  await page.getByLabel('搜索选项').fill('508')
  await option(page, '测试客户').click()
  await expect(page.getByLabel('客户', { exact: true })).toHaveValue('测试客户')
  await expect(panel(page)).toHaveCount(0)

  await trigger(page, '厚度').click()
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(0)
  await groupToggle(page, '厚度 · 常用').click()
  await option(page, '2').click()
  await expect(page.getByLabel('厚度', { exact: true })).toHaveValue('2 mm')

  await page.getByLabel('尺寸', { exact: true }).fill('35mm')
  await trigger(page, '尺寸').click()
  await groupToggle(page, '尺寸').click()
  await option(page, '上下').click()
  await expect(page.getByLabel('尺寸', { exact: true })).toHaveValue('上下 35mm')
  await trigger(page, '尺寸').click()
  await groupToggle(page, '尺寸').click()
  await option(page, '圆').click()
  await expect(page.getByLabel('尺寸', { exact: true })).toHaveValue('圆 35mm')

  await page.getByLabel('工艺', { exact: true }).fill('仿珐琅')
  await trigger(page, '工艺').click()
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(0)
  await expect(groupToggle(page, '工艺 · 基础工艺')).toHaveAttribute('aria-expanded', 'false')
  await groupToggle(page, '工艺 · 基础工艺').click()
  await expect(groupToggle(page, '工艺 · 基础工艺')).toHaveAttribute('aria-expanded', 'true')
  await expect(option(page, '烤漆')).toBeVisible()
  await groupToggle(page, '工艺 · 基础工艺').click()
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(0)
  await groupToggle(page, '工艺 · 基础工艺').click()
  await option(page, '烤漆').click()
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅、烤漆')
  await option(page, '烤漆').click()
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅')
  await page.getByLabel('搜索选项').fill('印刷')
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(1)
  await option(page, '加印刷').click()
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅、加印刷')
  await page.getByRole('button', { name: '完成', exact: true }).click()

  await page.getByLabel('配件', { exact: true }).fill('')
  await trigger(page, '配件').click()
  await groupToggle(page, '配件 · 针类').click()
  await option(page, '8mm针').click()
  await groupToggle(page, '配件 · 帽/扣类').click()
  await option(page, '蝴蝶扣').click()
  await expect(page.getByLabel('配件', { exact: true })).toHaveValue('8mm针、蝴蝶扣')
  await option(page, '8mm针').click()
  await expect(page.getByLabel('配件', { exact: true })).toHaveValue('蝴蝶扣')
  await page.getByRole('button', { name: '完成', exact: true }).click()

  await trigger(page, '电镀').click()
  await page.getByLabel('搜索选项').fill('镀金')
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(1)
  await option(page, '金').click()
  await expect(page.getByLabel('电镀要求', { exact: true })).toHaveValue('金')
  await page.getByRole('button', { name: '完成', exact: true }).click()

  await page.getByLabel('抛光', { exact: true }).fill('中砂')
  await trigger(page, '抛光').click()
  await expect(page.getByLabel('搜索选项')).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(panel(page)).toHaveCount(0)
  await expect(page.getByLabel('抛光', { exact: true })).toHaveValue('中砂')

  await trigger(page, '说明').click()
  await expect(page.getByRole('dialog', { name: '说明词典选项' })).toBeVisible()
  await groupToggle(page, '说明 · 刻字').click()
  await option(page, '刻编号和网址').click()
  await expect(page.getByLabel('说明', { exact: true })).toHaveValue('刻编号和网址')
  await groupToggle(page, '说明 · 物流规格').click()
  await option(page, '出UPS').click()
  await expect(page.getByLabel('说明', { exact: true })).toHaveValue('刻编号和网址；出UPS')
  await option(page, '刻编号和网址').click()
  await expect(page.locator('.dict-panel [role=status]')).toHaveText('该常用语已在说明中')
  await expect(page.getByLabel('说明', { exact: true })).toHaveValue('刻编号和网址；出UPS')
  await page.getByRole('button', { name: '完成', exact: true }).click()

  await page.reload()
  await page.getByRole('button', { name: /展开生产单补充项/ }).click()
  await expect(page.getByLabel('客户', { exact: true })).toHaveValue('测试客户')
  await expect(page.getByLabel('厚度', { exact: true })).toHaveValue('2 mm')
  await expect(page.getByLabel('尺寸', { exact: true })).toHaveValue('圆 35mm')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅、加印刷')
  await expect(page.getByLabel('配件', { exact: true })).toHaveValue('蝴蝶扣')
  await expect(page.getByLabel('电镀要求', { exact: true })).toHaveValue('金')
  await expect(page.getByLabel('说明', { exact: true })).toHaveValue('刻编号和网址；出UPS')
})

test('词典浮层内可滚动，浮层外滚轮不会关闭下拉框', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/order-dict/options', route => route.fulfill({ json: { code: 200, data: {
    version: 'scroll-1', categories: [{ code: 'process', name: '工艺', targetField: 'processRequirements', fieldLabel: '工艺', sortOrder: 40,
      items: Array.from({ length: 30 }, (_, i) => ({ id: 900 + i, zh: '工艺' + String(i + 1).padStart(2, '0'), en: 'craft ' + i, aliases: [], groupName: '基础工艺', sortOrder: i + 1, enabled: true })) }]
  } } }))
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  const btn = trigger(page, '工艺')
  const btnBox = await btn.boundingBox()
  expect(btnBox.height).toBeGreaterThanOrEqual(24)
  await btn.click()
  const panelEl = panel(page)
  const list = page.locator('.dict-list')
  await expect(panelEl).toBeVisible()
  await expect(page.locator('.dict-panel .dict-option')).toHaveCount(0)
  await groupToggle(page, '工艺 · 基础工艺').click()
  await page.mouse.move(20, 300)
  await page.mouse.wheel(0, 240)
  await expect(panelEl).toBeVisible()
  await page.setViewportSize({ width: 1280, height: 720 })
  await expect(panelEl).toBeVisible()
  await list.hover()
  await page.mouse.wheel(0, 260)
  await expect.poll(() => list.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
  await expect(panelEl).toBeVisible()
  await page.getByLabel('搜索选项').fill('工艺25')
  await expect(option(page, '工艺25')).toBeVisible()
  await page.keyboard.press('Enter')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('工艺25')
  await expect(panel(page)).toHaveCount(1)
  await page.getByRole('button', { name: '完成', exact: true }).click()
  await expect(panel(page)).toHaveCount(0)
})

test('词典接口失败时降级为纯文本表单且不产生页面错误', async ({ page }) => {
  await backend(page)
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  await page.route('**/prod-api/mes/order-dict/options', route => route.fulfill({ status: 500, json: { code: 500, msg: '词典服务暂不可用' } }))
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await expect(page.locator('.dict-trigger')).toHaveCount(0)
  await expect(page.locator('.sheet-field input,.sheet-field textarea')).toHaveCount(17)
  await page.getByLabel('客户', { exact: true }).fill('C-01')
  await page.getByLabel('工艺', { exact: true }).fill('仿珐琅')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅')
  expect(errors).toEqual([])
})

test('路线选择只同步工艺和材料，保留原单其他文字', async ({ page }) => {
  await backend(page)
  await routesMock(page)
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await page.getByLabel('工艺', { exact: true }).fill('烤漆 特殊备注')
  await page.getByLabel('材料', { exact: true }).fill('锌合金')
  await expect(page.getByLabel('主工艺',{exact:true})).toHaveValue('')
  await page.getByLabel('主工艺',{exact:true}).selectOption('仿珐琅')
  await expect(page.getByLabel('主工艺',{exact:true})).toHaveValue('仿珐琅')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅 特殊备注')
  await expect(page.getByLabel('材料', { exact: true })).toHaveValue('锌合金')
  await expect(page.getByText('路线预览',{exact:false})).toBeVisible()

  await page.getByLabel('主工艺',{exact:true}).selectOption('烤漆')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('烤漆 特殊备注')
  await page.getByLabel('主工艺',{exact:true}).selectOption('仿珐琅')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('仿珐琅 特殊备注')
})

test('路线材料变更只改写材料字段', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: routeConfig([]) } }))
  await login(page, '/orders/new')
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await page.getByLabel('工艺', { exact: true }).fill('烤漆 保留文字')
  await page.getByLabel('材料', { exact: true }).fill('锌合金')
  await page.getByLabel('制胚材料',{exact:true}).selectOption('铜')
  await expect(page.getByLabel('材料', { exact: true })).toHaveValue('铜')
  await expect(page.getByLabel('工艺', { exact: true })).toHaveValue('烤漆 保留文字')
})

test('开单词典管理页可查询、新增、编辑、停用与合并词条', async ({ page }) => {
  const state = await backend(page)
  const items = [
    { id: 1, categoryCode: 'process', categoryName: '工艺', zhName: '烤漆', enName: 'soft enamel', aliases: [], groupName: '基础工艺', sortOrder: 10, source: '开单参数', enabled: true, remark: '' },
    { id: 2, categoryCode: 'process', categoryName: '工艺', zhName: '仿珐琅', enName: 'hard enamel', aliases: ['珐琅'], groupName: '基础工艺', sortOrder: 20, source: '开单参数', enabled: true, remark: '' }
  ]
  let nextId = 3
  const calls = []
  await page.route('**/prod-api/mes/order-dict/categories', route => route.fulfill({ json: { code: 200, data: [
    ...[['process', '工艺'], ['customer', '客户']].map(([code, name]) => ({ code, name, totalCount: items.filter(x => x.categoryCode === code).length, enabledCount: items.filter(x => x.categoryCode === code && x.enabled).length }))
  ] } }))
  await page.route('**/prod-api/mes/order-dict/items**', async route => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname.replace('/prod-api', '')
    const method = req.method()
    const body = req.postDataJSON ? req.postDataJSON() : null
    calls.push({ path, method, body, query: Object.fromEntries(url.searchParams) })
    const reply = data => route.fulfill({ json: { code: 200, data } })
    if (path === '/mes/order-dict/items' && method === 'GET') {
      const keyword = (url.searchParams.get('keyword') || '').trim()
      const status = url.searchParams.get('status') || 'enabled'
      const category = url.searchParams.get('categoryCode')
      const filtered = items.filter(item => {
        if (category && item.categoryCode !== category) return false
        if (status === 'enabled' && !item.enabled) return false
        if (status === 'disabled' && item.enabled) return false
        if (keyword && !(item.zhName.includes(keyword) || item.customerNumber?.includes(keyword) || (item.aliases || []).some(a => a.includes(keyword)))) return false
        return true
      })
      return reply({ rows: filtered, total: filtered.length, pageNum: 1, pageSize: 25 })
    }
    if (path === '/mes/order-dict/items' && method === 'POST') {
      const created = { id: nextId++, categoryCode: body.categoryCode, categoryName: body.categoryCode === 'customer' ? '客户' : '工艺', zhName: body.zhName, customerNumber: body.customerNumber, enName: body.enName, aliases: body.aliases || [], groupName: body.groupName, sortOrder: body.sortOrder, source: body.source, enabled: body.enabled !== false, remark: body.remark || '' }
      items.push(created)
      return reply(created)
    }
    const idMatch = path.match(/^\/mes\/order-dict\/items\/(\d+)(\/status|\/merge)?$/)
    if (idMatch) {
      const item = items.find(x => x.id === Number(idMatch[1]))
      if (!item) return route.fulfill({ json: { code: 404, msg: '词条不存在' } })
      if (method === 'PUT') { Object.assign(item, { zhName: body.zhName, customerNumber: body.customerNumber, enName: body.enName, aliases: body.aliases || [], groupName: body.groupName, sortOrder: body.sortOrder, source: body.source, enabled: body.enabled !== false, remark: body.remark || '' }); return reply(item) }
      if (idMatch[2] === '/status' && method === 'PATCH') { item.enabled = body.enabled; return reply(item) }
      if (idMatch[2] === '/merge' && method === 'POST') { item.enabled = false; item.remark = '已合并至 烤漆'; return reply({ source: item, target: items.find(x => x.id === body.targetId) }) }
    }
    return route.fulfill({ json: { code: 404, msg: 'Unhandled ' + method + ' ' + path } })
  })
  await login(page, '/order-dict')
  await expect(page.getByRole('heading', { name: '开单词典', exact: true })).toBeVisible()
  await expect(page.locator('.dict-stats')).toContainText('2')
  await expect(page.locator('.el-table__row').filter({ hasText: '烤漆' })).toBeVisible()
  await expect(page.locator('.el-table__row').filter({ hasText: '仿珐琅' })).toContainText('别名：珐琅')

  await page.getByLabel('搜索词条').fill('珐琅')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect.poll(() => calls.some(c => c.path === '/mes/order-dict/items' && c.method === 'GET' && c.query.keyword === '珐琅')).toBe(true)
  await expect(page.locator('.el-table__row').filter({ hasText: '仿珐琅' })).toBeVisible()
  await page.getByRole('button', { name: '重置', exact: true }).click()

  await page.getByRole('button', { name: '新增词条', exact: true }).click()
  const createDialog = page.locator('.el-dialog').filter({ hasText: '新增词条' })
  await expect(createDialog).toBeVisible()
  await createDialog.getByLabel('中文主词').fill('新工艺')
  await createDialog.getByLabel('英文名称').fill('new craft')
  await createDialog.getByLabel('别名').fill('新词、同义词')
  await createDialog.getByRole('button', { name: '保存词条', exact: true }).click()
  await expect.poll(() => calls.filter(c => c.method === 'POST' && c.path === '/mes/order-dict/items').length).toBe(1)
  expect(calls.find(c => c.method === 'POST' && c.path === '/mes/order-dict/items').body).toMatchObject({ categoryCode: 'process', zhName: '新工艺', enName: 'new craft', aliases: ['新词', '同义词'], source: '手工', enabled: true })
  const newRow = page.locator('.el-table__row').filter({ hasText: '新工艺' })
  await expect(newRow).toBeVisible()

  await newRow.getByRole('button', { name: '编辑', exact: true }).click()
  const editDialog = page.locator('.el-dialog').filter({ hasText: '编辑词条' })
  await expect(editDialog).toBeVisible()
  await editDialog.getByLabel('英文名称').fill('craft v2')
  await editDialog.getByRole('button', { name: '保存词条', exact: true }).click()
  await expect.poll(() => calls.filter(c => c.method === 'PUT').length).toBe(1)
  expect(calls.find(c => c.method === 'PUT').body).toMatchObject({ zhName: '新工艺', enName: 'craft v2', aliases: ['新词', '同义词'] })

  await newRow.getByRole('button', { name: '合并', exact: true }).click()
  const mergeDialog = page.locator('.el-dialog').filter({ hasText: '合并词条' })
  await expect(mergeDialog).toBeVisible()
  await mergeDialog.locator('.el-select').click()
  await page.locator('.el-select-dropdown__item:visible').filter({ hasText: '烤漆' }).click()
  await mergeDialog.getByRole('button', { name: '合并', exact: true }).click()
  await page.getByRole('button', { name: '确认合并', exact: true }).click()
  await expect.poll(() => calls.filter(c => c.method === 'POST' && c.path.endsWith('/merge')).length).toBe(1)
  expect(calls.find(c => c.path.endsWith('/merge')).body).toEqual({ targetId: 1, remark: '' })
  await expect(mergeDialog).toBeHidden()
  await expect(page.locator('.el-table__row').filter({ hasText: '新工艺' })).toHaveCount(0)

  await page.locator('.dict-main .toolbar .el-select').click()
  await page.locator('.el-select-dropdown__item:visible').filter({ hasText: '全部' }).click()
  const mergedRow = page.locator('.el-table__row').filter({ hasText: '新工艺' })
  await expect(mergedRow).toBeVisible()
  await expect(mergedRow.getByRole('button', { name: '合并', exact: true })).toBeDisabled()

  const otherRow = page.locator('.el-table__row').filter({ hasText: '仿珐琅' })
  await otherRow.locator('.el-switch').click()
  await expect.poll(() => calls.filter(c => c.method === 'PATCH').length).toBe(1)
  expect(calls.find(c => c.method === 'PATCH').body).toEqual({ enabled: false })
  await expect(otherRow.locator('.el-switch')).not.toHaveClass(/is-checked/)
  expect(state.requests.some(r => r.authorization && r.authorization.includes('fixture-token'))).toBe(true)

  await page.locator('.cat-item').filter({ hasText: '客户' }).click()
  await page.getByRole('button', { name: '新增词条', exact: true }).click()
  await createDialog.getByLabel('客户名称', { exact: true }).fill('测试客户')
  await createDialog.getByLabel('客户编号', { exact: true }).fill('0508')
  await createDialog.getByRole('button', { name: '保存词条', exact: true }).click()
  const customerRow = page.locator('.el-table__row').filter({ hasText: '测试客户' })
  await expect(customerRow).toContainText('编号 0508')
  await customerRow.getByRole('button', { name: '编辑', exact: true }).click()
  await expect(editDialog.getByLabel('客户编号', { exact: true })).toHaveValue('0508')
  await editDialog.getByLabel('客户编号', { exact: true }).fill('0609')
  await editDialog.getByRole('button', { name: '保存词条', exact: true }).click()
  await expect(customerRow).toContainText('编号 0609')
  await page.getByLabel('搜索词条').fill('0609')
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(customerRow).toBeVisible()
})
