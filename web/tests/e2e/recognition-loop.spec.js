import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'
import { fileURLToPath } from 'node:url'
import { createHash } from 'node:crypto'
import { readFileSync } from 'node:fs'

const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/aNsAAAAASUVORK5CYII=', 'base64')
const hash = 'a'.repeat(64)
const analysisHash = 'b'.repeat(64)
const multipartValue = (body, key) => body.match(new RegExp('name="'+key+'"\\r\\n\\r\\n([^\\r]+)'))?.[1]
const reviewReceipt = body => ({ annotationId:42, progressApplied:false, operationId:multipartValue(body,'operationId'), workorderId:multipartValue(body,'workorderId'), artworkId:multipartValue(body,'artworkId'), sourceSha256:multipartValue(body,'sourceSha256'), analysisSha256:multipartValue(body,'expectedAnalysisSha256'), referenceSha256:multipartValue(body,'expectedReferenceSha256'), decision:multipartValue(body,'decision'), roi:multipartValue(body,'roiX') === undefined ? null : { x:Number(multipartValue(body,'roiX')),y:Number(multipartValue(body,'roiY')),width:Number(multipartValue(body,'roiWidth')),height:Number(multipartValue(body,'roiHeight')) } })

test('recognition offers explicit review and never calls production reporting', async ({ page }) => {
  const state = await backend(page)
  let previewBody = '', reviewBody = ''
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', async route => {
    previewBody = route.request().postData() || ''
    await route.fulfill({ json: { code: 200, data: { progressApplied: false, manualConfirmation: true, sourceSha256: hash, analysisSha256: analysisHash,
      ocr: { state: 'ok', codes: ['351020G01'] }, local: { state: 'ok', reason: '待复核', notExhaustive: true }, api: { state: 'ok', references:[{workorderId:100,artworkId:31,verdict:'可能相似',similarities:'轮廓类似',differences:'缺少眼睛',limitations:'存在遮挡'}] }, reasons: ['组件需人工确认'],
      candidates: [{ workorderId: 100, serialNo: 100001, designNo: '351020G01', artworks: [{ artworkId: 31, originalName: '背景.png' }] }] } } })
  })
  await page.route('**/prod-api/mes/orders/100/artworks/31/content', route => route.fulfill({ status: 200, contentType: 'image/png', body: png }))
  await page.route('**/prod-api/mes/orders/recognition-loop/review', async route => {
    reviewBody = route.request().postData() || ''
    await route.fulfill({ json: { code: 200, data: reviewReceipt(reviewBody) } })
  })
  await login(page, '/orders')
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  const dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await dialog.locator('input[type=file]').setInputFiles({ name: '现场.png', mimeType: 'image/png', buffer: png })
  await dialog.getByRole('button', { name: '识别当前图片' }).click()
  await expect(dialog.getByText('组件需人工确认')).toBeVisible()
  expect(previewBody).toContain('name="externalProcessingConsent"')
  expect(previewBody).toContain('false')
  await dialog.locator('label', { hasText: '候选订单' }).locator('select').selectOption('100')
  await dialog.locator('label', { hasText: '对照图稿' }).locator('select').selectOption('31')
  await expect(dialog.getByText('OCR 编号线索：351020G01（需核对，不代表图案确认）')).toBeVisible()
  await expect(dialog.getByText('模型建议：可能相似')).toBeVisible()
  await expect(dialog.getByText('差异：缺少眼睛')).toBeVisible()
  await dialog.locator('label', { hasText: '你的判断' }).locator('select').selectOption('MATCH')
  await dialog.getByPlaceholder('例如：人物轮廓一致，眼睛尚未制作').fill('轮廓相符，眼睛未制作')
  await dialog.getByRole('button', { name: '保存人工审核' }).click()
  await expect(dialog.getByText('审核记录已保存；生产状态未改变。')).toBeVisible()
  expect(reviewBody).toContain('name="sourceSha256"')
  expect(reviewBody).toContain(hash)
  expect(reviewBody).toContain('name="operationId"')
  expect(state.actionBodies).toHaveLength(0)
})

