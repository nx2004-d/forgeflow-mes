import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test.use({viewport:{width:375,height:812},serviceWorkers:'block'})

async function open(page, permissions, {quantity=20, failures=[]}={}) {
  const state=await backend(page,{permissions})
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/routes/**',route=>ok(route,route.request().url().endsWith('/config')
    ? {canManage:false,canReview:false,canCreate:false,departments:[],templates:[],presets:[]} : []))
  const assigned={handoffId:43,handoffLineId:1003,quantity,serialNo:'401002',nextStageName:'包装品检',
    nextReceiverName:'接收员',senderName:'电镀员',platingColor:'亮镍',sourceBatch:'批次一'}
  let rows=[assigned]
  let reads=0
  const requests=[]
  await page.route('**/prod-api/mes/plating/**',route=>{
    const req=route.request()
    requests.push(req)
    if(req.url().endsWith('/assigned-receipts')){
      if(failures.includes(++reads))return route.abort('timedout')
      return ok(route,{rows})
    }
    if(req.url().endsWith('/handoffs/43/confirm')) {
      rows=[]
      return ok(route,{})
    }
    throw new Error('不应访问额外电镀接口 '+req.url())
  })
  await login(page,'/production-routes')
  return {state,requests}
}

test('生产路线仅凭签收权限可处理本人电镀派单，差额须说明且不能超收',async({page})=>{
  const {state,requests}=await open(page,['badge:flow:receive'])
  const inbox=page.getByRole('region',{name:'电镀待签收'})
  await expect(inbox).toContainText('包装品检')
  await expect(inbox).toContainText('电镀员')
  await inbox.getByRole('button',{name:'核对签收'}).click()
  const dialog=page.getByRole('dialog')
  const confirm=dialog.getByRole('button',{name:'确认实收'})
  const qty=dialog.getByLabel('实收件数')
  await qty.fill('21')
  await expect(confirm).toBeDisabled()
  await qty.fill('18')
  await expect(dialog).toContainText('少 2 件')
  await expect(confirm).toBeDisabled()
  await dialog.getByLabel('差异说明').fill('实物少两件')
  await confirm.click()
  await expect(inbox).toContainText('暂无派给我的电镀批次。')
  await expect(inbox.locator('.incoming-row')).toHaveCount(0)
  const posts=requests.filter(request=>request.method()==='POST')
  expect(posts).toHaveLength(1)
  expect(posts[0].postDataJSON()).toEqual({operationId:posts[0].headers()['idempotency-key'],
    lines:[{handoffLineId:1003,receivedQuantity:18,remark:'实物少两件'}]})
  expect(state.requests.some(r=>r.path.startsWith('/mes/orders'))).toBe(false)
})

test('没有签收权限不读取待签收列表',async({page})=>{
  const {requests}=await open(page,['mes:route:inspect'])
  await expect(page).toHaveURL(/production-routes/)
  await expect(page.getByRole('region',{name:'电镀待签收'})).toHaveCount(0)
  expect(requests).toHaveLength(0)
})

test('首屏超时立即报错，重新读取 27 件，断网保留旧批次但禁止误签，联网自动恢复',async({page})=>{
  const {requests}=await open(page,['badge:flow:receive'],{quantity:27,failures:[1,3]})
  const inbox=page.getByRole('region',{name:'电镀待签收'})
  await expect(inbox.getByRole('alert')).toContainText('读取失败')
  await expect(inbox).not.toContainText('暂无派给我的')
  await inbox.getByRole('button',{name:'重新读取'}).click()
  await expect(inbox.locator('.incoming-row')).toHaveCount(1)
  await expect(inbox.locator('.hero b')).toContainText('27')
  const sign=inbox.getByRole('button',{name:'核对签收'})
  await expect(sign).toBeEnabled()
  await page.evaluate(()=>window.dispatchEvent(new Event('online')))
  await expect(inbox.getByRole('alert')).toContainText('核实前无法签收')
  await expect(inbox).toContainText('上次成功读取')
  await expect(sign).toBeDisabled()
  await page.evaluate(()=>window.dispatchEvent(new Event('online')))
  await expect(inbox.getByRole('alert')).toHaveCount(0)
  await expect(sign).toBeEnabled()
  await expect(inbox.locator('.incoming-row')).toHaveCount(1)
  expect(requests.every(req=>req.method()==='GET')).toBe(true)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})
