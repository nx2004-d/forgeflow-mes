import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('current step is highlighted and follows production progress',async({page})=>{
 await backend(page);await login(page,'/orders/100?tab=progress')
 const cards=page.locator('.flow-grid li'),current=page.locator('.flow-grid li[aria-current="step"]')
 await expect(current).toHaveCount(1);await expect(current).toContainText('制模');await expect(current.getByText('当前工序')).toBeVisible()
 const color=await current.evaluate(e=>getComputedStyle(e).backgroundColor),other=await cards.nth(1).evaluate(e=>getComputedStyle(e).backgroundColor);expect(color).not.toBe(other)
 await page.setViewportSize({width:390,height:840});await expect(current.getByText('当前工序')).toBeVisible();expect(await page.locator('.flow-grid').evaluate(e=>e.scrollWidth-e.clientWidth)).toBe(0)
 for(const action of ['接收并开始','完成本部门']){await page.getByRole('button',{name:action,exact:true}).click();await page.getByRole('button',{name:'确认操作',exact:true}).click();await expect(page.getByRole('dialog')).toBeHidden()}
 await expect(current).toHaveCount(1);await expect(current).toContainText('胚件');await expect(cards.first().getByText('当前工序')).toHaveCount(0)
})
