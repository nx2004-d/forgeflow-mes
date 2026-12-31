import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

test('手机快捷导航仅显示已授权入口，工作台筛选不加载未授权图稿', async ({ page }) => {
  const state=await backend(page,{permissions:['mes:pro:workorder:list']})
  await page.setViewportSize({width:390,height:844})
  await login(page,'/')
  const nav=page.getByRole('navigation',{name:'快捷导航'})
  await expect(nav.getByRole('link')).toHaveText(['工作台','生产订单','车间任务'])
  await expect(page.locator('.board-list article')).toHaveCount(1)
  await page.getByRole('button',{name:'生产中',exact:true}).click()
  await expect(page.locator('.board-list article')).toHaveCount(0)
  await page.getByRole('button',{name:'待接收',exact:true}).click()
  await expect(page.locator('.board-list article')).toHaveCount(1)
  await nav.getByRole('link',{name:'生产订单'}).click()
  await expect(page.locator('.order-line')).toHaveCount(1)
  expect(state.requests.some(r=>r.path.includes('/artworks'))).toBe(false)
  await nav.getByRole('link',{name:'车间任务'}).click()
  await expect(nav.getByRole('link')).toHaveText(['工作台','生产订单','车间任务'])
  await expect(nav.getByRole('link',{name:'车间任务'})).toHaveAttribute('aria-current','page')
  await page.setViewportSize({width:1280,height:800})
  await expect(nav).toHaveCount(0)
})

test('手机四个主页面保留固定底栏，顶部菜单跟随当前页面展开', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/coordination/summary', route =>
    route.fulfill({json:{code:200,data:{admin:true,pending:0}}}))
  await page.setViewportSize({width:390,height:844})
  await login(page,'/')

  const shortcuts=page.getByRole('navigation',{name:'快捷导航'})
  const mainNav=page.getByRole('navigation',{name:'主导航'})
  const menu=page.getByRole('button',{name:'功能菜单'})
  const production=mainNav.getByRole('button',{name:'生产管理',exact:true})
  const orders=mainNav.getByRole('button',{name:'订单管理',exact:true})

  async function checkShortcuts(current) {
    await expect(shortcuts).toBeVisible()
    await expect(shortcuts).toHaveCSS('position','fixed')
    await expect(shortcuts).toHaveCSS('bottom','0px')
    await expect(shortcuts.getByRole('link')).toHaveText(['工作台','生产订单','车间任务','进度看板'])
    await expect(shortcuts.locator('a[aria-current="page"]')).toHaveText(current)
  }

  await checkShortcuts('工作台')
  await shortcuts.getByRole('link',{name:'生产订单',exact:true}).click()
  await expect(page).toHaveURL(/\/orders$/)
  await checkShortcuts('生产订单')
  await shortcuts.getByRole('link',{name:'车间任务',exact:true}).click()
  await expect(page).toHaveURL(/\/workshop$/)
  await checkShortcuts('车间任务')

  await menu.click()
  await expect(production).toHaveAttribute('aria-expanded','true')
  await expect(mainNav.locator('a[aria-current="page"]')).toHaveText('车间任务')
  await mainNav.getByRole('link',{name:'进度看板',exact:true}).click()
  await expect(page).toHaveURL(/\/progress\/board$/)
  await expect(menu).toHaveAttribute('aria-expanded','false')
  await checkShortcuts('进度看板')

  await menu.click()
  await expect(production).toHaveAttribute('aria-expanded','true')
  const currentBoard=mainNav.getByRole('link',{name:'进度看板',exact:true})
  await expect(currentBoard).toHaveAttribute('aria-current','page')
  await currentBoard.click()
  await expect(menu).toHaveAttribute('aria-expanded','false')
  await menu.click()
  await expect(production).toHaveAttribute('aria-expanded','true')
  await expect(currentBoard).toHaveAttribute('aria-current','page')

  await shortcuts.getByRole('link',{name:'生产订单',exact:true}).click()
  await expect(menu).toHaveAttribute('aria-expanded','false')
  await checkShortcuts('生产订单')
  await menu.click()
  await expect(orders).toHaveAttribute('aria-expanded','true')
  await expect(production).toHaveAttribute('aria-expanded','false')
  await expect(mainNav.locator('a[aria-current="page"]')).toHaveText('生产订单')
})

