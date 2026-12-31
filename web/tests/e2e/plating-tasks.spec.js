import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { mobilePlatingTests } from './plating-mobile'
import { backend, login } from './fixtures'

const identity = {
  serialNo: '621128',
  orderNo: 'PLATING-FIXTURE-ORDER',
  designNo: 'PLATING-FIXTURE-ORDER',
  sourceBatch: 'PLATING-FIXTURE-BATCH',
  batchKind: 'BULK',
  platingColor: '亮镍',
  supplierName: '测试电镀供应商'
}
const dispatch = { dispatchId: 41, dispatchNo: 'PLATING-FIXTURE-DISPATCH', stageKey: 'BEFORE', supplierName: identity.supplierName }
const inspectionLine = { ...identity, reviewVersion:'test-52', returnLineId: 52, dispatchLineId: 51, quantity: 120, pendingInspectionQuantity: 2 }
const receipt = { ...dispatch, returnId: 42, receivedAt: '2026-12-10T08:00:00', lines: [inspectionLine] }
const handoff = {
  ...dispatch,
  rowType: 'WAITING_CONFIRM',
  handoffId: 43,
  nextStageName: '上色过程',
  canReceive: false,
  lines: [{ ...identity, returnLineId: 52, handoffLineId: 53, quantity: 118, receivedQuantity: null }]
}
const batch = `R-${inspectionLine.returnLineId}`
const inspectionLink = `/plating?stageKey=AFTER&lane=INSPECTION&batch=${batch}`
const inspectionPath = `/plating/returns/${receipt.returnId}/inspect`

async function platingBackend(page, permissions = ['mes:plating:manage']) {
  await backend(page, { permissions })
  await page.route('**/prod-api/mes/stage-handoffs/plating-orders?**', route => route.fulfill({ json:{ code:200, data:{ rows:[], total:0 } } }))
  const requests = []
  let inspection
  const coatingLot = {
    ...identity,
    returnLineId: inspectionLine.returnLineId,
    quantity: 120,
    physicalQuantity: 0,
    checkMode: 'REQUIRED',
    canReview: permissions.includes('mes:coating:review') || permissions.includes('mes:plating:manage')
  }
  const outgoing = { ...identity, workorderId:100, stageId:8, quantity:10, platingColor: undefined, platingRequirements:'亮镍' }

  await page.route('**/prod-api/mes/{plating,coating}/**', route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.replace('/prod-api/mes', '')
    const query = Object.fromEntries(url.searchParams)
    const method = request.method()
    const body = path === inspectionPath && method === 'POST' ? request.postDataJSON() : undefined
    requests.push({ path, query, method, body })
    const success = data => route.fulfill({ json: { code: 200, data } })

    if (body) {
      inspection = { ...body.lines[0], inspectionId: 54 }
      return success({ ...receipt, lines: [{ ...inspectionLine, pendingInspectionQuantity: 0, inspections: [inspection] }] })
    }
    if (method !== 'GET') return route.fallback()
    if (path === '/plating/scope') return success({ stageKeys: ['BEFORE', 'AFTER'] })
    if (path === '/plating/tasks') {
      const pageNum = Number(query.pageNum)
      const pageSize = Number(query.pageSize)
      const matches = [identity.serialNo, identity.orderNo, identity.sourceBatch, batch].includes(query.search)
      const sections = []
      if (matches && query.stageKey !== 'AFTER') {
        const addSection = (lane, rows) => sections.push({ stageKey: 'BEFORE', lane, total: rows.length, rows })
        const handoffs = [handoff]
        addSection('SEND', [outgoing])
        if (!inspection) addSection('INSPECTION', [receipt])
        if (inspection?.qualifiedQuantity > 0) {
          handoffs.push({
            ...receipt, rowType: 'READY', nextStageName: '上色过程',
            lines: [{ ...inspectionLine, ...inspection, qualifiedUnhandedQuantity: inspection.qualifiedQuantity }]
          })
        }
        if (inspection?.replateQuantity > 0) {
          addSection('REPLATE', [{
            ...receipt,
            lines: [{ ...inspectionLine, pendingInspectionQuantity: 0, replateToDispatchQuantity: inspection.replateQuantity }]
          }])
        }
        addSection('HANDOFF', handoffs)
      }
      return success({ sections, pageNum, pageSize })
    }
    if (path === '/plating/workbench') return query.lane === 'SEND' && query.search === identity.serialNo
      ? success({ total:1, rows:[outgoing] }) : success({ total:0, rows:[] })
    if (path === '/plating/dispatch-sources') return success([{
      workorderId: 100, stageId: 8, attemptNo: 1, stageKey: 'BEFORE', stageCapacityQuantity: 120,
      sentQuantity: 0, remainingQuantity: 120, eligible: true, reason: '', outboundBatchNo: 1, platingRequirements: '亮镍',
      sources: [{
        sourceBatch: identity.sourceBatch, sourceKind: 'STAMPING_BATCH', sourceId: 71,
        batchQuantity: 120, remainingQuantity: 120, provisional: false, releasedAt: '2026-12-10T08:00:00'
      }]
    }])
    if (path === '/plating/scan' && query.batch === batch && query.lane === 'INSPECTION' && query.stageKey === 'AFTER') {
      return success({ status: 'MATCH', matches: [{ ...dispatch, ...inspectionLine, returnId: receipt.returnId, quantity: 2 }] })
    }
    if (path === '/plating/scan' && query.batch === `D-${dispatch.dispatchId}` && query.lane === 'RETURN' && query.stageKey === 'AFTER') {
      return success({ status:'MATCH', matches:[{ ...dispatch, ...identity, dispatchLineId:51, quantity:10 }] })
    }
    if (path === `/plating/dispatches/${dispatch.dispatchId}`) return success({ dispatch, returns: [receipt] })
    if (path === '/coating/reminders') return success({ pendingApprovalCount: 0 })
    if (path === '/coating/workbench') return success({ total: 1, rows: [coatingLot] })
    if (path === `/coating/lots/${coatingLot.returnLineId}`) return success(coatingLot)
    return route.fallback()
  })
  return requests
}

