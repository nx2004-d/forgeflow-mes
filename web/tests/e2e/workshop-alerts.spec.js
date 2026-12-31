import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
const route='/workshop/alerts'
const base='/prod-api/mes/workshop/alerts'
const btn=(p,name)=>p.getByRole('button',{name,exact:true})
const label=(p,name)=>p.getByLabel(name,{exact:true})
const ok=(r,data)=>r.fulfill({json:{code:200,data}})
const policy={code:'FORGEFLOW-N009',name:'电镀品检',version:0,operatorMinutes:null,departmentMinutes:null,chiefMinutes:null}
const sample={key:'W-1',workorderId:45,serialNo:'001245',stageId:90,attemptNo:2,lotId:18,batchNo:'B18',
  version:11,code:'FORGEFLOW-N009',name:'电镀品检',kind:'DIFFERENCE',status:'WAITING',owner:'班组甲',quantity:6,
  startedAt:'2026-12-22 19:45:00',endedAt:null,elapsedSeconds:600,pausedSeconds:180,waitSeconds:90061,
  dueAt:'2026-12-23 17:00:00',requestDate:'2026-12-22',risk:'OVERDUE',level:'DEPARTMENT',
  reason:'实收少 6 件，请核实在途件数',source:'LOT',canAdjust:true,canPause:true,canResume:false}
async function setup(page,{permissions=['mes:route:manage'],roles=['fixture'],row=sample,canManage=true}={}){
  await page.setViewportSize({width:360,height:780})
  await backend(page,{permissions,roles})
  const state={queries:[],posts:[],row:{...row},policy:{...policy}}
  await page.route('**'+base+'**',async r=>{
    const req=r.request(),url=new URL(req.url()),query=Object.fromEntries(url.searchParams)
    if(req.method()==='GET'){
      state.queries.push(query)
      const history=query.scope==='HISTORY'
      const rows=history?[{...state.row,status:'RESOLVED',reason:'差异已核平',endedAt:'2026-12-23 18:00:00'}]:[state.row]
      return ok(r,{rows,total:state.total||1,pageSize:30,serverTime:'2026-12-23 19:20:00',policies:[state.policy],global:true,canManage})
    }
    const action=url.pathname.split('/').pop(),body=req.postDataJSON()
    state.posts.push({path:url.pathname,body})
    if(state.drop){state.drop=false;return r.abort('connectionreset')}
    if(state.conflict)return r.fulfill({json:{code:409,msg:'本单已变更，请先刷新'}})
    if(action==='policy')Object.assign(state.policy,body,{version:1})
    else {
      state.row.version++
      if(action==='pause')Object.assign(state.row,{canPause:false,canResume:true,kind:'PAUSE',reason:body.reason})
      if(action==='resume')Object.assign(state.row,{canPause:true,canResume:false,kind:'WORKING'})
    }
    return ok(r,{operationId:body.operationId,action:action.toUpperCase(),version:body.expectedVersion+1})
  })
  return state
}
test('T18 T41 手机看板区分计时和交期，筛选、翻页、历史回查均不写入',async({page},info)=>{
  const state=await setup(page,{permissions:['badge:progress:board'],canManage:false,
    row:{...sample,canAdjust:false,canPause:false,quantity:null}})
  state.total=31
  await login(page,route)
  const region=page.getByRole('region',{name:'生产预警'})
  await expect(region).toContainText('实收少 6 件')
  for(const value of ['001245','电镀品检','班组甲','收货差异','待处理','10分','3分','25小时1分1秒','逾期','部门主管'])
    await expect(region).toContainText(value)
  await expect(region).not.toContainText('0 件')
  await expect(btn(page,'设置工序时限')).toHaveCount(0)
  await expect(btn(page,'整单暂停')).toHaveCount(0)
  await expect(btn(page,'调整预计完成')).toHaveCount(0)
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.screenshot({path:info.outputPath('alert-board.png')})
  await btn(page,'筛选条件').click()
  await label(page,'生产流水号').fill('001245')
  await label(page,'工序').selectOption('FORGEFLOW-N009')
  await label(page,'事项类型').selectOption('DIFFERENCE')
  await label(page,'负责人').fill('班组甲')
  await label(page,'至少等待分钟').fill('60')
  await label(page,'交期风险').selectOption('OVERDUE')
  await btn(page,'查询').click()
  await expect.poll(()=>state.queries.at(-1)).toEqual({page:'1',scope:'OPEN',search:'001245',code:'FORGEFLOW-N009',
    kind:'DIFFERENCE',owner:'班组甲',minMinutes:'60',risk:'OVERDUE'})
  await btn(page,'下一页').click()
  await expect.poll(()=>state.queries.at(-1).page).toBe('2')
  await btn(page,'历史记录').click()
  await expect(region).toContainText('差异已核平')
  await expect(region).toContainText('已解决')
  expect(state.queries.at(-1)).toMatchObject({scope:'HISTORY',page:'1',search:'001245'})
  expect(state.posts).toEqual([])
})
test('T18 总主管明确配置累计分钟，断线重试复用原操作号，恢复后保留筛选',async({page})=>{
  const state=await setup(page)
  await login(page,route+'?search=001245')
  await btn(page,'设置工序时限').click()
  const dialog=page.getByRole('dialog')
  await label(dialog,'工序').selectOption('FORGEFLOW-N009')
  await expect(label(dialog,'操作员分钟')).toHaveValue('')
  await label(dialog,'操作员分钟').fill('5')
  await label(dialog,'部门主管分钟').fill('5')
  await label(dialog,'总主管分钟').fill('12')
  await label(dialog,'原因').fill('短周期核验')
  await expect(btn(dialog,'确认保存')).toBeDisabled()
  await expect(dialog).toContainText('依次增加')
  await label(dialog,'部门主管分钟').fill('9')
  state.drop=true
  await btn(dialog,'确认保存').click()
  await btn(page,'重试原操作').click()
  await expect.poll(()=>state.posts.length).toBe(2)
  expect(state.posts[0]).toEqual(state.posts[1])
  expect(state.posts[0]).toEqual({path:base+'/policy',body:{operationId:expect.stringMatching(/^[\da-f-]{36}$/i),
    code:'FORGEFLOW-N009',expectedVersion:0,operatorMinutes:5,departmentMinutes:9,chiefMinutes:12,reason:'短周期核验'}})
  await expect.poll(()=>state.queries.length).toBeGreaterThan(1)
  expect(state.queries.at(-1).search).toBe('001245')
})
test('T37 预警横屏调时可见原因和主按钮，恢复默认须明确勾选',async({page},info)=>{
  const state=await setup(page)
  await page.setViewportSize({width:640,height:320})
  await login(page,route)
  await btn(page,'调整预计完成').click()
  const dialog=page.getByRole('dialog')
  await label(dialog,'恢复默认时限').check()
  await label(dialog,'原因').fill('恢复正常生产')
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await expect(btn(dialog,'确认保存')).toBeInViewport()
  await page.screenshot({path:info.outputPath('alert-landscape.png')})
  await btn(dialog,'确认保存').click()
  await expect.poll(()=>state.posts.length).toBe(1)
  expect(state.posts[0].body.dueAt).toBeNull()
})

