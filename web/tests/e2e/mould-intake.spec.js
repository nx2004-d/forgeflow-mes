import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { login } from './fixtures'

const pendingOrder = { orderNo:'WO-FIXTURE-5', serialNo:'100005', stageId:'12345', attemptNo:1, flowVersion:7,
  mode:'REPORT', stageStatus:'WAIT_RECEIVE', hasArtwork:true, reviewVersion:'v1',slots:[], legacyPhotos:[] }
const userPermission = 'mes:mould:intake'
const action = (page, name) => page.getByRole('button', { name, exact:true })
async function openAdd(page, label) {
  await action(page, '添加照片').click()
  const dialog = page.getByRole('dialog', { name:'添加照片' })
  await dialog.getByRole('radio', { name:label, exact:true }).check()
  return dialog
}

async function setup(page, { binding = {}, photoFailures = [], finishFailures = [], removeFailures = [] } = {}) {
  const order = structuredClone({ ...pendingOrder, ...binding })
  const state = { order, lookups:[], searches:[], photos:[], finishes:[], removals:[], reads:[], nextPhoto:20 }
  const image = await QRCode.toBuffer('synthetic artwork or mould photo')
  await page.route('**/prod-api/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/prod-api'.length)
    const query = Object.fromEntries(url.searchParams)
    const reply = json => route.fulfill({ json:{ code:200, ...json } })
    const blob = () => route.fulfill({ contentType:'image/png;charset=UTF-8', body:image })
    if (path === '/captchaImage') return reply({ captchaEnabled:false })
    if (path === '/login') return reply({ token:'test-session' })
    if (path === '/getInfo') return reply({ user:{ userId:8, userName:'fixture' }, roles:['mould_intake'], permissions:[userPermission] })
    if (path === '/getRouters') return reply({ data:[] })
    if (path === '/mes/routes/lots') return reply({ data:[] })
    if (path === '/mes/mould-intake/lookup') {
      state.lookups.push(query)
      return reply({ data:order })
    }
    if (path === '/mes/mould-intake/pending') {
      state.searches.push(query)
      const belongs = (query.status === 'completed') === ['ADD_PHOTO','REPLACE_PHOTO'].includes(order.mode)
      const matches = !query.search || [order.orderNo, order.serialNo].some(value => value.includes(query.search.toUpperCase()))
      const rows = belongs && matches ? [{ ...order, photoCount:order.slots.length }] : []
      return reply({ data:{ rows, total:rows.length } })
    }
    if (/^\/mes\/mould-intake\/pending\/[0-9]+\/artworks$/.test(path)) return reply({data:[{artworkId:1}]})
    if (/^\/mes\/mould-intake\/(?:pending\/[0-9]+\/artwork|slot-photo\/[0-9]+)$/.test(path)) {
      state.reads.push({ path, query, auth:request.headers().authorization })
      return blob()
    }
    if (path === '/mes/mould-intake/slot-photo') {
      const form = await new Response(request.postDataBuffer(), {
        headers:{ 'Content-Type':request.headers()['content-type'] }
      }).formData()
      const { file, ...fields } = Object.fromEntries(form)
      state.photos.push({ ...fields, filename:file.name, bytes:Buffer.from(await file.arrayBuffer()) })
      const failure = photoFailures.shift()
      if (failure === 'network') return route.abort('connectionreset')
      if (failure) return reply({ code:failure, msg:'照片已变化' })
      const photo = { slot:fields.slot, photoId:String(++state.nextPhoto), originalName:file.name, remark:fields.remark }
      order.slots = [...order.slots, photo]
      return reply({ data:{ ...order, progressApplied:false, photoSaved:true } })
    }
    if (path === '/mes/mould-intake/slot-photo/remove') {
      const removal = request.postDataJSON()
      state.removals.push(removal)
      if (removeFailures.shift() === 'network') return route.abort('connectionreset')
      order.slots = order.slots.filter(photo => photo.photoId !== removal.photoId)
      return reply({ data:{ ...order, progressApplied:false, photoRemoved:true, removedPhotoId:removal.photoId } })
    }
    if (path === '/mes/mould-intake/finish') {
      state.finishes.push(request.postDataJSON())
      const failure = finishFailures.shift()
      if (failure === 'network') return route.abort('connectionreset')
      if (failure) return reply({ code:failure, msg:'工序已变化' })
      order.mode = 'REPLACE_PHOTO'
      order.stageStatus = 'DONE'
      return reply({ data:{ progressApplied:true, nextStageName:'冲压品检' } })
    }
    return reply({ code:404, msg:'Unexpected endpoint ' + path })
  })
  return state
}

