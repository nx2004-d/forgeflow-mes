import { expect, test } from '@playwright/test'
import { PNG } from 'pngjs'
import { backend, login } from './fixtures'
import { sample } from './shipping-photos'

test('T19 待核单尚无当前部门时引导开单员复核生产单',async({page})=>{
  const state=await backend(page)
  Object.assign(state.order,{templateVersion:'explicit-v1',flowStatus:'PENDING_REVIEW',currentStage:null,currentStageId:null,stages:[]})
  await login(page,'/orders/100?tab=progress')
  await expect(page.getByRole('link',{name:'前往生产单核对资料'})).toBeVisible()
  await expect(page.getByText('PENDING_REVIEW',{exact:true})).toHaveCount(0)
  expect(state.actionBodies).toEqual([])
})

for(const approve of [true,false])test('T03 T19 有旧版在制品须逐批隔离才可批准，允许直接驳回 '+(approve?'批准':'驳回'),async({page})=>{
  const order=original()
  Object.assign(order.execution,{canEdit:false,canApprove:true,state:'CHANGE_PENDING',
    affectedLots:[{lotId:88,quantity:17,state:'PASS',name:'冲压品检'},{lotId:90,quantity:21,state:'WORKING',name:'上色'}],
    pendingChange:{changeId:53,reason:'核对工艺',draft:{productionSheet:order.productionSheet,execution:work}}})
  await detail(page,order)
  let sent
  await page.route(path+'100/execution/'+(approve?'approve':'reject'),r=>{
    sent=r.request().postDataJSON()
    Object.assign(order.execution,{state:'ACTIVE',pendingChange:null,version:3})
    return reply(r,order.execution)
  })
  const area=page.locator('.execution-order')
  await area.getByLabel('在制品处置意见').fill('核实物料')
  await expect(area).toContainText('B88')
  await expect(area).toContainText('21 件')
  await expect(area).toContainText('先驳回')
  const accept=area.getByRole('button',{name:'批准变更'})
  const reject=area.getByRole('button',{name:'驳回变更'})
  await expect(accept).toBeDisabled()
  await expect(reject).toBeEnabled()
  if(approve)await area.getByLabel('已逐批核对并隔离下列旧版在制品，重新投产').check()
  await (approve?accept:reject).click()
  await expect.poll(()=>sent?.changeId).toBe(53)
  if(approve)expect(sent.isolateLots).toBe(true)
  else expect(sent).not.toHaveProperty('isolateLots')
})

test('T19 新版单进度只读，过时的通用权限不能绕过刻模专台',async({page})=>{
  const state = await backend(page,{permissions:['mes:pro:workorder:list','mes:pro:workorder:query','mes:order:artwork:upload','mes:mould:intake']})
  state.order.templateVersion='explicit-v1'
  Object.assign(state.order.stages[0], {workshopCodeSnapshot:'FORGEFLOW-N002',workshopNameSnapshot:'刻模'})
  await login(page,'/orders/100?tab=progress')
  await expect(page.getByText(/新版订单请在专用工作台/)).toBeVisible()
  await expect(page.getByRole('link',{name:'前往刻模报工'})).toBeVisible()
  await expect(page.getByRole('button',{name:'接收并开始'})).toHaveCount(0)
  await expect(page.getByText('上传工序照片',{exact:true})).toHaveCount(0)
  expect(state.actionBodies).toEqual([])
})

const reply = (route, data) => route.fulfill({json:{code:200,data}})
const path = '**/prod-api/mes/orders/'
const options = {sales:[{userId:12,name:'测试业务员'}],mould:[{userId:23,name:'测试刻模员'}]}
const preview = {phase:'SAMPLE',issues:['请补充黑白稿'],route:[
  {code:'N001',name:'黑白稿核对'},{code:'N002',name:'刻模'},{code:'N005',name:'冲压品检'},
  {code:'N008',name:'电镀'},{code:'N009',name:'电镀品检'},{code:'N011',name:'上色'},{code:'N026',name:'上色品检'}]}
const work = {salesUserId:12,craft:'烤漆',material:'铜',blank:true,plating:true,coloring:true,print:false,
  sample:true,confirmation:'STAGED',sampleQuantity:5,mouldUserId:23,mouldCount:2}
