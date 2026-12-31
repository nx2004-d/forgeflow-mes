import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { login } from './fixtures'

const progressPng = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')

// Mock the independent coloring namespace. Session endpoints still come from /prod-api.
async function v2Fixture(page, { admin = false, canOperate, quantity = 100, status = 'WAIT_ASSIGN', platingPending = false, wholeRework = null, intake = false } = {}) {
  await page.route('**/prod-api/**', route => {
    const path = new URL(route.request().url()).pathname
    const json = data => route.fulfill({ json: data })
    if (path.endsWith('/captchaImage')) return json({ code: 200, captchaEnabled: false })
    if (path.endsWith('/login')) return json({ code: 200, token: 'fixture-token' })
    if (path.endsWith('/getInfo')) return json({ code: 200, user: { userId: admin ? 1 : 7, userName: admin ? 'admin' : 'demo_color' },
      roles: [admin ? 'admin' : 'coloring_operator'], permissions: [admin ? '*:*:*' : 'mes:coloring:work'] })
    if (path.endsWith('/getRouters')) return json({ code: 200, data: [] })
    if (path.endsWith('/coloring-receipts')) return json({code:200,data:{rows:[]}})
    return json({ code: 200, data: {} })
  })

  const state = { status, quantity, platingPending, platingBlockers: [], assignments: [], inspections: [], reports: [], nextStage: null, hasFeedback: false, feedbacks: [], photos: [], completed: [], wholeRework, intake }
  // A voided row keeps its history but no longer counts towards the assigned total.
  const live = () => state.assignments.filter(a => !a.voided)
  const assigned = () => live().reduce((s,a)=>s+a.quantity,0)
  const splitFull = () => assigned() >= state.quantity
  // The backend owns the serial flow and reports which step is open. The mock
  // mirrors it: the split step ends once the whole batch is distributed.
  const flags = () => {
    const full = splitFull()
    const rework = state.status === 'REWORK'
    return {
      canReceive: state.status === 'WAIT_RECEIVE',
      canAssign: (state.status === 'WAIT_ASSIGN' || rework) && !full,
      canEditAssign: state.status === 'WAIT_ASSIGN' || rework,
      canProgress: (state.status === 'WAIT_ASSIGN' && full) || rework || (state.platingPending && state.photos.length > 0),
      canCompleteProgress: full && !state.platingPending,
      canInspect: state.status === 'WAIT_INSPECT' || rework,
      canReport: state.status === 'WAIT_REPORT',
      locked: state.status === 'DONE'
    }
  }
  const summary = () => ({
    id: 1, workOrderNo: 'WO-COLOR-V2', serialNo: '490001', orderNo: 'WO-COLOR-V2',
    styleName: '上色样例', model: '001', batchNo: 'CV2-TEST', artworkCount: 0, artworkId: null,
    quantity: state.quantity, receivedQty: state.quantity, status: state.status,
    todo: { WAIT_RECEIVE:'待收料', WAIT_ASSIGN:'待分工', WAIT_INSPECT:'待质检', WAIT_REPORT:'待报工', REWORK:'待返工', DONE:'已完成' }[state.status] || state.status,
    assignedQty: assigned(), assignmentPhase: live().length ? 'PARTIAL' : 'UNASSIGNED', rework: state.wholeRework
  })
  const detail = () => ({
    ...summary(), canOperate, platingPending: state.platingPending, platingBlockers: state.platingBlockers,
    platingOrderQuantity: platingPending ? quantity + 2 : quantity,
    assignmentSummary: { total: state.quantity, assigned: assigned(),
      remain: state.quantity - assigned(), phase: live().length ? 'PARTIAL' : 'UNASSIGNED',
      assignedFull: splitFull() },
    stepFlags: flags(),
    assignments: state.assignments.map((a,i)=>({ id:i+1, worker_name:a.workerName, quantity:a.quantity, actor_name:'demo_color', created_at:'2026-12-04 09:00:00', voided:a.voided || 0 })),
    inspections: state.inspections, reports: state.reports, nextStage: state.nextStage, feedbacks: state.feedbacks,
    // The feedback target is a list taken from this order's own stage chain, so
    // the mock mirrors the backend field instead of leaving the select empty.
    stages: [
      { seq_no:1, workshop_code:'FORGEFLOW-N001', workshop_name:'黑白稿', stage_status:'DONE' },
      { seq_no:2, workshop_code:'FORGEFLOW-N005', workshop_name:'冲压品检', stage_status:'BLOCKED' },
      { seq_no:3, workshop_code:'FORGEFLOW-N009', workshop_name:'电镀后', stage_status:'BLOCKED' },
      { seq_no:4, workshop_code:'FORGEFLOW-N011', workshop_name:'上色过程', stage_status:'BLOCKED' },
      { seq_no:5, workshop_code:'FORGEFLOW-N013', workshop_name:'上色打样过程', stage_status:'BLOCKED' },
      { seq_no:6, workshop_code:'FORGEFLOW-N014', workshop_name:'上色打样样品', stage_status:'BLOCKED' },
      { seq_no:7, workshop_code:'FORGEFLOW-N015', workshop_name:'印刷样品', stage_status:'BLOCKED' },
      { seq_no:8, workshop_code:'FORGEFLOW-N020', workshop_name:'包装品检', stage_status:'BLOCKED' }
    ],
    progress: [
      { workshopCode:'FORGEFLOW-N011', workshopName:'上色过程', available:true, completed:state.completed.includes('FORGEFLOW-N011'), uploadable:true, photos:state.photos },
      { workshopCode:'FORGEFLOW-N013', workshopName:'上色打样过程', available:true, completed:false, uploadable:true, photos:[] },
      { workshopCode:'FORGEFLOW-N014', workshopName:'上色打样样品', available:true, completed:false, uploadable:false, photos:[] }
    ]
  })

  const coloringApi = '/prod-api/api/coloring'
  await page.route(`**${coloringApi}/**`, route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice(coloringApi.length)
    const method = route.request().method()
    const json = data => route.fulfill({ json: data })
    if (path === '/task-board' && method === 'GET') {
      const filter = url.searchParams.get('status')
      // Mirrors the backend filter mapping: 未完成 covers everything but DONE,
      // 已完成 is DONE, 反馈 is the orders that carry feedback rows.
      const visible = !filter || filter === '全部'
        || (filter === '未完成' && state.status !== 'DONE')
        || (filter === '已完成' && state.status === 'DONE')
        || (filter === '反馈' && state.hasFeedback)
        || (filter === 'ROUTE_REWORK' && state.wholeRework && state.status !== 'DONE')
        || filter === state.status
      const rows = visible
        ? [{ ...summary(), ...(state.intake ? { kind:'INTAKE', key:'intake:1', payload:'WO-COLOR-V2' } : { kind:'PRODUCTION', key:'production:1' }) }]
        : []
      const reworkPendingCount = state.wholeRework?.canReceive === true && state.status === 'WAIT_RECEIVE' ? 1 : 0
      return json({ code: 200, data: { rows, total: rows.length, pageNum: 1, pageSize: 10, reworkPendingCount } })
    }
    if (path === '/scan' && method === 'POST') {
      state.intake = false
      return json({ code:200, data:{ job:detail() } })
    }
    if (path === '/jobs/1/receive' && method === 'POST') {
      state.status = 'WAIT_ASSIGN'
      if (state.wholeRework) state.wholeRework.status = 'IN_PROGRESS'
      return json({ code:200, data:{} })
    }
    if (path === '/jobs/1' && method === 'GET') return json({ code: 200, data: detail() })
    if (path === '/photos/1' && method === 'GET') return route.fulfill({ contentType: 'image/png', body: progressPng })
    if (path === '/jobs/1/progress/photos' && method === 'POST') {
      state.photos.push({ id: 1, originalName: 'progress.png', contentUrl: '/photos/1' })
      const operationId = route.request().postData().match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
      return json({ code: 200, data: {jobId:1,operationId,photoId:1} })
    }
    if (path === '/jobs/1/progress/complete' && method === 'POST') {
      state.completed.push(route.request().postDataJSON().workshopCode)
      return json({ code: 200, data: {} })
    }
    if (path === '/jobs/1/assignments' && method === 'POST') {
      const body = route.request().postDataJSON()
      state.assignments.push({ workerName: body.workerName, quantity: Number(body.quantity), voided: 0 })
      return json({ code: 200, data: { id: state.assignments.length, operationId:body.operationId, jobId:1,
        workerName:body.workerName, quantity:body.quantity, overAllocated:false, summary:detail().assignmentSummary } })
    }
    if (path === '/jobs/1/feedbacks' && method === 'POST') {
      const body = route.request().postDataJSON()
      state.feedbacks.push({feedback_id: state.feedbacks.length + 1, content: body.content, direction: body.direction, target_stage: body.targetStage, source_name: 'demo_color'})
      state.hasFeedback = true
      return json({ code: 200, data: {} })
    }
    const editMatch = path.match(/^\/jobs\/1\/assignments\/(\d+)$/)
    if (editMatch && method === 'POST') {
      const body = route.request().postDataJSON()
      const row = state.assignments[Number(editMatch[1]) - 1]
      if (row) { row.workerName = body.workerName; row.quantity = Number(body.quantity) }
      return json({ code: 200, data: { id: Number(editMatch[1]), summary: detail().assignmentSummary } })
    }
    const voidMatch = path.match(/^\/jobs\/1\/assignments\/(\d+)\/void$/)
    if (voidMatch && method === 'POST') {
      const row = state.assignments[Number(voidMatch[1]) - 1]
      if (row) row.voided = 1
      return json({ code: 200, data: { summary: detail().assignmentSummary } })
    }
    return json({ code: 200, data: {} })
  })
  return state
}