async function upload(page, filenames, camera = false) {
  const input = page.getByLabel(camera ? '刻模图片相机' : '刻模图片相册', { exact:true })
  if (camera) await expect(input).toHaveAttribute('capture', 'environment')
  const files = await Promise.all(filenames.map(async filename => ({ name:filename, mimeType:'image/png', buffer:await QRCode.toBuffer('evidence ' + filename) })))
  await input.setInputFiles(files)
  await expect(page.getByLabel('待上传照片').getByRole('listitem')).toHaveCount(files.length)
  await action(page, '上传所选照片').click()
  return files[0].buffer
}

test('mobile mould queue filters the current lane by arrival and clears only the date', async ({ page }) => {
  await page.setViewportSize({ width:360, height:780 })
  const state = await setup(page)
  await login(page, '/mould-intake')
  const search = page.getByRole('searchbox', { name:'订单号或流水号' })
  await search.fill('100005')
  await expect.poll(() => state.searches.at(-1)).toMatchObject({ search:'100005', status:'pending' })

  const date = action(page, '到岗日期')
  await date.click()
  const calendar = page.getByRole('dialog', { name:'到岗日期' })
  await calendar.getByRole('button', { name:'今天', exact:true }).click()
  await calendar.getByRole('button', { name:'应用日期', exact:true }).click()
  const filtered = () => state.searches.at(-1)
  await expect.poll(filtered).toMatchObject({
    pageNum:'1', search:'100005', status:'pending',
    dateFrom:expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/), dateTo:expect.stringMatching(/^\d{4}-\d{2}-\d{2}$/)
  })
  expect(filtered().dateFrom).toEqual(filtered().dateTo)
  expect(state.lookups).toEqual([])
  await expect(page.getByText(/^到岗\s+\d/)).toBeVisible()
  await action(page, '清除日期').click()
  await expect.poll(() => state.searches.at(-1)?.dateFrom).toBeUndefined()
  await expect(search).toHaveValue('100005')
  await expect(action(page, '扫码查订单')).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(360)
  await search.press('Enter')
  await expect.poll(() => state.lookups.at(-1)).toEqual({ identifier:'100005' })
})

