import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures.js'

const reply = (route, data) => route.fulfill({ json:{ code:200, data } })
const url = '/orders/100?tab=progress'

function stage(stageId, code, name, stageStatus) {
  return { stageId, seqNo:stageId, attemptNo:1, workshopCodeSnapshot:code, workshopNameSnapshot:name, stageStatus }
}

const sending = stage(16, 'FORGEFLOW-N016', '去印刷', 'IN_PROGRESS')
const returning = stage(17, 'FORGEFLOW-N017', '印刷回', 'IN_PROGRESS')

test('asks for the real dispatch quantity only when approving a return with missing native dispatch', async ({ page }) => {
  test.skip(process.env.VITE_ENABLE_STAGE_HANDOFF !== 'true', 'Requires formal stage handoff')
  const state = await backend(page)
  Object.assign(state.order, { stages:[sending, returning], currentStageId:17, currentStage:returning })
  const exception = { receiptId:49, sourceStageId:16, targetStageId:17, quantity:7, reference:'RETURN-FIXTURE',
    status:'PENDING', canApprove:true, requiresPrintingSourceQuantity:true }
  const snapshot = { orderId:100, enabled:true, stages:[
    { ...sending, workshopCode:sending.workshopCodeSnapshot, workshopName:sending.workshopNameSnapshot,
      canViewMakeup:true, makeupPendingCount:1, isFirstStage:true },
    { ...returning, workshopCode:returning.workshopCodeSnapshot, workshopName:returning.workshopNameSnapshot }
  ], exceptionReceipts:[exception] }
  const actions = []
  await page.route('**/prod-api/mes/stage-handoffs/orders/100', route => reply(route,snapshot))
  await page.route('**/prod-api/mes/stage-handoffs/orders/100/actions/approve-exception', route => {
    actions.push(route.request().postDataJSON())
    exception.status = 'APPROVED'
    exception.canApprove = false
    return reply(route,snapshot)
  })
  await login(page,url)
  await page.getByRole('group', { name:'去印刷交接操作' }).getByRole('button', { name:/补报审批/ }).click()
  const dialog = page.getByRole('dialog', { name:'补报审批' })
  await dialog.getByRole('button', { name:'不通过', exact:true }).click()
  await expect(dialog.getByLabel('实际送出件数')).toHaveCount(0)
  await dialog.getByRole('button', { name:'取消填写' }).click()
  await dialog.getByRole('button', { name:'通过', exact:true }).click()
  const quantity = dialog.getByLabel('实际送出件数')
  const submit = dialog.getByRole('button', { name:'确认提交' })
  await expect(submit).toBeDisabled()
  const hint = dialog.locator('.handoff-form .action-reason')
  await expect(hint).toContainText('至少 7 件')
  await quantity.fill('0')
  await expect(hint).toContainText('送出少了 7 件')
  await quantity.fill('6')
  await expect(submit).toBeDisabled()
  await expect(hint).toContainText('送出少了 1 件')
  await quantity.fill('10')
  await expect(hint).toHaveCount(0)
  await submit.click()
  await expect(dialog.getByText('操作已保存。')).toBeVisible()
  expect(actions).toEqual([{ stageId:16, receiptId:49, accepted:true, sourceQuantity:10, operationId:expect.any(String) }])
})

test('releases a fully approved printing return without re-entering or posting returned quantity', async ({ page }) => {
  const state = await backend(page)
  Object.assign(state.order, { stages:[{ ...sending, stageStatus:'DONE' }, returning], currentStageId:17, currentStage:returning })
  let completeBody
  await page.route('**/prod-api/badge/flow/orders/100/allowed-actions', route => reply(route,{
    order:state.order, allowedActions:['COMPLETE'], printingMovementRequired:true, printingMovementRemaining:0
  }))
  await page.route('**/prod-api/badge/flow/stages/17/complete', route => {
    completeBody = route.request().postDataJSON()
    return reply(route,{ workorderId:100, version:1, operationId:completeBody.operationId })
  })
  await login(page,url)
  await page.getByRole('button', { name:'确认回厂放行' }).click()
  const dialog = page.getByRole('dialog', { name:'确认回厂放行' })
  await expect(dialog.getByRole('spinbutton')).toHaveCount(0)
  await dialog.getByRole('button', { name:'确认操作' }).click()
  await expect.poll(() => completeBody).toEqual({ expectedVersion:0, operationId:expect.any(String) })
})

