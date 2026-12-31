import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { backend, login } from './fixtures.js'

const respond = (route, data) => route.fulfill({ json:{ code:200, data } })
const coatingPath = '/prod-api/mes/coating/lots/52'
const lot = { returnLineId:52, workorderId:100, serialNo:'100001', sourceBatch:'COAT-FIXTURE', checkMode:'REQUIRED',
  quantity:20, proofQuantity:0, physicalQuantity:0, canReview:true }
const proofPhoto = { photoId:'51', originalName:'fixture-coat.png', mimeType:'image/png', contentUrl:'/mes/coating/lots/52/proof-photos/51/content' }

test('coating proof requires a previewed photo, retries the original multipart request, and opens the saved original', async ({ page }) => {
  await page.setViewportSize({ width:390, height:844 })
  await backend(page,{ permissions:['mes:coating:review'] })
  const bytes = await QRCode.toBuffer('synthetic coating proof')
  const requests = []
  await page.route(url => url.pathname==='/prod-api/mes/coating/workbench', route => respond(route,{total:1,rows:[lot]}))
  await page.route(url => url.pathname===coatingPath, route => respond(route,lot))
  await page.route(url => url.pathname===`${coatingPath}/proof`,route => {
    const request=route.request(), posted=request.postDataBuffer()
    const body=posted.toString()
    requests.push({
      operation:request.headers()['idempotency-key'],
      fields:['operationId','quantity','evidenceType','basis','actualAt','evidenceSource','evidenceRef'].map(name =>
        [name,new RegExp(`name="${name}"\\r\\n\\r\\n([^\\r]+)`).exec(body)?.[1]]),
      originalBytes:posted.includes(bytes), hasFile:body.includes('name="files"; filename="fixture-coat.png"')
    })
    if (requests.length===1) return route.abort('connectionreset')
    return respond(route,{ ...lot, proofQuantity:20, proofPhotos:[proofPhoto] })
  })
  await page.route(url => url.pathname===`/prod-api${proofPhoto.contentUrl}`,
    route => route.fulfill({ contentType:'image/png', body:bytes }))

  await login(page,'/plating')
  await page.getByRole('button',{ name:'拍照上传凭证', exact:true }).click()
  const dialog=page.getByRole('dialog',{ name:'镀层放行凭证' })
  await dialog.getByRole('button',{ name:'登记镀层放行凭证' }).click()
  await dialog.getByLabel('凭证方式').selectOption('ORIGINAL')
  await dialog.getByLabel('原始凭证来源').fill('试用凭证簿')
  await dialog.getByLabel('原始凭证编号').fill('TEST-证-01')
  await dialog.getByLabel('凭证实际时间').fill('2026-12-11T09:30')
  await dialog.getByLabel('核实依据').fill('对照试用镀层记录')
  const save=dialog.getByRole('button',{ name:'确认登记凭证' })
  await expect(save).toBeDisabled()
  const photoField=dialog.getByRole('group',{ name:'凭证照片' })
  await photoField.getByLabel('镀层凭证照片相机').setInputFiles({ name:'fixture-coat.png', mimeType:'image/png', buffer:bytes })
  await expect(photoField.getByRole('img',{ name:'待上传镀层凭证照片' })).toBeVisible()
  await photoField.getByRole('button',{ name:'裁剪照片' }).click()
  const crop=page.getByRole('dialog',{ name:'裁剪照片' })
  await crop.getByRole('button',{ name:'取消', exact:true }).click()
  await expect(save).toBeEnabled()
  await save.click()
  await expect(dialog.getByRole('button',{ name:'重试原凭证提交' })).toBeEnabled()
  expect(requests).toHaveLength(1)

  await page.reload()
  await page.getByRole('button',{ name:'拍照上传凭证', exact:true }).click()
  await expect(dialog.getByLabel('原始凭证编号')).toHaveValue('TEST-证-01')
  await expect(dialog.getByLabel('原始凭证编号')).toBeDisabled()
  await dialog.getByRole('button',{ name:'重试原凭证提交' }).click()
  await expect(dialog.getByText('已留存凭证照片 1 张')).toBeVisible()
  expect(requests).toHaveLength(2)
  expect(requests[1]).toEqual(requests[0])
  expect(requests[0]).toMatchObject({ originalBytes:true, hasFile:true })
  expect(Object.fromEntries(requests[0].fields)).toMatchObject({operationId:requests[0].operation,quantity:'20',evidenceType:'ORIGINAL',
    evidenceSource:'试用凭证簿',evidenceRef:'TEST-证-01',actualAt:'2026-12-11T09:30',basis:'对照试用镀层记录'})
  await dialog.getByRole('button',{ name:'查看凭证原图 1' }).click()
  await expect(dialog.getByRole('img',{ name:'镀层凭证原图' })).toBeVisible()
})

