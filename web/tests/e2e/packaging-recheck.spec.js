import { expect, test } from '@playwright/test'
import { mockPhoto } from './shipping-photos'
import { backend, login } from './fixtures'

const order = { workorderId:100, serialNo:'100001', stageId:20, stageStatus:'WAIT_RECEIVE', attemptNo:1,
  quantity:50, remainingExpected:50, remainingInitial:50, nextStageName:'出货', canReview:true, batches:[] }
const success = (route, data) => route.fulfill({ json:{ code:200, data } })

test('包装在一个批次登记部分不良，复检后仅确认原批放行', async ({ page }) => {
  await backend(page, { permissions:['mes:packaging-qc:work'] })
  await page.setViewportSize({ width:375, height:812 })
  let current = order
  const bodies = []
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route, [current]))
  await page.route('**/prod-api/mes/packaging-qc/orders/100/reviews', route => {
    const body = route.request().postDataJSON()
    bodies.push(body)
    const batch = { ...bodies[0], initialReleased:47, reworkReserved:body.releaseRecheck ? 0 : 3, readyToRelease:0,
      recheckReleased:body.releaseRecheck ? 3 : 0 }
    current = { ...order, canReview:false, stageStatus:body.releaseRecheck ? 'DONE' : 'IN_PROGRESS',
      remainingExpected:body.releaseRecheck ? 0 : 3, remainingInitial:0, batches:[batch] }
    return success(route, current)
  })
  await login(page, '/packaging-qc')
  await page.getByRole('spinbutton', { name:/本批应检数/ }).fill('50')
  await page.getByRole('group', { name:'实物包装判定' }).getByRole('button', { name:'不通过', exact:true }).click()
  await page.getByRole('group', { name:'数量判定' }).getByRole('button', { name:'通过', exact:true }).click()
  await page.getByLabel('实物包装不通过原因').fill('包装破损')
  await page.getByRole('button', { name:'整批不通过' }).click()
  await expect(page.getByText(/全部件数将记为不良/)).toBeVisible()
  await page.getByRole('spinbutton', { name:'不良件数' }).fill('3')
  await expect(page.getByText('初检合格 47 件，不良 3 件。')).toBeVisible()
  await page.getByRole('button', { name:'保存品检结果' }).click()
  await expect(page.getByText(/已放行 47 件，3 件待返工/)).toBeVisible()
  expect(bodies[0]).toMatchObject({ expected:50, actual:50, rejected:3, photoPass:false, quantityPass:true })
  await expect(page.getByRole('button', { name:'确认放行 3 件' })).toHaveCount(0)
  current.batches[0].readyToRelease = 3
  await page.getByRole('button', { name:'查询', exact:true }).first().click()
  const release = page.getByRole('button', { name:'确认放行 3 件' })
  await expect(release).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await release.click()
  await expect(page.getByText('复检已放行 3 件至出货')).toBeVisible()
  expect(bodies[1]).toEqual({ attemptNo:1, batchNo:bodies[0].batchNo, releaseRecheck:true })
  await expect(release).toHaveCount(0)
  await page.getByText('审核记录（1）', { exact:true }).click()
  await expect(page.getByText(/初检放行 47 件 · 复检放行 3 件/)).toBeVisible()
})