async function setup(page) {
  const state = await backend(page)
  await page.route(path+'execution/options', r => reply(r,options))
  await page.route(path+'execution/preview', r => reply(r,preview))
  await page.setViewportSize({width:375,height:820})
  return state
}

test('T01 手机优先显示开单必填项，原单识别与次要信息按需展开',async({page},testInfo)=>{
  await setup(page)
  await page.setViewportSize({width:390,height:844})
  await login(page,'/orders/new')
  const footer=page.locator('.create-actions')
  await expect(footer).toContainText('生产流水号、产品、业务员')
  await expect(page.getByText(/流水号与固定二维码将在创建成功后自动生成/)).toHaveCount(0)
  await expect(page.getByLabel('产品',{exact:true})).toBeInViewport()
  await expect(page.getByLabel('上传下单资料并识别')).not.toBeVisible()
  await expect(page.getByLabel('说明',{exact:true})).not.toBeVisible()
  await expect(page.getByLabel('主工艺',{exact:true})).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollHeight)).toBeLessThan(2600)
  await page.screenshot({path:testInfo.outputPath('mobile-entry.png'),fullPage:true})
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await page.getByLabel('说明',{exact:true}).fill('请按样本')
  await page.getByRole('button',{name:/收起生产单补充项/}).click()
  await page.getByRole('button',{name:/展开生产单补充项/}).click()
  await expect(page.getByLabel('说明',{exact:true})).toHaveValue('请按样本')
  await page.getByRole('button',{name:/展开下单资料识别/}).click()
  await expect(page.getByRole('checkbox',{name:/我确认已获授权外发本图/})).not.toBeChecked()
  await page.getByLabel('生产流水号',{exact:true}).fill('000126')
  await page.getByLabel('产品',{exact:true}).fill('测试产品')
  await expect(footer).toContainText('还需填写或选择业务员')
})

test('T01 空单、空白产品和清空产品都不请求路线预览，补齐后可重新预览',async({page})=>{
  await setup(page)
  const sent=[]
  await page.route(path+'execution/preview', route=>{
    sent.push(route.request().postDataJSON().productionSheet.productName)
    return reply(route,preview)
  })
  await login(page,'/orders/new')
  const product=page.getByLabel('产品',{exact:true})
  const area=page.locator('.execution-preview')
  await expect(product).toBeVisible()
  await page.clock.install()
  await page.clock.fastForward(500)
  await page.getByLabel('生产流水号',{exact:true}).fill('100011')
  await page.getByLabel('业务员',{exact:true}).selectOption('12')
  await product.fill('  ')
  await page.clock.fastForward(500)
  expect(sent).toEqual([])
  await product.fill('合成徽章')
  await page.clock.fastForward(500)
  await expect(area).toContainText('上色品检')
  await product.clear()
  await page.clock.fastForward(500)
  await expect(area).not.toContainText('上色品检')
  await expect(area.getByRole('alert')).toHaveCount(0)
  expect(sent).toEqual(['合成徽章'])
  await product.fill('新徽章')
  await page.clock.fastForward(500)
  await expect(area).toContainText('上色品检')
  expect(sent).toEqual(['合成徽章','新徽章'])
})

for (const sets of [1,3]) test(`T01 手机恢复旧开单草稿时带出 ${sets} 套模具`, async ({page}) => {
  await setup(page)
  await page.addInitScript(sets => {
    const execution = {blank:true,craft:'烤漆',material:'铜'}
    if (sets > 1) execution.mouldCount = sets
    sessionStorage.setItem('forgeflow-order-draft:7',JSON.stringify({execution}))
  }, sets)
  let previewBody
  await page.route(path+'execution/preview', route => {
    previewBody = route.request().postDataJSON()
    return reply(route,preview)
  })
  await login(page,'/orders/new')
  await expect(page.locator('.execution-preview')).toContainText('填写产品后自动预览')
  await page.getByLabel('产品',{exact:true}).fill('恢复草稿产品')
  await expect.poll(() => previewBody?.execution).toMatchObject({blank:true,mouldCount:sets,material:'铜'})
  if (sets === 1) await expect(page.getByRole('button',{name:'改为多套'})).toBeVisible()
  else await expect(page.getByLabel('模具套数')).toHaveValue('3')
})