test('coloring keeps and clears the production arrival range independently of the search', async ({ page }) => {
  await page.setViewportSize({ width:360, height:780 })
  await v2Fixture(page)
  const queries = []
  page.on('request', request => {
    if (request.url().includes('/api/coloring/task-board')) {
      queries.push(Object.fromEntries(new URL(request.url()).searchParams))
    }
  })
  await login(page, '/coloring')
  const input = page.getByRole('searchbox', { name:'搜索工单' })
  await input.fill('490001')
  await input.press('Enter')
  await page.getByRole('button', { name:'到岗日期', exact:true }).click()
  const calendar = page.getByRole('dialog', { name:'到岗日期' })
  await calendar.getByRole('button', { name:'今天', exact:true }).click()
  await calendar.getByRole('button', { name:'应用日期', exact:true }).click()
  await expect.poll(() => queries.at(-1)).toMatchObject({
    search:'490001', pageNum:'1', dateFrom:expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/)
  })
  const selected = queries.at(-1).dateFrom
  expect(queries.at(-1).dateTo).toEqual(selected)
  await expect(page.getByText(/^生产任务 · 到岗\s+\d/)).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name:'清除日期', exact:true })).toBeVisible()
  await expect.poll(() => queries.at(-1)?.dateFrom).toBe(selected)
  await page.getByRole('button', { name:'清除日期', exact:true }).click()
  await expect.poll(() => queries.at(-1)?.dateFrom).toBeUndefined()
  await expect(input).toHaveValue('490001')
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360)
})