function lookupRequests(requests) {
  return requests.filter(({ path }) => path === '/plating/scan').map(({ query }) => query)
}

function taskRequests(requests) {
  return requests.filter(({ path }) => path === '/plating/tasks').map(({ query }) => query)
}

async function expectInspectionDialog(page) {
  const dialog = page.getByRole('dialog', { name: '回货质检' })
  await expect(dialog.getByText('本批待质检 2 件', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '保存质检结果' })).toBeDisabled()
}

for (const { permission, tab, action, dialog, query } of [
  { permission: 'mes:coating:reconcile', tab: '补报审批', action: '查看原收货回执', dialog: '补报审批', query: { arrivalOnly: 'true', pendingMakeup: 'true' } },
  { permission: 'mes:coating:review', tab: '镀层凭证', action: '拍照上传凭证', dialog: '镀层放行凭证', query: { pendingProof:'true' } }
]) {
  test(`keeps the dedicated ${tab} view for permission ${permission}`, async ({ page }) => {
    const requests = await platingBackend(page, [permission])
    await login(page, '/plating')
    await expect(page.getByRole('heading', { name: tab, exact: true })).toBeVisible()
    await expect(page.getByRole('heading', { name: '我的待办' })).toHaveCount(0)

    await page.getByRole('button', { name: action, exact: true }).click()
    await expect(page.getByRole('dialog', { name: dialog }).getByText(identity.serialNo, { exact: true })).toBeVisible()

    expect(requests.find(entry => entry.path === '/coating/workbench')?.query).toEqual({
      pageNum: '1', pageSize: '20', ...query
    })
    expect(requests.some(entry => ['/plating/tasks','/plating/mobile/tasks'].includes(entry.path))).toBe(false)
  })
}

