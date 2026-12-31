import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
for(const allowed of [true,false]){
 test('unified order header: create permission '+allowed,async({page})=>{
  await backend(page,allowed?{}:{permissions:['mes:pro:workorder:list']})
  await login(page,'/orders')
  const header=page.locator('header.topbar')
  await expect(header.getByRole('heading',{name:'生产订单管理'})).toBeVisible()
  await expect(page.locator('.orders-page .core-head,.orders-page .core-breadcrumb')).toHaveCount(0)
  const create=header.getByRole('link',{name:'创建订单'})
  await expect(create).toHaveCount(allowed?1:0)
  if(allowed){await page.setViewportSize({width:390,height:840});await expect(page.locator('.sidebar').getByRole('button',{name:'退出登录'})).toBeVisible();expect(await header.evaluate(h=>h.scrollWidth-h.clientWidth)).toBe(0);await create.click();await expect(page).toHaveURL(/orders\/new$/)}
 })
}

test('account and logout stay together in the sidebar',async({page})=>{
 await backend(page,{})
 await login(page,'/orders')
 const sidebar=page.locator('.sidebar'), account=sidebar.locator('.sidebar-account'), brand=sidebar.locator('.brand')
 await expect(account.getByRole('button',{name:'退出登录'})).toBeVisible()
 await expect(page.locator('header.topbar').getByRole('button',{name:'退出登录'})).toHaveCount(0)
 await expect(sidebar.getByText('让每一次交接')).toHaveCount(0)
 const desktop=await account.boundingBox(), nav=await sidebar.locator('nav').boundingBox()
 expect(desktop.y).toBeGreaterThan(nav.y+nav.height)
 await page.setViewportSize({width:390,height:840})
 await expect(account.getByRole('button',{name:'退出登录'})).toBeVisible()
 expect(await sidebar.evaluate(e=>e.scrollWidth-e.clientWidth)).toBe(0)
 expect((await account.boundingBox()).y).toBeGreaterThan((await brand.boundingBox()).y)
})

test('协作管理角色按生产顺序显示已授权工作台，不能通过菜单或直链进入上色', async ({ page }) => {
  await backend(page, {})
  await page.route('**/prod-api/getInfo', route => route.fulfill({ json: {
    code: 200, user: { userId: 7, userName: 'fixture' }, roles: ['admin'], permissions: ['*:*:*'],
  } }))
  await login(page, '/orders')
  await expect(page.getByRole('navigation', { name: '主导航' }).getByRole('link')).toHaveText([
    '工作台', '异常处理', '车间任务', '生产预警', '生产订单', '进度看板', '质量中心', '刻模报工', '冲压品检', '电镀工作台',
    '印刷订单', '包装品检', '出货', '出货提醒', '系统管理', '部门与员工', '角色权限', '生产工序', '旧订单查询', '路线模板',
  ])
  const coloring=[]
  page.on('request',r=>{if(r.url().includes('/api/coloring/'))coloring.push(r.url())})
  await page.goto('/coloring')
  await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
  expect(coloring).toEqual([])
})

test('管理员从系统管理切到路线模板，从看板进入订单时展开生产管理', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/getInfo', route => route.fulfill({ json: {
    code: 200, user: { userId: 1, userName: 'fixture-admin' }, roles: ['admin'], permissions: ['*:*:*'],
  } }))
  await page.route('**/prod-api/mes/coordination/summary', route => route.fulfill({ json: { code: 200, data: { admin: true, pending: 0 } } }))
  await page.route('**/prod-api/mes/routes/config', route => route.fulfill({ json: { code: 200, data: { canManage: true, templates: [], presets: [], departments: [] } } }))
  await login(page, '/system-management')
  const nav = page.getByRole('navigation', { name: '主导航' })
  await expect(page.locator('.system-entry-grid .system-entry')).toHaveCount(5)
  await expect(nav.locator('.subnav').getByRole('link')).toHaveText([
    '部门与员工', '岗位默认权限', '角色权限', '生产工序', '路线模板', '开单词典',
  ])
  await nav.getByRole('link', { name: '路线模板' }).click()
  await expect(page.getByRole('button', { name: '新增模板' })).toBeVisible()
  await expect(nav.getByRole('button', { name: '系统管理' })).toHaveAttribute('aria-expanded', 'true')
  await page.goto('/orders/100?tab=progress&from=board')
  await expect(nav.getByRole('button', { name: '生产管理' })).toHaveAttribute('aria-expanded', 'true')
  await expect(nav.getByRole('link',{name:'上色作业'})).toBeVisible()
  await expect(nav.getByRole('link', { name: '进度看板' })).toBeVisible()
  await expect(nav.getByRole('link', { name: '生产路线', exact: true })).toHaveCount(0)
})