test('mobile finds a whole-list match, previews artwork, appends batch photos in a category and finishes', async ({ page }) => {
  await page.setViewportSize({ width:390, height:780 })
  const state = await setup(page)
  await login(page, '/orders')
  await expect(page).toHaveURL(/\/mould-intake$/)
  await expect(page.getByRole('heading', { name:'刻模报工' })).toBeVisible()
  await page.getByRole('searchbox').fill('100005')
  await expect.poll(() => state.searches.at(-1)).toMatchObject({ search:'100005', status:'pending' })
  await action(page, '查看订单 WO-FIXTURE-5 的图稿').click()
  await expect(page.getByRole('dialog',{name:'订单图稿'}).getByRole('heading')).toContainText('100005')
  await expect(page.getByAltText('第 1 张图稿')).toBeVisible()
  await page.keyboard.press('Escape')
  await action(page, '上传图片 WO-FIXTURE-5').click()
  await expect(page).toHaveURL(/serial=100005/)
  const dialog = page.getByRole('dialog', { name:'添加照片' })
  await expect(dialog).toContainText('#100005')
  await expect(action(page, '确认报工')).toBeDisabled()
  await expect(action(page, '添加照片')).toHaveCount(1)
  await dialog.getByRole('radio', { name:'上件', exact:true }).check()
  await expect(dialog.getByRole('radio')).toHaveCount(4)
  await dialog.getByLabel('备注（本批照片）').fill('首件确认')
  const original = await upload(page, ['top.png'], true)
  await expect(page.locator('.photo-tile')).toHaveCount(1)
  await expect(page.locator('.notice.success')).toContainText('「确认报工」')
  await expect(page.locator('.mould-photo-remark')).toHaveText('首件确认')
  await openAdd(page, '上件')
  await upload(page, ['top-2.png', 'top-3.png'])
  await expect(page.locator('.photo-tile')).toHaveCount(3)
  await expect(page.locator('.photo-item-label')).toHaveText(['上件','上件','上件'])
  await openAdd(page, '背模')
  await upload(page, ['back.png'])
  await expect(page.locator('.photo-tile')).toHaveCount(4)
  expect(state.finishes).toEqual([])
  expect(state.photos[0]).toMatchObject({
    stageId:'12345', serialNo:'100005', orderNo:'WO-FIXTURE-5', attemptNo:'1', slot:'upper',
    expectedPhotoId:'0', bytes:original, remark:'首件确认', operationId:expect.stringMatching(/^[0-9a-f-]{36}$/)
  })
  expect(state.photos.map(photo => photo.slot)).toEqual(['upper','upper','upper','back'])
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
  await action(page, '确认报工').click()
  await action(page, '返回修改').click()
  expect(state.finishes).toEqual([])
  await action(page, '确认报工').click()
  await action(page, '确认本轮刻模已完成').click()
  await expect(page.getByText('刻模已报工 · 下一工序 冲压品检')).toBeVisible()
  expect(state.finishes[0]).toMatchObject({ flowVersion:7, allowSkip:false,reviewVersion:'v1' })
  await action(page, '返回列表').click()
  await action(page, '已完工').click()
  await expect(action(page, '查看／补传 WO-FIXTURE-5')).toBeVisible()
})

test('completed mould order returns directly to the compact list after single view', async ({page}) => {
  await setup(page,{binding:{mode:'REPLACE_PHOTO',stageStatus:'DONE'}})
  await login(page,'/mould-intake')
  await action(page,'已完工').click()
  await action(page,'单笔查看').click()
  await action(page,'查看／补传').click()
  await expect(page.locator('.detail-page')).toContainText('WO-FIXTURE-5')
  await action(page,'返回列表').click()
  await expect(action(page,'查看／补传 WO-FIXTURE-5')).toBeVisible()
  await expect(page.locator('.press-focus')).toHaveCount(0)
})

