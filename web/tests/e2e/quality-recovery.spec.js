import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const record = {
  id:501, orderNo:'WO-QC-501', serialNo:'QC501', stageName:'电镀后', mode:'SPECIAL', actor:'原检员',
  quantity:30, passed:27, rejected:3, createdAt:'2026-12-16 12:00:00', reason:'色差', batchKey:'RETURN-81-0',
  status:'CLOSED', disposition:'REWORK', origin:'PENDING', resumeStage:'FORGEFLOW-N009', canHandoff:true,
  canCancel:true, source:{replateQuantity:3,defectQuantity:0}, sourcePhoto:true, actions:[]
}
const button = (page,name) => page.getByRole('button',{name,exact:true})

async function open(page,row) {
  await page.setViewportSize({width:360,height:800})
  await backend(page)
  const submissions = [], searches = []
  await page.route('**/prod-api/mes/quality/**', async route => {
    const request = route.request(), url = new URL(request.url())
    const success = data => route.fulfill({json:{code:200,data}})
    if (url.pathname.endsWith('/center')) {
      searches.push(url.searchParams.get('search'))
      return success({manager:true,policies:[],total:1,rows:[row],pageSize:30})
    }
    if (url.pathname.endsWith('/candidates')) return success([{userId:72,name:'同岗检员'}])
    if (url.pathname.endsWith('/action')) {
      submissions.push(request.postDataJSON())
      return success({})
    }
    return route.fulfill({json:{code:403,msg:'没有此操作权限'}})
  })
  await login(page,'/quality?search=QC501')
  await expect(page.getByLabel('查找质检工单')).toHaveValue('QC501')
  await expect(page.getByRole('article',{name:'质检 QC501'})).toBeVisible()
  expect(searches.at(-1)).toBe('QC501')
  return submissions
}

test('换班前主管按原表实检数授权，原记录和数量可核对',async ({page}) => {
  const bodies = await open(page,record)
  await expect(page.getByRole('article')).toContainText('待完成提交')
  await expect(page.getByRole('article')).toContainText('返镀 3 件')
  await expect(button(page,'续交原表')).toHaveCount(0)
  await button(page,'指定同岗接手人').click()
  await page.getByLabel('同岗接手人').selectOption({index:1})
  await page.getByLabel('处理说明').fill('已核对原照片及实物')
  const submit = button(page,'确认授权 · 30 件')
  await page.getByLabel('核实件数').fill('3')
  await expect(submit).toBeDisabled()
  await expect(page.getByText('请核对本批件数。')).toBeVisible()
  await page.getByLabel('核实件数').fill('30')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await submit.click()
  await expect(page.getByRole('status').filter({hasText:'已授权同岗人员接手'})).toBeVisible()
  expect(bodies).toEqual([{action:'HANDOFF',assigneeId:72,quantity:30,remark:'已核对原照片及实物',operationId:expect.any(String)}])
})

test('撤销待提交记录保留原因和原授权，历史未结只读',async ({page}) => {
  const bodies = await open(page,{...record,handoffId:16,assignee:'同岗检员'})
  await button(page,'撤销重办').click()
  const submit = button(page,'确认撤销 · 30 件')
  await expect(submit).toBeDisabled()
  await page.getByLabel('处理说明').fill('实物数量有变，已暂停')
  await submit.click()
  await expect(page.getByRole('status').filter({hasText:'已撤销本次确认'})).toBeVisible()
  expect(bodies).toEqual([{action:'CANCEL',previousHandoffId:16,remark:'实物数量有变，已暂停',operationId:expect.any(String)}])
})