test('quick pagination navigates and jumps through 110 coloring tasks without changing filters', async ({ page }) => {
  await page.setViewportSize({ width:320, height:760 })
  await v2Fixture(page)
  const queries = []
  const tasks = Array.from({ length:110 }, (_, index) => ({
    id:index+1, key:`production:${index+1}`, kind:'PRODUCTION', serialNo:String(490001+index),
    orderNo:`PAGE-${index+1}`, quantity:50, receivedQty:50, assignedQty:0,
    status:'WAIT_ASSIGN', todo:'待分工', artworkCount:0
  }))
  let total = tasks.length
  await page.route('**/prod-api/api/coloring/task-board?**', route => {
    const query = Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(query)
    const number = Number(query.pageNum), size = Number(query.pageSize)
    return route.fulfill({json:{code:200,data:{rows:tasks.slice((number-1)*size, Math.min(number*size,total)),
      total, pageNum:number, pageSize:size}}})
  })
  await login(page, '/coloring')
  const pager = page.getByRole('navigation', {name:'快捷翻页'})
  const label = pager.getByRole('button', {name:/跳转页码/})
  const prev = pager.getByRole('button', {name:'上一页',exact:true})
  const next = pager.getByRole('button', {name:'下一页',exact:true})
  await expect(label).toContainText('1 / 10')
  await expect(prev).toBeDisabled()
  await expect(next).toBeEnabled()
  await expect(page.locator('.task-card')).toHaveCount(12)
  expect((await pager.boundingBox()).y).toBeLessThan((await page.locator('.task-card').first().boundingBox()).y)

  await page.getByRole('button',{name:'到岗日期',exact:true}).click()
  const calendar = page.getByRole('dialog',{name:'到岗日期'})
  await calendar.getByRole('button',{name:'今天',exact:true}).click()
  await calendar.getByRole('button',{name:'应用日期',exact:true}).click()
  await expect.poll(()=>queries.at(-1)?.dateFrom).toMatch(/^\d{4}-\d{2}-\d{2}$/)
  const date = queries.at(-1).dateFrom
  await next.click()
  await expect(label).toContainText('2 / 10')
  await expect(page.locator('.task-card').first()).toContainText('490013')
  expect(queries.at(-1)).toMatchObject({ pageNum:'2', status:'未完成', dateFrom:date, dateTo:date })

  await label.click()
  const dialog = page.getByRole('dialog',{name:'跳转页码'})
  const input = dialog.getByRole('spinbutton',{name:'页码'})
  const jump = dialog.getByRole('button',{name:'跳转',exact:true})
  await input.fill('11')
  await expect(jump).toBeDisabled()
  await input.fill('10')
  await jump.click()
  await expect(label).toContainText('10 / 10')
  await expect(next).toBeDisabled()
  await expect(page.locator('.task-card')).toHaveCount(2)
  expect(queries.at(-1)).toMatchObject({ pageNum:'10', status:'未完成', dateFrom:date, dateTo:date })
  await prev.click()
  await expect(label).toContainText('9 / 10')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth <= innerWidth)).toBe(true)

  total = 25
  await page.getByRole('button',{name:'刷新',exact:true}).click()
  await expect(label).toContainText('3 / 3')
  await expect(page.locator('.task-card')).toHaveCount(1)
  await expect(next).toBeDisabled()
})

test('上色分页连续异常时停止加载，保留旧列表，重试后恢复目标页', async ({ page }) => {
  await v2Fixture(page)
  const requests = []
  let broken = false
  await page.route('**/prod-api/api/coloring/task-board?**', route => {
    const pageNum = Number(new URL(route.request().url()).searchParams.get('pageNum'))
    requests.push(pageNum)
    const id = broken ? 9 : pageNum
    const rows = [{ id, key:'production:' + id, kind:'PRODUCTION', serialNo:'49000' + id, status:'WAIT_ASSIGN' }]
    return route.fulfill({ json:{ code:200, data:{ rows, pageNum:id, pageSize:1, total:2 } } })
  })
  await login(page, '/coloring')
  const board = page.locator('.task-board')
  const pager = page.getByRole('navigation', { name:'快捷翻页' })
  await expect(board.locator('.task-serial')).toHaveText('490001')
  broken = true
  await pager.getByRole('button', { name:'下一页' }).click()
  const alert = page.getByRole('alert').filter({ hasText:'分页异常' })
  await expect(alert).toContainText('当前显示上次读取的任务')
  await expect(board).toHaveAttribute('aria-busy', 'false')
  await expect(board.locator('.task-serial')).toHaveText('490001')
  await expect(pager).toContainText('1 / 2')
  expect(requests).toEqual([1, 2, 2])
  broken = false
  await alert.getByRole('button', { name:'重试加载' }).click()
  await expect(board.locator('.task-serial')).toHaveText('490002')
  await expect(pager).toContainText('2 / 2')
  await expect(alert).toHaveCount(0)
  expect(requests).toEqual([1, 2, 2, 2])
})

test('opens coloring intake from an album QR and keeps its live camera option', async ({ page }) => {
  await page.setViewportSize({ width:360, height:760 })
  await v2Fixture(page, { intake:true, canOperate:true })
  await login(page, '/coloring')
  const search = page.getByRole('form', { name:'搜索和筛选' })
  await search.getByRole('button', { name:'扫码录入', exact:true }).click()
  const sheet = page.getByRole('dialog', { name:'扫码方式' })
  await expect(sheet.getByRole('button', { name:'实时扫码' })).toBeVisible()
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'),
    sheet.getByRole('button', { name:'从相册选择' }).click()])
  const posts = []
  page.on('request', r => { if (r.method()==='POST' && r.url().includes('/api/coloring/')) posts.push(r.url()) })
  await chooser.setFiles({ name:'order.png', mimeType:'image/png', buffer:await QRCode.toBuffer('WO-COLOR-V2') })
  const preview = page.getByRole('region',{ name:'上色扫码核对' })
  await expect(preview).toContainText('流水号 490001')
  expect(posts).toEqual([])
  const request = page.waitForRequest(r => r.url().endsWith('/api/coloring/scan') && r.method() === 'POST')
  await preview.getByRole('button',{ name:'确认收料，核对实收数' }).click()
  expect((await request).postDataJSON()).toEqual({ payload:'WO-COLOR-V2' })
  await expect(sheet).not.toBeVisible()
  await expect(page.getByRole('button', { name:'继续分工' })).toBeVisible()
})

test('打开待收料卡片和关闭核对页均不创建上色任务',async({page})=>{
  await page.setViewportSize({width:360,height:760})
  await v2Fixture(page,{intake:true,canOperate:true})
  const posts=[]
  page.on('request',request=>{ if (request.method()==='POST' && request.url().includes('/api/coloring/')) posts.push(request.url()) })
  await login(page,'/coloring')
  await page.locator('.task-card .task-meta').click()
  const preview=page.getByRole('region',{name:'上色扫码核对'})
  await expect(preview).toContainText('流水号 490001')
  await page.locator('#coloring-scan-panel').getByRole('button',{name:'关闭',exact:true}).click()
  await expect(preview).toBeHidden()
  expect(posts).toEqual([])
})

