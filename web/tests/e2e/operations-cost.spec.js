import { expect,test } from '@playwright/test'
import { backend,login } from './fixtures'

const button=(root,name)=>root.getByRole('button',{name,exact:true})
const costs=page=>page.getByRole('region',{name:'成本核算',exact:true})
const card=(page,id)=>page.locator('.ops-item').filter({hasText:'9000'+id})
const storage=page=>page.evaluate(()=>{
  const key=Object.keys(sessionStorage).find(name=>/^forgeflow-v3-operation:costs:[a-f0-9]{64}$/.test(name))
  return key?sessionStorage.getItem(key):null
})
const ok=(route,data=null)=>route.fulfill({json:{code:200,data}})
const kinds=['MATERIAL','LABOR','MACHINE','OUTSOURCE','SCRAP','REWORK','OTHER']
const stamp={createdAt:'2026-12-30 11:00',actor:'核账员'}
function sample(id=15,complete=false){
  const amounts=Object.fromEntries(kinds.map((kind,i)=>[kind,i<2?'10.00':complete||i===2?'0.00':null]))
  const rows=kinds.map((kind,i)=>{
    const budget=amounts[kind]
    const actual=i===1?'9.99':complete?budget:null
    return {kind,budget,actual,knownActual:!complete&&i===0?'3.00':actual,
      variance:actual==null?null:i===1?'-0.01':'0.00',
      missing:actual==null?[i===0?'还有 1 项材料缺实付金额':'实际未登记，请按凭证补录']:[]}
  })
  return {id,orderNo:'WO-'+id,serialNo:'9000'+id,quantity:100,flowStatus:'ACTIVE',productName:'合成徽章',
    costs:[{id:1,kind:'LABOR',units:'1.0000',unitPrice:'9.9900',amount:'9.99',note:'人工凭证',...stamp}],
    costVariance:{scope:'本工单直接登记，样品与大货按原单累计。',scopeVersion:'a'.repeat(64),budgetVersion:1,
      rows,totals:{budget:complete?'20.00':null,actual:complete?'19.99':null,variance:complete?'-0.01':null,
        knownBudget:'20.00',knownActual:complete?'19.99':'12.99'},
      warnings:complete?[]:['齐套实付待核对'],history:[{...stamp,version:1,amounts,note:'首版预估'}]}}
}
async function open(page,{orders=[sample()],record,width=360}={}){
  await page.setViewportSize({width,height:820})
  await backend(page)
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:1,userName:'fixture',nickName:'测试管理员'},roles:['admin'],permissions:['*:*:*']}}))
  await page.route('**/prod-api/mes/operations/orders?*',r=>ok(r,{rows:orders,total:orders.length}))
  await page.route('**/prod-api/mes/operations/orders/*',r=>ok(r,orders.find(o=>o.id===Number(r.request().url().split('/').at(-1)))))
  await page.route('**/prod-api/mes/operations/kitting/*',r=>ok(r,{items:[],bom:[],events:[]}))
  const posts=[]
  await page.route('**/prod-api/mes/operations/record',r=>{
    const body=r.request().postDataJSON()
    posts.push(body)
    return record?record(r,body,posts.length):ok(r)
  })
  await login(page,'/operations')
  if(width<=900)await card(page,orders[0].id).click()
  await button(page,'成本核算').click()
  await expect(costs(page)).toBeVisible()
  return posts
}
async function noOverflow(page){
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
  expect(await costs(page).evaluate(el=>el.scrollWidth<=el.clientWidth)).toBe(true)
}

test('360 像素逐项列出七类、已知小计、缺失原因和来源，材料回齐套核对',async({page},testInfo)=>{
  await open(page)
  const view=costs(page),totals=view.locator('.totals')
  await expect(totals).toContainText('已知实际小计12.99')
  await expect(totals).toContainText('总差异待核对')
  await expect(totals).not.toContainText('实际总额')
  await expect(view.locator('section.line')).toHaveCount(7)
  await expect(view.getByRole('region',{name:'材料'})).toContainText('还有 1 项材料缺实付金额')
  await expect(view.getByRole('region',{name:'材料'})).toContainText('已知实际小计 3.00 元')
  await expect(view.getByRole('region',{name:'设备'})).toContainText('0.00')
  await expect(view.getByRole('region',{name:'人工'})).toContainText('-0.01')
  await noOverflow(page)
  await page.screenshot({path:testInfo.outputPath('summary-360.png'),fullPage:true})
  await button(view,'核对材料齐套').click()
  await expect(page.getByText('物料齐套',{exact:true})).toBeVisible()
})