test('T01 T04 T20 手工开单复核各段，待核可保存，预览与开单请求一致', async ({page}) => {
  const state = await setup(page)
  const sent = []
  await page.route(path+'execution/preview', r => {
    sent.push(r.request().postDataJSON())
    return reply(r,preview)
  })
  await login(page,'/orders/new')
  const submit = page.getByRole('button',{name:'确认创建',exact:true})
  await page.getByLabel('产品',{exact:true}).fill('合成徽章')
  await submit.click()
  await expect(page.getByRole('alert').filter({hasText:'流水号'}).first()).toBeVisible()
  await page.getByLabel('生产流水号',{exact:true}).fill('100001')
  await page.getByLabel('业务员',{exact:true}).selectOption('12')
  await page.getByLabel('数量',{exact:true}).fill('1000')
  await page.getByLabel('主工艺',{exact:true}).selectOption('烤漆')
  await page.getByLabel('制胚材料',{exact:true}).selectOption('铜')
  for (const [label,choice] of [['制胚','需要'],['电镀','需要'],['上色','需要'],['印刷','不需要'],['打样','需要']]) {
    await page.getByRole('group',{name:label,exact:true}).getByRole('button',{name:choice,exact:true}).click()
  }
  await page.getByLabel('刻模人员').selectOption('23')
  await expect.poll(()=>sent.at(-1)?.execution?.mouldCount).toBe(1)
  await expect(page.getByLabel('模具套数')).toHaveCount(0)
  await page.getByRole('button',{name:'改为多套'}).click()
  await page.getByLabel('模具套数').fill('2')
  await page.getByLabel('打样件数').fill('5')
  await page.getByLabel('客户确认方式').selectOption('STAGED')
  await expect(page.locator('.execution-preview')).toContainText('请补充黑白稿')
  await expect(page.locator('.execution-preview')).toContainText('上色品检')
  await expect.poll(()=>sent.at(-1)?.execution).toMatchObject(work)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({path:test.info().outputPath('execution-new.png'),fullPage:true})
  await submit.evaluate(el => {el.click();el.click()})
  await expect(page).toHaveURL(/orders\/100\?tab=sheet/)
  expect(state.createBodies).toHaveLength(1)
  const body = state.createBodies[0]
  expect(body).toMatchObject({source:'WEB',serialNo:'100001',execution:work,createOperationId:expect.any(String)})
  expect(body.routeSpec).toBeUndefined()
  expect(body.execution).toEqual(sent.at(-1).execution)
})

const art = {artworkId:5,originalName:'mock.png'}
const original = () => ({workorderId:100,serialNo:'100001',productionSheet:{designNo:'A-1',productName:'测试',quantity:100},
  orderInfo:{},permissions:['mes:pro:workorder:edit','mes:order:artwork:read'],artworks:[art],dataVersion:4,
  execution:{...work,version:2,revision:1,state:'WAIT_ARTWORK',phase:'SAMPLE',issues:['请核对黑白稿'],
    canEdit:true,canApprove:false,artworkId:null,history:[],route:preview.route}})
