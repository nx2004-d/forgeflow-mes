import { expect, test } from '@playwright/test'
import { login } from './fixtures'

// 上色作业的两个界面改动：进度筛选拆成横向按钮，质检按人分行录入。
//
// 这里把后端整段 mock 掉，只保留页面真正用到的字段，断言的是页面自己的行为：
//   1. 三个筛选项并排排在生产任务上方，不再是下拉菜单；
//   2. 质检表单按分工逐人一行，各自录入合格、不合格与待返工数量；
//   3. 提交时按人打包成 items，服务端收到每个人的数量。

const PEOPLE = [
  { assignmentId: 1, workerName: '员工甲', quantity: 60 },
  { assignmentId: 2, workerName: '员工乙', quantity: 40 },
]

async function coloringFixture(page, { status = 'WAIT_INSPECT' } = {}) {
  const state = { inspections: [], submitted: [], photoOwners: null,reviewVersion:'v1',artworkCount:0 }

  await page.route('**/prod-api/**', route => {
    const path = new URL(route.request().url()).pathname
    const json = data => route.fulfill({ json: data })
    if (path.endsWith('/captchaImage')) return json({ code: 200, captchaEnabled: false })
    if (path.endsWith('/login')) return json({ code: 200, token: 'fixture-token' })
    if (path.endsWith('/getInfo')) return json({ code: 200, user: { userId: 7, userName: 'demo_color', nickName: '上色员' },
      roles: ['coloring_operator'], permissions: ['mes:coloring:work'] })
    if (path.endsWith('/getRouters')) return json({ code: 200, data: [] })
    return json({ code: 200, data: {} })
  })

  const detail = () => ({
    id: 1, workOrderNo: 'WO-COLOR-V2', serialNo: '490001', orderNo: 'WO-COLOR-V2',
    styleName: '上色样例', model: '001', batchNo: 'CV2-TEST', artworkCount: state.artworkCount, artworkId: null,
    quantity: 100, receivedQty: 100, status, canOperate: true, reviewVersion:state.reviewVersion,attemptNo:2,color_code:'PMS 123',
    assignmentSummary: { total: 100, assigned: 100, remain: 0, phase: 'FULL', assignedFull: true },
    stepFlags: { canReceive: false, canAssign: false, canEditAssign: false, canProgress: false,
      canInspect: status === 'WAIT_INSPECT', canReport: false, locked: false },
    assignments: PEOPLE.map(p => ({ id: p.assignmentId, worker_name: p.workerName, quantity: p.quantity,
      actor_name: 'demo_color', created_at: '2026-12-09 09:00:00', voided: 0 })),
    // 每个人的质检进度：分得多少、已检多少、还差多少。
    inspectionProgress: PEOPLE.map(p => ({ assignment_id: p.assignmentId, worker_name: p.workerName,
      quantity: p.quantity, inspected: 0, remaining: p.quantity, passed: 0, rejected: 0, rework: 0 })),
    inspections: state.inspections,
    inspectionPendingQuantity: state.inspectionPendingQuantity,
    reports: [],
    progress: [
      { workshopCode: 'FORGEFLOW-N011', workshopName: '上色过程', available: true, completed: true, uploadable: false, photos: [] },
      { workshopCode: 'FORGEFLOW-N013', workshopName: '上色打样过程', available: true, completed: true, uploadable: false, photos: [] },
      { workshopCode: 'FORGEFLOW-N014', workshopName: '上色打样样品', available: true, completed: false, uploadable: false, photos: [] }
    ]
  })

  const coloringApi = '/prod-api/api/coloring'
  await page.route(`**${coloringApi}/**`, route => {
    const url = new URL(route.request().url())
    const path = url.pathname.slice(coloringApi.length)
    const method = route.request().method()
    const json = data => route.fulfill({ json: data })
    if (path === '/task-board' && method === 'GET') {
      const rows = [{ id: 1, kind: 'PRODUCTION', key: 'production:1', serialNo: '490001', status: 'WAIT_INSPECT' }]
      return json({ code: 200, data: { rows, total: rows.length, pageNum: 1, pageSize: 10 } })
    }
    if (path === '/jobs/1' && method === 'GET') return json({ code: 200, data: detail() })
    if (path === '/jobs/1/inspections' && method === 'POST') {
      // 质检带照片，走的是 multipart 表单；items 是表单里的一个 JSON 字段。
      const body = route.request().postData() || ''
      const part = body.match(/name="items"\r\n\r\n([\s\S]*?)\r\n--/)
      const items = JSON.parse(part ? part[1] : '[]')
      state.submitted.push(items)
      // 照片归属和文件同序：photoOwners[i] 说的是第 i 张照片归谁。
      const owners = body.match(/name="photoOwners"\r\n\r\n([\s\S]*?)\r\n--/)
      state.photoOwners = owners ? JSON.parse(owners[1]) : null
      const operationId = body.match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
      const total = key => items.reduce((sum,row)=>sum+row[key],0)
      return json({ code: 200, data: { id: 1, status:'WAIT_REPORT', jobId:1, operationId, items,
        passedQty:total('passedQty'), rejectedQty:total('rejectedQty'), reworkQty:total('reworkQty') } })
    }
    return json({ code: 200, data: {} })
  })
  return state
}

