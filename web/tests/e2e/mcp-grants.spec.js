import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

const button=(p,name)=>p.getByRole('button',{name,exact:true})
const grant={grantId:51,ownerId:'1',ownerName:'模拟主管',state:'生效中',serials:'6300001',tools:'order_progress',expiresAt:'2027-01-02 10:20:00'}
const secret='browser-fixture-visible-once'
async function fixture(page) {
  const state={grants:[],writes:[],interrupted:false,reads:[]}
  await backend(page)
  const reply=(r,data)=>r.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:1,userName:'fixture'},roles:['admin'],permissions:['*:*:*']}}))
  await page.route('**/prod-api/mes/operations/**',r=>reply(r,{rows:[],total:0,summary:{active:0},shipping:{},quality:[],wait:{}}))
  await page.route('**/prod-api/mes/mcp/grants**',r=>{
    const req=r.request(), url=new URL(req.url())
    if(req.method()==='GET') {
      state.reads.push(url.search)
      const older=url.searchParams.get('before')==='51'
      const active=url.searchParams.get('activeOnly')==='true'
      const grants=older?[{...grant,grantId:49,state:'已到期'}]:state.grants.filter(g=>!active||g.state==='生效中')
      return reply(r,{currentOwner:'1',perMinute:30,tools:{order_progress:'工单进度',quality_exceptions:'质检异常'},grants,
        before:!active && !older && grants.length?'51':null,audit:[]})
    }
    if(req.method()==='POST') {
      state.writes.push(req.postDataJSON())
      state.grants=[{...grant}]
      return state.interrupted?r.abort('connectionreset'):reply(r,{token:secret,grantId:51})
    }
    if(req.method()==='DELETE' && url.pathname.endsWith('/51')) {
      state.writes.push('revoke')
      state.grants[0].state='已撤销'
      return reply(r,51)
    }
    return r.abort()
  })
  await login(page,'/operations')
  await button(page,'只读查询授权').click()
  const panel=page.getByRole('dialog',{name:'只读查询授权'})
  await button(panel,'填入当前账号 #1').click()
  await panel.getByLabel('工单进度').check()
  await panel.getByLabel('生产流水号').fill('6300001')
  return {state,panel,submit:button(panel,'签发只读令牌')}
}

test('手机签发限单查询，显示一次，关闭后可翻页和撤销',async({page})=>{
  await page.setViewportSize({width:360,height:800})
  const {state,panel,submit}=await fixture(page)
  await panel.getByLabel('生产流水号').fill('6300001，6300001')
  await expect(submit).toBeDisabled()
  await expect(panel).toContainText('去掉重复')
  await panel.getByLabel('生产流水号').fill('6300001')
  await submit.click()
  await expect(panel.getByLabel('一次性显示的令牌')).toHaveValue(secret)
  expect(state.writes).toEqual([{ownerId:'1',hours:1,serials:['6300001'],tools:['order_progress']}])
  expect(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBeTruthy()
  expect(await page.evaluate(v=>JSON.stringify([localStorage,sessionStorage]).includes(v),secret)).toBeFalsy()
  await button(panel,'关闭').click()
  await expect(page.locator('.mcp-once')).toHaveCount(0)
  await button(page,'只读查询授权').click()
  await button(panel,'加载更早的授权').click()
  await expect(panel).toContainText('#49')
  await expect(panel).toContainText('#51')
  await expect(panel.getByLabel('一次性显示的令牌')).toHaveCount(0)
  await button(panel,'只看生效中').click()
  await expect(panel).not.toContainText('#49')
  page.once('dialog',d=>d.accept())
  await button(panel,'撤销').click()
  await expect(panel).toContainText('当前无生效授权')
  expect(state.writes[1]).toBe('revoke')
  await button(panel,'查看全部授权').click()
  await expect(panel.locator('article')).toContainText('已撤销')
})

test('授权回执丢失时禁止再次签发，先刷新记录核对',async({page})=>{
  const {state,panel,submit}=await fixture(page)
  state.interrupted=true
  await submit.click()
  await expect(panel.getByRole('alert')).toContainText('结果未确认')
  await expect(submit).toBeDisabled()
  await button(panel,'刷新').click()
  await expect(panel).toContainText('#51')
  await expect(submit).toBeEnabled()
  await expect(panel.getByLabel('一次性显示的令牌')).toHaveCount(0)
  expect(state.writes).toHaveLength(1)
})