test('completed order preserves old labels and supplements, previews and deletes new category photos', async ({ page }) => {
  const state = await setup(page, { binding:{ mode:'REPLACE_PHOTO', stageStatus:'DONE',
    slots:[{ slot:'bottom-back', photoId:'19', originalName:'existing.png' }],
    legacyPhotos:[{ photoId:'18', originalName:'historical.png' }] } })
  await login(page, '/mould-intake')
  await action(page, '已完工').click()
  await action(page, '查看／补传 WO-FIXTURE-5').click()
  await expect(page.getByRole('heading', { name:'未分类照片' })).toBeVisible()
  await expect(page.getByRole('heading', { name:'旧版分类照片' })).toBeVisible()
  await expect(action(page, '下件 · 背模 · existing.png')).toBeVisible()
  await action(page, 'historical.png').click()
  await expect(page.getByAltText('未分类照片')).toBeVisible()
  await page.keyboard.press('Escape')
  const thumbnail=page.locator('.detail-thumb img')
  await expect(thumbnail).toBeVisible()
  const initial=await thumbnail.getAttribute('src')
  Object.assign(state.order,{reviewVersion:'v2',reviewArtworkCount:2})
  await openAdd(page, '正模')
  await upload(page, ['supplement.png', 'second.png'])
  await expect(page.locator('.photo-tile')).toHaveCount(2)
  await expect(thumbnail).toHaveCount(0)
  await expect(page.locator('.detail-page')).toContainText('有多张图稿')
  await action(page, '预览第 1 张照片').click()
  await expect(page.getByAltText('正模 · 1 / 2')).toBeVisible()
  await action(page, '下一张').click()
  await expect(page.getByAltText('正模 · 2 / 2')).toBeVisible()
  await action(page, '删除').click()
  await action(page, '取消').click()
  expect(state.removals).toEqual([])
  await action(page, '预览第 2 张照片').click()
  Object.assign(state.order,{reviewVersion:'v3',reviewArtworkCount:1})
  await action(page, '删除').click()
  await action(page, '删除照片').click()
  await expect(page.locator('.photo-tile')).toHaveCount(1)
  await expect(thumbnail).toBeVisible()
  await expect(thumbnail).not.toHaveAttribute('src',initial)
  await expect(page.locator('.detail-page')).toContainText('图稿或照片记录已变化')
  expect(state.removals[0]).toMatchObject({ photoId:'22', serialNo:'100005', stageId:'12345', attemptNo:1 })
  expect(state.order.slots.find(photo => photo.photoId === '19').slot).toBe('bottom-back')
  expect(state.finishes).toEqual([])
})

test('a lost batch photo response recovers the original bytes, UUID and later files after reload', async ({ page }) => {
  const state = await setup(page, { photoFailures:[false,'network'] })
  await login(page, '/mould-intake')
  await action(page, '上传图片 WO-FIXTURE-5').click()
  await openAdd(page, '上件')
  await upload(page, ['first.png', 'middle.png', 'last.png'])
  // 暂存时按钮已经出现，等第二张的模拟断网被处理完再刷新。
  await expect(action(page, '重试原照片')).toBeEnabled()
  expect(state.photos.map(photo=>photo.filename)).toEqual(['first.png','middle.png'])
  await page.reload()
  await action(page, '重试原照片').click()
  await expect(page.locator('.photo-tile')).toHaveCount(3)
  expect(state.photos).toHaveLength(4)
  expect(state.photos[2]).toEqual(state.photos[1])
  expect(state.photos[3].filename).toBe('last.png')
})

test('an invalid album file does not discard valid photos, and a lost delete replays the same single-photo request', async ({ page }) => {
  const state = await setup(page, { removeFailures:['network'] })
  await login(page, '/mould-intake')
  await action(page, '上传图片 WO-FIXTURE-5').click()
  await openAdd(page, '下件')
  const image = await QRCode.toBuffer('valid mould')
  await page.getByLabel('刻模图片相册', { exact:true }).setInputFiles([
    { name:'valid.png', mimeType:'image/png', buffer:image },
    { name:'notes.txt', mimeType:'text/plain', buffer:Buffer.from('notes') }
  ])
  await action(page, '上传所选照片').click()
  await expect(page.locator('.photo-tile')).toHaveCount(1)
  await expect(page.getByRole('alert')).toContainText('有 1 张照片未添加')
  await action(page, '预览第 1 张照片').click()
  await action(page, '删除').click()
  await action(page, '删除照片').click()
  await expect(action(page, '重试原删除')).toBeVisible()
  await page.reload()
  await action(page, '重试原删除').click()
  await expect(page.locator('.photo-tile')).toHaveCount(0)
  expect(state.removals).toHaveLength(2)
  expect(state.removals[1]).toEqual(state.removals[0])
  expect(state.finishes).toEqual([])
})

