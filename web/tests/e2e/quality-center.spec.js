import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const image = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
const sample = {
  id:11, serialNo:'Q001', orderNo:'WO-Q001', stageName:'包装品检', mode:'SPECIAL', actor:'质检员',
  quantity:20, passed:17, rejected:3, createdAt:'2026-12-16 16:00:00', status:'OPEN', reason:'漏色',
  targetName:'印刷', disposition:'REWORK', batchKey:'第 1 批', hasPhoto:true
}
const button = (page, name) => page.getByRole('button',{name,exact:true})
async function setup(page, rows, {manager=false, loss=false, policies}={}) {
  await backend(page)
  if (!manager) await page.route('**/prod-api/getInfo', route => route.fulfill({json:{
    code:200, user:{userId:8,userName:'fixture',nickName:'印刷员'}, roles:['printing_operator'], permissions:['mes:printing:work']
  }}))
  const data = {
    manager, rows, total:rows.length, pageSize:30, enabled:true, strict:false,
    policies:policies ?? [{code:'a',name:'包装品检',mode:'SPECIAL',mandatory:true},{code:'b',name:'印刷',mode:'SELF'}],
    stats:[{stageName:'包装品检',quantity:20,passed:17,rejected:3,abnormal:1,rework:1}], reasons:[{reason:'漏色',count:1}]
  }
  const actions = [], queries = []
  await page.route('**/prod-api/mes/quality/**', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname.split('/quality/')[1]
    const ok = value => route.fulfill({json:{code:200,data:value}})
    if (path === 'center') {
      queries.push(Object.fromEntries(url.searchParams))
      return ok(data)
    }
    if (path==='checks/11/photo') return route.fulfill({contentType:'image/png',body:image})
    if (path==='checks/11/recheck') return ok({...sample,quantity:3,ticket:'fixture-recheck',targets:[]})
    if (path==='checks' && req.method()==='POST') {
      actions.push({path, ticket:req.postDataBuffer().includes('fixture-recheck')})
      data.rows = []
      data.total = 0
      return ok({passed:true})
    }
    if (req.method()==='POST' && (/^checks\/\d+\/action$/.test(path) || ['settings','strict'].includes(path))) {
      actions.push({path,body:req.postDataJSON()})
      if (loss) { loss=false; return route.abort('connectionreset') }
      if (path.endsWith('/action')) { data.rows=[];data.total=0 }
      return ok({ok:true})
    }
    return route.fulfill({json:{code:404,msg:'未定义的质检接口'}})
  })
  await login(page,'/quality')
  await expect(page).toHaveURL(/\/quality$/)
  await expect(button(page,'异常待办')).toBeEnabled()
  return {data,actions,queries}
}

test('关键工序说明换行，质检方式保持在所在列内', async ({page})=>{
  const policies=['冲压品检','电镀后','上色样品品检','合金胚子品检','印刷回厂品检','包装品检']
    .map((name,i)=>({name,code:'test-'+i,mode:'SPECIAL',mandatory:true}))
  const {actions}=await setup(page,[],{manager:true,policies})
  await button(page,'质检设置').click()
  const rows=page.locator('.quality-policies label')
  await expect(rows).toHaveCount(policies.length)
  await expect(page.getByLabel('合金胚子品检质检方式')).toBeDisabled()
  for(const width of [1360,1280,1024,900,390,360,320]){
    await page.setViewportSize({width,height:820})
    await expect(rows.last().getByText('关键工序固定为专检，不能更改。')).toBeVisible()
    expect(await rows.evaluateAll(labels=>labels.every(row=>{
      const r=row.getBoundingClientRect(), hint=row.querySelector('small').getBoundingClientRect()
      const control=row.querySelector('select').getBoundingClientRect()
      return control.width>=103 && control.right<=r.right+1 && hint.right<=control.left+1 &&
        hint.left>=r.left-1 && row.scrollWidth<=row.clientWidth+1
    })), '工序说明与选择框应在同一列内，宽度 '+width).toBe(true)
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1)).toBe(true)
  }
  expect(actions).toEqual([])
})