async function detail(page,order) {
  await setup(page)
  await page.route(path+'100',r => reply(r,order))
  await page.route(path+'100/artworks/5/content**',r=>r.fulfill({contentType:'image/png',body:sample}))
  await login(page,'/orders/100?tab=sheet')
}
test('I01 切换资料页签及上传新图后保留原稿，提交变更后按新图号核定',async({page})=>{
  const order=original(), sent=[]
  const submitted=Promise.withResolvers(), acknowledgement=Promise.withResolvers()
  order.permissions.push('mes:order:artwork:upload')
  await detail(page,order)
  await page.route(path+'100/artworks/6/content**',r=>r.fulfill({contentType:'image/png',body:sample}))
  await page.route(path+'100/artworks',r=>{
    const added={artworkId:6,originalName:'second.png'}
    order.artworks.push(added)
    return reply(r,added)
  })
  await page.route(path+'100/execution/*',async r=>{
    const body=r.request().postDataJSON()
    sent.push(body)
    if (body.draft) {
      submitted.resolve()
      await acknowledgement.promise
      order.productionSheet=body.draft.productionSheet
    }
    else Object.assign(order.execution,{state:'ACTIVE',artworkId:body.artworkId})
    order.execution.version++
    return reply(r,order.execution)
  })
  const area=page.locator('.execution-order')
  const button=name=>area.getByRole('button',{name,exact:true})
  const inspect=async()=>{
    await button('查看本单原图').click()
    await expect(area.getByRole('img',{name:'本单黑白稿'})).toBeVisible()
    await area.getByLabel('已核对流水号、图号和黑白稿').check()
  }
  await button('完善生产资料').click()
  await area.getByLabel('图号',{exact:true}).fill('B-2')
  await button('收起变更').click()
  await page.getByRole('tab',{name:'订单资料'}).click()
  await expect(area).toHaveCount(0)
  await page.getByRole('tab',{name:'生产单'}).click()
  await inspect()
  await expect(button('核定本版图稿')).toBeDisabled()
  await page.getByLabel('插入图稿').setInputFiles({name:'second.png',mimeType:'image/png',buffer:sample})
  await expect(area.locator('select[aria-label="候选图稿"] option')).toHaveCount(3)
  await area.getByLabel('候选图稿').selectOption('6')
  await inspect()
  await expect(button('核定本版图稿')).toBeDisabled()
  await expect(button('放弃本次生产资料修改')).toBeVisible()
  await button('完善生产资料').click()
  await expect(area.getByLabel('图号',{exact:true})).toHaveValue('B-2')
  await area.getByLabel('变更说明').fill('核对变更后的图号')
  await button('提交变更').click()
  await submitted.promise
  await page.getByRole('tab',{name:'订单资料'}).click()
  await expect(area).toHaveCount(0)
  const reloaded=page.waitForResponse(r=>r.url().endsWith('/mes/orders/100'))
  acknowledgement.resolve()
  await reloaded
  await page.getByRole('tab',{name:'生产单'}).click()
  await expect(area.locator('.binding')).toContainText('图号 B-2')
  await expect(button('放弃本次生产资料修改')).toHaveCount(0)
  await area.getByLabel('候选图稿').selectOption('6')
  await inspect()
  await button('核定本版图稿').click()
  await expect(area).toContainText('已核定')
  expect(sent).toHaveLength(2)
  expect(sent[0]).toMatchObject({expectedVersion:2,draft:{productionSheet:{designNo:'B-2'}}})
  expect(sent[1]).toMatchObject({expectedVersion:3,serialNo:order.serialNo,designNo:'B-2',artworkId:6})
})
test('T02 T03 核对原图后才绑定，关键数量修改只走版本申请，旧数据不得直接覆盖',async({page})=>{
  const order = original()
  await detail(page,order)
  const sent=[]
  await page.route(path+'100/execution/*',r=>{
    const body=r.request().postDataJSON()
    sent.push(body)
    if(sent.length===1)Object.assign(order.execution,{state:'ACTIVE',version:3,artworkId:5,issues:[]})
    else Object.assign(order.execution,{state:'CHANGE_PENDING',version:4,pendingChange:{changeId:7,reason:body.reason,draft:body.draft}})
    return reply(r,order.execution)
  })
  const area=page.locator('.execution-order')
  const bind=area.getByRole('button',{name:'核定本版图稿'})
  await expect(bind).toBeDisabled()
  await area.getByRole('button',{name:'查看本单原图'}).click()
  await expect(area.getByRole('img',{name:'本单黑白稿'})).toBeVisible()
  await area.getByLabel('已核对流水号、图号和黑白稿').check()
  await bind.click()
  await expect(area).toContainText('已核定')
  expect(sent[0]).toMatchObject({expectedVersion:2,serialNo:'100001',designNo:'A-1',artworkId:5,operationId:expect.any(String)})
  await area.getByRole('button',{name:'申请变更'}).click()
  await area.getByLabel('数量',{exact:true}).fill('120')
  await area.getByLabel('变更说明').fill('核对订购数量')
  await area.getByRole('button',{name:'提交变更'}).click()
  await expect(area).toContainText('待审批')
  expect(sent[1]).toMatchObject({expectedVersion:3,draft:{productionSheet:{designNo:'A-1',quantity:'120'},artworkId:5,execution:work}})
  expect(sent[1].draft.execution.canEdit).toBeUndefined()
  await expect(area.getByRole('button',{name:'批准变更'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'保存生产单'})).toHaveCount(0)
})

