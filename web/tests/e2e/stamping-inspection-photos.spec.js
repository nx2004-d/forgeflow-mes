import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { backend, login } from './fixtures'

const inspectionOrder = { workorderId:100, serialNo:'100001', attemptNo:1, quantity:40, remainingExpected:25,
  mouldReceived:true, canReview:true, photos:[], batches:[] }
const photoPath = '/prod-api/mes/stamping/orders/100/inspection-photos'
const success = (route, data) => route.fulfill({ json:{ code:200, data } })

test('冲压收模默认一套，多套按实收修改，断网重试不复位', async ({page})=>{
  await backend(page,{permissions:['mes:stamping:work']})
  const current={...inspectionOrder,mouldReceived:false,canReceiveMould:true,canReview:false}
  const sent=[]
  await page.route('**/prod-api/mes/stamping/orders',r=>success(r,[current]))
  await page.route('**/prod-api/mes/stamping/orders/100/mould-receipt',r=>{
    sent.push(r.request().postDataJSON())
    if(sent.length===1)return r.abort('connectionreset')
    return success(r,{...inspectionOrder,mouldReceipt:sent[1]})
  })
  await login(page,'/stamping-inspection')
  const sets=page.getByLabel('实收模具套数')
  await expect(sets).toHaveValue('1')
  await sets.fill('2')
  await page.getByRole('button',{name:'确认模具接收'}).click()
  await expect(sets).toBeDisabled()
  await page.reload()
  await expect(sets).toHaveValue('2')
  await page.getByRole('button',{name:'重试原接收操作'}).click()
  await expect(page.getByText('实收 2 套',{exact:true})).toBeVisible()
  expect(sent[0].receivedSets).toBe(2)
  expect(sent[1]).toEqual(sent[0])
})

test('stamping gates both verdicts on uploaded current-batch evidence', async ({ page }) => {
  await backend(page, { permissions:['mes:stamping:work'] })
  await page.setViewportSize({ width:390, height:844 })
  await page.route('**/prod-api/mes/stamping/orders', route => success(route, [inspectionOrder]))
  const bytes = await QRCode.toBuffer('synthetic stamping QA evidence')
  let sentBatch, requestBody
  await page.route(url => url.pathname === photoPath, route => {
    const request = route.request()
    if (request.method() === 'GET') return success(route, [])
    sentBatch = /name="batchNo"\r\n\r\n([^\r]+)/.exec(request.postDataBuffer().toString())?.[1]
    return success(route, { photoId:'51', mimeType:'image/png', contentUrl:'/mes/stamping/orders/100/inspection-photos/51' })
  })
  await page.route(url => url.pathname === `${photoPath}/51`, route => route.fulfill({ contentType:'image/png', body:bytes }))
  await page.route('**/prod-api/mes/stamping/orders/100/reviews', route => {
    requestBody = route.request().postDataJSON()
    return success(route, { ...inspectionOrder, remainingExpected:24, batches:[{ ...requestBody, photos:[{ photoId:'51' }] }] })
  })
  await login(page, '/stamping-inspection')
  const photoPass = page.getByRole('group', { name:'照片判定' }).getByRole('button', { name:'通过', exact:true })
  const countPass = page.getByRole('group', { name:'数量判定' }).getByRole('button', { name:'通过', exact:true })
  const save = page.getByRole('button', { name:'保存品检结果' })
  await expect(page.getByText('（剩余 25 件）', { exact:true })).toBeVisible()
  await expect(photoPass).toBeDisabled()
  await expect(countPass).toBeDisabled()
  await expect(save).toBeDisabled()
  await expect(page.getByRole('button', { name:'从相册选择' })).toBeEnabled()
  await page.getByLabel('选择品检照片').setInputFiles({ name:'stamping.png', mimeType:'image/png', buffer:bytes })
  await expect(photoPass).toBeDisabled()
  await page.getByRole('button', { name:'确认上传照片' }).click()
  await expect(page.getByText('已上传 1 张品检照片')).toBeVisible()
  await expect(photoPass).toBeEnabled()
  await expect(countPass).toBeEnabled()
  await page.getByRole('spinbutton', { name:/本批应检数/ }).fill('1')
  await photoPass.click()
  await countPass.click()
  await save.click()
  await expect(page.getByText('（剩余 24 件）', { exact:true })).toBeVisible()
  expect(requestBody).toMatchObject({ batchNo:sentBatch, attemptNo:1, expected:1, actual:1, photoPass:true, quantityPass:true })
  expect(sentBatch).toMatch(/^[0-9a-f-]{36}$/)
  await page.getByText('审核记录（1）', { exact:true }).click()
  await expect(page.getByRole('button', { name:'查看已提交品检照片 1' })).toBeVisible()
})

