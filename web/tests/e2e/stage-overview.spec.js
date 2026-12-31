import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('many stages wrap across rows with a clear current step',async({page})=>{
 const state=await backend(page)
 state.order.stages=Array.from({length:20},(_,i)=>({...state.order.stages[1],stageId:i+1,seqNo:i+1,workshopNameSnapshot:'工序 '+(i+1),receivedAt:i===0?'2026-11-02 08:00':null}))
 await page.setViewportSize({width:1440,height:900});await login(page,'/orders/100?tab=progress')
 const grid=page.getByRole('list',{name:'生产工序'}),items=grid.locator(':scope > li')
 await expect(items).toHaveCount(20);await expect(grid.locator('[aria-current="step"]')).toContainText('工序 1')
 await expect(items.first()).toContainText('2026-11-02 08:00')
 await expect(items.nth(1).locator('dt')).toHaveText(['接收时间','完成时间'])
 await expect(items.nth(1).locator('dd')).toHaveText(['—','—'])
 expect((await items.nth(2).boundingBox()).y).toBe((await items.first().boundingBox()).y)
 for(const width of [768,390]){await page.setViewportSize({width,height:900});expect(await grid.evaluate(el=>el.scrollWidth-el.clientWidth)).toBe(0)}
})