test('七项预估同次提交，空白和显式零分开，弱网原操作号重试且不暂存金额或备注',async({page},testInfo)=>{
  const order=sample()
  const posts=await open(page,{orders:[order],record:(route,b,n)=>{
    if(n===1){
      order.costVariance.history.unshift({...stamp,...b,version:2})
      order.costVariance.budgetVersion=2
      return route.abort('connectionreset')
    }
    return ok(route)
  }})
  const view=costs(page)
  await button(view,'调整七项预估').click()
  await expect(view.getByLabel('设备预估')).toHaveValue('0.00')
  await expect(view.getByLabel('外协预估')).toHaveValue('')
  await view.getByLabel('材料预估').fill('1234567890123456.91')
  await view.getByLabel('报废预估').fill('0')
  await view.getByLabel('返工预估').fill('-1')
  await expect(button(view,'提交七项预估')).toBeDisabled()
  await expect(view.locator('form .action-reason')).toContainText('返工')
  await view.getByLabel('返工预估').fill('1.23')
  await view.getByLabel('预估或调整依据').fill('批量预估专用凭证')
  await noOverflow(page)
  expect(await view.getByLabel('材料预估').evaluate(input=>input.scrollWidth<=input.clientWidth)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('budget-360.png')})
  await button(view,'提交七项预估').click()
  await expect(button(view,'重试原操作')).toBeVisible()
  const raw=await storage(page)
  expect(raw).not.toContain('批量预估专用凭证')
  expect(raw).not.toContain('1234567890123456.91')
  expect(posts[0]).toMatchObject({orderId:15,action:'costBudget',scopeVersion:'a'.repeat(64),budgetVersion:1,
    amounts:{MATERIAL:'1234567890123456.91',LABOR:'10.00',MACHINE:'0.00',OUTSOURCE:'',SCRAP:'0',REWORK:'1.23',OTHER:''}})
  await button(view,'重试原操作').click()
  await expect(view.getByText('预估历史 · 2 版')).toBeVisible()
  expect(posts).toEqual([posts[0],posts[0]])
  expect(await storage(page)).toBeNull()
  await view.locator('.versions summary').click()
  await expect(view.locator('.versions')).toContainText('批量预估专用凭证')
  await expect(view.locator('.versions')).toContainText('首版预估')
  await noOverflow(page)
})

test('旧版不套用金额，全空撤回明确确认，版本冲突后必须刷新',async({page})=>{
  const order=sample()
  order.costVariance.history[0].stale=true
  const posts=await open(page,{orders:[order],record:r=>r.fulfill({json:{code:409,msg:'已有新预估，请刷新核对'}})})
  const view=costs(page)
  await button(view,'调整七项预估').click()
  await expect(view.getByLabel('材料预估')).toHaveValue('')
  await view.getByLabel('预估或调整依据').fill('撤回待复核')
  await expect(button(view,'撤回本单预估')).toBeDisabled()
  await view.getByLabel('确认撤回整版预估').check()
  await button(view,'撤回本单预估').click()
  await expect(view.getByRole('alert')).toContainText('已有新预估')
  await expect(button(view,'调整七项预估')).toHaveCount(0)
  expect(Object.values(posts[0].amounts)).toEqual(Array(7).fill(''))
  expect(await storage(page)).toBeNull()
  await button(page.locator('.ops-head'),'刷新').click()
  await expect(button(view,'调整七项预估')).toBeVisible()
})