test('system admin can assign, upload and complete a coloring step on mobile', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 667 })
  const state = await v2Fixture(page, { admin: true, canOperate: true })
  await login(page, '/coloring')
  await expect(page.getByRole('button', { name: '扫码录入' })).toBeVisible()
  await page.getByRole('button', { name: '490001', exact: true }).click()
  const assign = page.getByRole('button', { name: '继续分工' })
  await expect(page.getByRole('heading', { name: '打样决策' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '登记决定' })).toHaveCount(0)
  await expect(page.getByLabel('客户决定')).toHaveCount(0)
  await assign.click()
  await expect(page.getByLabel('人员姓名')).toBeInViewport()
  await expect(page.locator('.progress-node .upload-panel')).toHaveCount(0)
  await page.getByLabel('人员姓名').fill('员工甲')
  await page.getByRole('button', { name: '全部 100 件' }).click()
  await expect(page.getByLabel('分配数量')).toHaveValue('100')
  expect(state.assignments).toHaveLength(0)
  await page.getByRole('button', { name: '添加分工' }).click()
  const node = page.locator('.progress-node').filter({ hasText: '上色过程' })
  await expect(node.getByText('拍照上传')).toBeVisible()
  await expect(assign).toHaveCount(0)
  await node.getByLabel('上传图片').setInputFiles({ name: 'progress.png', mimeType: 'image/png', buffer: progressPng })
  await expect(node.getByText('已上传照片')).toBeVisible()
  await expect(page.getByText(/照片已上传，进度看板已同步/)).toBeVisible()
  await expect(node.locator('.photo-frame img')).toHaveJSProperty('naturalWidth', 1)
  await node.getByRole('button', { name: '标记上色过程完成' }).click()
  await expect(node.getByText('已完成')).toBeVisible()
  expect(state.completed).toEqual(['FORGEFLOW-N011'])
})

test('上色进度详情中的自检可取消、裁剪后返回，合格后只重试一次原操作', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 667 })
  const state = await v2Fixture(page, { canOperate: true })
  state.assignments.push({ workerName: '员工甲', quantity: 100 })
  state.photos.push({ id: 1, originalName: 'progress.png', contentUrl: '/photos/1' })
  const attempts = [], checks = []
  const task = { ticket: 'coloring-self', mode: 'SELF', quantity: 100, stageName: '上色过程', serialNo: '490001' }
  await page.route('**/api/coloring/jobs/1/progress/complete', route => {
    attempts.push(route.request().postDataJSON())
    if (!checks.length) return route.fulfill({ json: { code: 460, data: task } })
    return route.fallback()
  })
  await page.route('**/mes/quality/checks', async route => {
    const req = route.request()
    const form = await new Response(req.postDataBuffer(), { headers: { 'Content-Type': req.headers()['content-type'] } }).formData()
    checks.push(Object.fromEntries(form))
    return route.fulfill({ json: { code: 200, data: { passed: true } } })
  })

  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  const node = page.locator('.progress-node').filter({ hasText: '上色过程' })
  const complete = node.getByRole('button', { name: '标记上色过程完成' })
  const dialog = page.locator('.quality-dialog')
  await complete.click()
  await dialog.getByRole('button', { name: '取消' }).click()
  await expect(dialog).toHaveCount(0)
  await expect(complete).toBeEnabled()
  expect(attempts).toHaveLength(1)
  expect(checks).toHaveLength(0)

  await complete.click()
  await expect(dialog).toContainText('上色过程 · 自检')
  await dialog.getByRole('button', { name: /发现不良/ }).click()
  await dialog.getByLabel('质检相册').setInputFiles({ name: 'check.png', mimeType: 'image/png', buffer: progressPng })
  await dialog.getByRole('button', { name: '裁剪照片' }).click()
  await expect(page.getByRole('button', { name: '应用裁剪' })).toBeEnabled()
  await page.locator('.photo-crop-actions').getByRole('button', { name: /取\s*消/ }).click()
  await dialog.getByRole('button', { name: '返回全部合格' }).click()
  await dialog.getByRole('button', { name: '全部合格并继续' }).click()
  await expect(node.getByText('已完成')).toBeVisible()
  expect(checks).toMatchObject([{ ticket: task.ticket, rejected: '0' }])
  expect(attempts).toHaveLength(3)
  expect(attempts[1].operationId).toBeTruthy()
  expect(attempts[2]).toEqual(attempts[1])
  expect(state.completed).toEqual(['FORGEFLOW-N011'])
})

test('system admin can upload but cannot finish before all plating receipts', async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 667 })
  const state = await v2Fixture(page, { admin: true, canOperate: true, quantity: 118, platingPending: true })
  state.platingBlockers = [{ kind: 'INSPECTION', quantity: 2 }]
  state.assignments.push({ workerName: '员工甲', quantity: 118 })
  state.photos.push({ id: 1, originalName: 'progress.png', contentUrl: '/photos/1' })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.locator('.work-summary')).toContainText('已收 118/120 件 · 与订单相差 2 件')
  await expect(page.locator('.work-summary')).toContainText('可先安排已收材料作业')
  await expect(page.locator('[data-step="PROGRESS"]')).not.toContainText('与订单相差 2 件')
  await expect(page.locator('[data-step="PROGRESS"] h3')).toHaveText('作业记录')
  await expect(page.locator('[data-step="PROGRESS"]').getByRole('button', {name:'查看电镀进度'})).toHaveCount(0)
  await expect(page.getByRole('button', { name: '去签收' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '去分工' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '标记上色过程完成' })).toBeDisabled()
  await expect(page.locator('.progress-node .upload-option input')).toHaveCount(4)
  const guidance = page.locator('.plating-guidance')
  await expect(guidance.getByText('电镀还有 2 件待质检')).toBeHidden()
  await guidance.getByText('交接明细与处理人').click()
  await expect(guidance.getByText('电镀还有 2 件待质检')).toBeVisible()
  await expect(guidance.getByText('请电镀质检员检查合格后交货。')).toBeVisible()
  expect(await guidance.evaluate(el => el.scrollWidth <= el.clientWidth)).toBeTruthy()
  if (process.env.VITE_ENABLE_PLATING_MOBILE === 'true') {
    await page.getByRole('button', { name: '查看电镀进度' }).click()
    await expect(page).toHaveURL(/\/plating\?batch=490001$/)
  } else await expect(page.getByRole('button', { name: '查看电镀进度' })).toHaveCount(0)
})

test('上色工人看到件数和处理人，刷新后改为签收提示，不会进入越权页面', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true, quantity: 118, platingPending: true })
  state.platingBlockers = [{ kind: 'INSPECTION', quantity: 2 }]
  state.assignments.push({ workerName: '员工甲', quantity: 118 })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.locator('.work-summary')).toContainText('与订单相差 2 件')
  await page.getByText('交接明细与处理人').click()
  await expect(page.getByText('请电镀质检员检查合格后交货。')).toBeVisible()
  await expect(page.getByRole('button', { name: '查看电镀进度' })).toHaveCount(0)
  state.platingBlockers = [{ kind: 'CONFIRM', quantity: 2 }]
  await page.getByRole('button', { name: '刷新收料状态' }).click()
  await expect(page.getByText('有 2 件待签收。')).toBeVisible()
  await expect(page.getByText('电镀还有 2 件待质检')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '去签收' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '标记上色过程完成' })).toBeDisabled()
})