for (const cached of [false,true]) test(cached?'同机旧请求重试也要锁定原质检批次':'包装换班打开原批次后核对原数续交', async ({ page }) => {
  await backend(page, { permissions:['mes:packaging-qc:work'] })
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route, [order]))
  await page.route('**/prod-api/mes/packaging-qc/orders?search=*', route => success(route, [order]))
  await page.route('**/prod-api/mes/quality/checks/22/resume', route => success(route, {
    id:22, orderId:100, stageId:20, attemptNo:1, batchKey:'ALL50', quantity:50, rejected:3,
    source:{ expected:50, quantityPass:true, reason:'破损' }
  }))
  let sent
  await page.route('**/prod-api/mes/packaging-qc/orders/100/reviews', route => {
    sent = route.request().postDataJSON()
    return success(route, { ...order, canReview:false, remainingInitial:0, remainingExpected:3 })
  })
  if(cached)await page.addInitScript(()=>sessionStorage.setItem('forgeflow-packaging-qc-review:7:100:1', JSON.stringify({
    attemptNo:1, batchNo:'ALL50', expected:50, actual:50, rejected:3, reason:'破损', photoPass:false, quantityPass:true
  })))
  await login(page, '/packaging-qc?search=100001&resumeCheck=22')
  await expect(page.getByText(/续交原批次 ALL50/)).toBeVisible()
  await expect(page.getByRole('spinbutton', { name:'不良件数' })).toHaveValue('3')
  await page.getByRole('button', { name:cached?'重试保存':'核对并续交原批次' }).click()
  await expect.poll(() => sent).toMatchObject({ batchNo:'ALL50', actual:50, rejected:3, reason:'破损', resumeCheckId:22 })
})

test('T28 T29 包装最后一次终检有独立成品照片，备用不进箱，补打不重复装箱', async ({page}) => {
  const state = await backend(page,{permissions:['mes:packaging-qc:work'],roles:['packaging_qc_operator'],nickname:'测试包装员'})
  await page.setViewportSize({width:320,height:780})
  await page.addInitScript(() => { window.printed = []; window.print = () => window.printed.push(document.querySelector('.box-label-print')?.textContent) })
  let current = {...order,version:4,quantity:1000,remainingInitial:1020,remainingExpected:1020,
    accessoryRequirements:'蝴蝶扣',packagingRequirements:'独立袋装',canBox:false,boxes:[]}
  const reviews = [], boxes = []
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route,[current]))
  await page.route('**/prod-api/mes/packaging-qc/orders/100/reviews', route => {
    const body = route.request().postDataJSON()
    reviews.push(body)
    current = {...current,version:5,remainingExpected:0,remainingInitial:0,canReview:false,canBox:true,
      stageStatus:'DONE',qualifiedQuantity:1020,boxedQuantity:0,spareQuantity:20,finalPhotoId:body.photoId,batches:[body]}
    return success(route,current)
  })
  await page.route('**/prod-api/mes/packaging-qc/orders/100/boxes', route => {
    boxes.push(route.request().postDataJSON())
    if (boxes.length === 1) return route.abort('connectionreset')
    current = {...current,version:6,canBox:false,boxedQuantity:1000,boxes:[{boxNo:'BOX-100-A',quantity:1000,revision:1}]}
    return success(route,current)
  })
  await login(page,'/packaging-qc')
  await expect(page.getByText('蝴蝶扣')).toBeVisible()
  await page.getByRole('spinbutton',{name:/本批应检数/}).fill('1020')
  for (const name of ['实物包装判定','数量判定']) await page.getByRole('group',{name}).getByRole('button',{name:'通过',exact:true}).click()
  const save = page.getByRole('button',{name:'保存品检结果'})
  await expect(save).toBeDisabled()
  await expect(page.getByText(/请包装品检人员先上传最终成品照片/)).toBeVisible()
  await mockPhoto(page,100,'成品照片','PACKAGING',4)
  await save.click()
  const pack = page.getByRole('button',{name:'按订购量装箱'})
  await expect(pack).toBeEnabled()
  expect(reviews).toHaveLength(1)
  expect(reviews[0]).toMatchObject({actual:1020,expected:1020,version:4,photoId:61})
  await pack.click()
  await expect(page.getByRole('button',{name:'重试原操作'})).toBeVisible()
  await page.reload()
  await page.getByRole('button',{name:'重试原操作'}).click()
  await expect(page.locator('.boxes')).toContainText('留厂备用 20 件')
  await expect(page.locator('.boxes')).toContainText('BOX-100-A · 1000 件')
  await expect(page.getByText('重试读取交接记录')).toHaveCount(0)
  expect(state.requests.filter(row => row.path.startsWith('/mes/coordination/'))).toEqual([])
  await page.screenshot({path:test.info().outputPath('packaging-boxes.png'),fullPage:true})
  const print = page.getByRole('button',{name:'补打箱标'})
  await print.click()
  await print.click()
  expect(await page.evaluate(() => window.printed)).toEqual([expect.stringContaining('BOX-100-A'),expect.stringContaining('BOX-100-A')])
  expect(boxes).toHaveLength(2)
  expect(boxes[0]).toEqual({version:5,attemptNo:1,operationId:expect.any(String)})
  expect(boxes[1]).toEqual(boxes[0])
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('T28 真实批次专检只在批次作业办理，包装台仅提交最终成品照',async({page})=>{
  const state=await backend(page,{permissions:['mes:packaging-qc:work'],roles:['packaging_qc_operator']})
  const current={...order,lotBased:true,version:9,canReview:false,canAddFinalPhoto:true,
    reviewBlockedReason:'本单已完成专检，请提交最终成品照片',lotRows:[{lotId:27,batchNo:'B27',quantity:50,state:'PASS'}]}
  await page.route('**/prod-api/mes/packaging-qc/orders',route=>success(route,[current]))
  let sent
  await page.route('**/prod-api/mes/packaging-qc/orders/100/final-photo',route=>{
    sent=route.request().postDataJSON()
    return success(route,{...current,version:10,canAddFinalPhoto:false,canBox:true,finalPhotoId:61})
  })
  await login(page,'/packaging-qc')
  await expect(page.getByRole('link',{name:'按批次清点、专检与处置'})).toHaveAttribute('href','/lots?id=100')
  await expect(page.getByText(/B27 · 合格 50 件/)).toBeVisible()
  await expect(page.locator('.review-panel form')).toHaveCount(0)
  await mockPhoto(page,100,'成品照片','PACKAGING',9)
  await page.getByRole('button',{name:'提交最终成品照'}).click()
  await expect(page.getByRole('button',{name:'按订购量装箱'})).toBeEnabled()
  expect(sent).toEqual({attemptNo:1,version:9,photoId:61})
  expect(state.requests.some(r=>r.path.endsWith('/reviews'))).toBe(false)
})