test('完整总差异保留负号，已关单可更正和冲销，原记录与经办人可追溯',async({page})=>{
  const order=sample(15,true)
  order.flowStatus='CLOSED'
  order.status='FINISHED'
  const posts=await open(page,{orders:[order],width:1280,record:(route,b)=>{
    const old=order.costs.find(row=>row.id===(b.replacesId||b.id))
    Object.assign(old,{voidAt:'2026-12-30 11:08',voidBy:'复核员',voidReason:b.note,voidOperationId:b.operationId})
    if(b.replacesId){
      old.replacedById=2
      order.costs.unshift({...b,...stamp,id:2,amount:'0.00'})
    }
    return ok(route)
  }})
  const view=costs(page)
  await expect(view.locator('.totals')).toContainText('实际总额19.99')
  await expect(view.locator('.totals')).toContainText('总差异-0.01')
  await button(view,'更正 #1').click()
  await view.getByLabel('费用类别').selectOption('REWORK')
  await view.getByLabel('实际单价（元）').fill('0')
  await expect(button(view,'确认更正')).toBeDisabled()
  await view.getByLabel('更正原因、单位及凭证').fill('错记返工，工时凭证 A')
  await button(view,'确认更正').click()
  await expect(view).toContainText('已冲销，更正为 #2')
  await expect(view).toContainText('更正自 #1')
  await expect(view).toContainText('人工凭证')
  await expect(button(view,'冲销 #1')).toHaveCount(0)
  await button(view,'冲销 #2').click()
  await expect(button(view,'确认冲销')).toBeDisabled()
  await view.getByLabel('冲销原因').fill('重复凭证')
  await button(view,'确认冲销').click()
  await expect(view).toContainText('操作人 复核员 · 重复凭证')
  await expect(button(view,'更正 #2')).toHaveCount(0)
  expect(posts).toHaveLength(2)
  expect(posts[0]).toMatchObject({orderId:15,action:'cost',replacesId:1,kind:'REWORK',unitPrice:'0',scopeVersion:'a'.repeat(64)})
  expect(posts[1]).toMatchObject({orderId:15,action:'voidCost',id:2,note:'重复凭证',scopeVersion:'a'.repeat(64)})
  expect(posts[0].operationId).not.toBe(posts[1].operationId)
})

test('回执丢失后换单不串单，回原单按操作号核实记账，刷新无需重提',async({page})=>{
  const first=sample(),other=sample(16)
  other.flowStatus='CANCELED'
  const posts=await open(page,{orders:[first,other],record:(route,b)=>{
    first.costs.unshift({...stamp,...b,id:2,amount:'222.22'})
    return route.abort('connectionreset')
  }})
  const view=costs(page)
  await button(view,'登记实际费用').click()
  await view.getByLabel('费用类别').selectOption('SCRAP')
  await view.getByLabel('实际用量').fill('2')
  await view.getByLabel('实际单价（元）').fill('111.11')
  await view.getByLabel('单位及凭证').fill('报废凭证 A')
  await button(view,'登记费用').click()
  await expect(button(view,'重试原操作')).toBeVisible()
  await button(page,'‹ 返回列表').click()
  await card(page,16).click()
  await expect(view).toContainText('费用仅供查阅')
  await expect(view).not.toContainText('报废凭证 A')
  await expect(button(view,'重试原操作')).toHaveCount(0)
  await expect(button(view,'调整七项预估')).toHaveCount(0)
  await expect(button(view,'更正 #1')).toHaveCount(0)
  await page.reload()
  await card(page,15).click()
  await button(page,'成本核算').click()
  await expect(view).toContainText('已按操作号核对')
  await expect(view).toContainText('报废凭证 A')
  expect(await storage(page)).toBeNull()
  expect(posts).toHaveLength(1)
})

test('普通账号即使有通用菜单权限也无法打开统筹成本',async({page})=>{
  const state=await backend(page)
  await login(page,'/operations')
  await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
  await expect(costs(page)).toHaveCount(0)
  expect(state.requests.some(r=>r.path.startsWith('/mes/operations/'))).toBe(false)
})