test('精确定位单条质检，提交冲突关闭旧表单并保留原因，查无记录不回退到其他批次',async ({page}) => {
  await backend(page)
  const ids = []
  let changed = false
  await page.route('**/prod-api/mes/quality/**',async route => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/center')) {
      ids.push(url.searchParams.get('checkId'))
      const rows = changed && ids.at(-1) ? [] : [record]
      return route.fulfill({json:{code:200,data:{manager:true,policies:[],total:rows.length,rows,pageSize:30}}})
    }
    changed = true
    return route.fulfill({json:{code:409,msg:'原授权已变更，请核对接手人'}})
  })
  await login(page,'/quality?search=QC501&checkId=501')
  await button(page,'撤销重办').click()
  await page.getByLabel('处理说明').fill('实物数量有变，已暂停')
  await button(page,'确认撤销 · 30 件').click()
  await expect(page.getByText('原授权已变更，请核对接手人')).toBeVisible()
  await expect(page.getByText(/未找到指定的质检记录/)).toBeVisible()
  await expect(page.getByLabel('处理说明')).toHaveCount(0)
  expect(ids).toEqual(['501','501'])
  await button(page,'取消定位并查询').click()
  await expect(page.getByRole('article',{name:'质检 QC501'})).toBeVisible()
  expect(ids.at(-1)).toBe(null)
  await page.goto('/quality?search=QC501&checkId=0')
  await expect(page.getByText(/质检记录编号无效/)).toBeVisible()
  expect(ids).toHaveLength(3)
})

async function coloringForm(page,{source,sourcePhoto=false,stale=false}) {
  await backend(page,{permissions:['mes:coloring:work']})
  await page.addInitScript(() => sessionStorage.setItem('coloring:view',JSON.stringify({jobId:999})))
  await page.route('**/prod-api/getInfo', route => route.fulfill({json:{code:200,
    user:{userId:7,userName:'fixture',nickName:'同岗人员'},roles:['coloring_operator'],permissions:['mes:coloring:work']}}))
  const requests = [], posts = []
  const check = {...record,source,sourcePhoto,resumeStage:'FORGEFLOW-N014',batchKey:'ASSIGN-12-30',
    jobId:3,orderId:5,assignmentId:12}
  await page.route('**/prod-api/mes/quality/checks/501/resume',route => route.fulfill({json:{code:200,data:check}}))
  await page.route('**/prod-api/api/coloring/**',route => {
    const request = route.request(), path = new URL(request.url()).pathname
    const success = data => route.fulfill({json:{code:200,data}})
    if (path.endsWith('/task-board')) return success({rows:[],total:0,pageNum:1,pageSize:12})
    requests.push(path)
    if (path.endsWith('/jobs/3')) return success({id:3,workorderId:5,serialNo:'QC501',reviewVersion:'QC501-v3',quantity:99,status:'WAIT_INSPECT',
      canOperate:true,stepFlags:{canInspect:true},inspectionProgress:[
        {assignment_id:9,worker_name:'其他人员',quantity:59,inspected:0,remaining:59},
        {assignment_id:12,worker_name:'乙师傅',quantity:40,inspected:8,remaining:32}]})
    if (path.endsWith('/jobs/3/inspections')) {
      posts.push(request.postData() || '')
      if (stale) return route.fulfill({json:{code:409,msg:'原质检记录已被撤销，请重新核对'}})
      const body = posts.at(-1)
      const items = JSON.parse(body.match(/name="items"\r\n\r\n([^\r]+)/)[1])
      const operationId = body.match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
      return success({jobId:3,operationId,items,passedQty:27,rejectedQty:3,reworkQty:2})
    }
    return route.fulfill({json:{code:403,msg:'无权查看此分工'}})
  })
  await login(page,'/coloring?serialNo=QC501&resumeCheck=501')
  await expect(page.getByText(/仅续交乙师傅的 30 件/)).toBeVisible()
  expect(requests).toEqual(['/prod-api/api/coloring/jobs/3'])
  await expect(page.getByLabel('其他人员 合格数量')).toHaveCount(0)
  await expect(page.getByText('已检 8')).toBeVisible()
  await expect(page.getByLabel('乙师傅 合格数量')).toHaveValue('27')
  await expect(page.getByLabel('乙师傅 不合格数量')).toHaveValue('3')
  return posts
}

async function confirmResume(page,posts) {
  const review=page.locator('dialog.smart-review[open]')
  await expect(review).toContainText('QC501')
  await expect(review).toContainText('乙师傅')
  await expect(review).not.toContainText('其他人员')
  expect(posts).toHaveLength(0)
  await review.getByRole('button',{name:'确认提交质检 30 件',exact:true}).click()
}

