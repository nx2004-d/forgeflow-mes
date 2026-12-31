import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('restores artwork before mould photos without moving the current stage',async({page})=>{
 const state=await backend(page)
 const names=['黑白稿','模具照片','冲压品检','电镀前','电镀后','上色过程','上色打样过程','上色打样样品','印刷样品','去印刷','印刷回','包装品检','出货']
 state.order.stages=names.map((name,i)=>({stageId:1000+i,seqNo:i+1,workshopId:1000+i,workshopNameSnapshot:name,stageStatus:['SKIPPED','WAIT_RECEIVE'][i]||'BLOCKED',attemptNo:1}))
 state.order.currentStageId=1001
 state.events=[{eventId:1,eventType:'HANDOFF_READY',stageId:1,stageName:'刻模',toStatus:'WAIT_RECEIVE',source:'SYSTEM',createdAt:'2026-11-05 10:00'},
  {eventId:2,eventType:'FLOW_RECONFIGURED',stageId:1000,stageName:'黑白稿',toStatus:'WAIT_RECEIVE',source:'SYSTEM',createdAt:'2026-11-05 11:00'}]
 await login(page,'/orders/100?tab=progress')
 const steps=page.getByRole('list',{name:'生产工序'})
 const stages=steps.locator(':scope > li')
 await expect(stages).toHaveCount(13)
  await expect(stages.nth(10)).toContainText('印刷回')
  await expect(stages.nth(11)).toContainText('包装品检')
  await expect(steps).not.toContainText('大货照片')
 await expect(stages.first()).toContainText('黑白稿')
 await expect(stages.first()).toContainText('已跳过')
 await expect(stages.nth(1)).toContainText('模具照片')
 await expect(stages.nth(1)).toHaveAttribute('aria-current','step')
 await expect(page.locator('.timeline-panel')).toContainText('刻模')
 await expect(page.locator('.timeline-panel')).toContainText('更新生产节点')
 await expect(page.getByRole('link',{name:'圆模比对'})).toHaveCount(0)
 await page.goto('/mould-review')
 await expect(page.getByRole('heading',{name:'圆模比对'})).toHaveCount(0)
})