test('旧管理入口发起交接按开关进入指定质检批次的派单或原交接表单',async({page})=>{
  const requests=await platingBackend(page)
  const line={...inspectionLine,inspectionId:54,qualifiedUnhandedQuantity:2,nextStageName:'上色过程',
    nextStageId:111,receivers:[{userId:9,nickName:'接收员甲'},{userId:10,nickName:'接收员乙'}]}
  const task={...line,workorderId:100,key:'HANDOFF-54',returnId:42,lane:'HANDOFF',quantity:2,qualifiedQuantity:2}
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/plating/tasks?**',route=>ok(route,{pageNum:1,pageSize:10,
    sections:[{stageKey:'BEFORE',lane:'HANDOFF',total:1,rows:[{...receipt,rowType:'READY',lines:[line]}]}]}))
  await page.route('**/prod-api/mes/plating/mobile/tasks?**',route=>ok(route,{pageNum:1,pageSize:100,total:2,
    rows:[{...task,inspectionId:55,key:'HANDOFF-55',quantity:8},task]}))
  await page.route('**/prod-api/mes/plating/mobile/orders/100',route=>ok(route,{rows:[task],records:[],batches:[]}))
  await page.route('**/prod-api/mes/plating/mobile/orders/100/artwork**',route=>route.fulfill({status:404}))
  await login(page,'/plating?lane=HANDOFF_REVIEW')
  await page.getByRole('button',{name:'发起交接',exact:true}).click()
  expect(requests.some(r=>r.method==='POST')).toBe(false)
  if(process.env.VITE_ENABLE_PLATING_MOBILE === 'true'){
    await expect(page).toHaveURL(/lane=HANDOFF&inspectionId=54/)
    const picker=page.getByRole('dialog',{name:'派单'})
    await expect(picker.getByLabel('本次派单件数')).toHaveValue('2')
    await expect(picker.getByRole('button',{name:'接收员甲'})).toBeVisible()
  }else{
    const dialog=page.getByRole('dialog',{name:'交下一道'})
    const submit=dialog.getByRole('button',{name:'确认交接'})
    await expect(dialog).toBeVisible()
    await expect(submit).toBeDisabled()
    await expect(dialog).toContainText('请选择下一工序的签收人')
    await dialog.getByLabel('下一工序签收人').selectOption({label:'接收员乙'})
    await expect(submit).toBeEnabled()
    const posts=[]
    await page.route('**/prod-api/mes/plating/returns/42/handoffs',route=>{
      posts.push(route.request())
      return ok(route,{handoffId:88,nextReceiverId:10})
    })
    await submit.click()
    await expect(dialog).toBeHidden()
    expect(posts).toHaveLength(1)
    expect(posts[0].postDataJSON()).toMatchObject({nextReceiverId:10,lines:[{inspectionId:54,quantity:2}],
      operationId:posts[0].headers()['idempotency-key']})
  }
})

