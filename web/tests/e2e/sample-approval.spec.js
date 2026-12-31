import { test,expect } from '@playwright/test'
import { backend,login } from './fixtures'
import { sample } from './shipping-photos'

const item={id:9,workorderId:100,serialNo:'100001',designNo:'TEST',revision:1,sampleRound:1,sampleQuantity:5,
  confirmation:'STAGED',stageId:6,stageCode:'FORGEFLOW-N026',stageName:'上色品检',status:'PENDING',version:8,
  canDecide:true,canRelease:false,finalStage:false,photos:[{photoId:10,contentUrl:'/mes/samples/9/photos/10'}],
  targets:[{stageId:5,name:'上色'}]}
const reply=(route,data)=>route.fulfill({json:{code:200,data}})
async function setup(page,current,permission) {
  await backend(page,{permissions:[permission],nickname:permission==='mes:sales:work'?'业务员':'开单员'})
  await page.setViewportSize({width:320,height:790})
  await page.route(/\/prod-api\/mes\/samples(\?.*)?$/,r=>reply(r,[current]))
  await page.route('**/prod-api/mes/samples/9/photos/10',r=>r.fulfill({contentType:'image/png',body:sample}))
  await login(page,'/samples?search=100001')
}

test('T24 业务员核准客户样品意见后等待开单员放行，不提交退回目标',async({page})=>{
  const current={...item}
  await setup(page,current,'mes:sales:work')
  let sent
  await page.route('**/prod-api/mes/samples/9/decision',r=>{
    sent=r.request().postDataJSON()
    Object.assign(current,{canDecide:false,status:'CONFIRMED',version:9,feedback:sent.feedback})
    return reply(r,{operationId:sent.operationId,workorderId:100,version:9,phase:'SAMPLE'})
  })
  const confirm=page.getByRole('button',{name:'客户已确认'})
  await expect(confirm).toBeDisabled()
  await page.getByLabel('客户反馈').fill('客户确认颜色与样品一致')
  await confirm.click()
  await expect(page.getByText('客户确认颜色与样品一致')).toBeVisible()
  expect(sent).toEqual({operationId:expect.any(String),approved:true,expectedVersion:8,feedback:'客户确认颜色与样品一致'})
  await expect(page.getByRole('button',{name:'继续后续样品'})).toHaveCount(0)
})

test('T24 业务员登记改样意见和退回工序，原操作可重试，不能放行大货',async({page})=>{
  const current={...item}
  await setup(page,current,'mes:sales:work')
  const sent=[]
  await page.route('**/prod-api/mes/samples/9/decision',r=>{
    sent.push(r.request().postDataJSON())
    if(sent.length===1)return r.abort('connectionreset')
    Object.assign(current,{canDecide:false,status:'REJECTED',version:9,feedback:sent[0].feedback})
    return reply(r,{operationId:sent[0].operationId,workorderId:100,version:9,phase:'SAMPLE'})
  })
  await page.getByRole('button',{name:'样品原图 1'}).click()
  await expect(page.getByRole('img',{name:'样品原图'})).toBeVisible()
  await page.getByLabel('客户反馈').fill('客户要求改色')
  const reject=page.getByRole('button',{name:'退回改样'})
  await expect(reject).toBeDisabled()
  await page.getByLabel('退回工序',{exact:true}).selectOption('5')
  await expect(page.getByText('放行大货',{exact:true})).toHaveCount(0)
  await page.screenshot({path:test.info().outputPath('sample-feedback.png'),fullPage:true})
  await reject.click()
  await page.getByRole('button',{name:'重试原操作'}).click()
  await expect(page.getByText('客户要求改色')).toBeVisible()
  expect(sent[1]).toEqual(sent[0])
  expect(sent[0]).toMatchObject({approved:false,expectedVersion:8,targetStageId:5,feedback:'客户要求改色'})
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})

for(const finalStage of [false,true])test('T25 仅开单员按当前确认节点放行 '+(finalStage?'大货':'后续样品'),async({page})=>{
  const current={...item,finalStage,canDecide:false,canRelease:true,status:'CONFIRMED',sampleRound:2,feedback:'客户同意'}
  await setup(page,current,'mes:pro:workorder:add')
  let sent
  await page.route('**/prod-api/mes/samples/9/release',r=>{
    sent=r.request().postDataJSON()
    Object.assign(current,{canRelease:false,status:'RELEASED',version:9})
    return reply(r,{operationId:sent.operationId,workorderId:100,version:9,phase:finalStage?'BULK':'SAMPLE'})
  })
  await expect(page.getByLabel('客户反馈')).toHaveCount(0)
  await expect(page.getByRole('button',{name:finalStage?'继续后续样品':'放行大货'})).toHaveCount(0)
  await page.getByRole('button',{name:finalStage?'放行大货':'继续后续样品'}).click()
  await expect(page.getByText('已放行',{exact:true})).toBeVisible()
  expect(sent).toEqual({operationId:expect.any(String),expectedVersion:8})
})