test('刷新后无回执只允许原内容重试，重试仍保留原操作号',async({page})=>{
  const order=sample()
  const posts=await open(page,{orders:[order],record:(route,b,n)=>{
    if(n===1)return route.abort('connectionreset')
    Object.assign(order.costs[0],{voidAt:'2026-12-30 11:09',voidOperationId:b.operationId,voidReason:b.note})
    return ok(route)
  }})
  const view=costs(page)
  await button(view,'冲销 #1').click()
  await view.getByLabel('冲销原因').fill('核对后冲销')
  await button(view,'确认冲销').click()
  await expect(button(view,'重试原操作')).toBeVisible()
  await page.reload()
  await card(page,15).click()
  await button(page,'成本核算').click()
  await expect(view).toContainText('按原内容重填')
  await button(view,'冲销 #1').click()
  await view.getByLabel('冲销原因').fill('不同内容')
  await expect(button(view,'按原内容重试')).toBeDisabled()
  await expect(view.locator('.action-reason')).toContainText('与待核操作不一致')
  await view.getByLabel('冲销原因').fill('核对后冲销')
  await button(view,'按原内容重试').click()
  await expect(view).toContainText('已保存')
  expect(posts).toEqual([posts[0],posts[0]])
  expect(await storage(page)).toBeNull()
})

test('新单批量登记时连续提交仅送一笔，刷新核算范围后不可沿用旧编辑',async({page})=>{
  const order=sample()
  order.costVariance.history=[]
  order.costVariance.budgetVersion=0
  let release
  const hold=new Promise(resolve=>{release=resolve})
  const posts=await open(page,{orders:[order],record:async(route,b)=>{
    await hold
    order.costVariance.history=[{...b,...stamp,version:1}]
    order.costVariance.budgetVersion=1
    return ok(route)
  }})
  const view=costs(page)
  await button(view,'填写七项预估').click()
  await view.getByLabel('材料预估').fill('1')
  await view.getByLabel('预估或调整依据').fill('整单首版')
  order.costVariance.scopeVersion='b'.repeat(64)
  await button(page.locator('.ops-head'),'刷新').click()
  await expect(view.locator('form .action-reason')).toContainText('核算范围已变')
  await expect(button(view,'提交七项预估')).toBeDisabled()
  await button(view,'取消').click()
  await button(view,'填写七项预估').click()
  await view.getByLabel('材料预估').fill('1')
  await view.getByLabel('预估或调整依据').fill('整单首版')
  await view.locator('form').evaluate(form=>{form.requestSubmit();form.requestSubmit()})
  await expect(button(view,'提交七项预估')).toBeDisabled()
  await expect(view.locator('form .action-reason')).toContainText('正在保存')
  release()
  await expect(view).toContainText('已保存')
  expect(posts).toHaveLength(1)
  expect(posts[0]).toMatchObject({budgetVersion:0,scopeVersion:'b'.repeat(64),amounts:{MATERIAL:'1',LABOR:''}})
})

async function addCharge(view){
  await button(view,'登记实际费用').click()
  await view.getByLabel('费用类别').selectOption('OUTSOURCE')
  await view.getByLabel('实际用量').fill('1')
  await view.getByLabel('实际单价（元）').fill('543.21')
  await view.getByLabel('单位及凭证').fill('单件外协核对凭证')
}

