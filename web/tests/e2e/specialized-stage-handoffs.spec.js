import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures.js'

test.skip(process.env.VITE_ENABLE_STAGE_HANDOFF !== 'true', 'Requires the specialized handoff feature')

const apiPath = '/prod-api/mes/stage-handoffs'
const serial = '480015'
const row = { workorderId:80, serialNo:serial, orderNo:'TEST-HANDOFF-80' }
const reply = (route, data) => route.fulfill({ json:{ code:200, data } })

test('历史出货页签收与旧发货时间按同一北京时间显示', async ({ page }) => {
  await backend(page)
  const stages = [
    phase(20, 'FORGEFLOW-N020', '包装品检', { stageStatus:'DONE' }),
    phase(21, 'FORGEFLOW-N021', '出货', { stageStatus:'DONE' })
  ]
  await page.route('**/prod-api/mes/shipping/orders?**', route => {
    const closed = new URL(route.request().url()).searchParams.get('status') === 'CLOSED'
    return reply(route, closed ? [{ ...row, stageId:21, attemptNo:2, quantity:155, artworks:[],
      customerStatus:'LEGACY', shipment:{ carrier:'UPS', quantityResult:'ENOUGH', quantityDifference:0, closedAt:'2026-12-14T01:28:32Z' }
    }] : [])
  })
  await page.route('**' + apiPath + '/orders/' + row.workorderId, route => reply(route, {
    ...context(stages), signedDeliveries:[{
      deliveryId:1, sourceStageId:20, targetStageId:21, quantity:155, signedAt:'2026-12-14T01:28:30Z'
    }]
  }))
  await login(page, '/shipping')
  await page.getByRole('button', { name:'已发货', exact:true }).click()
  await expect(page.locator('.handoff-records')).toContainText('实收 155 件 · 2026-12-14 09:28')
  await expect(page.locator('article.sheet dd').filter({ hasText:'2026-12-14 09:28' })).toHaveCount(1)
})

function phase(stageId, code, name, flags = {}) {
  return { stageId, workshopCode:code, workshopName:name, attemptNo:2, seqNo:stageId, stageStatus:'BLOCKED',
    isFirstStage:false, canViewExceptionReceive:false, canViewMakeup:false, canExceptionReceive:false, ...flags }
}

const previous = phase(10, 'FORGEFLOW-N009', '电镀后',
  { isFirstStage:true, stageStatus:'IN_PROGRESS', canViewMakeup:true })
const coloring = phase(11, 'FORGEFLOW-N011', '上色过程',
  { canViewExceptionReceive:true, canViewMakeup:true, canExceptionReceive:true })
const sample = phase(13, 'FORGEFLOW-N013', '上色打样过程',
  { stageStatus:'SKIPPED', canViewExceptionReceive:true, canViewMakeup:true })
const printing = phase(15, 'FORGEFLOW-N015', '印刷样品',
  { isFirstStage:true, canViewMakeup:true, stageStatus:'IN_PROGRESS', makeupPendingCount:1 })
const printProcess = phase(16, 'FORGEFLOW-N016', '印刷过程', { canViewExceptionReceive:true })
const context = (stages, exceptionReceipts = []) => ({ orderId:row.workorderId, enabled:true, stages,
  correctionPendingCount:0, exceptionReceipts })

async function mockSearch(page, workbench, current, opts = {}) {
  await backend(page)
  const role = workbench.toLowerCase()
  await page.route('**/prod-api/getInfo', route => route.fulfill({ json:{
    code:200, user:{ userId:7, userName:'fixture' }, roles:[role + '_operator'], permissions:[`mes:${role}:work`]
  } }))
  const requests = [], actions = []
  await page.route(`**${apiPath}/workbench-orders?**`, route => {
    const query = Object.fromEntries(new URL(route.request().url()).searchParams)
    requests.push(query)
    return reply(route, { rows:query.workbench === workbench && query.search === serial ? [row] : [] })
  })
  await page.route(`**${apiPath}/orders/${row.workorderId}`, route => reply(route, current))
  await page.route(`**${apiPath}/orders/${row.workorderId}/actions/*`, route => {
    const action = new URL(route.request().url()).pathname.split('/').at(-1)
    actions.push({ action, body:route.request().postDataJSON() })
    return reply(route, opts.updated || current)
  })
  return { requests, actions }
}

