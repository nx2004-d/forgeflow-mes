import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('stage and timeline dates show Shanghai time to the minute without overflow',async({page})=>{
 const state=await backend(page)
 state.order.stages[0].receivedAt='2026-11-06T09:25:30.000+08:00'
 state.order.stages[0].completedAt='2026-11-06T02:50:49.000Z'
 state.events=[{eventId:1,eventType:'RECEIVED_STARTED',stageId:1,createdAt:'2026-11-06T09:25:30.000+08:00'},
  {eventId:2,eventType:'STAGE_COMPLETED',stageId:1,createdAt:'2026-11-06 10:50:49'}]
 await login(page,'/orders/100?tab=progress')
 const stages=page.getByRole('list',{name:'生产工序'}).locator(':scope > li')
 const first=stages.first()
 await expect(first.locator('.flow-times dd').nth(0)).toHaveText('2026-11-06 09:25')
 await expect(first.locator('.flow-times dd').nth(1)).toHaveText('2026-11-06 10:50')
 await expect(stages.nth(1).locator('.flow-times dd').first()).toHaveText('—')
 await expect(page.locator('.el-timeline-item__timestamp').nth(0)).toHaveText('2026-11-06 09:25')
 await expect(page.locator('.el-timeline-item__timestamp').nth(1)).toHaveText('2026-11-06 10:50')
 for(const width of [1440,390]){
  await page.setViewportSize({width,height:900})
  expect(await first.locator('.flow-times').evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
 }
})