for(const recorded of [true,false]){
  test('同标签页退出换号再返回，'+(recorded?'已入账只回读':'未入账原内容原号重试')+'，其他账号不可见',async({page})=>{
    const order=sample()
    const posts=await open(page,{orders:[order],record:(route,b,n)=>{
      if(recorded||n>1)order.costs.unshift({...b,...stamp,id:2,amount:'543.21'})
      return n===1?route.abort('connectionreset'):ok(route)
    }})
    const view=costs(page)
    await addCharge(view)
    await button(view,'登记费用').click()
    await expect(button(view,'重试原操作')).toBeVisible()
    await expect(view).toContainText('关闭标签页后须先人工查账')
    const raw=await storage(page)
    expect(JSON.parse(raw).body.operationId).toBe(posts[0].operationId)
    await button(page,'退出登录').click()
    await expect(page).toHaveURL(/\/login/)
    expect(await storage(page)).toBe(raw)
    const other=r=>r.fulfill({json:{code:200,user:{userId:7,userName:'other'},roles:['fixture'],permissions:['*:*:*']}})
    const otherRequests=[]
    const capture=req=>{if(req.url().includes('/mes/operations/'))otherRequests.push(req.url())}
    await page.route('**/prod-api/getInfo',other)
    page.on('request',capture)
    await login(page,'/operations')
    await expect(page.getByText('页面不可用或无访问权限')).toBeVisible()
    await expect(view).toHaveCount(0)
    await expect(page.locator('body')).not.toContainText('单件外协核对凭证')
    expect(await storage(page)).toBe(raw)
    const saved=await page.evaluate(()=>JSON.stringify(sessionStorage))
    expect(saved).not.toContain('单件外协核对凭证')
    expect(saved).not.toContain('543.21')
    expect(saved).not.toContain('forgeflow-v3-operation:1:costs:15')
    await page.goto('/')
    await button(page,'退出登录').click()
    await expect(page).toHaveURL(/\/login/)
    expect(otherRequests).toEqual([])
    page.off('request',capture)
    await page.unroute('**/prod-api/getInfo',other)
    await login(page,'/operations')
    await card(page,15).click()
    await button(page,'成本核算').click()
    if(!recorded){
      await expect(view).toContainText('按原内容重填')
      await addCharge(view)
      await view.getByLabel('实际单价（元）').fill('543.22')
      await expect(button(view,'按原内容重试')).toBeDisabled()
      await view.getByLabel('实际单价（元）').fill('543.21')
      await button(view,'按原内容重试').click()
    }
    await expect(view).toContainText('已按操作号核对')
    await expect(view).toContainText('单件外协核对凭证')
    expect(posts).toEqual(recorded?[posts[0]]:[posts[0],posts[0]])
    expect(order.costs.filter(c=>c.kind==='OUTSOURCE')).toHaveLength(1)
    expect(await storage(page)).toBeNull()
  })
}

test('360 像素提交后立刻切齐套，迟到成功响应等原单回读后才解除待核',async({page})=>{
  const order=sample()
  let release
  const hold=new Promise(resolve=>{release=resolve})
  const posts=await open(page,{orders:[order],record:async(route,b)=>{
    await hold
    order.costs.unshift({...b,...stamp,id:2,amount:'543.21'})
    return ok(route)
  }})
  const view=costs(page)
  await addCharge(view)
  await button(view,'登记费用').click()
  await expect.poll(()=>posts.length).toBe(1)
  const before=await storage(page)
  expect(before).toBeTruthy()
  await button(page,'材料齐套').click()
  await expect(view).toHaveCount(0)
  const response=page.waitForResponse('**/prod-api/mes/operations/record')
  release()
  await response
  expect(await storage(page)).toBe(before)
  await button(page,'成本核算').click()
  await expect(view).toContainText('已按操作号核对')
  await expect(view).toContainText('单件外协核对凭证')
  expect(await storage(page)).toBeNull()
  expect(posts).toHaveLength(1)
  await noOverflow(page)
})

test('人工解除前必须成功刷新本单，再确认历史，失败不能解除',async({page})=>{
  const posts=await open(page,{record:r=>r.abort('connectionreset')})
  const view=costs(page)
  await addCharge(view)
  await button(view,'登记费用').click()
  await view.getByText('核对历史后解除待核标记').click()
  const confirm=view.getByLabel('已核对预估历史和费用台账，确认无需重试')
  await expect(confirm).toBeDisabled()
  await expect(button(view,'解除待核标记')).toBeDisabled()
  await page.route('**/prod-api/mes/operations/orders/15',r=>r.fulfill({json:{code:503,msg:'本单刷新失败'}}),{times:1})
  await button(page.locator('.ops-head'),'刷新').click()
  await expect(page.getByText('本单刷新失败')).toBeVisible()
  await expect(confirm).toBeDisabled()
  await button(page.locator('.ops-head'),'刷新').click()
  await expect(confirm).toBeEnabled()
  await expect(button(view,'解除待核标记')).toBeDisabled()
  await confirm.check()
  await button(view,'解除待核标记').click()
  await expect(view).toContainText('原提交没有撤回')
  expect(posts).toHaveLength(1)
  expect(await storage(page)).toBeNull()
})