test('early-stage saving does not advance progress, and confirmed report preserves UUID after lost response', async ({ page }) => {
  const state = await setup(page, { binding:{ mode:'WAIT_STAGE', stageStatus:'BLOCKED', skippedStageNames:['黑白稿'] }, finishFailures:['network'] })
  await login(page, '/mould-intake')
  await action(page, '上传图片 WO-FIXTURE-5').click()
  await openAdd(page, '上件')
  await upload(page, ['top.png'])
  await expect(page.locator('.photo-tile')).toHaveCount(1)
  expect(state.finishes).toEqual([])
  await action(page, '确认报工').click()
  await expect(page.getByText('报工将跳过「黑白稿」，并完成刻模工序。')).toBeVisible()
  await action(page, '取消').click()
  expect(state.finishes).toEqual([])
  await page.locator('.footer-bar').getByRole('button', { name:'确认报工' }).click()
  await page.getByRole('dialog').getByRole('button', { name:'确认报工' }).click()
  await action(page, '确认本轮刻模已完成').click()
  await expect(action(page, '重试原报工')).toBeVisible()
  await action(page, '重试原报工').click()
  await expect(page.getByText('刻模已报工 · 下一工序 冲压品检')).toBeVisible()
  expect(state.finishes).toHaveLength(2)
  expect(state.finishes[1]).toEqual(state.finishes[0])
  expect(state.finishes[0].allowSkip).toBe(true)
})

test('a photo conflict refreshes displayed photos and awaits a new explicit upload', async ({ page }) => {
  const state = await setup(page, { photoFailures:[409] })
  await login(page, '/mould-intake')
  await action(page, '上传图片 WO-FIXTURE-5').click()
  await openAdd(page, '上件')
  await upload(page, ['top.png'])
  await expect(page.locator('.detail-page > .notice.error')).toHaveText('照片已变化，请核对最新照片。')
  expect(state.photos).toHaveLength(1)
  expect(state.lookups).toHaveLength(2)
  await expect(action(page, '重试原照片')).toHaveCount(0)
})

test('photo-decoded production QR and login QR destination both open the precise order', async ({ page }) => {
  const state = await setup(page)
  await login(page, '/scan/upload?orderNo=WO-FIXTURE-5')
  await expect(page).toHaveURL(/\/mould-intake\?qr=WO-FIXTURE-5$/)
  await expect(page.getByRole('heading', { name:'WO-FIXTURE-5' })).toBeVisible()
  await page.getByRole('button', { name:/返回订单/ }).click()
  await action(page, '扫码查订单').click()
  const buffer = await QRCode.toBuffer('http://192.0.2.44:8082/scan/upload?orderNo=WO-FIXTURE-5')
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'),
    page.getByRole('dialog', { name:'扫码方式' }).getByRole('button', { name:'从相册选择' }).click()])
  expect(await chooser.element().getAttribute('capture')).toBeNull()
  await chooser.setFiles({ name:'qr.png', mimeType:'image/png', buffer })
  await expect(page.getByRole('heading', { name:'WO-FIXTURE-5' })).toBeVisible()
  expect(state.lookups).toEqual([{ orderNo:'WO-FIXTURE-5' }, { orderNo:'WO-FIXTURE-5' }])
  expect(state.photos).toEqual([])
  expect(state.finishes).toEqual([])
})


test('手机点流水号只查单，点上传直达选图前仍核对退回原因',async({page})=>{
  await page.setViewportSize({width:320,height:780})
  const state=await setup(page)
  await login(page,'/mould-intake')
  await action(page,'查看刻模订单 100005').click()
  await expect(action(page,'添加照片')).toBeEnabled()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.goBack()
  state.order.mouldReturnReason='请先核对退回要求'
  await action(page,'上传图片 WO-FIXTURE-5').click()
  await expect(page.locator('.detail-page')).toContainText('请先核对退回要求')
  await expect(action(page,'添加照片')).toBeEnabled()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  expect(state.photos).toHaveLength(0)
})