if (process.env.VITE_ENABLE_PLATING_MOBILE === 'true') {
  test.describe('mobile plating', mobilePlatingTests)
} else {
  test('finds the pending inspection and coloring handoff for one serial from My Tasks on mobile', async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    const requests = await platingBackend(page)
    await login(page, '/plating')
    await expect(page.getByRole('heading', { name: '我的待办' })).toBeVisible()
    await expect(page.getByRole('button', { name: '电镀前', exact: true })).toHaveAttribute('aria-pressed', 'true')
    const filters = page.getByRole('group', { name: '待办类型' })
    await expect(filters.getByRole('button')).toHaveText(['待回货', '待质检', '待交接'])
    await expect(page.getByText('工序与台账')).toHaveCount(0)

    await page.getByRole('searchbox', { name: '搜索电镀待办' }).fill(identity.serialNo)
    await page.getByRole('button', { name: '查找', exact: true }).click()
    await expect.poll(() => taskRequests(requests)).toContainEqual({
      search: identity.serialNo, stageKey: 'BEFORE', pageNum: '1', pageSize: '10'
    })

    const order = page.getByRole('listitem').filter({ has: page.getByRole('heading', { name: identity.serialNo, exact: true }) })
    const inspectionTask = order.getByRole('listitem').filter({ hasText: '2 件待质检' })
    const handoffTask = order.getByRole('listitem').filter({ hasText: '118 件待上色签收' })
    await expect(inspectionTask.getByText('回货 120 件', { exact: true })).toBeVisible()
    await expect(handoffTask.getByText('118 件待上色签收', { exact: true })).toBeVisible()
    await expect(handoffTask).toContainText('此交接未指定签收人')
    await expect(handoffTask.getByRole('button', { name: '确认接收实数', exact: true })).toHaveCount(0)
    await expect(inspectionTask.getByText('118 件待上色签收', { exact: true })).toHaveCount(0)
    await expect(order.getByRole('button', { name: '登记外发', exact: true })).toBeVisible()
    await order.getByRole('button', { name: '登记外发', exact: true }).click()
    const dispatchDialog = page.getByRole('dialog', { name: '创建外发单' })
    const dispatchColor = dispatchDialog.getByRole('textbox', { name: '电镀颜色' })
    await expect(dispatchColor).toHaveValue('亮镍')
    await dispatchColor.fill('古银')
    await expect(dispatchColor).toHaveValue('古银')
    await page.keyboard.press('Escape')
    await filters.getByRole('button', { name: '待质检' }).click()
    await expect(inspectionTask).toBeVisible()
    await expect(handoffTask).toHaveCount(0)
    expect(lookupRequests(requests)).toEqual([])
    expect(requests.some(({ path }) => path === '/plating/workbench')).toBe(false)

    await inspectionTask.getByRole('button', { name: '登记质检', exact: true }).click()
    await expectInspectionDialog(page)
    expect(requests.filter(({ method }) => method !== 'GET')).toEqual([])

    await page.keyboard.press('Escape')
    await page.getByRole('button', { name: '电镀后', exact: true }).click()
    await expect(page.getByRole('heading', { name: '镀层凭证' })).toBeVisible()
    await expect(page.getByRole('button', { name: '拍照上传凭证' })).toBeVisible()
    await expect(filters).toHaveCount(0)
    await expect.poll(() => requests.find(({ path }) => path === '/coating/workbench')?.query.pendingProof).toBe('true')
  })

  test('filters My Tasks by the date range and clears it independently of the order number', async ({ page }) => {
    await page.setViewportSize({ width: 360, height: 800 })
    const requests = await platingBackend(page)
    await login(page, '/plating')
    const input = page.getByRole('searchbox', { name: '搜索电镀待办' })
    const calendar = page.getByRole('button', { name: '待办日期', exact: true })
    const search = page.getByRole('button', { name: '查找', exact: true })
    await expect(calendar).toBeVisible()
    await expect(page.getByRole('button', { name: '清除日期' })).toHaveCount(0)
    const [inputBox, calendarBox, searchBox] = await Promise.all([input.boundingBox(), calendar.boundingBox(), search.boundingBox()])
    expect(inputBox.x + inputBox.width).toBeLessThan(calendarBox.x)
    expect(calendarBox.x + calendarBox.width).toBeLessThan(searchBox.x)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)

    await input.fill(identity.serialNo)
    await calendar.click()
    const sheet = page.getByRole('dialog', { name: '待办日期' })
    await sheet.getByRole('button', { name: '今天', exact: true }).click()
    await sheet.getByRole('button', { name: '应用日期' }).click()
    await expect.poll(() => taskRequests(requests).at(-1)?.dateFrom).toMatch(/^\d{4}-\d{2}-\d{2}$/)
    expect(taskRequests(requests).at(-1)).toMatchObject({
      search:identity.serialNo, dateTo:taskRequests(requests).at(-1).dateFrom, pageNum:'1'
    })
    await page.getByRole('button', { name: '待质检', exact: true }).click()
    await expect(page.getByRole('button', { name: '回厂日期', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '清除日期', exact: true }).click()
    await expect.poll(() => taskRequests(requests).at(-1)).toEqual({
      search:identity.serialNo, stageKey:'BEFORE', pageNum:'1', pageSize:'10'
    })
    await expect(input).toHaveValue(identity.serialNo)
  })

  test('opens camera and album from a single QR action', async ({ page }) => {
    await page.setViewportSize({ width:320, height:760 })
    await platingBackend(page)
    await login(page, '/plating')
    const input = page.getByRole('searchbox', { name:'搜索电镀待办' })
    const scan = page.getByRole('button', { name: '扫码', exact: true })
    const choices = page.getByRole('dialog', { name: '扫码方式' })
    await expect(scan).toHaveCount(1)
    await expect(choices).not.toBeVisible()

    const [fieldBox, scanBox] = await Promise.all([input.boundingBox(), scan.boundingBox()])
    expect(scanBox.x + scanBox.width).toBeLessThanOrEqual(fieldBox.x + fieldBox.width)
    expect(fieldBox.x + fieldBox.width - scanBox.x - scanBox.width).toBeLessThan(4)
    expect(scanBox.height).toBeGreaterThanOrEqual(44)
    await input.fill('保留搜索内容')
    await scan.click()
    const sheetBox = await choices.boundingBox()
    expect(sheetBox.y + sheetBox.height).toBeCloseTo(760, 0)
    await choices.getByRole('button', { name:'取消', exact:true }).click()
    await expect(scan).toBeFocused()
    await expect(input).toHaveValue('保留搜索内容')

    for (const [label,capture] of [['拍照','environment'],['从相册选择',null]]) {
      await scan.click()
      await expect(choices).toBeVisible()
      const [chooser] = await Promise.all([
        page.waitForEvent('filechooser'),
        choices.getByRole('button',{ name:label, exact:true }).click()
      ])
      expect(await chooser.element().getAttribute('capture')).toBe(capture)
      await expect(choices).not.toBeVisible()
    }
  })

  test('saves qualified and unqualified inspection quantities and refreshes the corresponding tasks', async ({ page }) => {
    const requests = await platingBackend(page)
    await login(page, '/plating')
    await page.getByRole('searchbox', { name: '搜索电镀待办' }).fill(identity.serialNo)
    await page.getByRole('button', { name: '查找', exact: true }).click()
    await page.getByRole('button', { name: '登记质检', exact: true }).click()

    const dialog = page.getByRole('dialog', { name: '回货质检' })
    const qualified = dialog.getByRole('spinbutton', { name: '合格', exact: true })
    const unqualified = dialog.getByRole('spinbutton', { name: '不合格', exact: true })
    const save = dialog.getByRole('button', { name: '保存质检结果', exact: true })
    await expect(dialog.getByRole('spinbutton')).toHaveCount(2)
    await expect(save).toBeDisabled()
    await expect(dialog.getByRole('button', { name: /^本次全部/ })).toHaveCount(0)

    await expect(qualified).toHaveValue('')
    await expect(unqualified).toHaveValue('')
    await unqualified.fill('0')
    await expect(qualified).toHaveValue('2')
    await unqualified.fill('2')
    await expect(qualified).toHaveValue('0')

    await unqualified.fill('1')
    await expect(unqualified).toHaveValue('1')
    await unqualified.fill('3')
    await expect(save).toBeDisabled()
    expect(requests.filter(({ method }) => method === 'POST')).toHaveLength(0)
    await unqualified.fill('1')
    await expect(qualified).toHaveValue('1')
    await expect(save).toBeDisabled()
    await dialog.getByLabel('不合格原因').fill('镀层色差')
    await save.click()
    await page.locator('.smart-review .commit').click()

    await expect(dialog).toBeHidden()
    const order = page.getByRole('listitem').filter({ has: page.getByRole('heading', { name: identity.serialNo, exact: true }) })
    const replateTask = order.getByRole('listitem').filter({ hasText: '1 件不合格待返镀' })
    await expect(replateTask.getByText('1 件不合格待返镀', { exact: true })).toBeVisible()
    await expect(page.getByText('1 件待交接', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '发起交接', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '登记质检', exact: true })).toHaveCount(0)

    const submitted = requests.filter(({ method, path }) => method === 'POST' && path === inspectionPath)
    expect(submitted).toHaveLength(1)
    expect(submitted[0].body.lines).toMatchObject([{
      returnLineId: inspectionLine.returnLineId, reviewVersion: "test-52", remark:"镀层色差", quantity: 2, qualifiedQuantity: 1, replateQuantity: 1, defectQuantity: 0
    }])

    await replateTask.getByRole('button', { name: '安排返镀', exact: true }).click()
    await expect(page.getByRole('dialog', { name: '安排返镀' }).getByRole('spinbutton', { name: '本次安排返镀数量' })).toHaveValue('1')
  })

  test('uses the batch lookup for an explicit inspection QR image from My Tasks', async ({ page }) => {
    const requests = await platingBackend(page)
    await login(page, '/plating')
    await expect(page.getByRole('heading', { name: '我的待办' })).toBeVisible()
    expect(lookupRequests(requests)).toEqual([])

    const buffer = await QRCode.toBuffer(`https://mes.example.test${inspectionLink}`)
    await page.getByLabel('待办批次二维码', { exact: true }).setInputFiles({ name: 'inspection.png', mimeType: 'image/png', buffer })
    await expect(page.getByRole('region', { name: '批次核对结果' }).getByText(identity.serialNo, { exact: true })).toBeVisible()
    expect(lookupRequests(requests)).toEqual([{ batch, lane: 'INSPECTION', stageKey: 'AFTER' }])

    await page.getByRole('button', { name: '登记质检' }).click()
    await expectInspectionDialog(page)
  })

  test('opens the original batch and action for an existing inspection deep link', async ({ page }) => {
    const requests = await platingBackend(page)
    await login(page, inspectionLink)
    await expect(page.getByRole('heading', { name: '待质检', exact: true })).toBeVisible()
    await expect(page.getByRole('region', { name: '批次核对结果' }).getByText(identity.serialNo, { exact: true })).toBeVisible()
    expect(lookupRequests(requests)).toEqual([{ batch, lane: 'INSPECTION', stageKey: 'AFTER' }])
    await expect(page.getByText('批次台账')).toHaveCount(0)
    await page.getByRole('button', { name:'返回待办' }).click()
    await expect(page.getByRole('heading', { name:'镀层凭证', exact:true })).toBeVisible()
  })

  test('retains the authorized arrival link for external dispatch without opening a ledger', async ({ page }) => {
    const requests = await platingBackend(page, ['mes:plating:work'])
    await login(page, `/plating?stage=FORGEFLOW-N008&arrivals=${identity.serialNo}`)
    await expect(page.getByRole('heading', { name:'待外发' })).toBeVisible()
    await page.getByRole('checkbox', { name:'选择订单外发' }).check()
    await page.getByRole('button', { name:'创建外发单' }).click()
    const dialog = page.getByRole('dialog', { name:'创建外发单' })
    await expect(dialog.getByText(`${identity.orderNo} #${identity.serialNo}`, { exact:true })).toBeVisible()
    await expect(dialog.getByRole('spinbutton', { name:'本次送出数量' })).toHaveValue('10')
    const colorInput = dialog.getByRole('textbox', { name:'电镀颜色' })
    await expect(colorInput).toHaveValue('亮镍')
    await colorInput.fill('古银')
    await expect(colorInput).toHaveValue('古银')
    expect(requests.some(({ path,query }) => path === '/plating/workbench' && query.stageKey === 'BEFORE' && query.lane === 'SEND')).toBe(true)
    await expect(page.getByText('批次台账')).toHaveCount(0)
  })

  test('标准电镀提醒先定位第一单，只确认可见的外发记录',async({page})=>{
    await platingBackend(page,['mes:plating:work'])
    const arrivals=[identity.serialNo,'621129'].map((serialNo,i)=>({serialNo,workorderId:String(100+i),
      stageId:String(8+i),stageCode:'FORGEFLOW-N008',stageName:'电镀前',kind:'HANDOFF',attemptNo:1}))
    await page.route('**/prod-api/mes/production-arrivals*',r=>r.fulfill({json:{code:200,data:{cursor:'2',arrivals}}}))
    await login(page,'/plating')
    await page.locator('.arrival-toast').getByRole('button',{name:'查看待办'}).click()
    await expect(page.getByRole('checkbox',{name:'选择订单外发'})).toBeVisible()
    await expect(page.locator('.arrival-badge summary')).toContainText('新增 1 单')
    await page.locator('.arrival-badge summary').click()
    await expect(page.locator('.arrival-details').getByRole('button',{name:'621129',exact:true})).toBeVisible()
  })

  test('keeps the electric plating after stage dedicated to proofs for an ordinary worker', async ({ page }) => {
    const requests = await platingBackend(page, ['mes:plating:work'])
    await login(page, '/plating')
    await expect(page.getByRole('group', { name:'待办类型' }).getByRole('button')).toHaveText(['待回货', '待交接'])
    await page.getByRole('button', { name:'电镀后', exact:true }).click()
    await expect(page.getByRole('heading', { name:'镀层凭证', exact:true })).toBeVisible()
    await expect(page.getByText('当前账号没有登记镀层凭证的权限。')).toBeVisible()
    await expect(page.getByRole('group', { name:'待办类型' })).toHaveCount(0)
    await expect(page.getByRole('button', { name:'拍照上传凭证' })).toHaveCount(0)
    expect(requests.filter(({ path, query }) => path.startsWith('/coating/') || query.stageKey === 'AFTER')).toEqual([])
  })

  test('does not reveal proof data or the native queue through a proof link without proof permission', async ({ page }) => {
    const requests = await platingBackend(page, ['mes:plating:work'])
    await login(page, `/plating?lane=COAT_PROOF&stageKey=AFTER&batch=${batch}`)
    await expect(page.getByText('当前账号没有登记镀层凭证的权限。')).toBeVisible()
    await expect(page.getByRole('heading', { name:'待回货', exact:true })).toHaveCount(0)
    expect(requests.map(({ path }) => path)).toEqual(['/plating/scope'])
  })

  test('标准回厂扫码按未回量预填，取消不写入，换版重核，弱网仅重试原请求', async ({ page }) => {
    await page.setViewportSize({ width:390, height:844 })
    const requests = await platingBackend(page, ['mes:plating:work'])
    const line = { ...identity, workorderId:100, stageId:8, attemptNo:1, dispatchLineId:51,
      pendingReturnQuantity:10, reviewVersion:'v1', reviewArtworkCount:0 }
    const posted = []
    await page.route('**/prod-api/mes/plating/dispatches/41', route =>
      route.fulfill({ json:{ code:200, data:{ dispatch:{ ...dispatch, lines:[line] } } } }))
    await page.route('**/prod-api/mes/plating/dispatches/41/returns', route => {
      posted.push(route.request().postDataJSON())
      return posted.length===1 ? route.abort('connectionreset') : route.fulfill({ json:{ code:200, data:{} } })
    })
    await login(page, '/plating?stageKey=AFTER&lane=RETURN&batch=D-41')
    const open = page.getByRole('button',{name:'登记实收'})
    const dialog = page.getByRole('dialog',{name:'登记本次回货'})
    const qty = dialog.getByLabel('本次实收数量')
    const submit = dialog.getByRole('button',{name:'确认本次回货'})
    await open.click()
    await expect(qty).toHaveValue('10')
    await qty.fill('4')
    await submit.click()
    const review = page.locator('.smart-review')
    await expect(review).toContainText('剩余 6 件')
    await expect(review).toContainText('本批缺少有效图稿')
    await review.getByRole('button',{name:'返回修改'}).click()
    await dialog.getByRole('button',{name:'取消'}).click()
    await open.click()
    await expect(qty).toHaveValue('4')
    await dialog.getByRole('button',{name:'取消'}).click()
    line.reviewVersion = 'v2'
    line.pendingReturnQuantity = 7
    await open.click()
    await expect(submit).toBeDisabled()
    await dialog.getByRole('button',{name:/放弃旧草稿/}).click()
    await expect(qty).toHaveValue('7')
    await submit.click()
    expect(posted).toEqual([])
    expect(requests.some(r => r.method==='POST')).toBe(false)
    await review.locator('.commit').click()
    await dialog.getByRole('button',{name:'重试原提交'}).click()
    await expect(dialog).toBeHidden()
    expect(posted).toHaveLength(2)
    expect(posted[1]).toEqual(posted[0])
    expect(posted[0].lines).toMatchObject([{dispatchLineId:51,quantity:7,reviewVersion:'v2'}])
  })

  test('retains an ordinary worker’s exact return link outside the simplified default view', async ({ page }) => {
    const requests = await platingBackend(page, ['mes:plating:work'])
    const returnBatch = `D-${dispatch.dispatchId}`
    await login(page, `/plating?stageKey=AFTER&lane=RETURN&batch=${returnBatch}`)
    const match = page.getByRole('region', { name:'批次核对结果' })
    await expect(match.getByText(identity.serialNo, { exact:true })).toBeVisible()
    await expect(match.getByRole('button', { name:'登记实收' })).toBeVisible()
    expect(lookupRequests(requests)).toEqual([{ batch:returnBatch, lane:'RETURN', stageKey:'AFTER' }])
    await page.getByRole('link', { name:'电镀工作台', exact:true }).click()
    await expect(page.getByRole('heading', { name:'我的待办', exact:true })).toBeVisible()
    await page.getByRole('button', { name:'电镀后', exact:true }).click()
    await expect(page.getByRole('heading', { name:'镀层凭证', exact:true })).toBeVisible()
    await expect(page.getByText('当前账号没有登记镀层凭证的权限。')).toBeVisible()
    await expect(match).toHaveCount(0)
  })

  test('presents exceptional receipt and report approval as separate operations for an authorized worker', async ({ page }) => {
    const requests = await platingBackend(page, ['mes:plating:work', 'badge:flow:receive', 'mes:coating:reconcile'])
    await login(page, '/plating')
    const operations = page.getByRole('group', { name:'工序额外操作' })
    await expect(operations.getByRole('button')).toHaveText(['异常收货', '补报审批'])
    await expect(page.getByRole('button', { name:'待质检', exact:true })).toHaveCount(0)
    await operations.getByRole('button', { name:'异常收货' }).click()
    await expect(page.getByRole('heading', { name:'异常收货', exact:true })).toBeVisible()
    await operations.getByRole('button', { name:'补报审批' }).click()
    await expect(page.getByRole('heading', { name:'补报审批', exact:true })).toBeVisible()
    await expect.poll(() => requests.filter(({ path }) => path === '/coating/workbench').map(({ query }) => query.pendingMakeup)).toEqual([undefined,'true'])
    await page.getByRole('button', { name:'返回待办' }).click()
    await expect(page.getByRole('heading', { name:'我的待办' })).toBeVisible()
  })
}