test('packaging accepts physical checks without artwork and keeps both decisions mandatory', async ({ page }) => {
  await backend(page, { permissions:['mes:packaging-qc:work'] })
  await page.setViewportSize({ width:390, height:844 })
  const current = { ...inspectionOrder, stageStatus:'WAIT_RECEIVE', packagingRequirements:'每袋 5 件', nextStageName:'出货' }
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route, [current]))
  const submitted = []
  await page.route('**/prod-api/mes/packaging-qc/orders/100/reviews', route => {
    submitted.push(route.request().postDataJSON())
    return success(route, { ...current, stageStatus:'DONE', remainingExpected:0, canReview:false, batches:submitted })
  })
  await login(page, '/packaging-qc')
  await expect(page.getByRole('heading', { name:'包装品检', exact:true })).toBeVisible()
  await expect(page.getByText('暂无订单图稿，可按包装要求核对实物。')).toBeVisible()
  await expect(page.getByText(/保存首批品检时会同时签收/)).toBeVisible()
  await expect(page.getByRole('region', { name:'本批品检照片' })).toHaveCount(0)
  await expect(page.getByText('（剩余 25 件）', { exact:true })).toBeVisible()
  await page.getByRole('spinbutton', { name:/本批应检数/ }).fill('25')
  const save = page.getByRole('button', { name:'保存品检结果' })
  await save.click()
  await expect(page.getByText('请选择实物包装和数量的判定')).toBeVisible()
  const quality = page.getByRole('group', { name:'实物包装判定' })
  await quality.getByRole('button', { name:'不通过', exact:true }).click()
  await page.getByRole('group', { name:'数量判定' }).getByRole('button', { name:'通过', exact:true }).click()
  await save.click()
  await expect(page.getByText('请填写实物包装不通过的原因')).toBeVisible()
  expect(submitted).toHaveLength(0)
  await quality.getByRole('button', { name:'通过', exact:true }).click()
  await save.click()
  await expect(page.getByText('已放行 25 件至出货')).toBeVisible()
  expect(submitted).toHaveLength(1)
  expect(submitted[0]).toMatchObject({ attemptNo:1, expected:25, actual:25, photoPass:true, quantityPass:true })
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('packaging shows partial receipt limits and keeps unresolved arrivals read only', async ({ page }) => {
  await backend(page, { permissions:['mes:packaging-qc:work'] })
  const partial = { ...inspectionOrder, receivedQuantity:20, stageStatus:'IN_PROGRESS', photos:[{ photoId:'88' }] }
  const blocked = { ...inspectionOrder, workorderId:101, serialNo:'100002', stageStatus:'BLOCKED', canReview:false,
    reviewBlockedReason:'印刷回还未完成，请印刷人员在「印刷订单」核对回厂件数并完成交接，再查找本单。' }
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route, [partial,blocked]))
  await page.route('**/prod-api/mes/packaging-qc/orders?search=*', route => success(route, []))
  await page.route('**/prod-api/mes/packaging-qc/orders/100/photos/88', route => route.fulfill({ status:404 }))
  await login(page, '/packaging-qc')
  const list = page.getByRole('navigation', {name:'包装品检订单列表'})
  await expect(list.getByRole('button')).toHaveCount(2)
  await expect(page.locator('.inspection-sheet')).toHaveCount(0)
  await list.getByRole('button',{name:/100001/}).click()
  await expect(list).toHaveCount(0)
  await expect(page.getByText(/图稿暂时打不开，可按包装要求核对实物/)).toBeVisible()
  await expect(page.getByText(/已登记实收 20 件，还差 20 件。可再放行 5 件/)).toBeVisible()
  await expect(page.getByRole('button', { name:'保存品检结果' })).toBeEnabled()
  await page.getByRole('button', { name:'下一单' }).click()
  await expect(page.getByText(blocked.reviewBlockedReason)).toBeVisible()
  await expect(page.getByRole('button', { name:'保存品检结果' })).toHaveCount(0)
  await page.getByRole('searchbox', { name:'搜索流水号', exact:true }).fill('439393')
  await page.getByRole('button', { name:'查询', exact:true }).click()
  await expect(page.getByText(/未找到该流水号/)).toBeVisible()
  await expect(page.getByRole('article', { name:'当前包装品检订单' })).toHaveCount(0)
})

test('full process gallery displays both current N005 photos', async ({ page }) => {
  const state = await backend(page)
  Object.assign(state.order.stages[0], { workshopCodeSnapshot:'FORGEFLOW-N005', workshopNameSnapshot:'冲压品检' })
  const bytes = await QRCode.toBuffer('synthetic gallery evidence')
  const file = (photoId, attemptNo) => ({ photoId, stageId:1, attemptNo, originalFilename:`qa-${photoId}.png`,
    contentUrl:`/mes/orders/100/stage-photos/${photoId}/content` })
  await page.route('**/prod-api/mes/orders/100/stage-photos', route => success(route, [file(51, 1), file(52, 1), file(53, 2)]))
  await page.route(url => /^\/prod-api\/mes\/orders\/100\/stage-photos\/\d+\/content$/.test(url.pathname),
    route => route.fulfill({ contentType:'image/png', body:bytes }))
  await login(page, '/orders/100?tab=progress&gallery=1')
  const gallery = page.getByRole('dialog', { name:'全流程进度图与工序照片' })
  const stage = gallery.locator('[data-stage-id="1"]')
  await expect(stage.getByRole('img')).toHaveCount(2)
  await expect(stage.getByText('qa-51.png', { exact:false })).toBeVisible()
  await expect(stage.getByText('qa-52.png', { exact:false })).toBeVisible()
  await expect(stage.getByText('qa-53.png', { exact:false })).toHaveCount(0)
})