test('T03 T19 审批必须核对在制品处置，带变更号与最新版本',async({page})=>{
  const order=original()
  Object.assign(order.execution,{canEdit:false,canApprove:true,state:'CHANGE_PENDING',pendingChange:{
    changeId:52,reason:'取消印刷',draft:{productionSheet:{...order.productionSheet,quantity:80},execution:work}}})
  await detail(page,order)
  let sent
  await page.route(path+'100/execution/approve',r=>{
    sent=r.request().postDataJSON()
    Object.assign(order.execution,{state:'ACTIVE',pendingChange:null,version:3,revision:2})
    return reply(r,order.execution)
  })
  const area=page.locator('.execution-order')
  await expect(area).toContainText('取消印刷')
  await expect(area).toContainText('80')
  const approve=area.getByRole('button',{name:'批准变更'})
  await expect(approve).toBeDisabled()
  await area.getByLabel('在制品处置意见').fill('在制品留厂备用')
  await approve.click()
  await expect(area).toContainText('第 2 版')
  expect(sent).toMatchObject({operationId:expect.any(String),expectedVersion:2,changeId:52,reason:'在制品留厂备用'})
  expect(sent).not.toHaveProperty('isolateLots')
})

test('T32 T38 仅明示授权时为历史订单指定业务员',async({page})=>{
  const order=original()
  delete order.execution
  Object.assign(order,{canAssign:true,version:11})
  await detail(page,order)
  let sent
  await page.route(path+'100/execution/assign',r=>{
    sent=r.request().postDataJSON()
    Object.assign(order,{salesUserId:12,canAssign:false,version:12})
    return reply(r,{version:12})
  })
  const area=page.locator('.execution-order')
  await area.getByLabel('业务员',{exact:true}).selectOption('12')
  await area.getByLabel('分配说明').fill('补齐历史业务归属')
  await area.getByRole('button',{name:'指定业务员'}).click()
  await expect.poll(()=>sent).toMatchObject({expectedVersion:11,salesUserId:12,reason:'补齐历史业务归属'})
})

test('T37 窄屏切换横竖屏后更正相近候选，重传不自动绑定',async({page},info)=>{
  const state=await setup(page)
  const selected=[],uploads=[]
  function proof(marker){
    const image=new PNG({width:172,height:104})
    for(let y=0;y<image.height;y++)for(let x=0;x<image.width;x++){
      const distance=Math.hypot(x-86,y-52)
      const ink=distance<45 && (distance>41 || distance<35)
      const stripe=Math.abs(x-86)+Math.abs(y-52)<22 || Math.hypot(x-marker,y-52)<4
      image.data.writeUInt32BE(stripe?0xe4b450ff:ink?0x164b43ff:0xf3f7f4ff,(y*image.width+x)*4)
    }
    return PNG.sync.write(image)
  }
  const reference=proof(114)
  const candidates=[92,93].map((id,i)=>({workorderId:id,serialNo:'4900'+id,designNo:'近似图稿-'+id,
    artworkId:id+10,artworkUrl:'/mes/orders/'+id+'/artworks/'+(id+10)+'/content',similarity:99-i}))
  await page.route(path+'execution/candidates',r=>{
    const content=r.request().postDataBuffer()
    expect(content.includes(reference)).toBe(true)
    uploads.push(content.toString().match(/[a-f0-9-]{36}/i)?.[0])
    if(uploads.length===1)return r.abort('connectionreset')
    return reply(r,{searchId:'9812f5b4-696e-4a86-9242-42af6891ff76',candidates,advice:'请先核对两张候选原图'})
  })
  for(const item of candidates){
    const picture=item.workorderId===93?reference:proof(58)
    await page.route('**/prod-api'+item.artworkUrl,r=>r.fulfill({contentType:'image/png',body:picture}))
    await page.route(path+item.workorderId+'/reorder-draft',r=>{
      selected.push(item.workorderId)
      return reply(r,{source:item,sheet:{designNo:item.designNo,productName:'合成续订'}})
    })
  }
  await page.setViewportSize({width:320,height:640})
  await login(page,'/orders/new')
  await page.getByText('用客户照片查找旧单').click()
  const file=page.getByLabel('选择客户照片')
  const photo={name:'fixture.png',mimeType:'image/png',buffer:reference}
  await file.setInputFiles(photo)
  const search=page.getByRole('button',{name:'查找历史图稿'})
  await search.click()
  await expect(page.locator('.photo-lookup [role="alert"]')).toBeVisible()
  await search.click()
  const cards=page.locator('.photo-lookup article')
  await expect(cards).toHaveCount(2)
  expect(uploads[0]).toBeTruthy()
  expect(uploads[1]).toBe(uploads[0])
  const inspect=i=>cards.nth(i).getByRole('button',{name:'查看候选原图'})
  const confirm=i=>cards.nth(i).getByRole('button',{name:'核对相符，作为续单'})
  await expect(confirm(0)).toBeDisabled()
  await expect(cards.first()).toContainText('请查看原图')
  await inspect(0).click()
  await expect(confirm(0)).toBeEnabled()
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await cards.first().scrollIntoViewIfNeeded()
  await page.screenshot({path:info.outputPath('candidate-portrait.png')})
  await file.setInputFiles(photo)
  await expect(cards).toHaveCount(0)
  await search.click()
  await expect(confirm(0)).toBeDisabled()
  await inspect(0).click()
  await expect(confirm(0)).toBeEnabled()
  await page.setViewportSize({width:640,height:320})
  await inspect(1).click()
  await expect(confirm(0)).toBeDisabled()
  await expect(confirm(1)).toBeEnabled()
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await confirm(1).evaluate(button=>button.scrollIntoView({block:'center'}))
  await expect(confirm(1)).toBeInViewport()
  await expect.poll(()=>confirm(1).evaluate(button=>{
    const rect=button.getBoundingClientRect()
    return document.elementFromPoint(rect.x+rect.width/2,rect.y+rect.height/2)===button
  })).toBe(true)
  await page.screenshot({path:info.outputPath('candidate-landscape.png')})
  expect(selected).toEqual([])
  await confirm(1).click()
  await expect(page.locator('.reorder-card')).toContainText('490093')
  expect(selected).toEqual([93])
  expect(state.createBodies).toHaveLength(0)
})