test('T28 旧单仅在明确可补登时上传终照，缺件原因来自本单',async ({page}) => {
  await backend(page,{permissions:['mes:packaging-qc:work']})
  const current = {...order,version:9,stageStatus:'DONE',canReview:false,canBox:false,canAddFinalPhoto:false,
    quantity:1000,remainingInitial:0,remainingExpected:20,qualifiedQuantity:980,boxedQuantity:0,
    boxes:[],boxBlockedReason:'本单还差 20 件，请主管核对'}
  let sent
  await page.route('**/prod-api/mes/packaging-qc/orders', route => success(route,[current]))
  await page.route('**/prod-api/mes/packaging-qc/orders/100/final-photo', route => {
    sent = route.request().postDataJSON()
    return success(route,{...current,version:10,canBox:true,canAddFinalPhoto:false,finalPhotoId:61})
  })
  await login(page,'/packaging-qc')
  await expect(page.getByText(/本单还差 20 件，请主管核对/)).toBeVisible()
  await expect(page.getByRole('button',{name:'按订购量装箱'})).toBeDisabled()
  await expect(page.getByLabel('选择成品照片')).toHaveCount(0)
  Object.assign(current,{remainingExpected:0,qualifiedQuantity:1000,canAddFinalPhoto:true})
  await page.reload()
  await mockPhoto(page,100,'成品照片','PACKAGING',9)
  await page.getByRole('button',{name:'补登成品照片'}).click()
  await expect(page.getByRole('button',{name:'按订购量装箱'})).toBeEnabled()
  expect(sent).toEqual({attemptNo:1,version:9,photoId:61})
})
