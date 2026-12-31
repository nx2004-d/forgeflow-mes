import { test, expect } from '@playwright/test'
import { PNG } from 'pngjs'
import { backend, login } from './fixtures'

test.use({viewport:{width:390,height:844},hasTouch:true,isMobile:true})

async function open(page, overrides = {}, passed = true, loseFirst = false) {
  const state = await backend(page)
  const calls = { actions:[], checks:[] }
  const task = { ticket:'quality-fixture', checkKey:'order-1', orderNo:'WO-TEST', serialNo:'100001',
    stageId:1, stageName:'制模', mode:'SELF', quantity:12, batchKey:'X01', targets:[{stageId:1,name:'制模'}], ...overrides }
  await page.route('**/badge/flow/**/complete', async route => {
    calls.actions.push(route.request().postData())
    if (calls.actions.length === 1) return route.fulfill({json:{code:460,data:task}})
    return route.fallback()
  })
  await page.route('**/mes/quality/checks', async route => {
    const req = route.request()
    const form = await new Response(req.postDataBuffer(), {headers:{'Content-Type':req.headers()['content-type']}}).formData()
    expect(form.get('operationId')).toBe(req.headers()['idempotency-key'])
    calls.checks.push(Object.fromEntries(form))
    if (loseFirst && calls.checks.length === 1) return route.abort('connectionreset')
    return route.fulfill({json:{code:200,data:{passed}}})
  })
  state.qualityConfirmation = task.mode === 'SELF'
  state.order.currentStage.stageStatus='IN_PROGRESS'
  await login(page,'/orders/100?tab=progress')
  await page.getByRole('button',{name:state.qualityConfirmation?'质检并完成本部门':'完成本部门',exact:true}).click()
  if (!state.qualityConfirmation) await page.getByRole('button',{name:'确认操作',exact:true}).click()
  const dialog = page.locator('.quality-dialog')
  await expect(dialog).toBeVisible()
  return {dialog,calls}
}

async function photo(dialog) {
  const png = new PNG({width:240,height:180})
  png.data.fill(255)
  await expect(dialog.getByLabel('质检拍照')).toHaveAttribute('capture','environment')
  await dialog.getByLabel('质检相册').setInputFiles({name:'fixture.png',mimeType:'image/png',buffer:PNG.sync.write(png)})
  await expect(dialog.getByRole('button',{name:'裁剪照片'})).toBeEnabled()
}

test('自检等待明确确认，重放同一报工',async({page})=>{
  const {dialog,calls}=await open(page)
  expect(calls.checks).toHaveLength(0)
  await expect(dialog.getByLabel('质检拍照')).toHaveCount(0)
  await dialog.getByRole('button',{name:'全部合格并继续'}).click()
  await expect.poll(()=>calls.actions.length).toBe(2)
  expect(calls.actions[1]).toBe(calls.actions[0])
  expect(calls.checks[0]).toMatchObject({rejected:'0',ticket:'quality-fixture'})
  await expect(dialog).toHaveCount(0)
})

test('专检必拍，支持原图裁剪和不确定提交重试',async({page})=>{
  const {dialog,calls}=await open(page,{mode:'SPECIAL'},true,true)
  const send=dialog.getByRole('button',{name:'全部合格并继续'})
  await expect(send).toBeDisabled()
  await photo(dialog)
  await dialog.getByRole('button',{name:'裁剪照片'}).click()
  await page.getByRole('button',{name:'应用裁剪'}).click()
  await send.click()
  await dialog.getByRole('button',{name:'重试原质检记录'}).click()
  await expect.poll(()=>calls.actions.length).toBe(2)
  expect(calls.checks[0].file.size).toBeGreaterThan(0)
  expect(calls.checks[0].operationId).toBe(calls.checks[1].operationId)
})

test('互检异常必须明确责任与说明，保存后不交接',async({page},testInfo)=>{
  const {dialog,calls}=await open(page,{mode:'PEER'},false)
  await dialog.getByRole('button',{name:/发现不良/}).click()
  await dialog.getByLabel('不良件数').fill('3')
  await expect(dialog.getByText('合格 9 件。')).toBeVisible()
  await dialog.getByLabel('不良原因').selectOption('其他')
  await dialog.getByLabel('处理方式').selectOption('SCRAP')
  await expect(dialog.getByRole('alert')).toHaveText(/责任工序/)
  await dialog.getByLabel('责任工序').selectOption('1')
  expect((await dialog.getByLabel('责任工序').boundingBox()).width).toBeGreaterThan(250)
  await expect(dialog.getByRole('alert')).toHaveText(/具体的不良原因/)
  await dialog.getByRole('textbox').fill('边缘缺口')
  await expect(dialog.getByRole('button',{name:'拍照'})).toBeInViewport({ratio:1})
  await page.screenshot({path:testInfo.outputPath('quality-mobile.png')})
  await photo(dialog)
  await dialog.getByRole('button',{name:'保存异常，暂缓交接'}).click()
  await expect(dialog).toHaveCount(0)
  expect(calls.actions).toHaveLength(1)
  expect(calls.checks[0]).toMatchObject({rejected:'3',reason:'其他',targetStageId:'1',disposition:'SCRAP',remark:'边缘缺口'})
})

test('原表已判定件数和照片不重复登记',async({page})=>{
  const {dialog,calls}=await open(page,{mode:'SPECIAL',existingRejected:2,sourcePhoto:true,photoRequired:false})
  await expect(dialog.getByText('已关联本批质检照片')).toBeVisible()
  await expect(dialog.getByLabel('不良件数')).toHaveCount(0)
  await expect(dialog.getByRole('button',{name:'全部合格并继续'})).toHaveCount(0)
  await dialog.getByLabel('不良原因').selectOption('划痕')
  await dialog.getByLabel('责任工序').selectOption('1')
  await dialog.getByRole('button',{name:'补齐记录并继续原质检'}).click()
  await expect.poll(()=>calls.actions.length).toBe(2)
  expect(calls.checks[0]).toMatchObject({rejected:'2',disposition:'REWORK'})
  expect(calls.checks[0].file).toBeUndefined()
})

test('登录过期关闭质检并阻止原业务重放',async({page})=>{
  const {dialog,calls}=await open(page)
  await page.evaluate(()=>window.dispatchEvent(new Event('forgeflow-session-expired')))
  await expect(dialog).toHaveCount(0)
  await expect(page).toHaveURL(/login/)
  expect(calls.checks).toHaveLength(0)
  expect(calls.actions).toHaveLength(1)
})