test('多份未绑定图稿不预选，同版刷新也不恢复照片，必须重新对稿',async({page})=>{
  const state=await setup(page,{binding:{reviewArtworkCount:2,slots:[{slot:'upper',photoId:'20'}]}})
  await login(page,'/mould-intake?serial=100005')
  await expect(page.locator('.detail-page')).toContainText('有多张图稿')
  await expect(page.locator('.detail-thumb img')).toHaveCount(0)
  Object.assign(state.order,{reviewArtworkCount:1,workorderId:5,artworkId:12,revision:1,mouldCount:2,reportedSets:[]})
  await page.reload()
  await page.getByLabel('第 1 套模具照片').selectOption('20')
  await page.getByLabel('已对照本版图稿核实模具').check()
  await page.reload()
  await expect(page.getByLabel('第 1 套模具照片')).toHaveValue('')
  await expect(page.getByLabel('已对照本版图稿核实模具')).not.toBeChecked()
  state.order.reviewVersion='v2'
  await page.reload()
  await expect(page.getByLabel('第 1 套模具照片')).toHaveValue('')
  await expect(page.locator('.mould-sets')).toContainText('返回或刷新后需重新选择')
  expect(state.finishes).toEqual([])
})

test('T05 旧模核验可用，原操作补回执后不重复提交新模',async({page})=>{
  const state=await setup(page,{binding:{workorderId:5,artworkId:12,revision:2,mouldCount:1,sourceOrderId:1,
    reuseStatus:'REQUESTED',reportedSets:[],slots:[]}})
  const sent=[]
  await page.route('**/prod-api/mes/mould-intake/reuse',route=>{
    const body=route.request().postDataJSON()
    sent.push(body)
    if(sent.length===1)return route.abort('connectionreset')
    Object.assign(state.order,{flowVersion:8,reuseStatus:'APPROVED',stageStatus:'DONE',mode:'REPLACE_PHOTO'})
    return route.fulfill({json:{code:200,data:{operationId:body.operationId,workorderId:5,version:8,completed:true}}})
  })
  await login(page,'/mould-intake?serial=100005')
  await page.getByLabel('已对照本版图稿核实模具').check()
  await expect(action(page,'原模可用，确认复用')).toBeDisabled()
  await page.getByLabel('旧模核验结果').fill('套数和本次图稿一致')
  await action(page,'原模可用，确认复用').click()
  await action(page,'确认复用原模').click()
  await action(page,'重试原模具核验').click()
  await expect(action(page,'返回列表').first()).toBeVisible()
  expect(sent[0]).toMatchObject({checked:true,usable:true,reason:'套数和本次图稿一致',flowVersion:7,artworkId:12})
  expect(sent[1]).toEqual(sent[0])
  expect(state.finishes).toEqual([])
})

test('T06 单套仅有本轮一张有效照片沿用原关联，须本人对稿并确认提交', async ({page},testInfo)=>{
  await page.setViewportSize({width:360,height:780})
  const state=await setup(page,{binding:{workorderId:5,artworkId:12,revision:1,mouldCount:1,reportedSets:[]}})
  const sent=[]
  await page.route('**/prod-api/mes/mould-intake/sets',route=>{
    const body=route.request().postDataJSON()
    sent.push(body)
    state.order.mode='REPLACE_PHOTO'
    return route.fulfill({json:{code:200,data:{operationId:body.operationId,workorderId:5,version:8,completed:true}}})
  })
  await login(page,'/mould-intake?serial=100005')
  const submit=action(page,'提交本次模具')
  const check=page.getByLabel('已对照本版图稿核实模具')
  await check.check()
  await expect(submit).toBeDisabled()
  await check.uncheck()
  await openAdd(page,'下件')
  await upload(page,['single.png'])
  await expect(page.getByText('已选用本次上传的模具照片')).toBeVisible()
  await action(page,'预览第 1 张照片').click()
  const dialog=page.getByRole('dialog').filter({hasText:'预览列表只有这一张'})
  await expect(dialog.locator('.preview-image')).toBeVisible()
  const hint=await dialog.getByText(/预览列表只有这一张/).boundingBox()
  const buttons=await dialog.locator('.el-dialog__footer button').evaluateAll(items=>items.map(item=>item.getBoundingClientRect().toJSON()))
  expect(buttons).toHaveLength(4)
  expect(buttons.every(button=>button.height<=52 && button.bottom<=hint.y && button.right<=360)).toBe(true)
  expect(hint.width).toBeGreaterThan(240)
  await page.screenshot({path:testInfo.outputPath('mould-preview-360.png'),animations:'disabled'})
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(page.locator('.notice.success')).toContainText('「提交本次模具」')
  await expect(page.locator('.mould-sets select')).toHaveCount(0)
  await expect(submit).toBeDisabled()
  await check.check()
  await expect(submit).toBeEnabled()
  await submit.click()
  await action(page,'确认提交本批 1 套').click()
  await expect.poll(()=>sent.length).toBe(1)
  expect(sent[0]).toMatchObject({checked:true,sets:[{setNo:1,photoId:21}]})
})