test('T18 部门主管只调本轮预计完成，冲突保留原因，历史页不办理',async({page})=>{
  const state=await setup(page,{permissions:['badge:flow:rework:approve'],canManage:false,row:{...sample,canPause:false}})
  await login(page,route)
  await btn(page,'调整预计完成').click()
  const dialog=page.getByRole('dialog')
  await label(dialog,'预计完成时间').fill('2026-12-24T08:20')
  await label(dialog,'原因').fill('协商顺延')
  state.conflict=true
  await btn(dialog,'确认保存').click()
  await expect(dialog).toContainText('本单已变更')
  await expect(label(dialog,'原因')).toHaveValue('协商顺延')
  expect(state.posts[0]).toEqual({path:base+'/orders/45/deadline',body:{operationId:expect.any(String),expectedVersion:11,
    stageId:90,attemptNo:2,dueAt:'2026-12-24 08:20',reason:'协商顺延'}})
  await btn(dialog,'返回').click()
  await btn(page,'历史记录').click()
  await expect(page.getByText('差异已核平')).toBeVisible()
  await expect(btn(page,'调整预计完成')).toHaveCount(0)
  await expect(btn(page,'整单暂停')).toHaveCount(0)
})
test('T18 整单暂停、恢复必须分别说明原因，批次或样品暂停无整单恢复',async({page})=>{
  const state=await setup(page)
  await login(page,route)
  for(const [name,reason] of [['整单暂停','等待确认'],['整单恢复','确认完毕']]){
    await btn(page,name).click()
    const dialog=page.getByRole('dialog')
    await expect(btn(dialog,'确认保存')).toBeDisabled()
    await label(dialog,'原因').fill(reason)
    await btn(dialog,'确认保存').click()
    await expect(dialog).toHaveCount(0)
  }
  expect(state.posts).toEqual(['pause','resume'].map((action,index)=>({path:base+'/orders/45/'+action,
    body:{operationId:expect.any(String),expectedVersion:11+index,reason:index?'确认完毕':'等待确认'}})))
  expect(state.posts[0].body.operationId).not.toBe(state.posts[1].body.operationId)
  Object.assign(state.row,{kind:'PAUSE',canPause:false,canResume:false,reason:'个人暂停，等待原操作员恢复'})
  await btn(page,'刷新').click()
  await expect(page.getByText('个人暂停，等待原操作员恢复')).toBeVisible()
  await expect(btn(page,'整单恢复')).toHaveCount(0)
})
test('T18 个人提醒按当前岗位回批次，不自动办理',async({page})=>{
  const state=await setup(page,{permissions:['mes:stamping:work'],roles:['stamping_operator'],canManage:false,
    row:{...sample,canAdjust:false,canPause:false}})
  await login(page,route+'?notice=1')
  await expect(page.getByText('实收少 6 件，请核实在途件数')).toBeVisible()
  expect(state.queries).toEqual([{notice:'true',scope:'OPEN',page:'1'}])
  await expect(page.getByRole('link',{name:'核对批次'})).toHaveAttribute('href','/lots?id=45')
  await expect(btn(page,'调整预计完成')).toHaveCount(0)
  expect(state.posts).toEqual([])
})
test('T19 无生产权限不发预警查询，原入口维持可用',async({page})=>{
  const state=await setup(page,{permissions:['mes:printing:work'],roles:['printing_operator'],canManage:false})
  await login(page,route)
  await expect(page).not.toHaveURL(/\/workshop\/alerts/)
  await expect(page.getByRole('link',{name:'生产预警'})).toHaveCount(0)
  expect(state.queries).toEqual([])
  expect(state.posts).toEqual([])
})