test('full gallery keeps historical native coating proof with its own round and excludes ordinary historical photos', async ({ page }) => {
  const state=await backend(page)
  Object.assign(state.order.stages[0],{ workshopCodeSnapshot:'FORGEFLOW-N009',workshopNameSnapshot:'电镀后',attemptNo:3 })
  Object.assign(state.order.stages[1],{ workshopCodeSnapshot:'FORGEFLOW-N008',workshopNameSnapshot:'电镀前',attemptNo:3 })
  const bytes=await QRCode.toBuffer('synthetic gallery proof'), reads=[]
  const photo=(photoId,remark,attemptNo=3,extra={})=>({ photoId,stageId:1,attemptNo,remark,...extra,
    originalFilename:`photo-${photoId}.png`,contentUrl:`/mes/orders/100/stage-photos/${photoId}/content` })
  await page.route('**/prod-api/mes/orders/100/stage-photos',route=>respond(route,[
    photo(51,'镀层放行凭证 · 实回批次 R-52',3,{kind:'COATING_PROOF'}),
    photo(52,'镀层放行凭证 · 实回批次 R-53',3,{coatingProof:true}),photo(53,'普通工序照片'),
    photo(54,'旧凭证，含原始轮次',2,{kind:'COATING_PROOF'}),
    photo(55,'镀层放行凭证 · 实回批次 R-55',2),
    photo(56,'未来轮次',4,{kind:'COATING_PROOF'}),
    photo(57,'仅有历史凭证',1,{stageId:2,coatingProof:true})
  ]))
  await page.route(url=>/^\/prod-api\/mes\/orders\/100\/stage-photos\/\d+\/content$/.test(url.pathname),route=>{
    reads.push(new URL(route.request().url())); return route.fulfill({contentType:'image/png',body:bytes})
  })
  await login(page,'/orders/100?tab=progress&gallery=1')
  const gallery=page.getByRole('dialog',{name:'全流程进度图与工序照片'})
  const stage=gallery.locator('[data-stage-id="1"]')
  await expect(stage.locator('img')).toHaveCount(4)
  await expect(stage.getByText('photo-55.png',{exact:false})).toHaveCount(0)
  await expect(stage.getByText('photo-56.png',{exact:false})).toHaveCount(0)
  const olderOnly=gallery.locator('[data-stage-id="2"]')
  await expect(olderOnly.getByText('本轮暂无照片',{exact:true})).toBeVisible()
  await expect(olderOnly.getByRole('img',{name:'第 1 轮镀层放行凭证照片'})).toBeVisible()
  await expect(page.locator('.stage-photo-gallery.compact [data-stage-id="2"] img')).toHaveCount(0)
  await stage.getByRole('button',{name:'放大第 2 轮镀层放行凭证照片'}).click()
  await expect(page.getByRole('dialog',{name:'第 2 轮镀层放行凭证',exact:true}).locator('img')).toBeVisible()
  expect(reads.some(url=>url.pathname.endsWith('/54/content')&&!url.search)).toBe(true)
})
