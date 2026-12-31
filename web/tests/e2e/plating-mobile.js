import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { backend, login } from './fixtures'

const order = {
  workorderId:100, serialNo:'621128', orderNo:'TEST-PLATING-100', orderQuantity:120,
  stageKey:'BEFORE', stageId:8, stageVersion:2, attemptNo:1, batchKind:'BULK',
  sourceBatch:'TEST-BULK', platingColor:'亮镍', supplierName:'测试电镀厂'
}
const lot = { ...order, reviewVersion:'r1', dispatchId:41, dispatchNo:'PL202612140000000000000041', dispatchLineId:51, batchNo:1 }
const inspection = { ...lot, key:'INSPECTION:52', lane:'INSPECTION', returnId:42, returnLineId:52, quantity:2, photoCount:0 }
const returning = { ...lot, stageKey:'AFTER', key:'RETURN:51', lane:'RETURN', sentQuantity:120, returnedQuantity:110, quantity:10 }
const outgoing = { ...order, key:'SEND:8', lane:'SEND', quantity:120 }
const unrelated = { ...order, key:'RECEIVE:9', lane:'RECEIVE', quantity:35, stageId:9,
  workorderId:101, serialNo:'621129', orderNo:'TEST-PLATING-101', sourceBatch:'OTHER-BULK' }
const inspectionLink = '/plating?stageKey=AFTER&lane=INSPECTION&batch=R-52'
const worker = ['mes:plating:work']
const button = (scope, name) => scope.getByRole('button', { name, exact:true })
const picture = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')

async function openBoard(page, { path='/plating', permissions=['mes:plating:manage'], task=inspection, extra } = {}) {
  await backend(page, { permissions })
  const requests = []
  let current = task
  let uploaded = false
  const stages = [{
    stageId:8, workshopCode:'FORGEFLOW-N008', workshopName:'电镀前', isFirstStage:false,
    canViewExceptionReceive:true, canViewMakeup:true, makeupPendingCount:1
  }]
  await page.route('**/prod-api/mes/{plating,coating,stage-handoffs,flow-trial}/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const query = Object.fromEntries(url.searchParams)
    const endpoint = request.method() + ' ' + url.pathname.replace('/prod-api/mes/', '')
    requests.push({ endpoint, query, request })
    const ok = data => route.fulfill({ json:{ code:200, data } })
    switch (endpoint) {
      case 'GET plating/mobile/tasks': {
        // The steps and batch lookup share one permission-scoped list.
        const search = (query.search || '').toLowerCase()
        const matches = (extra ? [extra,current] : [current]).filter(row =>
          [row.serialNo,row.orderNo,row.sourceBatch,row.dispatchNo,row.supplierName].some(value => value?.toLowerCase().includes(search)) ||
          (row.returnLineId && query.search === 'R-' + row.returnLineId))
        const rows = matches.filter(row => ['ALL',row.lane].includes(query.lane))
        return ok({ rows, total:rows.length, allTotal:matches.length, pendingCount:0,
          pageNum:Number(query.pageNum), pageSize:Number(query.pageSize) })
      }
      case 'GET plating/mobile/orders/100':
        return ok({
          rows:[current],
          batches:current.batchNo ? [{ ...current, status:task === inspection ? '合格 118 件已发起交接' : '待回货' }] : [],
          records:task === inspection ? [{ title:'发起交接', remark:'上色过程', quantity:118, batchNo:1, returnLineId:52 }] : []
        })
      case 'GET plating/mobile/orders/100/artwork':
      case 'GET plating/mobile/orders/101/artwork':
        return route.fulfill({ contentType:'image/png', body:picture })
      case 'POST plating/returns/42/photos':
        uploaded = true
        return ok({ photoId:60 })
      case 'POST plating/returns/42/inspect': {
        if (!uploaded) return route.fulfill({ json:{ code:409, msg:'缺少本批凭证' } })
        const line = request.postDataJSON().lines[0]
        current = { ...inspection, key:'REPLATE:52', lane:'REPLATE', quantity:line.replateQuantity }
        return ok({ automaticHandoffs:[{ nextStageName:'上色过程', quantity:line.qualifiedQuantity }] })
      }
      case 'GET stage-handoffs/plating-orders':
      case 'GET flow-trial/plating-orders': {
        const rows = query.stageKey === 'BEFORE' ? [{ ...order, enabled:true, stages }] : []
        return ok({ rows, total:rows.length })
      }
      default:
        await route.fulfill({ json:{ code:404, msg:'Unmocked ' + endpoint } })
        throw new Error('Unmocked workbench request: ' + endpoint)
    }
  })
  await login(page, path)
  await expect.poll(() => requests.some(r => r.endpoint === 'GET plating/mobile/tasks')).toBe(true)
  expect(requests.find(r => r.endpoint === 'GET plating/mobile/tasks').query).toEqual({ lane:'ALL',pageNum:'1',pageSize:'100' })
  return requests
}