test('missing candidates allow exact manual order lookup and artwork selection', async ({ page }) => {
  await backend(page)
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', route => route.fulfill({ json: { code:200, data:{ progressApplied:false, manualConfirmation:true, sourceSha256:hash, analysisSha256:analysisHash, candidates:[] } } }))
  await page.route('**/prod-api/mes/orders/100/artworks', route => route.fulfill({ json:{ code:200, data:[{ artworkId:31, originalName:'图稿.png', status:'READY' }] } }))
  await login(page, '/orders')
  await page.getByRole('button', { name:'资料识别与人工审核' }).click()
  const dialog=page.getByRole('dialog',{name:'资料识别与人工审核'})
  await dialog.locator('input[type=file]').setInputFiles({ name:'现场.png', mimeType:'image/png', buffer:png })
  await dialog.getByRole('button',{name:'识别当前图片'}).click()
  await expect(dialog.getByText('没有可确认的候选，请人工查找。')).toBeVisible()
  await dialog.getByPlaceholder('输入完整流水号').fill('100001')
  await dialog.getByRole('button',{name:'查找订单及图稿'}).click()
  await expect(dialog.getByText('该订单由人工流水号查找，并非模型视觉匹配结果。')).toBeVisible()
  await expect(dialog.locator('label',{hasText:'对照图稿'}).locator('select').locator('option')).toHaveCount(2)
})

test('a lost review response retains the exact request across reload', async ({ page }) => {
  await backend(page)
  const posted = []
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', route => route.fulfill({ json: { code: 200, data: { progressApplied: false, manualConfirmation: true, sourceSha256: hash, analysisSha256: analysisHash, candidates: [{ workorderId: 100, serialNo: 100001, designNo: '351020G01', artworks: [{ artworkId: 31, originalName: '图稿.png' }] }] } } }))
  await page.route('**/prod-api/mes/orders/100/artworks/31/content', route => route.fulfill({ status: 200, contentType: 'image/png', body: png }))
  await page.route('**/prod-api/mes/orders/recognition-loop/review', async route => {
    const body = route.request().postData() || ''
    posted.push(body.match(/name="operationId"\r\n\r\n([^\r]+)/)?.[1])
    if (posted.length === 1) return route.abort('connectionreset')
    return route.fulfill({ json: { code: 200, data: reviewReceipt(body) } })
  })
  await login(page, '/orders')
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  let dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await dialog.locator('input[type=file]').setInputFiles({ name: '现场.png', mimeType: 'image/png', buffer: png })
  await dialog.getByRole('button', { name: '识别当前图片' }).click()
  await dialog.locator('label', { hasText: '候选订单' }).locator('select').selectOption('100')
  await dialog.locator('label', { hasText: '对照图稿' }).locator('select').selectOption('31')
  await dialog.locator('label', { hasText: '你的判断' }).locator('select').selectOption('UNSURE')
  await dialog.getByPlaceholder('例如：人物轮廓一致，眼睛尚未制作').fill('看不清')
  await dialog.getByRole('button', { name: '保存人工审核' }).click()
  await expect(dialog.getByText('有一条审核结果尚未确认')).toBeVisible()
  await page.reload()
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await expect(dialog.getByText('有一条审核结果尚未确认')).toBeVisible()
  await dialog.getByRole('button', { name: '重试原审核' }).click()
  await expect(dialog.getByText('审核记录已保存；生产状态未改变。')).toBeVisible()
  expect(posted).toHaveLength(2)
  expect(posted[0]).toBeTruthy()
  expect(posted[1]).toBe(posted[0])
})

test('video is sampled locally and its selected frame carries the time into review', async ({ page }) => {
  const state = await backend(page)
  let previewBody = '', reviewBody = ''
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', async route => {
    previewBody = route.request().postData() || ''
    await route.fulfill({ json: { code: 200, data: { progressApplied: false, manualConfirmation: true, sourceSha256: hash, analysisSha256: analysisHash, candidates: [{ workorderId: 100, serialNo: 100001, designNo: 'X', artworks: [{ artworkId: 31, originalName: '图稿.png' }] }] } } })
  })
  await page.route('**/prod-api/mes/orders/100/artworks/31/content', route => route.fulfill({ status: 200, contentType: 'image/png', body: png }))
  await page.route('**/prod-api/mes/orders/recognition-loop/review', async route => {
    reviewBody = route.request().postData() || ''
    await route.fulfill({ json: { code: 200, data: reviewReceipt(reviewBody) } })
  })
  await login(page, '/orders')
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  const dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await dialog.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('./fixtures/synthetic-video.mp4', import.meta.url)))
  const frame = dialog.getByRole('button', { name: /1\.00 秒/ })
  await expect(frame).toBeVisible(); await frame.click()
  await dialog.getByRole('button', { name: '识别当前图片' }).click()
  expect(previewBody).toContain('filename="frame-1000ms.jpg"')
  await dialog.locator('label', { hasText: '候选订单' }).locator('select').selectOption('100')
  await dialog.locator('label', { hasText: '对照图稿' }).locator('select').selectOption('31')
  await dialog.locator('label', { hasText: '你的判断' }).locator('select').selectOption('MATCH')
  await dialog.getByPlaceholder('例如：人物轮廓一致，眼睛尚未制作').fill('合成视频测试')
  await dialog.getByRole('button', { name: '保存人工审核' }).click()
  await expect(dialog.getByText('审核记录已保存；生产状态未改变。')).toBeVisible()
  expect(reviewBody).toContain('name="frameTimeMs"')
  expect(reviewBody).toMatch(/name="frameTimeMs"\r\n\r\n1000/)
  expect(state.actionBodies).toHaveLength(0)
})

