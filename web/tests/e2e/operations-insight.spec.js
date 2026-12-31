import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

const title='交期预测与主管排产'
const date='2026-12-30 08:00:00'
const button=(page,name)=>page.getByRole('button',{name,exact:true})
const reply=(route,data)=>route.fulfill({json:{code:200,data}})
const order={id:100,quantity:100,version:7,revision:2,sampleRound:0,phase:'BULK',status:'CONFIRMED',
  flowStatus:'ACTIVE',state:'ACTIVE',dueDate:'2027-01-02',serialNo:'100001',orderNo:'WO-100',productName:'合成徽章'}
const stage={stageId:81,code:'FORGEFLOW-N009',name:'电镀后检验',attempt:2,remaining:54,planned:0,status:'IN_PROGRESS',
  lotIds:[19],outside:54,historyCount:8,historyWaitMinutes:12,waitMinutes:13,reason:'请主管核实外协批次 19 的预计回厂时间'}
const forecast={asOf:date,status:'PENDING',risk:'UNKNOWN',committedDate:order.dueDate,finishDate:null,shipDate:null,
  stages:[stage],reasons:[stage.reason]}
const report={scope:'当前工单',asOf:date,summary:[{kind:'PLATING',phase:'BULK',supplier:'合成厂',groupId:1,batches:1,
  inspected:46,passed:46,firstPassRate:100,reworked:0,reworkBase:46,reworkRate:0,onTime:0,dated:0,pending:54,cycleCount:0,
  supplierFault:0,internalFault:0,transportDifference:0,unknownFault:0,incomplete:1}],
  batches:[{groupId:1,source:'LOT',kind:'PLATING',sourceId:19,stageId:81,orderId:100,phase:'BULK',revision:2,sampleRound:0,
    attempt:2,round:1,sent:100,pending:54,received:46,signs:1,receiptIds:'23',checkIds:'91',inspected:46,rejected:0,
    missing:['首次约定回厂时间待核']}]}
const resources=[{id:5,kind:'MACHINE',name:'设备甲',code:'M1',used:40,capacity:90,nominal:90,dayId:1,calendarVersion:1},
  {id:6,kind:'PERSON',name:'人员甲',code:'P1',used:20,capacity:50,nominal:50,dayId:2,calendarVersion:2}]

async function setup(page,admin=false) {
  await backend(page,{permissions:['mes:route:manage','mes:pro:workorder:list','mes:pro:workorder:query']})
  if(admin)await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:1,userName:'fixture'},
    roles:['admin'],permissions:['*:*:*']}}))
  const state={posts:[],reads:[],drop:false,forecast,report}
  await page.route('**/prod-api/mes/operations/**',r=>{
    const req=r.request(),path=new URL(req.url()).pathname.split('/operations/')[1]
    if(req.method()==='POST'){
      state.posts.push(req.postDataJSON())
      if(state.truncated){state.truncated=false;return r.fulfill({status:200,contentType:'application/json',body:'{"code":'})}
      if(state.drop){state.drop=false;return r.abort('connectionreset')}
      return reply(r,{})
    }
    state.reads.push(path)
    if(path==='orders')return reply(r,{rows:[order],total:1,summary:{active:1}})
    if(path==='orders/100')return reply(r,order)
    if(path==='kitting/100')return reply(r,{items:[],bom:[],events:[]})
    if(path==='orders/100/planning')return reply(r,{...order,forecast:state.forecast,plans:[],outsourcing:state.report})
    if(path==='metrics')return reply(r,{from:'2026-12-01',to:'2026-12-30',asOf:date,shipping:{shipped:0,dated:0,onTime:0},
      quality:[],wait:{measured:0,arrivals:0},suppliers:report})
    if(path==='orders/100/availability'||path==='calendar')return reply(r,{resources,bookings:[],legacy:[]})
    return r.fulfill({json:{code:404,msg:'原始测试数据不提供此资源'}})
  })
  return state
}

test('手机进度页按需展开，主管核对待回批次，弱网原号重试，不修改承诺',async({page})=>{
  await page.setViewportSize({width:360,height:800})
  const state=await setup(page)
  await login(page,'/orders/100?tab=progress')
  const heading=page.getByText(title,{exact:true})
  await expect(heading).toBeVisible()
  expect(state.reads).toEqual([])
  await heading.click()
  const panel=page.locator('.insights')
  await expect(panel).toContainText('风险待核')
  await expect(panel).toContainText(order.dueDate)
  await panel.locator('.vendor summary').click()
  await expect(panel).toContainText('签收记录 23')
  await button(panel,'调整预计回厂').click()
  await expect(button(panel,'主管确认回厂计划')).toBeDisabled()
  await expect(panel).toContainText('请填写晚于现在')
  await panel.locator('input[type=datetime-local]').fill('2099-01-01T10:00')
  await panel.getByLabel('核对依据').fill('合成供应商确认')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  state.drop=true
  await button(panel,'主管确认回厂计划').click()
  await button(panel,'重试原操作').click()
  await expect(panel).toContainText('已保存调整')
  expect(state.posts[0]).toMatchObject({action:'returnPlan',sourceId:19,attempt:2,orderId:100,confirmed:true,expectedVersion:7})
  expect(state.posts).toHaveLength(2)
  expect(state.posts[1]).toEqual(state.posts[0])
  expect(state.reads).not.toContain('calendar')
})