async function openSearch(page) {
  const lookup = page.getByRole('region', { name:'工序交接查单' })
  await lookup.getByRole('button', { name:'查找交接工单', exact:true }).click()
  return { lookup, field:lookup.getByRole('searchbox', { name:'交接工单流水号' }),
    submit:lookup.getByRole('button', { name:'查找', exact:true }) }
}

test('coloring exact lookup receives a scoped order before it is available in the production queue', async ({ page }) => {
  const waiting = { sourceStageId:10, targetStageId:11, receiptId:31, quantity:7,
    reference:'包件-7', status:'PENDING' }
  const mock = await mockSearch(page, 'COLORING', context([previous,coloring,sample,printing]), {
    updated:context([previous,{ ...coloring, stageStatus:'IN_PROGRESS', canExceptionReceive:false },sample,printing], [waiting])
  })
  await page.route('**/prod-api/api/coloring/task-board?**', route => reply(route, { rows:[], total:0, pageNum:1, pageSize:12 }))
  await page.setViewportSize({ width:390, height:844 })
  await login(page, '/coloring')
  const { lookup, field, submit } = await openSearch(page)
  await field.fill('WO-TEST-80')
  await expect(submit).toBeDisabled()
  await expect(lookup.locator('.action-reason')).toContainText('完整流水号')
  expect(mock.requests).toEqual([])
  await field.fill(serial)
  await submit.click()
  const stage = lookup.getByRole('group', { name:'上色交接操作', exact:true })
  await expect(lookup.getByRole('group', { name:/上色打样|印刷|电镀/ })).toHaveCount(0)
  await stage.getByRole('button', { name:'异常收货', exact:true }).click()
  expect(mock.requests).toEqual([{ workbench:'COLORING', search:serial }])
  const dialog = page.getByRole('dialog', { name:'异常收货', exact:true })
  await expect(dialog.getByRole('button', { name:/打样|印刷|电镀/ })).toHaveCount(0)
  await dialog.getByRole('button', { name:'上色过程', exact:true }).click()
  await expect(dialog.getByRole('button', { name:'保存异常收货' })).toBeDisabled()
  const hint = dialog.locator('.handoff-form .action-reason')
  await expect(hint).toContainText('实收件数')
  await dialog.getByLabel('实收件数').fill('7')
  await expect(hint).toContainText('凭证或包件标识')
  await expect(hint).not.toContainText('实收件数')
  await dialog.getByLabel('凭证或包件标识').fill('包件-7')
  await expect(hint).toHaveText('请填写原因。')
  await dialog.getByLabel('原因', { exact:true }).fill('隔离验收补登记')
  await expect(hint).toHaveCount(0)
  await dialog.getByRole('button', { name:'保存异常收货' }).click()
  await expect(dialog.getByText('操作已保存。')).toBeVisible()
  expect(mock.actions).toEqual([{ action:'exception-receive', body:{
    stageId:11, attemptNo:2, quantity:7, reference:'包件-7', reason:'隔离验收补登记', operationId:expect.any(String)
  } }])
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('printing searches exact serial, respects denial flags, and approves only the upstream receipt', async ({ page }) => {
  const pending = { sourceStageId:15, targetStageId:16, receiptId:41, quantity:7, reference:'印刷件-7',
    status:'PENDING', canApprove:true }
  const mock = await mockSearch(page, 'PRINTING', context([printing,printProcess,coloring], [pending]), {
    updated:context([{ ...printing, makeupPendingCount:0 },printProcess,coloring],
      [{ ...pending, status:'APPROVED', canApprove:false }])
  })
  await page.route('**/prod-api/mes/printing/people', route => reply(route, []))
  await page.route('**/prod-api/mes/printing/tasks?**', route => reply(route, { rows:[], total:0 }))
  await login(page, '/printing')
  const { lookup, field, submit } = await openSearch(page)
  await field.fill('480016')
  await submit.click()
  await expect(lookup.getByText('未找到可处理的交接工单。')).toBeVisible()
  await expect(lookup.getByRole('group')).toHaveCount(0)
  await field.fill(serial)
  await submit.click()
  const incoming = lookup.getByRole('group', { name:'印刷过程交接操作', exact:true })
  await incoming.getByRole('button', { name:'异常收货', exact:true }).click()
  const noPermission = page.getByRole('dialog', { name:'异常收货', exact:true })
  await expect(noPermission.getByText('当前不可登记异常收货。')).toBeVisible()
  await expect(noPermission.getByRole('button', { name:'登记异常收货' })).toHaveCount(0)
  await noPermission.locator('.el-dialog__headerbtn').click()
  const first = lookup.getByRole('group', { name:'印刷样品交接操作', exact:true })
  await expect(first.getByRole('button', { name:'异常收货' })).toHaveCount(0)
  await first.getByRole('button', { name:'补报审批 1' }).click()
  const approval = page.getByRole('dialog', { name:'补报审批', exact:true })
  await approval.getByRole('button', { name:'通过', exact:true }).click()
  await approval.getByRole('button', { name:'确认提交' }).click()
  await expect(approval.getByText('操作已保存。')).toBeVisible()
  expect(mock.requests).toEqual([{workbench:'PRINTING', search:'480016'},{workbench:'PRINTING', search:serial}])
  expect(mock.actions).toEqual([{action:'approve-exception', body:{ stageId:15, receiptId:41, accepted:true, operationId:expect.any(String) }}])
  await expect(first.getByRole('button', { name:'补报审批', exact:true })).toBeVisible()
})

test('coloring task detail hosts the authorized handoff dialog within the native modal', async ({ page }) => {
  const mock = await mockSearch(page, 'COLORING', context([previous,{ ...coloring, canExceptionReceive:false }]))
  const job = { id:8, workorderId:row.workorderId, serialNo:serial, quantity:7, batchNo:'COLOR-08',
    kind:'PRODUCTION', key:'production:8', status:'WAIT_ASSIGN', artworkCount:0, stepFlags:{} }
  await page.route('**/prod-api/api/coloring/task-board?**', route => reply(route, { rows:[job], total:1, pageNum:1, pageSize:12 }))
  await page.route('**/prod-api/api/coloring/jobs/8', route => reply(route, job))
  await login(page, '/coloring')
  await page.getByRole('button', { name:serial, exact:true }).click()
  const detail = page.getByRole('dialog', { name:serial, exact:true })
  await detail.getByRole('group', { name:'上色交接操作' }).getByRole('button', { name:'异常收货' }).click()
  const inner = detail.getByRole('dialog', { name:'异常收货', exact:true })
  await inner.getByRole('button', { name:'上色过程', exact:true }).click()
  await expect(inner.getByText('当前不可登记异常收货。')).toBeVisible()
  await inner.locator('.el-dialog__headerbtn').click()
  await expect(inner).toHaveCount(0)
  await expect(detail.getByText('上色任务详情')).toBeVisible()
  expect(mock.actions).toEqual([])
  expect(mock.requests).toEqual([])
})

test('coloring records independent sample counts without treating original splits as the inspection limit', async ({ page }) => {
  await mockSearch(page, 'COLORING', context([previous,coloring]))
  const job = { id:8, workorderId:row.workorderId, serialNo:serial, quantity:18, received_qty:18,
    kind:'PRODUCTION', key:'production:8', status:'WAIT_INSPECT', artworkCount:0, canOperate:true, stepFlags:{canInspect:true},
    sampleProcessReceiptQuantity:11, sampleReceiptQuantity:16, inspectionReceiptQuantity:16, inspectionPendingQuantity:16,
    inspectionProgress:[{assignment_id:12,worker_name:'甲',quantity:8,remaining:16,inspected:0},
      {assignment_id:13,worker_name:'乙',quantity:10,remaining:16,inspected:0}] }
  const requests = []
  await page.route('**/prod-api/api/coloring/task-board?**', route => reply(route, { rows:[job], total:1, pageNum:1, pageSize:12 }))
  await page.route('**/prod-api/api/coloring/jobs/8', route => reply(route, job))
  await page.route('**/prod-api/api/coloring/jobs/8/inspections', async route => {
    const multipart = await new Response(route.request().postDataBuffer(), {
      headers:{'content-type':route.request().headers()['content-type']}
    }).formData()
    requests.push(JSON.parse(multipart.get('items')))
    return reply(route, { id:17 })
  })
  await login(page, '/coloring')
  await page.getByRole('button', { name:serial, exact:true }).click()
  const detail = page.getByRole('dialog', { name:serial, exact:true })
  await expect(detail.getByText('上色打样过程实收 11 件。')).toBeVisible()
  await expect(detail.getByText('样品实收 16')).toBeVisible()
  const passed = detail.getByRole('spinbutton', { name:'甲 合格数量' })
  await expect(passed).toHaveValue('')
  const rejected=detail.getByLabel('甲 不合格数量')
  const rework=detail.getByLabel('甲 待返工数量')
  await expect(rejected).toHaveValue('')
  await expect(rework).toHaveValue('')
  await rejected.fill('0')
  await rework.fill('0')
  await passed.fill('17')
  await detail.getByRole('button', { name:'确认质检', exact:true }).click()
  await expect(detail.getByRole('alert')).toContainText('超过待检的 16 件')
  expect(requests).toEqual([])
  await passed.fill('16')
  await detail.getByRole('button', { name:'确认质检', exact:true }).click()
  const review=page.locator('dialog.smart-review[open]')
  await expect(review).toContainText(serial)
  await expect(review).toContainText('甲')
  await expect(review).not.toContainText('乙')
  expect(requests).toEqual([])
  await review.getByRole('button',{name:'确认提交质检 16 件',exact:true}).click()
  await expect.poll(() => requests).toEqual([[{assignmentId:12,passedQty:16,rejectedQty:0,reworkQty:0,reason:''}]])
})

test('上色只显示一组按钮，选工序后才登记或审批，首道补报不重复记件', async ({ page }) => {
  const first = { ...coloring, isFirstStage:true, canViewExceptionReceive:false, canExceptionReceive:false,
    canRequestFirstStage:true, stageStatus:'IN_PROGRESS' }
  const process = { ...sample, stageStatus:'BLOCKED', canExceptionReceive:true, makeupPendingCount:1 }
  const proof = phase(14, 'FORGEFLOW-N014', '上色打样样品', { canViewExceptionReceive:true, canExceptionReceive:true, canViewMakeup:true })
  const pending = { receiptId:34, sourceStageId:13, targetStageId:14, status:'PENDING', quantity:5, reason:'少报一包', canApprove:true }
  const mock = await mockSearch(page, 'COLORING', context([first,process,proof],[pending]))
  await page.setViewportSize({ width:360, height:760 })
  await login(page, '/coloring')
  const {lookup,field,submit} = await openSearch(page)
  await field.fill(serial)
  await submit.click()
  const group = lookup.getByRole('group', { name:'上色交接操作' })
  await expect(group.getByRole('button')).toHaveCount(2)
  await expect(lookup.getByText('上色打样过程',{exact:true})).toHaveCount(0)
  await group.getByRole('button',{name:'异常收货'}).click()
  const dialog = page.getByRole('dialog', {name:'异常收货'})
  await dialog.getByRole('button',{ name:'上色过程', exact:true }).click()
  await expect(dialog.getByText(/实收件数不变/)).toBeVisible()
  await expect(dialog.getByLabel('实收件数')).toHaveCount(0)
  await dialog.getByRole('button',{ name:'重选工序' }).click()
  await dialog.getByRole('button',{ name:'上色打样过程' }).click()
  await dialog.getByLabel('实收件数').fill('1')
  await dialog.getByRole('button',{name:'重选工序'}).click()
  await dialog.getByRole('button',{ name:'上色打样样品' }).click()
  await expect(dialog.getByLabel('实收件数')).toHaveValue('')
  await dialog.getByLabel('实收件数').fill('5')
  await dialog.getByLabel('凭证或包件标识').fill('B-2')
  await dialog.getByLabel('原因',{exact:true}).fill('漏报')
  await dialog.getByRole('button',{ name:'保存异常收货' }).click()
  await expect(dialog.getByText('操作已保存。')).toBeVisible()
  await dialog.locator('.el-dialog__headerbtn').click()
  await group.getByRole('button',{name:'补报审批 1'}).click()
  const approval = page.getByRole('dialog', {name:'补报审批'})
  await approval.getByRole('button',{name:'上色过程',exact:true}).click()
  await expect(approval.getByText('少报一包')).toHaveCount(0)
  await approval.getByRole('button',{name:'重选工序'}).click()
  await approval.getByRole('button',{name:/上色打样过程.*1 条待审批/}).click()
  await expect(approval.getByText('少报一包')).toBeVisible()
  await approval.getByRole('button',{name:'通过',exact:true}).click()
  await approval.getByRole('button',{name:'确认提交'}).click()
  await expect(approval.getByText('操作已保存。')).toBeVisible()
  expect(mock.actions).toMatchObject([
    {action:'exception-receive',body:{stageId:14,attemptNo:2,quantity:5}},
    {action:'approve-exception',body:{stageId:13,receiptId:34,accepted:true}}
  ])
})