test('batch video keeps each frame result including failures', async ({ page }) => {
  await backend(page)
  let count = 0, previews = []
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', async route => {
    count++; previews.push(route.request().postData() || '')
    if (count === 2) return route.fulfill({ status: 503, json: { code: 503, msg: '暂时不可用' } })
    return route.fulfill({ json: { code: 200, data: { progressApplied: false, manualConfirmation: true, sourceSha256: hash, analysisSha256: analysisHash, candidates: [], reasons: ['第 '+count+' 帧候选'] } } })
  })
  await login(page, '/orders')
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  const dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await dialog.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('./fixtures/synthetic-video.mp4', import.meta.url)))
  await expect(dialog.getByRole('button', { name: '识别全部抽帧' })).toBeVisible()
  await dialog.getByRole('button', { name: '识别全部抽帧' }).click()
  await expect(dialog.locator('.attempts button')).toHaveCount(3)
  await expect(dialog.locator('.attempts button').nth(1)).toContainText('失败')
  expect(previews.every(body => body.includes('name="frameTimeMs"'))).toBeTruthy()
  await dialog.locator('.attempts button').first().click()
  await expect(dialog.getByText('第 1 帧候选')).toBeVisible()
  await dialog.locator('.attempts button').last().click()
  await expect(dialog.getByText('第 3 帧候选')).toBeVisible()
})

test('selected region is bound to the original image for preview and review', async ({ page }) => {
  await backend(page)
  let previewBody = '', reviewBody = ''
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', async route => {
    previewBody = route.request().postData() || ''
    const field = key => Number(previewBody.match(new RegExp('name="'+key+'"\\r\\n\\r\\n([^\\r]+)'))?.[1])
    const roi = { x:field('roiX'), y:field('roiY'), width:field('roiWidth'), height:field('roiHeight') }
    await route.fulfill({ json: { code: 200, data: { progressApplied: false, manualConfirmation: true, sourceSha256: hash, analysisSha256: analysisHash, roi, candidates: [{ workorderId: 100, serialNo: 100001, designNo: 'X', artworks: [{ artworkId: 31, originalName: '图稿.png' }] }] } } })
  })
  await page.route('**/prod-api/mes/orders/100/artworks/31/content', route => route.fulfill({ status: 200, contentType: 'image/png', body: png }))
  await page.route('**/prod-api/mes/orders/recognition-loop/review', async route => {
    reviewBody = route.request().postData() || ''
    await route.fulfill({ json: { code: 200, data: reviewReceipt(reviewBody) } })
  })
  await login(page, '/orders')
  await page.getByRole('button', { name: '资料识别与人工审核' }).click()
  const dialog = page.getByRole('dialog', { name: '资料识别与人工审核' })
  await dialog.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('./fixtures/synthetic-image.png', import.meta.url)))
  const image = dialog.getByAltText('当前图片或视频帧'); await expect(image).toBeVisible()
  const box = await image.boundingBox()
  await page.mouse.move(box.x+box.width*.2,box.y+box.height*.2); await page.mouse.down(); await page.mouse.move(box.x+box.width*.8,box.y+box.height*.8); await page.mouse.up()
  await dialog.getByRole('button', { name: '识别选中区域' }).click()
  await expect(dialog.getByText(/已选区域/)).toBeVisible()
  expect(previewBody).toContain('filename="synthetic-image.png"')
  for (const key of ['roiX','roiY','roiWidth','roiHeight']) expect(previewBody).toContain('name="'+key+'"')
  await dialog.locator('label', { hasText: '候选订单' }).locator('select').selectOption('100')
  await dialog.locator('label', { hasText: '对照图稿' }).locator('select').selectOption('31')
  await dialog.locator('label', { hasText: '你的判断' }).locator('select').selectOption('MATCH')
  await dialog.getByPlaceholder('例如：人物轮廓一致，眼睛尚未制作').fill('局部轮廓一致')
  await dialog.getByRole('button', { name: '保存人工审核' }).click()
  await expect(dialog.getByText('审核记录已保存；生产状态未改变。')).toBeVisible()
  expect(reviewBody).toContain('filename="synthetic-image.png"')
  for (const key of ['roiX','roiY','roiWidth','roiHeight']) expect(reviewBody).toContain('name="'+key+'"')
})