test('只有电镀未结批次时展示进度和车间入口，不能再次登记同一返工',async ({page})=>{
  const {data}=await setup(page,[],{manager:true})
  data.platingTotal=1
  data.platingLots=[{returnLineId:19,batchKey:'RETURN-19-0',serialNo:'619730',stageName:'电镀后',lotStatus:'转电镀处理 · 待送返镀 3 件'}]
  await button(page,'刷新').click()
  const open=page.getByRole('region',{name:'电镀未结批次'})
  await expect(open).toContainText('待送返镀 3 件')
  await expect(open.getByRole('link',{name:'核对此单'})).toHaveAttribute('href','/workshop?lane=ISSUE&search=619730')
  await expect(page.getByText('暂无待处理异常。')).toHaveCount(0)
  await expect(button(page,'完成返工')).toHaveCount(0)
  data.platingTotal=0
  data.platingLots=[]
  await button(page,'刷新').click()
  await expect(page.getByText('暂无待处理异常。')).toBeVisible()
})

test('印刷专岗手机处理返工，断线后保留原操作，不显示管理入口', async ({page},info) => {
  await page.setViewportSize({width:360,height:800})
  const {actions} = await setup(page,[{...sample,canRepair:true},{...sample,id:12,serialNo:'Q002',disposition:'HOLD'}],{loss:true})
  await expect(page.getByRole('link',{name:'印刷订单'})).toBeVisible()
  await expect(page.getByRole('link',{name:'车间任务'})).toHaveAttribute('href','/workshop')
  await expect(page.getByRole('link',{name:'生产路线'})).toHaveCount(0)
  await expect(button(page,'质量统计')).toHaveCount(0)
  await expect(button(page,'质检设置')).toHaveCount(0)
  await expect(page.getByRole('region',{name:'其他待办'}).getByRole('button',{name:'完成返工'})).toHaveCount(0)
  await expect(page.getByRole('region',{name:'其他待办'})).toContainText('待主管确认')
  await page.getByRole('article',{name:'质检 Q001'}).getByRole('button',{name:'查看照片'}).click()
  await expect(page.getByRole('dialog').getByRole('img',{name:'Q001 · 包装品检质检照片'})).toBeVisible()
  await page.keyboard.press('Escape')
  await button(page,'完成返工').click()
  await page.getByLabel('处理说明').fill('补印完毕')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({path:info.outputPath('repair.png'),fullPage:true})
  await button(page,'提交原岗复检 · 3 件').click()
  await expect(button(page,'重试原操作')).toBeVisible()
  await page.reload()
  await button(page,'重试原操作').click()
  await expect(page.getByText('返工已登记，请交回原岗位复检。')).toBeVisible()
  expect(actions).toHaveLength(2)
  expect(actions[1]).toEqual(actions[0])
  expect(actions[0]).toEqual({path:'checks/11/action',body:{action:'REPAIR',remark:'补印完毕',operationId:expect.any(String)}})
})

test('只有订单查看权限的用户没有质量中心入口，直接访问也不读质检记录',async ({page}) => {
  const state = await backend(page,{permissions:['mes:pro:workorder:list']})
  await login(page,'/orders')
  await expect(page.getByRole('link',{name:'生产路线'})).toBeVisible()
  await expect(page.getByRole('link',{name:'质量中心'})).toHaveCount(0)
  await page.goto('/quality')
  await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
  await expect(page.getByRole('button',{name:'异常待办'})).toHaveCount(0)
  expect(state.requests.some(r=>r.path.startsWith('/mes/quality/'))).toBe(false)
})

test('主管将报废申请转为返工，设置新单规则并单独确认工单加严', async ({page}) => {
  const {actions} = await setup(page,[{...sample,disposition:'SCRAP',canDecide:true,targets:[{stageId:7,name:'印刷'}]}],{manager:true})
  await expect(page.getByText(/不会自动扣减件数/)).toBeVisible()
  await button(page,'转为返工').click()
  const submit = button(page,'确认转为返工 · 3 件')
  await expect(submit).toBeDisabled()
  await page.getByLabel('责任工序').selectOption({index:1})
  await page.getByLabel('处理说明').fill('重新印刷')
  await submit.click()
  await expect(page.getByText('已转为返工，请责任工序处理。')).toBeVisible()
  expect(actions[0]).toEqual({path:'checks/11/action',body:{action:'ASSIGN',remark:'重新印刷',targetStageId:7,operationId:expect.any(String)}})
  await button(page,'质量统计').click()
  await expect(page.getByRole('table')).toContainText('包装品检')
  await button(page,'质检设置').click()
  await page.setViewportSize({width:390,height:844})
  await expect(page.getByLabel('包装品检质检方式')).toBeDisabled()
  await expect(page.getByLabel('包装品检质检方式')).toHaveCSS('width','104px')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.getByLabel('印刷质检方式').selectOption('PEER')
  await page.getByLabel(/严格模式/).check()
  await button(page,'保存质检设置').click()
  await expect(page.getByText(/已保存设置/)).toBeVisible()
  expect(actions[1]).toEqual({path:'settings',body:{enabled:true,strict:true,policies:[{code:'a',mode:'SPECIAL'},{code:'b',mode:'PEER'}]}})
  await page.getByLabel('完整工单号').fill(' WO-Q001 ')
  await button(page,'加严此单').click()
  await expect(page.getByRole('dialog')).toContainText('无法撤销')
  expect(actions).toHaveLength(2)
  await button(page,'确认加严').click()
  await expect(page.getByText(/WO-Q001 已加严/)).toBeVisible()
  expect(actions[2]).toEqual({path:'strict',body:{orderNo:'WO-Q001'}})
})

