import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jV2kAAAAASUVORK5CYII=', 'base64')

test('desktop refresh reads new mould photos and the production state in the open order', async ({ page }) => {
  const state = await backend(page)
  const mould = state.order.stages[0]
  mould.workshopCodeSnapshot = 'FORGEFLOW-N002'
  const photos = []
  await page.route('**/prod-api/mes/orders/100/stage-photos', route => route.fulfill({ json:{ code:200, data:photos } }))
  await page.route(/\/prod-api\/mes\/orders\/100\/stage-photos\/42\/content\?thumbnail=true$/, route => route.fulfill({ contentType:'image/png', body:png }))

  await login(page, '/orders/100?tab=progress')
  const stageList = page.getByRole('list', { name:'生产工序' })
  await expect(stageList.locator('[aria-current=step]')).toContainText('制模')
  await expect(page.locator('.detail-status-value')).toHaveText('生产中')
  await expect(stageList.getByText('首件已复核')).toHaveCount(0)

  // Simulate a remote phone upload and report committed after this page opened.
  photos.push({ photoId:42, stageId:mould.stageId, attemptNo:1, slot:'front', remark:'首件已复核',
    originalFilename:'mould.png', contentUrl:'/mes/orders/100/stage-photos/42/content' })
  mould.stageStatus = 'DONE'
  const next = state.order.stages[1]
  next.stageStatus = 'WAIT_RECEIVE'
  state.order.currentStage = next
  state.order.currentStageId = next.stageId
  state.order.progressPercent = 25
  state.order.version++
  state.events.push({ eventId:2, eventType:'STAGE_COMPLETED', stageId:mould.stageId, fromStatus:'IN_PROGRESS',
    toStatus:'DONE', createdAt:'2026-11-23 15:30:00' })

  await page.getByRole('button', { name:/刷新(?:工序照片|进度与照片)/ }).click()
  await expect(stageList.getByText('备注：首件已复核')).toBeVisible()
  await expect(stageList.getByRole('img', { name:'正模 第1轮照片' })).toBeVisible()
  await expect(stageList.locator('[aria-current=step]')).toContainText('胚件')
  await expect(page.locator('.el-timeline')).toContainText('部门完工')

  // A return to the open window also refreshes the parent status.
  state.order.flowStatus = 'WAIT_CLOSE'
  state.order.currentStage = null
  state.order.currentStageId = null
  await page.evaluate(() => window.dispatchEvent(new Event('focus')))
  await expect(page.locator('.detail-status-value')).toHaveText('生产完成，待核对发货')
  await expect(stageList.locator('[aria-current=step]')).toHaveCount(0)
  expect(state.actionBodies).toHaveLength(0)
})