test('上色续交只提交原人员和实际分工，忽略上次手机停留的任务',async ({page}) => {
  const posts = await coloringForm(page,{source:{reworkQty:2,reason:'色差'}})
  await expect(page.getByLabel('乙师傅 待返工数量')).toHaveValue('2')
  await expect(page.getByLabel('乙师傅 质检原因')).toHaveValue('色差')
  await button(page,'确认续交原表 · 30 件').click()
  await confirmResume(page,posts)
  await expect(page.getByText(/原表已续交/)).toBeVisible()
  await expect(page.getByText(/实记合格 27 件，不合格 3 件，待返工 2 件/)).toBeVisible()
  expect(posts).toHaveLength(1)
  expect(posts[0]).toContain('name="resumeCheckId"\r\n\r\n501')
  expect(posts[0]).toContain('name="reviewVersion"\r\n\r\nQC501-v3')
  const values = posts[0].match(/name="items"\r\n\r\n([^\r]+)/)
  expect(JSON.parse(values[1])).toEqual([{assignmentId:12,passedQty:27,rejectedQty:3,reworkQty:2,reason:'色差'}])
  expect(new URL(page.url()).searchParams.has('resumeCheck')).toBe(false)
})

test('上色旧原表不猜待返工数，续交遇到撤销关闭旧表单',async ({page}) => {
  const posts = await coloringForm(page,{source:{},stale:true})
  const submit = button(page,'确认续交原表 · 30 件')
  await expect(submit).toBeDisabled()
  await expect(page.getByLabel('乙师傅 待返工数量')).toHaveValue('')
  await page.getByLabel('乙师傅 待返工数量').fill('0')
  await submit.click()
  await confirmResume(page,posts)
  await expect(page.getByText(/原质检记录已被撤销/)).toBeVisible()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  expect(posts).toHaveLength(1)
})

test('上色未提交照片需重新附上，无法直接确认续交',async ({page}) => {
  const posts = await coloringForm(page,{source:{reworkQty:1},sourcePhoto:true})
  await expect(page.getByText(/原表照片尚未提交/)).toBeVisible()
  await expect(button(page,'确认续交原表 · 30 件')).toBeDisabled()
  expect(posts).toHaveLength(0)
})

test('报废原单据仅接受本笔不良数量，旧轮次履历保留原决定',async ({page}) => {
  const row = {...record,status:'OPEN',origin:'INLINE',disposition:'SCRAP',originalDisposition:'SCRAP',
    canHandoff:false,canCancel:false,canScrap:true,canDecide:true,targets:[]}
  const bodies = await open(page,row)
  await button(page,'登记报废单据').click()
  await page.getByLabel('外部单号').fill('BF-QC501')
  await page.getByLabel('批准人').fill('示例主管')
  await page.getByLabel('处理说明').fill('已核实外部处置')
  const submit = button(page,'确认报废结案 · 3 件')
  await page.getByLabel('报废数量').fill('2')
  await expect(submit).toBeDisabled()
  await page.getByLabel('报废数量').fill('3')
  await submit.click()
  await expect(page.getByRole('status').filter({hasText:'已结案'})).toBeVisible()
  expect(bodies).toEqual([{action:'SCRAP',quantity:3,externalNo:'BF-QC501',approvedBy:'示例主管',remark:'已核实外部处置',operationId:expect.any(String)}])
  Object.assign(row,{archived:true,attemptNo:1,currentAttemptNo:2,disposition:'REWORK',canScrap:false,canDecide:false,
    actions:[{action:'ASSIGN',actor:'主管',createdAt:record.createdAt,originalDisposition:'SCRAP',targetName:'电镀'}]})
  await button(page,'质检记录').click()
  await expect(page.getByText('历史未结 · 已归档')).toBeVisible()
  await expect(page.getByText('报废申请 → 电镀返工')).toBeVisible()
  await expect(page.getByRole('article').getByRole('button')).toHaveCount(0)
})