test('分工已保存但详情刷新失败时，不能再次提交旧表单', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await page.getByLabel('人员姓名').fill('示例甲')
  await page.getByLabel('分配数量').fill('10')
  await page.route('**/api/coloring/jobs/1', route => route.abort(), { times: 1 })
  const submit = page.getByRole('button', { name: '添加分工' })
  await submit.click()
  await expect(page.locator('.coloring-detail .detail-message.error')).toBeVisible()
  await expect(page.getByLabel('人员姓名')).toHaveValue('')
  await expect(page.getByLabel('分配数量')).toHaveValue('')
  await submit.click()
  expect(state.assignments).toHaveLength(1)
})

test('刷新后保留未提交的分工，已签收的件数只计入分工缺口', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true, quantity: 118, platingPending: true })
  state.assignments.push({ workerName: '员工甲', quantity: 116 })
  state.photos.push({ id: 1, originalName: 'progress.png', contentUrl: '/photos/1' })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.locator('.work-summary')).toContainText('已收 118/120 件')
  await expect(page.getByText('还差 2 件未分配。')).toBeVisible()
  await expect(page.getByRole('button', { name: '标记上色过程完成' })).toBeDisabled()
  await page.getByLabel('人员姓名').fill('示例甲')
  await page.getByLabel('分配数量').fill('2')
  state.quantity = 120
  state.platingPending = false
  await page.getByRole('button', { name: '刷新收料状态' }).click()
  await expect(page.locator('.plating-guidance')).toHaveCount(0)
  await expect(page.getByText('还差 4 件未分配。')).toBeVisible()
  await expect(page.getByRole('button', { name: '去分工' })).toHaveCount(0)
  await expect(page.getByLabel('人员姓名')).toHaveValue('示例甲')
  await expect(page.getByLabel('分配数量')).toHaveValue('2')
  await expect(page.getByRole('button', { name: '添加分工' })).toBeDisabled()
  await page.getByRole('button', { name: '已核对当前分工' }).click()
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByText('还差 2 件未分配。')).toBeVisible()
  await page.getByLabel('人员姓名').fill('示例乙')
  await page.getByRole('button', { name: '剩下 2 件' }).click()
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByRole('button', { name: '标记上色过程完成' })).toBeEnabled()
})

test('去签收直接定位到当前订单，仍需人工核对并确认', async ({ page }) => {
  const state = await v2Fixture(page, { admin: true, canOperate: true, quantity: 118, platingPending: true })
  state.platingBlockers = [{ kind: 'CONFIRM', quantity: 2 }]
  state.assignments.push({ workerName: '员工甲', quantity: 118 })
  await page.route('**/coloring-receipts', route => route.fulfill({ json: {code: 200, data: {
    rows: [{serialNo:'490001', handoffLineId:12, quantity:2}, {serialNo:'490002', sourceBatch:'B-490001', handoffLineId:13, quantity:80}]
  }}}))
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await page.getByRole('button', { name: '去签收' }).click()
  await expect(page.getByRole('searchbox', { name: '搜索工单' })).toHaveValue('490001')
  await expect(page.locator('.incoming-row')).toHaveCount(1)
  await expect(page.locator('.incoming-row')).toContainText('490001')
  await expect(page.getByRole('button', { name: '核对签收' })).toBeVisible()
})

test('待核对和指定他人签收时不显示空入口，刷新后按本单签收资格更新', async ({ page }) => {
  const state = await v2Fixture(page, { admin: true, canOperate: true, quantity: 118, platingPending: true })
  state.platingBlockers = [{kind: 'HANDOFF_REVIEW', quantity: 2}]
  state.assignments.push({workerName: '员工甲', quantity: 118})
  const rows = [{serialNo:'490002', sourceBatch:'490001', handoffLineId: 14, quantity: 2}]
  await page.route('**/coloring-receipts', route => route.fulfill({json: {code: 200, data:{rows}}}))
  await login(page, '/coloring')
  await page.getByRole('button', {name: '490001', exact: true}).click()
  await expect(page.locator('.work-summary')).toContainText('工序状态待主管核对')
  await page.getByText('交接明细与处理人').click()
  await expect(page.getByText('电镀交接相差 2 件')).toBeVisible()
  await expect(page.getByRole('button', {name: '查看电镀进度'})).toHaveCount(0)
  const refresh = page.getByRole('button', {name: '刷新收料状态'})
  const receive = page.getByRole('button', {name: '去签收'})
  state.platingBlockers = [{kind: 'CONFIRM', quantity: 2}]
  await refresh.click()
  await expect(page.getByText('有 2 件待签收。')).toBeVisible()
  await expect(refresh).toBeEnabled()
  await expect(receive).toHaveCount(0)
  rows.push({serialNo:'490001', handoffLineId: 15, quantity: 2, ownHandoff:true})
  await refresh.click()
  await expect(refresh).toBeEnabled()
  await expect(receive).toHaveCount(0)
  if (process.env.VITE_ENABLE_PLATING_MOBILE === 'true') rows[1].adminOverride = true
  else Object.assign(rows[1], {ownHandoff:false,nextReceiverId:1})
  await refresh.click()
  await expect(receive).toBeVisible()
  await receive.click()
  await expect(page.locator('.incoming-row')).toHaveCount(1)
  await expect(page.locator('.incoming-row')).toContainText('490001')
  await expect(page.locator('.incoming-row')).not.toContainText('490002')
})

test('server canOperate denial keeps admin job read-only even when step flags allow assignment', async ({ page }) => {
  await v2Fixture(page, { admin: true, canOperate: false })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.getByText('当前账号仅可查看作业记录。')).toBeVisible()
  await expect(page.getByRole('button', { name: '去分工' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '确认收料' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: /添加分工|追加分工/ })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '修改', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '作废', exact: true })).toHaveCount(0)
  await expect(page.locator('input[type=file]')).toHaveCount(0)
})