test('the three progress filters sit next to each other above the task list', async ({ page }) => {
  await coloringFixture(page)
  await login(page, '/coloring')

  const filters = page.getByRole('group', { name: '进度筛选' }).getByRole('button')
  await expect(filters).toHaveCount(3)
  await expect(filters.nth(0)).toHaveText('未完成')
  await expect(filters.nth(1)).toHaveText('已完成')
  await expect(filters.nth(2)).toHaveText('反馈')

  // 三个按钮在同一行：从左到右依次排开。
  const boxes = []
  for (let i = 0; i < 3; i++) boxes.push(await filters.nth(i).boundingBox())
  for (const box of boxes) expect(box).not.toBeNull()
  expect(Math.abs(boxes[0].y - boxes[1].y)).toBeLessThan(4)
  expect(Math.abs(boxes[1].y - boxes[2].y)).toBeLessThan(4)
  expect(boxes[1].x).toBeGreaterThan(boxes[0].x)
  expect(boxes[2].x).toBeGreaterThan(boxes[1].x)

  // 选中的那个用高亮的样式，其余保持普通样式。
  await expect(filters.nth(0)).toHaveClass(/active/)
  await filters.nth(2).click()
  await expect(filters.nth(2)).toHaveClass(/active/)
  await expect(filters.nth(0)).not.toHaveClass(/active/)
})

for (const [pending, expected] of [[null, 2], [0, 0]]) {
  test(`旧整批质检不重复累计分人待检，接口待检为 ${pending} 时显示 ${expected} 件`, async ({ page }) => {
    const state = await coloringFixture(page)
    state.inspectionPendingQuantity = pending
    state.inspections.push({ inspection_id: 1, assignment_id: null, passed_qty: 95, rejected_qty: 5, rework_qty: 2 })
    await login(page, '/coloring')
    await page.getByRole('button', { name: '490001', exact: true }).click()
    await expect(page.locator('.stat-line').filter({ hasText: '待检' })).toContainText('待检 ' + expected)
    await expect(page.locator('.inspect-meta, .history').filter({ hasText: '待检' })).toHaveCount(0)
  })
}