async function printingWorkbench(page) {
  await backend(page)
  await page.route('**/prod-api/getInfo', route => route.fulfill({ json:{
    code:200, user:{ userId:7, userName:'printer' }, roles:['printing_operator'], permissions:['mes:printing:work']
  } }))
  await page.route('**/prod-api/mes/printing/people', route => reply(route,[]))
  await page.route('**/prod-api/mes/printing/tasks?**', route => reply(route,{ rows:[], total:0 }))
  await page.route('**/prod-api/mes/stage-handoffs/workbench-orders?**', route => {
    const parameters = new URL(route.request().url()).searchParams
    expect(parameters.get('workbench')).toBe('PRINTING')
    expect(parameters.get('search')).toBe('100001')
    return reply(route,{ rows:[{workorderId:100,serialNo:'100001',orderNo:'PRINT-MOVE-FIXTURE'}] })
  })
  await page.route('**/prod-api/mes/stage-handoffs/orders/100', route => reply(route,{ orderId:100, enabled:true, stages:[] }))
}

async function findPrintingOrder(page) {
  await page.getByRole('button', { name:'查找交接工单' }).click()
  await page.getByRole('searchbox', { name:'交接工单流水号' }).fill('100001')
  await page.getByRole('button', { name:'查找', exact:true }).click()
}

test('printing worker releases an approved N017 return and retries the original request after a lost response', async ({ page }) => {
  test.skip(process.env.VITE_ENABLE_STAGE_HANDOFF !== 'true', 'Requires formal stage handoff')
  await printingWorkbench(page)
  const posts = []
  await page.route('**/prod-api/badge/flow/orders/100/allowed-actions', route => reply(route,{
    order:{ workorderId:100, version:4, currentStage:returning }, expectedVersion:4, allowedActions:['COMPLETE'],
    printingMovementRequired:true, printingMovementRemaining:0
  }))
  await page.route('**/prod-api/badge/flow/stages/17/complete', route => {
    const posted = route.request().postDataJSON()
    posts.push(posted)
    if (posts.length === 1) return route.abort('connectionreset')
    return reply(route,{ workorderId:100, version:5, operationId:posted.operationId })
  })
  await login(page,'/printing')
  await findPrintingOrder(page)
  await page.getByRole('button', { name:'确认回厂放行' }).click()
  const dialog = page.getByRole('dialog', { name:'确认回厂放行' })
  await expect(dialog.getByRole('spinbutton')).toHaveCount(0)
  await dialog.getByRole('button', { name:'确认操作' }).click()
  await expect(page.getByRole('button', { name:'重试原操作' })).toBeVisible()
  expect(posts).toEqual([{ expectedVersion:4, operationId:expect.any(String) }])
  await page.reload()
  await findPrintingOrder(page)
  await page.getByRole('button', { name:'重试原操作' }).click()
  await expect(page.getByText('印刷工序操作已确认。')).toBeVisible()
  expect(posts).toEqual([posts[0],posts[0]])
})

test('printing workbench offers quantity entry only for an authorized current N016 dispatch', async ({ page }) => {
  test.skip(process.env.VITE_ENABLE_STAGE_HANDOFF !== 'true', 'Requires formal stage handoff')
  await printingWorkbench(page)
  let allow = false, requestBody
  await page.route('**/prod-api/badge/flow/orders/100/allowed-actions', route => reply(route,{
    order:{ workorderId:100, version:7, currentStage:sending }, expectedVersion:7,
    allowedActions:allow ? ['COMPLETE'] : [], printingMovementRequired:true
  }))
  await page.route('**/prod-api/badge/flow/stages/16/complete', route => {
    requestBody = route.request().postDataJSON()
    return reply(route,{ workorderId:100, version:8, operationId:requestBody.operationId })
  })
  await login(page,'/printing')
  const state = page.waitForResponse('**/prod-api/badge/flow/orders/100/allowed-actions')
  await findPrintingOrder(page)
  await state
  await expect(page.getByRole('button', { name:'登记实际送出' })).toHaveCount(0)
  allow = true
  await page.reload()
  await findPrintingOrder(page)
  await page.getByRole('button', { name:'登记实际送出' }).click()
  const dialog = page.getByRole('dialog', { name:'登记实际送出' })
  await expect(dialog.getByRole('button', { name:'确认操作' })).toBeDisabled()
  await dialog.getByRole('spinbutton').fill('13')
  await dialog.getByRole('button', { name:'确认操作' }).click()
  await expect(page.getByText('印刷工序操作已确认。')).toBeVisible()
  expect(requestBody).toEqual({ expectedVersion:7, handoffQuantity:13, operationId:expect.any(String) })
})