test('coloring page offers the three progress filters side by side', async ({ page }) => {
  await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  // 进度筛选收敛成三个横排按钮：未完成、已完成、反馈，不再是下拉菜单。
  const filters = page.getByRole('group', { name: '进度筛选' }).getByRole('button')
  await expect(filters).toHaveCount(3)
  await expect(filters.nth(0)).toHaveText('未完成')
  await expect(filters.nth(1)).toHaveText('已完成')
  await expect(filters.nth(2)).toHaveText('反馈')
  await expect(page.locator('.status-trigger')).toHaveCount(0)
  await expect(page.locator('.status-option')).toHaveCount(0)
  await expect(page.locator('.search-wrap input')).toBeVisible()

  // 默认停在「未完成」，点「已完成」后请求带上新的筛选条件。
  await expect(filters.nth(0)).toHaveClass(/active/)
  const requested = []
  page.on('request', req => {
    if (req.url().includes('/task-board')) requested.push(new URL(req.url()).searchParams.get('status'))
  })
  await filters.nth(1).click()
  await expect(filters.nth(1)).toHaveClass(/active/)
  await expect(filters.nth(0)).not.toHaveClass(/active/)
  await expect.poll(() => requested[requested.length - 1]).toBe('已完成')
})

test('the serial number leads the task card and the order number sits under it', async ({ page }) => {
  await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  const card = page.getByRole('list', { name: '上色任务' }).getByRole('listitem').first()
  await expect(card.locator('.task-serial')).toHaveText('490001')
  await expect(card.locator('.task-order')).toHaveText('WO-COLOR-V2')
  await expect(card.locator('.art-cell')).toBeVisible()
})

test('the workbench keeps only the production task view', async ({ page }) => {
  await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await expect(page.getByRole('heading', { name: '生产任务', exact: true })).toHaveCount(1)
  await expect(page.getByRole('searchbox', { name: '搜索工单' })).toBeVisible()
  await expect(page.getByRole('group', { name: '进度筛选' })).toBeVisible()
  await expect(page.getByRole('button', { name: '扫码录入' })).toBeVisible()
  await expect(page.getByRole('list', { name: '上色任务' }).getByRole('listitem').first()).toBeVisible()
})

test('coloring admin appends assignment rows as an append-only ledger', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await expect(page.getByRole('button', { name: '扫码录入' })).toBeVisible()
  await page.getByRole('button', { name: '490001', exact: true }).click()
  // The progress step stays locked while the split is incomplete.
  await expect(page.locator('.progress-node .upload-option')).toHaveCount(0)
  await page.getByLabel('人员姓名').fill('员工甲')
  await page.getByLabel('分配数量').fill('50')
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByText(/还差 50 件未分配/)).toBeVisible()
  await page.getByLabel('人员姓名').fill('员工乙')
  await page.getByLabel('分配数量').fill('30')
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByText(/还差 20 件未分配/)).toBeVisible()
  expect(state.assignments.length).toBe(2)
})

test('failed assignment keeps the draft and retries the same operation after a lost response', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  const attempts = []
  await page.route('**/api/coloring/jobs/1/assignments', async route => {
    attempts.push(route.request().postDataJSON())
    if (attempts.length === 1) return route.abort('failed')
    return route.fallback()
  })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await page.getByLabel('人员姓名').fill('员工甲')
  await page.getByLabel('分配数量').fill('50')
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByRole('alert').filter({ hasText: '已保留本次分工' })).toBeVisible()
  await expect(page.getByText('分工待确认 · 员工甲 50 件')).toBeVisible()
  await expect(page.getByLabel('分配数量')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '添加分工' })).toHaveCount(0)
  expect(attempts).toHaveLength(1)
  await page.getByRole('button', { name: '重试原分工' }).click()
  await expect(page.getByText('还差 50 件未分配。')).toBeVisible()
  expect(attempts[1]).toEqual(attempts[0])
  expect(attempts[0]).toMatchObject({ expectedAssigned:0, expectedReceived:100 })
  expect(state.assignments).toHaveLength(1)
  await expect(page.getByLabel('人员姓名')).toHaveValue('')
})

test('分工已入账但超时，重试被拒绝、刷新后分满，仍可查询原回执且不重复派工', async ({ page,context }) => {
  const state=await v2Fixture(context,{canOperate:true,quantity:20})
  const posts=[]
  const lookups=[]
  await context.route('**/api/coloring/jobs/1/assignments', async route=>{
    const body=route.request().postDataJSON()
    posts.push(body)
    if (posts.length===1) {
      state.assignments.push({workerName:body.workerName,quantity:body.quantity})
      return route.abort('failed')
    }
    return route.fulfill({json:{code:403,msg:'权限暂时变更'}})
  })
  await context.route('**/api/coloring/jobs/1/assignments/receipt/*', async route=>{
    lookups.push(route.request().url().split('/').pop())
    if (lookups.length===1) return route.fulfill({json:{code:404,msg:'暂未查到'}})
    return route.fulfill({json:{code:200,data:{...posts[0],jobId:1,found:true,id:1,voided:false}}})
  })
  await login(page,'/coloring')
  await page.getByRole('button',{name:'490001',exact:true}).click()
  const second=await context.newPage()
  await login(second,'/coloring')
  await second.getByRole('button',{name:'490001',exact:true}).click()
  await second.getByLabel('人员姓名').fill('模拟乙')
  await second.getByLabel('分配数量').fill('10')
  await page.getByLabel('人员姓名').fill('模拟甲')
  await page.getByLabel('分配数量').fill('20')
  await page.getByRole('button',{name:'添加分工'}).click()
  await expect(page.getByText('分工待确认 · 模拟甲 20 件')).toBeVisible()
  await second.getByRole('button',{name:'添加分工'}).click()
  await expect(second.getByText('分工待确认 · 模拟甲 20 件')).toBeVisible()
  expect(posts).toHaveLength(1)
  await second.close()
  await page.close()
  const reopened=await context.newPage()
  await login(reopened,'/coloring')
  await reopened.getByRole('button',{name:'490001',exact:true}).click()
  await expect(reopened.getByText('分工待确认 · 模拟甲 20 件')).toBeVisible()
  await reopened.getByRole('button',{name:'重试原分工'}).click()
  await expect(reopened.getByRole('alert').filter({hasText:'权限暂时变更'})).toBeVisible()
  await reopened.reload()
  const query=reopened.getByRole('button',{name:'查询原分工回执'})
  await expect(query).toBeVisible()
  await expect(reopened.getByRole('button',{name:'添加分工'})).toHaveCount(0)
  await query.click()
  await expect(reopened.getByRole('alert').filter({hasText:'已保留本次分工'})).toBeVisible()
  await query.click()
  await expect(reopened.getByText('原分工已记录 模拟甲 20 件。')).toBeVisible()
  await expect(query).toHaveCount(0)
  expect(posts).toEqual([posts[0],posts[0]])
  expect(lookups).toEqual([posts[0].operationId,posts[0].operationId])
  expect(state.assignments).toHaveLength(1)
  await reopened.close()
})