test('the quality inspection is entered per person and sent as one item per share', async ({ page }) => {
  const state = await coloringFixture(page)
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()

  // 每人一行，写明分得、已检和待检；照片轨道是紧跟其后的附加行，不算人数。
  const rows = page.locator('.inspect-table tbody tr.inspect-row')
  await expect(rows).toHaveCount(2)
  await expect(rows.nth(0)).toContainText('员工甲')
  await expect(rows.nth(0)).toContainText('60')
  await expect(rows.nth(1)).toContainText('员工乙')
  await expect(rows.nth(1)).toContainText('40')

  await expect(page.getByLabel('员工甲 合格数量')).toHaveValue('')
  await expect(page.getByLabel('员工乙 合格数量')).toHaveValue('')
  await expect(page.getByLabel('员工乙 不合格数量')).toHaveValue('')

  // 员工甲 58 合格 2 不合格（其中 1 件返工），员工乙 40 件全合格。
  await page.getByLabel('员工甲 合格数量').fill('58')
  await page.getByLabel('员工甲 不合格数量').fill('2')
  await page.getByLabel('员工甲 待返工数量').fill('1')
  await page.getByLabel('员工甲 质检原因').fill('色差偏暗')
  await page.getByLabel('员工乙 合格数量').fill('40')
  await page.getByLabel('员工乙 不合格数量').fill('0')
  await page.getByLabel('员工乙 待返工数量').fill('0')
  await page.getByRole('button', { name: '确认质检' }).click()
  await expect(page.locator('.smart-review')).toContainText('PMS 123')
  await expect(page.locator('.smart-review')).toContainText('第 2 轮')
  await page.getByRole('button',{name:'返回修改'}).click()
  expect(state.submitted).toEqual([])
  await expect(page.getByLabel('员工甲 合格数量')).toHaveValue('58')
  await page.getByRole('button', { name: '确认质检' }).click()
  await page.getByRole('button', { name: '确认提交质检 100 件' }).click()

  await expect.poll(() => state.submitted.length).toBe(1)
  const items = state.submitted[0]
  expect(items).toHaveLength(2)
  expect(items[0]).toMatchObject({ assignmentId: 1, passedQty: 58, rejectedQty: 2, reworkQty: 1, reason: '色差偏暗' })
  expect(items[1]).toMatchObject({ assignmentId: 2, passedQty: 40, rejectedQty: 0, reworkQty: 0 })
  await expect(page.getByText(/实记合格 98 件，不合格 2 件，待返工 1 件/)).toBeVisible()
})

// 照片按人上传：每人的轨道各自计数，提交时文件顺序与 photoOwners 一一对应。
test('the inspection photos are uploaded per person and carry their owner', async ({ page }) => {
  const state = await coloringFixture(page)
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()

  const rails = page.locator('.inspect-photo-row')
  await expect(rails).toHaveCount(2)
  await expect(rails.nth(0)).toContainText('员工甲 的照片')
  await expect(rails.nth(1)).toContainText('员工乙 的照片')
  // 没传之前两张轨道都是 0/6，且各自带「拍照 / 相册」入口。
  await expect(rails.nth(0)).toContainText('0/6')
  await expect(rails.nth(0).getByText('相册')).toBeVisible()

  const png = {
    name: 'check.png',
    mimeType: 'image/png',
    // 1x1 的 PNG，页面只负责预览与上传，真正的尺寸校验在后端。
    buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64'),
  }
  // 员工甲 2 张（相册入口的 input 是 multiple），员工乙 1 张。
  await rails.nth(0).locator('input[type=file]').nth(1).setInputFiles([png, { ...png, name: 'check-2.png' }])
  await rails.nth(1).locator('input[type=file]').nth(1).setInputFiles([png])
  await expect(rails.nth(0)).toContainText('2/6')
  await expect(rails.nth(1)).toContainText('1/6')
  await expect(rails.nth(0).locator('.rail-thumbs li')).toHaveCount(2)
  await expect(rails.nth(1).locator('.rail-thumbs li')).toHaveCount(1)

  // 删掉一张，计数跟着回退。
  await rails.nth(0).getByRole('button', { name: '删除 员工甲 的第 2 张照片' }).click()
  await expect(rails.nth(0)).toContainText('1/6')

  for (const p of PEOPLE) {
    await page.getByLabel(p.workerName+' 合格数量').fill(String(p.quantity))
    await page.getByLabel(p.workerName+' 不合格数量').fill('0')
    await page.getByLabel(p.workerName+' 待返工数量').fill('0')
  }
  await page.getByRole('button', { name: '确认质检' }).click()
  await page.getByRole('button', { name: '确认提交质检 100 件' }).click()
  await expect.poll(() => state.photoOwners).not.toBeNull()
  // 员工甲一张（删掉一张后）+ 员工乙一张，归属按上传顺序记录。
  expect(state.photoOwners).toEqual([1, 2])
})

