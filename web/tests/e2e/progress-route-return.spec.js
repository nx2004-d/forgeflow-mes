import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test('返工审批和退回确认以当前工序为准，旧轮次只留在时间线', async ({page}) => {
  const {order,events,actionBodies}=await backend(page,{readonly:true,permissions:['badge:progress:board','mes:pro:workorder:query']})
  const [target,source]=order.stages
  Object.assign(target,{stageStatus:'DONE',completedAt:'2026-12-18 10:00:00'})
  source.stageStatus='ROUTE_HOLD'
  Object.assign(order,{flowStatus:'ON_HOLD',currentStageId:2,currentStage:source,pendingReworkStageId:1,progressPercent:25})
  events.push({eventId:2,eventType:'STAGE_COMPLETED',stageId:1,attemptNo:1,toStatus:'DONE',createdAt:target.completedAt})
  const photo={photoId:12,stageId:1,attemptNo:1,originalFilename:'old.png',contentUrl:'/mes/orders/100/stage-photos/12/content'}
  await page.route('**/prod-api/mes/orders/100/stage-photos',r=>r.fulfill({json:{code:200,data:[photo]}}))

  await login(page,'/progress/board')
  const row=page.locator('tr').filter({hasText:'100001'})
  await expect(row).toContainText('申请退回至制模')
  await expect(row).toContainText('胚件')
  await page.goto('/orders/100?tab=progress')
  const current=page.locator('.flow-grid > [aria-current=step]')
  await expect(current).toContainText('胚件')
  await expect(page.locator('.detail-status-value')).toHaveText('返工待审批')
  await expect(page.locator('.progress-content')).toContainText('申请退回至制模')

  Object.assign(order,{pendingReworkStageId:null,returnStageId:1})
  await page.getByRole('button',{name:'刷新进度与照片'}).click()
  await expect(page.locator('.detail-status-value')).toHaveText('待确认整单退回')
  await expect(current).toContainText('胚件')
  await page.goto('/progress/board')
  await expect(row).toContainText('待确认整单退回')
  await expect(row).toContainText('胚件')

  Object.assign(target,{stageStatus:'WAIT_RECEIVE',attemptNo:2,completedAt:null})
  Object.assign(source,{stageStatus:'BLOCKED',attemptNo:2})
  Object.assign(order,{flowStatus:'ACTIVE',currentStageId:1,currentStage:target,returnStageId:null,progressPercent:0})
  events.push({eventId:3,eventType:'REWORK_RESET',stageId:1,attemptNo:2,toStatus:'WAIT_RECEIVE'})
  await page.evaluate(()=>window.dispatchEvent(new Event('focus')))
  await expect(row).toContainText('制模')
  await expect(row).toContainText('待接收')
  await expect(row).toContainText('第 2 轮')
  await expect(row).not.toContainText('待确认整单退回')
  await row.getByRole('button',{name:'查看全流程图'}).click()
  const gallery=page.getByRole('dialog',{name:'全流程进度图与工序照片'})
  const returned=gallery.locator('[aria-current=step]')
  await expect(returned).toContainText('制模')
  await expect(returned).toContainText('本轮暂无照片')
  await expect(gallery).not.toContainText('old.png')
  await expect(current).toContainText('第 2 轮')
  await expect(current).toHaveAttribute('data-state','WAIT_RECEIVE')
  await expect(current.locator('.flow-times dd').last()).toHaveText('—')
  await expect(page.locator('.timeline-entry').filter({hasText:'部门完工'})).toContainText('第 1 轮')
  await expect(page.locator('.timeline-entry').filter({hasText:'进入返工新轮次'})).toContainText('第 2 轮')
  expect(actionBodies).toHaveLength(0)
})

test('撤回批准后恢复原工序，其他路线暂停不显示返工信息',async ({page})=>{
  const {order,events}=await backend(page,{readonly:true})
  const source=order.stages[1]
  source.stageStatus='ROUTE_HOLD'
  Object.assign(order,{flowStatus:'ON_HOLD',currentStageId:2,currentStage:source,returnStageId:1})
  events.push({eventId:2,eventType:'ROUTE_APPROVE',stageId:2,attemptNo:1})
  await login(page,'/orders/100?tab=progress')
  const status=page.locator('.detail-status-value')
  const refresh=page.getByRole('button',{name:'刷新进度与照片'})
  await expect(status).toHaveText('待确认整单退回')
  await expect(page.locator('.flow-handoff-notice')).toContainText('已批准退回至制模')

  Object.assign(order,{flowStatus:'ACTIVE',returnStageId:null})
  source.stageStatus='IN_PROGRESS'
  events.push({eventId:3,eventType:'ROUTE_REVOKE_RETURN',stageId:2,attemptNo:1})
  await refresh.click()
  await expect(status).toHaveText('生产中')
  await expect(page.locator('.flow-grid > [aria-current=step]')).toContainText('胚件')
  await expect(page.locator('.flow-handoff-notice')).toHaveCount(0)
  await expect(page.locator('.timeline-panel')).toContainText('撤回整单退回批准')

  order.flowStatus='ON_HOLD'
  source.stageStatus='ROUTE_HOLD'
  await refresh.click()
  await expect(status).toHaveText('路线待处理')
  await expect(page.locator('.flow-handoff-notice')).toHaveCount(0)
})