test('管理首页展示接口汇总和工序积压，切换关注类型不扩大图稿授权',async({page})=>{
  const state=await backend(page,{permissions:['mes:route:manage','mes:pro:workorder:list']})
  const success=data=>route=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/coordination/summary',success({admin:true,pending:0}))
  await page.route('**/prod-api/mes/coordination/cases?*',success({rows:[],total:0}))
  await page.route('**/prod-api/mes/workshop/overview?*',success({
    received:{orders:12,pieces:400},packed:{orders:5,pieces:150},shipped:{orders:2,pieces:70},
    quality:{rejected:1,inspected:30},asOf:'2026-12-21 09:00:00',counts:{ISSUE:1,DUE:0,LATE:0},
    backlog:[{name:'电镀',orders:2,code:'TEST'}],rows:[{orderId:9,refId:2,serialNo:'100009',stageName:'电镀'}]
  }))
  await login(page,'/')
  await expect(page.locator('.mh-stats')).toContainText('150')
  await expect(page.locator('.mh-bar')).toContainText('电镀')
  await page.getByRole('button',{name:/生产异常/}).click()
  await expect(page.locator('.mh-task')).toContainText('100009')
  for (const width of [1366,390,320]) {
    await page.setViewportSize({width,height:844})
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  }
  expect(state.requests.some(r=>r.path.includes('/artworks'))).toBe(false)
})

test('首页生产异常联动各返工状态，先进入对应异常清单再查看申请',async({page})=>{
  await backend(page)
  await page.setViewportSize({width:390,height:844})
  const success=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/coordination/summary',r=>success(r,{admin:true,pending:0}))
  await page.route('**/prod-api/mes/coordination/cases?*',r=>success(r,{rows:[],total:0}))
  let status='PENDING'
  const issue={kind:'ROUTE',orderId:24,refId:3,serialNo:'100017',stageName:'上色样品品检',quantity:60,
    note:'样品色号偏深',owner:'上色管理员(demo_color)',sourceName:'上色样品品检',targetName:'上色过程',receiverName:'上色管理员(demo_color)'}
  const request={workorderId:24,requestId:3,serialNo:'100017',sourceName:issue.sourceName,targetName:issue.targetName,
    reason:issue.note,receiverName:issue.receiverName,quantity:60}
  let focused=false
  await page.route('**/prod-api/mes/routes/rework-workbench*',r=>{
    if(new URL(r.request().url()).pathname.endsWith('/counts')) return success(r,{pending:status==='PENDING'?1:0})
    const id=new URL(r.request().url()).searchParams.get('requestId')
    focused ||= id==='3'
    return success(r,{canManage:true,counts:{[status]:1},pending:status==='PENDING'?1:0,total:1,rows:[{...request,status,canReview:status==='PENDING'}]})
  })
  await page.route('**/prod-api/mes/workshop/overview?*',r=>{
    const rows=status==='DONE'?[]:[{...issue,reworkStatus:status}]
    return success(r,{received:{orders:1,pieces:60},packed:{orders:0,pieces:0},shipped:{orders:0,pieces:0},
      quality:{rejected:0,inspected:0},asOf:'2026-12-22 11:00:00',page:1,total:rows.length,pageSize:25,
      counts:{ISSUE:rows.length,DUE:0,LATE:0,SHIFT:0,TRACK:1},backlog:[],rows})
  })
  await login(page,'/')
  const tab=page.getByRole('button',{name:/生产异常/})
  const item=page.locator('.mh-task')
  await expect(tab).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.manager-home .rework-entry')).toHaveCount(0)
  const topEntry=page.locator('header .rework-inbox')
  await expect(topEntry).toHaveCount(0)
  await expect(item.getByRole('link',{name:/查看/})).toHaveAttribute('href','/workshop?lane=ISSUE&search=100017')
  for (const [state,label] of [['PENDING','待审批'],['WAIT_RETURN','待退回'],['WAIT_RECEIVE','待签收'],['IN_PROGRESS','返工中'],['WAIT_REINSPECT','待复检']]) {
    status=state
    await page.evaluate(()=>window.dispatchEvent(new Event('focus')))
    await expect(item).toContainText('整单返工 · '+label)
    await expect(tab).toHaveText('生产异常 1')
    await expect(tab).toHaveAttribute('aria-pressed','true')
    await expect(item).toContainText('样品色号偏深')
    await expect(item).toContainText('上色管理员(demo_color)')
  }
  await item.getByRole('link',{name:/查看/}).click()
  await expect(page).toHaveURL(/\/workshop\?lane=ISSUE&search=100017$/)
  await expect(page.getByRole('searchbox',{name:'按流水号或工单号查询'})).toHaveValue('100017')
  await expect(page.locator('.ws-item')).toContainText('整单返工 · 待复检')
  const link=page.locator('.ws-item').getByRole('link',{name:'查看返工',exact:true})
  await expect(link).toHaveAttribute('href',/requestId=3/)
  status='DONE'
  await link.click()
  await expect(page.locator('.rw-card')).toContainText('本轮返工已完成')
  expect(focused).toBe(true)
  await page.getByRole('link',{name:'查看全部返工任务 ›'}).click()
  await expect(page.getByRole('navigation',{name:'返工状态'})).toBeVisible()
  await page.goto('/')
  await page.getByRole('button',{name:/生产异常/}).click()
  await expect(page.getByRole('button',{name:/生产异常/})).toHaveText('生产异常 0')
  await expect(page.locator('.mh-task')).toHaveCount(0)
  await expect(page.getByText('暂无待处理生产异常')).toBeVisible()
  await expect(topEntry).toHaveCount(0)
})
