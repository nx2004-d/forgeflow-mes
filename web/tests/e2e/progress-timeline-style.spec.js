import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('timeline is legible alongside current stage',async({page})=>{
 const state=await backend(page);state.events.push({eventId:2,eventType:'HANDOFF_READY',stageId:1,attemptNo:1,fromStatus:'BLOCKED',toStatus:'WAIT_RECEIVE',actorUserId:1,source:'SYSTEM',createdAt:'2026-11-02 10:53:29'})
 await login(page,'/orders/100?tab=progress');await expect(page.locator('.timeline-entry')).toHaveCount(2)
 await expect(page.locator('.timeline-entry').nth(1)).toContainText('移交待接收')
 await page.setViewportSize({width:390,height:840});await expect(page.locator('.timeline-entry').first()).toBeVisible()
 expect(await page.locator('.timeline-panel').evaluate(e=>e.scrollWidth-e.clientWidth)).toBe(0)
 await expect(page.locator('.timeline-entry').nth(1)).toContainText('制模')
})