for(const match of [true,false]) test('T05 客户照片查找历史图稿须人工核对 '+(match?'续单':'重绘'),async({page})=>{
  const state = await setup(page)
  const searchId='9812f5b4-696e-4a86-9242-42af6891ff76'
  const artworkUrl='/mes/orders/92/artworks/5/content'
  await page.route(path+'execution/candidates',r=>{
    expect(r.request().postDataBuffer().includes(sample)).toBe(true)
    return reply(r,{searchId,candidates:match?[{workorderId:92,serialNo:'490092',designNo:'C-4',similarity:90,artworkId:5,artworkUrl}]:[],
      advice:match?'请核对候选原图':'未找到匹配图稿'})
  })
  await page.route('**/prod-api'+artworkUrl,r=>r.fulfill({contentType:'image/png',body:sample}))
  await page.route(path+'92/reorder-draft',r=>reply(r,{source:{workorderId:92,serialNo:'490092'},sheet:{designNo:'C-4',productName:'合成续订'}}))
  await login(page,'/orders/new')
  await page.getByText('用客户照片查找旧单').click()
  await page.getByLabel('选择客户照片').setInputFiles({name:'sample.png',mimeType:'image/png',buffer:sample})
  await page.getByRole('button',{name:'查找历史图稿'}).click()
  expect(state.createBodies).toHaveLength(0)
  if(match) {
    const choose=page.getByRole('button',{name:'核对相符，作为续单'})
    await expect(choose).toBeDisabled()
    await page.getByRole('button',{name:'查看候选原图'}).click()
    await choose.click()
    await expect(page.locator('.reorder-card')).toContainText('490092')
    await expect(page.getByLabel('生产流水号')).toHaveValue('')
  } else {
    await expect(page.getByText('未找到匹配图稿')).toBeVisible()
    await page.getByRole('button',{name:'未匹配，转重绘'}).click()
    await page.getByLabel('产品',{exact:true}).fill('需重绘')
  }
  await page.getByLabel('生产流水号').fill('100001')
  await page.getByLabel('业务员',{exact:true}).selectOption('12')
  await page.getByRole('button',{name:'确认创建',exact:true}).click()
  await expect.poll(()=>state.createBodies.length).toBe(1)
  expect(state.createBodies[0].execution.searchId).toBe(searchId)
  expect(state.createBodies[0].reorderSourceId).toBe(match?92:undefined)
})