test('统筹指标按批次下钻，人员不足显示原因，确认后仅发一笔排产',async({page})=>{
  const state=await setup(page,true)
  await login(page,'/operations')
  await page.locator('.metrics>summary').click()
  await page.locator('.metrics .vendor summary').click()
  await button(page,'查看工单 #100').click()
  await button(page,'设备排产').click()
  const panel=page.locator('.insights')
  await panel.getByLabel('设备或人员').selectOption('5')
  await panel.getByLabel('同班人员').selectOption('6')
  await panel.locator('.ops-form select').nth(1).selectOption('81')
  await panel.getByLabel('计划件数').fill('50')
  await panel.getByLabel('占用分钟').fill('31')
  await panel.getByLabel('排产依据与插单影响').fill('合成排产')
  await expect(button(panel,'主管确认排产')).toBeDisabled()
  await expect(panel.locator('.action-reason')).toContainText('人员产能不足')
  expect(state.posts).toHaveLength(0)
  await panel.getByLabel('占用分钟').fill('30')
  await button(panel,'主管确认排产').click()
  await expect(panel).toContainText('已保存调整')
  expect(state.posts).toHaveLength(1)
  expect(state.posts[0]).toMatchObject({action:'plan',personId:6,resourceId:5,stageId:81,attempt:2,revision:2,expectedVersion:7,confirmed:true})
})

test('今日计划只占剩余可排量，截断的预约回包沿用原提交号',async({page})=>{
  const state=await setup(page)
  state.forecast={...forecast,stages:[{...stage,planned:100,scheduledFromToday:20}]}
  await login(page,'/orders/100?tab=progress')
  await page.getByText(title,{exact:true}).click()
  const panel=page.locator('.insights')
  await panel.getByLabel('设备或人员').selectOption('5')
  await panel.locator('.ops-form select').nth(1).selectOption('81')
  await panel.getByLabel('计划件数').fill('35')
  await panel.getByLabel('占用分钟').fill('20')
  await panel.getByLabel('排产依据与插单影响').fill('只使用今日可排余量')
  await expect(panel).toContainText('最多可再排 34 件')
  await expect(button(panel,'主管确认排产')).toBeDisabled()
  await panel.getByLabel('计划件数').fill('34')
  state.truncated=true
  await button(panel,'主管确认排产').click()
  await expect(panel.getByLabel('计划件数')).toBeDisabled()
  await button(panel,'提交结果待核对，重试原操作').click()
  await expect(panel).toContainText('已保存调整')
  expect(state.posts).toHaveLength(2)
  expect(state.posts[0].action).toEqual('plan')
  expect(state.posts[1]).toEqual(state.posts[0])
})

test('同量换来源不沿用旧判责，重新复核和重试绑定当前原始记录',async({page})=>{
  const state=await setup(page)
  const reviewBasis='a7'.repeat(32)
  state.report={...report,summary:[{...report.summary[0],passed:44,firstPassRate:95.7,unknownFault:2}],
    batches:[{...report.batches[0],passed:44,rejected:2,reviewId:3,reviewBase:2,reviewedSupplier:2,
      reviewStale:true,reviewBasis,notYetDue:true,missing:['原判责依据已变或未留存，请主管重新核对']}]}
  await page.setViewportSize({width:360,height:760})
  await login(page,'/orders/100?tab=progress')
  await page.getByText(title,{exact:true}).click()
  const panel=page.locator('.insights')
  await panel.locator('.vendor summary').click()
  await expect(panel).toContainText('尚未到期')
  await button(panel,'复核责任').click()
  const form=panel.locator('.vendor form')
  await expect(form.getByLabel('加工方')).toHaveValue('')
  await form.getByLabel('加工方').fill('0')
  await form.getByLabel('运输差异').fill('1')
  await form.getByLabel('内部').fill('1')
  await form.getByLabel('核对依据').fill('核实本次收货与检验单据')
  state.truncated=true
  await button(panel,'主管确认责任分配').click()
  await button(panel,'重试原操作').click()
  await expect(panel).toContainText('已保存调整')
  expect(state.posts).toHaveLength(2)
  expect(state.posts[0]).toMatchObject({action:'reviewBatch',reviewBasis,previousId:3,reviewBase:2,transportQty:1})
  expect(state.posts[1]).toEqual(state.posts[0])
})

test('普通工单查看账号不会请求排产或供应商数据',async({page})=>{
  const state=await backend(page,{permissions:['mes:pro:workorder:list','mes:pro:workorder:query']})
  await login(page,'/orders/100?tab=progress')
  await expect(page.getByText('生产状态',{exact:true})).toBeVisible()
  await expect(page.getByText(title,{exact:true})).toHaveCount(0)
  expect(state.requests.filter(r=>r.path.startsWith('/mes/operations/'))).toHaveLength(0)
})