test('unmatched item persists as task, restores original, and is explicitly resolved after review', async ({ page }) => {
  const state = await backend(page)
  const source = readFileSync(fileURLToPath(new URL('./fixtures/synthetic-image.png', import.meta.url)))
  const sourceSha = createHash('sha256').update(source).digest('hex')
  let task = null, resolveBody = null, requests = 0
  await page.route('**/prod-api/mes/orders/recognition-loop/preview', route => route.fulfill({ json:{ code:200, data:{ progressApplied:false, manualConfirmation:true, sourceSha256:sourceSha, analysisSha256:analysisHash, candidates:requests++ ? [{workorderId:100,serialNo:100001,designNo:'X',artworks:[{artworkId:31,originalName:'图稿.png'}]}] : [] } } }))
  await page.route('**/prod-api/mes/orders/recognition-loop/tasks', async route => {
    if (route.request().method() === 'GET') return route.fulfill({ json:{ code:200, data:task ? [task] : [] } })
    const body = route.request().postData() || ''
    task = {taskId:88,operationId:multipartValue(body,'operationId'),sourceSha256:sourceSha,analysisSha256:analysisHash,scene:'UNKNOWN',reason:'未找到候选',roi:null,status:'PENDING',version:0,manualConfirmation:true,progressApplied:false}
    return route.fulfill({json:{code:200,data:task}})
  })
  await page.route('**/prod-api/mes/orders/recognition-loop/tasks/88/content', route => route.fulfill({status:200,contentType:'image/png',body:source}))
  await page.route('**/prod-api/mes/orders/100/artworks/31/content', route => route.fulfill({status:200,contentType:'image/png',body:png}))
  await page.route('**/prod-api/mes/orders/recognition-loop/review', route => route.fulfill({json:{code:200,data:reviewReceipt(route.request().postData() || '')}}))
  await page.route('**/prod-api/mes/orders/recognition-loop/tasks/88/resolve', route => {
    resolveBody = route.request().postDataJSON(); task.status='RESOLVED'; task.version=1
    return route.fulfill({json:{code:200,data:{taskId:88,operationId:resolveBody.operationId,status:'RESOLVED',progressApplied:false}}})
  })
  await login(page, '/orders')
  await page.getByRole('button',{name:'资料识别与人工审核'}).click()
  let dialog=page.getByRole('dialog',{name:'资料识别与人工审核'})
  await dialog.locator('input[type=file]').setInputFiles(fileURLToPath(new URL('./fixtures/synthetic-image.png',import.meta.url)))
  await dialog.getByRole('button',{name:'识别当前图片'}).click()
  await dialog.getByPlaceholder('例如：图稿缺失、编号冲突或主体被遮挡').fill('未找到候选')
  await dialog.getByRole('button',{name:'保存待核对记录'}).click()
  await expect(dialog.getByText('待核对记录已保存；尚未完成审核，生产状态未改变。')).toBeVisible()
  await page.reload(); await page.getByRole('button',{name:'资料识别与人工审核'}).click()
  dialog=page.getByRole('dialog',{name:'资料识别与人工审核'})
  await dialog.getByRole('button',{name:'恢复原图核对'}).click()
  await expect(dialog.getByText(/已恢复待办 88/)).toBeVisible()
  await dialog.getByRole('button',{name:'识别当前图片'}).click()
  await dialog.locator('label',{hasText:'候选订单'}).locator('select').selectOption('100')
  await dialog.locator('label',{hasText:'对照图稿'}).locator('select').selectOption('31')
  await dialog.locator('label',{hasText:'你的判断'}).locator('select').selectOption('MATCH')
  await dialog.getByPlaceholder('例如：人物轮廓一致，眼睛尚未制作').fill('核对完成')
  await dialog.getByRole('button',{name:'保存人工审核'}).click()
  await expect(dialog.getByText('审核记录已保存；生产状态未改变。')).toBeVisible()
  await dialog.getByRole('button',{name:'完成审核待办'}).click()
  await expect(dialog.getByText('审核待办已处理；生产状态未改变。')).toBeVisible()
  expect(resolveBody).toMatchObject({expectedVersion:0,outcome:'REVIEWED',annotationId:42})
  expect(state.actionBodies).toHaveLength(0)
})