test('T05 T06 新版旧模不合用后分套报工，同一照片只可使用一次', async ({page})=>{
  const state=await setup(page,{binding:{workorderId:5,artworkId:12,revision:2,mouldCount:2,sourceOrderId:1,
    reuseStatus:'REQUESTED',reportedSets:[],slots:[{slot:'upper',photoId:'20',originalName:'first.png'},{slot:'back',photoId:'22',originalName:'second.png'}]}})
  const sent=[]
  await page.route(/\/prod-api\/mes\/mould-intake\/(sets|reuse)$/,route=>{
    const body=route.request().postDataJSON()
    sent.push(body)
    state.order.flowVersion++
    if(body.sets)state.order.reportedSets.push(...body.sets)
    else state.order.reuseStatus='DECLINED'
    const completed=state.order.reportedSets.length===2
    if(completed) state.order.mode='REPLACE_PHOTO'
    return route.fulfill({json:{code:200,data:{operationId:body.operationId,workorderId:5,version:state.order.flowVersion,completed}}})
  })
  await login(page,'/mould-intake?serial=100005')
  const original=page.getByLabel('已对照本版图稿核实模具')
  await expect(action(page,'原模可用，确认复用')).toBeDisabled()
  await original.check()
  await page.getByLabel('旧模核验结果').fill('磨损，须重新刻模')
  await action(page,'原模不可用，转新刻').click()
  await action(page,'确认转新刻').click()
  await expect(page.getByLabel('第 1 套模具照片')).toBeVisible()
  await original.check()
  await page.getByLabel('第 1 套模具照片').selectOption('20')
  await page.getByLabel('第 2 套模具照片').selectOption('20')
  await expect(action(page,'提交本次模具')).toBeDisabled()
  await page.getByLabel('第 2 套模具照片').selectOption('')
  await action(page,'提交本次模具').click()
  await expect(page.locator('.smart-review')).toContainText('本次提交后仍有 1 套待完成')
  await action(page,'返回修改').click()
  expect(sent).toHaveLength(1)
  await expect(page.getByLabel('第 1 套模具照片')).toHaveValue('20')
  await action(page,'提交本次模具').click()
  await action(page,'确认提交本批 1 套').click()
  await expect(page.getByText('已完成 1 / 2 套')).toBeVisible()
  await original.check()
  await page.getByLabel('第 2 套模具照片').selectOption('22')
  await action(page,'提交本次模具').click()
  await action(page,'确认提交本批 1 套').click()
  await expect(action(page,'返回列表').first()).toBeVisible()
  expect(sent[0]).toMatchObject({usable:false,reason:'磨损，须重新刻模',checked:true,flowVersion:7,artworkId:12})
  expect(sent[1].sets).toEqual([{setNo:1,photoId:20}])
  expect(sent[2].sets).toEqual([{setNo:2,photoId:22}])
  expect(state.finishes).toHaveLength(0)
})