test('a completed multi-person task shows its actual successor without a stale inspection warning', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true, status: 'DONE', quantity: 60 })
  state.assignments.push({ workerName: '员工甲', quantity: 40 }, { workerName: '员工乙', quantity: 20 })
  state.inspections.push({inspection_id: 1, passed_qty: 40}, {inspection_id: 2, passed_qty: 20})
  state.reports.push({report_id: 1, inspection_id: 1, quantity: 60, flow_advanced: 1})
  state.nextStage = {workshopName: '上色样品品检', status: 'WAIT_RECEIVE'}
  await login(page, '/coloring')
  await page.getByRole('group', { name: '进度筛选' }).getByRole('button', { name: '已完成' }).click()
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.getByText('上色报工完成 · 合格 60 件')).toBeVisible()
  await expect(page.getByText('下一工序 上色样品品检 · 待接收')).toBeVisible()
  await expect(page.locator('[data-step="REPORT"]')).not.toContainText('请先完成质检')
  await expect(page.getByRole('navigation', { name: '上色步骤导航' }).getByRole('button', {name:'质检 已完成'})).toBeVisible()
})

test('the split must cover the batch before the progress step opens', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  // 50 of 100 distributed: the progress upload is still hidden.
  await page.getByLabel('人员姓名').fill('员工甲')
  await page.getByLabel('分配数量').fill('50')
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.locator('.progress-node .upload-option')).toHaveCount(0)

  // The remaining 50 pieces unlock the progress step and close the split form.
  await page.getByLabel('人员姓名').fill('员工乙')
  await page.getByLabel('分配数量').fill('50')
  await page.getByRole('button', { name: '添加分工' }).click()
  // 两个可上传的进度节点（过程、打样过程），每个节点一块上传区，
  // 区内并排「上传图片」与「拍照上传」两个选项。
  await expect(page.locator('.progress-node .upload-panel')).toHaveCount(2)
  await expect(page.locator('.progress-node .upload-option')).toHaveCount(4)
  await expect(page.getByLabel('人员姓名')).toHaveCount(0)
  expect(state.assignments.length).toBe(2)
})

test('coloring admin edits and voids an assignment row', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await page.getByLabel('人员姓名').fill('员工甲')
  await page.getByLabel('分配数量').fill('50')
  await page.getByRole('button', { name: '添加分工' }).click()
  await expect(page.getByText(/还差 50 件未分配/)).toBeVisible()

  await page.getByRole('button', { name: '修改', exact: true }).first().click()
  await page.locator('.edit-row input').nth(0).fill('员工甲改')
  await page.locator('.edit-row input').nth(1).fill('60')
  await page.getByRole('button', { name: '保存修改' }).click()
  await expect(page.locator('.assign-name').first()).toContainText('员工甲改')
  await expect(page.locator('.assign-name em').first()).toHaveText('60 件')
  expect(state.assignments[0].workerName).toBe('员工甲改')
  expect(state.assignments[0].quantity).toBe(60)

  // The void action asks for a confirmation before it runs.
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', { name: '作废', exact: true }).first().click()
  // 作废后直接展开已作废记录，操作员能立刻看到这一行变成「已作废」，而不是以为没生效。
  await expect(page.locator('.tag-void')).toHaveCount(1)
  await expect(page.locator('.feedback', { hasText: '已作废' })).toBeVisible()
  // 折叠按钮变成「隐藏已作废记录」。
  await expect(page.getByRole('button', { name: /隐藏已作废记录/ })).toBeVisible()
})
test('the feedback target lists this order stages and narrows with the direction', async ({ page }) => {
  await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.getByLabel('反馈内容')).not.toBeVisible()
  await page.getByRole('button', { name: '我要反馈' }).click()

  const target = page.locator('label', { hasText: '目标工序' }).locator('select')
  const direction = page.locator('label', { hasText: '反馈方向' }).locator('select')
  // 工人不认识工序编码，所以目标工序是下拉列表而不是自由文本。
  await expect(target).toHaveCount(1)
  await expect(page.locator('label', { hasText: '目标工序' }).locator('input')).toHaveCount(0)

  // 发给前方只列上色之前的工序，显示中文名，不含编码。
  const before = await target.locator('option').allInnerTexts()
  expect(before).toEqual(['不指定', '黑白稿', '冲压品检', '电镀后'])

  // 切到后续，列表换成上色之后的工序，前方工序不再可选。
  await direction.selectOption('TO_NEXT')
  const after = await target.locator('option').allInnerTexts()
  expect(after).toEqual(['不指定', '印刷样品', '包装品检'])
})

test('feedback editor collapses, preserves drafts and shows submitted history', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  const content = page.getByLabel('反馈内容')
  await expect(content).not.toBeVisible()
  await page.getByRole('button', { name: '我要反馈' }).click()
  await content.fill('请核对图稿')
  await page.getByRole('button', { name: '收起填写' }).click()
  await expect(content).not.toBeVisible()
  await page.getByRole('button', { name: '我要反馈' }).click()
  await expect(content).toHaveValue('请核对图稿')
  await page.getByRole('button', { name: '提交反馈' }).click()
  await expect(content).not.toBeVisible()
  await expect(page.getByText('请核对图稿', {exact:true})).toBeVisible()
  expect(state.feedbacks).toHaveLength(1)
  await page.getByRole('button', { name: '收起反馈' }).click()
  await expect(page.getByText('请核对图稿', {exact:true})).not.toBeVisible()
  await page.getByRole('button', { name: '查看反馈（1）' }).click()
  await expect(page.getByText('请核对图稿', {exact:true})).toBeVisible()
})

