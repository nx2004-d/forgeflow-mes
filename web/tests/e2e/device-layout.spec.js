import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

test('手机菜单、查询及电脑表格切换保留查单条件和岗位权限', async ({page}) => {
  const state = await backend(page,{permissions:['mes:pro:workorder:list']})
  await page.setViewportSize({width:390,height:844})
  await page.route('**/prod-api/mes/coordination/summary', route => route.fulfill({json:{code:200,data:{admin:false,pending:2}}}))
  await login(page,'/orders')
  const menu=page.getByRole('button',{name:'功能菜单'})
  await expect(page.locator('.order-line')).toHaveCount(1)
  await expect(page.locator('.sidebar .case-inbox')).toContainText('督办核对2')
  await expect(page.getByRole('navigation',{name:'主导航'})).toBeHidden()
  await menu.click()
  await expect(page.getByRole('link',{name:'旧订单查询'})).toBeVisible()
  await expect(page.getByRole('link',{name:'角色权限'})).toHaveCount(0)
  await page.keyboard.press('Escape')
  await expect(menu).toHaveAttribute('aria-expanded','false')
  await page.getByLabel('搜索流水号或 PO').fill('100001')
  await page.getByRole('button',{name:'筛选'}).click()
  await page.getByLabel('产品',{exact:true}).fill('TEST')
  await page.getByRole('button',{name:'应用筛选'}).click()
  await expect(page.getByLabel('产品',{exact:true})).toBeHidden()
  await page.locator('.order-line summary').click()
  await expect(page.locator('.order-line dl')).toContainText('电镀')
  await expect(page.locator('.order-line')).not.toContainText('产品')
  await expect(page.locator('.order-line dl')).not.toContainText('单价')
  await expect(page.locator('.art-cell')).toHaveCount(0)
  await page.setViewportSize({width:320,height:760})
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  const queries=()=>state.requests.filter(r=>r.path==='/mes/orders').length
  await expect.poll(queries).toBe(2)
  await page.setViewportSize({width:1366,height:768})
  await expect(page.locator('.spreadsheet-orders')).toBeVisible()
  await expect(page.locator('.topbar .case-inbox')).toContainText('督办核对2')
  await expect(page.getByLabel('产品',{exact:true})).toHaveValue('TEST')
  await expect(page.getByLabel('搜索流水号或 PO')).toHaveValue('100001')
  await page.getByTitle('收起导航').click()
  await expect(page.locator('.sidebar')).toBeHidden()
  await page.getByTitle('展开导航').click()
  await expect(page.locator('.sidebar')).toBeVisible()
  expect(queries()).toBe(2)
})

test('手机生产订单突出类型、状态和两项日期，展开保留状态原因，电脑仍有原字段',async({page})=>{
  await backend(page)
  const rows=['ACTIVE','ON_HOLD','CLOSED','PREPARE','WAIT_CLOSE'].map((displayStatus,i)=>({
    workorderId:100+i,serialNo:String(621121+i),displayStatus,flowStatus:'ACTIVE',businessOrderType:i?'大货':'样品',
    productName:'徽章',packagingRequirements:'独立装',orderDate:'2026-12-18',requestDate:i?'2026-12-24':null,
    designNo:'S123456',quantity:200,finance:{unitPrice:0}
  }))
  await page.route('**/prod-api/mes/orders?*',r=>r.fulfill({json:{code:200,data:{rows,total:rows.length}}}))
  await page.setViewportSize({width:320,height:760})
  await login(page,'/orders')
  const cards=page.locator('.order-line')
  await expect(cards.locator('.order-type')).toHaveText(['样','大','大','大','大'])
  await expect(cards.locator('.order-state')).toHaveText(['生产中','异常','结束','草稿','生产完成，待核对发货'])
  for(const [index,tone] of ['active','exception','ended'].entries()){
    await expect(cards.nth(index).locator('.order-state')).toHaveClass('order-state '+tone)
  }
  await expect(cards.first().getByRole('link')).toHaveAttribute('href','/orders/100')
  await expect(cards.first()).toContainText('交期 —')
  await expect(cards.nth(1)).toContainText('下单 12/18')
  await expect(cards.nth(1)).toContainText('交期 12/24')
  await expect(cards.nth(2).getByRole('button',{name:'续订'})).toBeVisible()
  await cards.nth(1).locator('summary').click()
  await expect(cards.nth(1).locator('dl')).toContainText('返工待审批')
  await expect(cards.nth(1).locator('dl')).toContainText('单价0')
  await expect(cards.nth(1)).not.toContainText(/包装|产品|独立装|徽章/)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  await page.setViewportSize({width:1366,height:768})
  for(const text of ['样品','徽章','独立装','2026-12-18','2026-12-24']){
    await expect(page.locator('.spreadsheet-orders')).toContainText(text)
  }
})