async function expectInspection(page) {
  await expect(page.getByRole('heading', { name:order.serialNo })).toBeVisible()
  await button(page,'质检第 1 批 · 2 件').click()
  const sheet = page.getByRole('dialog', { name:'质检', exact:true })
  await expect(sheet).toContainText('第 1 批 · R-52')
  await expect(button(sheet,'确认结果')).toBeDisabled()
  return sheet
}

export function mobilePlatingTests() {
  test.use({ viewport:{ width:390, height:844 } })

  test('searches by serial and shows inspection and coloring handoff history', async ({ page }) => {
    const requests = await openBoard(page, { extra:unrelated })
    const tabs = page.getByRole('navigation',{ name:'电镀任务' })
    await button(tabs,'质检 1').click()
    await expect(button(tabs,'质检 1')).toHaveAttribute('aria-pressed','true')
    await expect(button(page,'查看 621128 订单详情')).toBeVisible()
    await button(tabs,'接收 1').click()
    await expect(button(page,'查看 621129 订单详情')).toBeVisible()
    await page.getByLabel('流水号或订单号').fill(order.serialNo)
    await button(page,'查找').click()
    await expect(page.getByText('找到 1 批')).toBeVisible()
    await expect(button(page,'查看 621129 订单详情')).toHaveCount(0)
    await button(page,'查看 621128 订单详情').click()
    await expect(button(page,'质检第 1 批 · 2 件')).toBeVisible()
    expect(requests.filter(r => r.endpoint === 'GET plating/mobile/tasks')).toHaveLength(2)
    await expect(page.getByText('合格 118 件已发起交接')).toBeVisible()
    await button(page,'查看订单记录').click()
    await expect(page.getByRole('dialog')).toContainText('发起交接 118 件')
    await expect(page.getByRole('dialog')).toContainText('上色过程')
    expect(requests.every(r => r.request.method() === 'GET')).toBe(true)
  })

  test('requires batch proof, validates quantities, submits once and refreshes replate tasks', async ({ page }) => {
    const requests = await openBoard(page)
    await button(page,'查看 621128 订单详情').click()
    const sheet = await expectInspection(page)
    const allGood = sheet.locator('.plate-submit')
    await sheet.getByLabel('从相册选择').setInputFiles({ name:'proof.png', mimeType:'image/png', buffer:picture })
    await expect(allGood).toBeDisabled()
    await button(sheet,'确认上传').click()
    await expect(allGood).toBeDisabled()
    await button(sheet,'无不合格（0 件）').click()
    await expect(allGood).toBeEnabled()
    const upload = requests.find(r => r.endpoint.endsWith('/photos')).request
    const form = await new Response(upload.postDataBuffer(), { headers:upload.headers() }).formData()
    expect(form.get('returnLineId')).toBe('52')
    expect(form.get('operationId')).toBeTruthy()
    expect(form.get('operationId')).toBe(upload.headers()['idempotency-key'])
    expect(form.get('file').size).toBe(picture.length)
    await button(sheet,'有不合格的').click()
    const save = button(sheet,'确认结果')
    const bad = sheet.getByLabel('有几件不合格？')
    await bad.fill('0')
    await expect(save).toBeDisabled()
    await bad.fill('3')
    await expect(save).toBeDisabled()
    await expect(sheet.getByRole('alert')).toContainText('1 到 2')
    expect(requests.some(r => r.endpoint.endsWith('/inspect'))).toBe(false)
    await bad.fill('1')
    await expect(sheet.getByText('1 件合格，待派单')).toBeVisible()
    await expect(sheet.getByText('1 件不合格，待返镀')).toBeVisible()
    await sheet.getByLabel('不合格原因').fill('色差')
    await save.click()
    await page.locator('.smart-review .commit').click()
    await expect(page.getByText('合格件已发起交接，等下道工序签收')).toBeVisible()
    await expect(button(page,'送返镀')).toBeVisible()
    await expect(button(page,'质检 0')).toBeVisible()
    await expect(button(page,'质检')).toHaveCount(0)
    const posts = requests.filter(r => r.request.method() === 'POST')
    expect(posts.map(r => r.endpoint)).toEqual(['POST plating/returns/42/photos','POST plating/returns/42/inspect'])
    const submitted = posts[1].request.postDataJSON()
    expect(submitted.operationId).toBeTruthy()
    expect(submitted.operationId).toBe(posts[1].request.headers()['idempotency-key'])
    expect(submitted.lines).toMatchObject([{ returnLineId:52, quantity:2, qualifiedQuantity:1, replateQuantity:1, defectQuantity:0 }])
    await button(page,'送返镀').click()
    const replate = page.getByRole('dialog',{ name:'送返镀' })
    await expect(button(replate,'全部 1 件')).toBeVisible()
    await button(replate,'只发一部分').click()
    await expect(replate.getByLabel('本次件数')).toHaveAttribute('max','1')
  })

  test('decodes an inspection QR image and selects its return line', async ({ page }) => {
    const requests = await openBoard(page, { extra:unrelated })
    await button(page,'扫码').click()
    const buffer = await QRCode.toBuffer('https://mes.example.test' + inspectionLink)
    const [chooser] = await Promise.all([page.waitForEvent('filechooser'), button(page,'从相册选择').click()])
    await chooser.setFiles({ name:'inspection.png', mimeType:'image/png', buffer })
    await expectInspection(page)
    expect(requests.filter(r => r.endpoint === 'GET plating/mobile/tasks')).toHaveLength(2)
    expect(requests.some(r => r.endpoint === 'GET plating/mobile/orders/100')).toBe(true)
  })

  test('opens the matching batch from an inspection link', async ({ page }) => {
    const requests = await openBoard(page, { path:inspectionLink, extra:unrelated })
    await expectInspection(page)
    expect(requests.some(r => r.endpoint === 'GET plating/mobile/orders/100')).toBe(true)
  })

  test('opens the arrival for dispatch with its authorized quantity', async ({ page }) => {
    const requests = await openBoard(page, { permissions:worker, task:outgoing, extra:unrelated,
      path:'/plating?stage=FORGEFLOW-N008&arrivals=' + order.serialNo })
    await expect(page.getByText('新到订单 1 批')).toBeVisible()
    await expect(button(page,'查看 621129 订单详情')).toHaveCount(0)
    await button(page,'查看 621128 订单详情').click()
    await button(page,'登记外发 · 120 件').click()
    const sheet = page.getByRole('dialog',{ name:'外发' })
    await expect(sheet).toContainText(order.platingColor)
    await button(sheet,'只发一部分').click()
    const quantity = sheet.getByLabel('本次件数')
    await expect(quantity).toHaveAttribute('max','120')
    await quantity.fill('121')
    await expect(button(sheet,'确认外发')).toBeDisabled()
    await quantity.fill('120')
    await expect(button(sheet,'确认外发 120 件')).toBeEnabled()
    expect(requests.every(r => r.request.method() === 'GET')).toBe(true)
  })

  test('keeps inspection, replate and coating controls out of worker navigation', async ({ page }) => {
    const requests = await openBoard(page, { permissions:worker, task:returning })
    await expect(button(page,'回货')).toBeVisible()
    const tabs = page.getByRole('navigation', { name:'电镀任务' })
    await expect(tabs.getByRole('button')).toHaveText([/^接收\s*0$/,/^外发\s*0$/,/^回货\s*1$/,/^派单\s*0$/])
    await button(page,'更多').click()
    const menu = page.getByRole('dialog', { name:'更多' })
    await expect(button(menu,'刷新订单')).toBeVisible()
    await expect(menu.getByRole('button', { name:/质检|复检|返镀|镀层凭证/ })).toHaveCount(0)
    expect(requests.some(r => r.endpoint.includes('coating/') || r.query.stageKey === 'AFTER')).toBe(false)
  })

  test('does not expose restricted proofs through a worker link', async ({ page }) => {
    const requests = await openBoard(page, { permissions:worker, task:returning,
      path:'/plating?lane=COAT_PROOF&stageKey=AFTER&batch=R-52' })
    await expect(page.getByLabel('流水号或订单号')).toHaveValue('R-52')
    await expect(page.getByText('没找到这张单，请核对单号')).toBeVisible()
    await expect(page.getByRole('button',{ name:/镀层凭证|原图|质检|复检|返镀/ })).toHaveCount(0)
    await expect(page.getByLabel('拍照上传')).toHaveCount(0)
    expect(requests.map(r => r.endpoint)).toEqual(['GET plating/mobile/tasks'])
  })

  test('opens the worker return link by dispatch number and limits the outstanding quantity', async ({ page }) => {
    const requests = await openBoard(page, { permissions:worker, task:returning, extra:unrelated,
      path:'/plating?stageKey=AFTER&lane=RETURN&batch=' + lot.dispatchNo })
    await button(page,'登记回货 · 10 件').click()
    const sheet = page.getByRole('dialog',{ name:'回货' })
    await expect(sheet).toContainText('本批送出 120 件 · 已回 110 件 · 待回 10 件')
    await button(sheet,'只回一部分').click()
    const qty = sheet.getByLabel('本次件数')
    await expect(qty).toHaveAttribute('max','10')
    await qty.fill('11')
    await expect(button(sheet,'确认回货')).toBeDisabled()
    await qty.fill('10')
    await expect(button(sheet,'确认回货 10 件')).toBeEnabled()
    expect(requests.some(r => r.endpoint === 'GET plating/mobile/orders/100')).toBe(true)
    expect(requests.every(r => r.request.method() === 'GET')).toBe(true)
  })

  test('separates exceptional receipt and makeup approval for authorized workers', async ({ page }) => {
    const requests = await openBoard(page, { task:returning,
      permissions:[...worker,'badge:flow:receive','mes:coating:reconcile'] })
    await expect(button(page,'回货')).toBeVisible()
    await expect(page.getByRole('button',{ name:/质检/ })).toHaveCount(0)
    const base = process.env.VITE_ENABLE_STAGE_HANDOFF === 'true' ? 'stage-handoffs' : 'flow-trial'
    for (const mode of ['异常收货','补报审批']) {
      await button(page,'更多').click()
      await button(page.getByRole('dialog',{ name:'更多' }),mode).click()
      const dialog = page.getByRole('dialog', { name:mode })
      await expect(dialog.getByLabel('查找异常工单')).toBeVisible()
      await expect(dialog).toContainText(order.orderNo)
      if (process.env.VITE_ENABLE_STAGE_HANDOFF === 'true' || process.env.VITE_ENABLE_STAGE_HANDOFF_TRIAL === 'true') {
        await expect(dialog.getByRole('button', { name:/电镀前 ·/ })).toHaveText([mode === '异常收货' ? '电镀前 · 异常收货' : '电镀前 · 补报审批 1'])
      }
      await page.keyboard.press('Escape')
      await expect(dialog).toBeHidden()
    }
    expect(requests.every(r => r.request.method() === 'GET')).toBe(true)
    const queries = requests.filter(r => r.endpoint === 'GET ' + base + '/plating-orders')
    expect(queries.map(r => r.query.stageKey).sort()).toEqual(['AFTER','AFTER','BEFORE','BEFORE'])
  })
}