test('a card opened from the feedback filter shows the feedback stream only', async ({ page }) => {
  const state = await v2Fixture(page, { canOperate: true })
  state.hasFeedback = true
  state.feedbacks.push({feedback_id:1, content:'测试反馈历史', direction:'TO_PREVIOUS', source_name:'demo_color'})
  await login(page, '/coloring')

  // 「反馈」筛选只列出带反馈的订单。
  await page.getByRole('group', { name: '进度筛选' }).getByRole('button', { name: '反馈' }).click()
  await expect(page.getByRole('button', { name: '490001', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '490001', exact: true }).click()

  // 详情只剩反馈一段：收料、分工、进度、质检、报工、打样决策全部隐藏。
  await expect(page.locator('.detail-body > .step')).toHaveCount(1)
  await expect(page.locator('.detail-body > .step h3')).toHaveText('反馈')
  for (const title of ['收料', '具体分工', '作业记录', '质检', '报工', '打样决策']) {
    await expect(page.locator('.detail-body h3', { hasText: title })).toHaveCount(0)
  }
  // 顶部仍保留任务是哪一张，否则操作员不知道看的是谁的反馈。
  await expect(page.locator('.detail-identity h2')).toHaveText('490001')
  await expect(page.getByRole('button', { name: /返回列表/ })).toBeVisible()
  await expect(page.getByText('测试反馈历史')).toBeVisible()
  await expect(page.getByLabel('反馈内容')).not.toBeVisible()
})

test('the unfinished filter opens a second level of stage filters', async ({ page }) => {
  await v2Fixture(page, { canOperate: true })
  await login(page, '/coloring')

  const group = page.getByRole('group', { name: '进度筛选' })
  const unfinished = group.getByRole('button', { name: '未完成' })
  // 默认已经是「全部未完成」，所以再点一次才是展开细分。
  await unfinished.click()
  const menu = page.getByRole('menu', { name: '未完成细分' })
  await expect(menu).toBeVisible()
  await expect(menu.getByRole('menuitemradio')).toHaveCount(8)
  await expect(menu.getByRole('menuitemradio', { name: '全部未完成' }))
    .toHaveAttribute('aria-checked', 'true')
  await expect(unfinished).toHaveAttribute('aria-expanded', 'true')

  // 选一个细分后菜单收起，主按钮仍高亮，条数前缀写明当前范围。
  await menu.getByRole('menuitemradio', { name: '待质检' }).click()
  await expect(menu).toHaveCount(0)
  await expect(unfinished).toHaveAttribute('aria-pressed', 'true')
  await expect(page.locator('.list-title span')).toContainText('待质检')

  // 再展开时当前项要打在「待质检」上，而不是回到全部。
  await unfinished.click()
  await expect(page.getByRole('menuitemradio', { name: '待质检' }))
    .toHaveAttribute('aria-checked', 'true')

  // 点别处收起，切到「已完成」后分组高亮要撤掉。
  await page.locator('#task-board-heading').click()
  await expect(page.getByRole('menu', { name: '未完成细分' })).toHaveCount(0)
  await group.getByRole('button', { name: '已完成' }).click()
  await expect(unfinished).toHaveAttribute('aria-pressed', 'false')
  await expect(page.locator('.list-title span')).not.toContainText('待质检')
})

test('待收料时不把订单数量显示为已实收', async ({page}) => {
  await v2Fixture(page, {admin:true, canOperate:true, status:'WAIT_RECEIVE', quantity:45})
  await login(page, '/coloring')
  await page.getByRole('button', { name:'490001', exact:true }).click()
  await expect(page.getByRole('button', { name:'确认收料' })).toBeVisible()
  await expect(page.locator('section.step').filter({hasText:'具体分工'}).locator('.stat-line')).toHaveCount(0)
})

const returnedOrder = {
  requestId: 81, round: 2, status: 'WAIT_RECEIVE', reason: '样品颜色偏差', workInstruction: '重新核对颜色后制作',
  sourceName: '上色样品品检', receiverId: 7, receiverName: '上色员甲', quantity: 60, canReceive: true,
  history: [{ jobId: 9, round: 1, batchNo: 'CV2-FIRST', status:'DONE' }]
}

test('整单退回收料显示返工提醒、主管要求和历史轮次，签收后继续分工', async ({page}) => {
  await v2Fixture(page, {canOperate:true, status:'WAIT_RECEIVE', quantity:60, wholeRework:{...returnedOrder}, intake:true})
  await login(page, '/coloring')
  await expect(page.getByText('1 单返工待收料')).toBeVisible()
  await page.getByRole('button', {name:'查看返工任务'}).click()
  await expect(page.locator('.list-title span')).toContainText('返工任务')
  const card = page.locator('.task-card[data-rework="true"]')
  await expect(card.getByText('返工 · 第2轮')).toBeVisible()
  await card.getByRole('button', {name:'490001 确认收料'}).click()
  await page.getByRole('region',{name:'上色扫码核对'}).getByRole('button',{name:'确认收料，核对实收数'}).click()
  const detail = page.getByRole('region', {name:'返工任务信息'})
  await expect(detail).toContainText('样品颜色偏差')
  await expect(detail).toContainText('重新核对颜色后制作')
  await expect(detail).toContainText('上色样品品检')
  await expect(detail).toContainText('上色员甲')
  await detail.getByText('查看此前作业记录（1）').click()
  await expect(detail.getByRole('link', {name:'查看记录'})).toHaveAttribute('href','/coloring?job=9')
  await page.getByRole('button', {name:'确认收料', exact:true}).click()
  await expect(page.getByLabel('人员姓名')).toBeVisible()
  await expect(detail).toContainText('返工中')
  await expect(page.getByText('1 单返工待收料')).toHaveCount(0)
})

test('非指定返工签收人看到指定人提示但无收料入口', async ({page}) => {
  await v2Fixture(page, {canOperate:true, status:'WAIT_RECEIVE', quantity:60, wholeRework:{...returnedOrder, canReceive:false}, intake:true})
  await login(page, '/coloring')
  const card = page.locator('.task-card[data-rework="true"]')
  await expect(card).toContainText('请由指定签收人 上色员甲 确认返工收料。')
  await expect(card.getByRole('button',{name:'490001 确认收料'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'查看返工任务'})).toHaveCount(0)
})

test('已创建的返工任务仍按指定人限制收料', async ({page}) => {
  await v2Fixture(page, {canOperate:true, status:'WAIT_RECEIVE', quantity:60, wholeRework:{...returnedOrder, canReceive:false}})
  await login(page, '/coloring')
  await page.getByRole('button',{name:'490001',exact:true}).click()
  await expect(page.getByRole('region',{name:'返工任务信息'})).toContainText('请由指定签收人 上色员甲 确认返工收料。')
  await expect(page.getByRole('button',{name:'确认收料',exact:true})).toHaveCount(0)
})