// 照片是证据，挂在没有质检数量的人名下会被后端拒绝，所以前端先拦住。
test('photos without an inspection quantity are rejected before submitting', async ({ page }) => {
  const state = await coloringFixture(page)
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()

  const rails = page.locator('.inspect-photo-row')
  await rails.nth(1).locator('input[type=file]').nth(1).setInputFiles([{
    name: 'check.png',
    mimeType: 'image/png',
    buffer: Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64'),
  }])
  // 员工乙的数量清零，只留照片。
  await page.getByLabel('员工乙 合格数量').fill('0')
  await page.getByRole('button', { name: '确认质检' }).click()

  await expect(page.getByText('「员工乙」上传了照片，请同时填写他的质检数量。')).toBeVisible()
  expect(state.submitted).toHaveLength(0)
})

// 打开表单什么都不改就返回，不该弹出「会清除尚未保存的填写内容」的确认框。
test('returning to the list asks for confirmation only after the inspection was edited', async ({ page }) => {
  await coloringFixture(page)
  await login(page, '/coloring')
  await page.getByRole('button', { name: '490001', exact: true }).click()

  const dialog = page.locator('dialog.coloring-detail')
  await expect(dialog).toHaveAttribute('open', '')

  // 没有填写结果时不提示丢弃草稿。
  let confirmations = 0
  page.on('dialog', async d => { confirmations++; await d.accept() })
  await page.getByRole('button', { name: /返回列表/ }).click()
  await expect(dialog).not.toHaveAttribute('open', '')
  expect(confirmations).toBe(0)

  // 重新打开，改了合格数量，这次才该问。
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await page.getByLabel('员工甲 合格数量').fill('50')
  await page.getByRole('button', { name: /返回列表/ }).click()
  await expect.poll(() => confirmations).toBe(1)
  await expect(dialog).not.toHaveAttribute('open', '')
  await page.getByRole('button', { name: '490001', exact: true }).click()
  await expect(page.getByLabel('员工甲 合格数量')).toHaveValue('50')
  await expect(dialog).toContainText('已恢复本单未提交的质检草稿')
})

test('刷新保留本轮输入，图稿版本改变时不套用旧草稿，多稿不自动选图',async({page})=>{
  const state=await coloringFixture(page)
  await login(page,'/coloring')
  await page.getByRole('button',{name:'490001',exact:true}).click()
  await page.getByLabel('员工甲 合格数量').fill('31')
  const rail=page.locator('.inspect-photo-row').first()
  await rail.locator('input[type=file]').nth(1).setInputFiles({
    name:'draft.png',mimeType:'image/png',buffer:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==','base64')
  })
  await expect(rail).toContainText('1/6')
  await page.reload()
  await expect(page.getByLabel('员工甲 合格数量')).toHaveValue('31')
  await expect(rail).toContainText('0/6')
  await expect(page.locator('.coloring-detail')).toContainText('请重新附上原质检照片')
  state.artworkCount=2
  state.reviewVersion='v2'
  await page.reload()
  await expect(page.getByLabel('员工甲 合格数量')).toHaveValue('')
  await expect(page.locator('.coloring-detail')).toContainText('原草稿未套用')
  await expect(page.locator('.coloring-detail')).toContainText('有多张图稿')
  await expect(page.locator('.coloring-detail .art-cell img')).toHaveCount(0)
  expect(state.submitted).toEqual([])
})

test('上色提醒只确认已查到的单号，未找到的保留',async({page})=>{
  await coloringFixture(page)
  const arrivals=[1,2].map(id=>({workorderId:String(id),serialNo:'49000'+id,stageId:String(id+10),
    stageCode:'FORGEFLOW-N011',stageName:'上色过程',kind:'HANDOFF',attemptNo:1}))
  await page.route('**/prod-api/mes/production-arrivals*',r=>r.fulfill({json:{code:200,data:{cursor:'2',arrivals}}}))
  await login(page,'/coloring')
  await page.locator('.arrival-toast').getByRole('button',{name:'查看待办'}).click()
  await expect(page.getByLabel('搜索工单')).toHaveValue('490001')
  await expect(page.locator('.arrival-badge summary')).toContainText('新增 1 单')
  const response=page.waitForResponse(r=>r.url().includes('/task-board?') && r.url().includes('490002'))
  await page.locator('.arrival-selection').getByRole('button',{name:'490002',exact:true}).click()
  await response
  await expect(page.locator('.arrival-badge summary')).toContainText('新增 1 单')
})