test('原岗复检仅复核不良件，照片必填，成功后刷新待办和按工单搜索记录', async ({page}) => {
  const {actions,queries} = await setup(page,[{...sample,status:'REPAIRED',canRecheck:true,hasPhoto:false,sourcePhoto:true,
    actions:[{action:'REPAIR',remark:'已补印',actor:'印刷员',createdAt:'2026-12-16 18:00:00'}]}],{manager:true})
  await expect(page.getByRole('article')).toContainText('完成返工 · 印刷员')
  await expect(page.getByRole('article')).toContainText('已补印')
  await expect(page.getByRole('article')).toContainText('已关联原工序照片')
  await expect(button(page,'查看照片')).toHaveCount(0)
  await button(page,'原岗复检').click()
  const modal = page.getByRole('dialog')
  await expect(modal).toContainText('3 件')
  await expect(button(modal,'复检全部合格')).toBeDisabled()
  await modal.locator('input[type=file]').last().setInputFiles({name:'check.png',mimeType:'image/png',buffer:image})
  await button(modal,'复检全部合格').click()
  await expect(page.getByText('复检已通过。')).toBeVisible()
  await expect(page.getByText('暂无待处理异常。')).toBeVisible()
  expect(actions).toEqual([{path:'checks',ticket:true}])
  await button(page,'质检记录').click()
  await page.getByLabel('查找质检工单').fill('Q001')
  await button(page,'查询').click()
  await expect.poll(() => queries.at(-1)).toEqual({page:'1',scope:'HISTORY',search:'Q001'})
})
test('同工单不同质检批次的图稿滑动定位到正确返工记录',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  const {actions}=await setup(page,[{...sample,orderId:100,canRepair:true,batchKey:'第 1 批'},{...sample,id:12,orderId:100,canRepair:true,batchKey:'第 2 批'}],{manager:true})
  await page.route('**/prod-api/mes/orders/100/artworks',r=>r.fulfill({json:{code:200,data:[{artworkId:7}]}}))
  await page.route('**/prod-api/mes/orders/100/artworks/7/content*',r=>r.fulfill({contentType:'image/png',body:image}))
  await button(page,'刷新').click()
  const cards=page.locator('.quality-row')
  await expect(cards).toHaveCount(2)
  await cards.nth(1).getByRole('button',{name:/预览图稿/}).click()
  const gallery=page.getByRole('dialog',{name:'订单图稿'})
  await expect(gallery.getByRole('heading')).toContainText('质检 #12')
  await expect(gallery.getByAltText('第 1 张图稿')).toBeVisible()
  await gallery.getByRole('button',{name:'上一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('质检 #11')
  await expect(gallery.getByAltText('第 1 张图稿')).toBeVisible()
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('质检 #12')
  await expect(gallery.getByAltText('第 1 张图稿')).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(page.locator('[data-gallery-selected=true]')).toHaveCount(1)
  await expect(cards.nth(1)).toHaveAttribute('data-gallery-selected','true')
  await cards.nth(1).getByRole('button',{name:'完成返工',exact:true}).click()
  await cards.nth(1).getByLabel('处理说明').fill('第二批返工核对')
  await cards.nth(1).getByRole('button',{name:/预览图稿/}).click()
  await expect(gallery.getByRole('button',{name:'上一张'})).toHaveCount(0)
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(cards.nth(1).getByLabel('处理说明')).toHaveValue('第二批返工核对')
  await cards.nth(1).getByRole('button',{name:'提交原岗复检 · 3 件'}).click()
  await expect.poll(()=>actions.length).toBe(1)
  expect(actions[0]).toMatchObject({path:'checks/12/action',body:{action:'REPAIR',remark:'第二批返工核对'}})
})
