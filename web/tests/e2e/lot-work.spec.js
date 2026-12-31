import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'
import { sample } from './shipping-photos'

const stage = {stageId:15,attemptNo:2,code:'FORGEFLOW-N005',name:'冲压品检'}
const lot = { ...stage,lotId:25,batchNo:'A-25',quantity:1000,state:'WAIT_CHECK',actions:['CHECK'],canRead:true }
const base = '/prod-api/mes/routes'
const endpoint = base+'/orders/100/lots'
const answer = (r,data)=>r.fulfill({json:{code:200,data}})
const btn = (p,name)=>p.getByRole('button',{name,exact:true})
async function setup(page,fields={},permissions=['mes:route:inspect'],roles=['fixture']){
  await backend(page,{permissions,roles})
  await page.setViewportSize({width:360,height:780})
  const order={...stage,workorderId:100,serialNo:'100001',designNo:'ART-4',quantity:1000,required:1000,material:'铁',
    version:7,revision:3,phase:'BULK',steps:[stage,{stageId:17,attemptNo:1,code:'FORGEFLOW-N009',name:'电镀品检'}],
    lots:[{...lot}],issues:[],actions:[],totals:{planned:1100,produced:1000,open:1000},...fields}
  const state={order,reads:[],posts:[],photos:[],receipts:[],attempts:0}
  await page.route(/\/prod-api\/mes\/routes\/lots(\?.*)?$/,r=>{
    state.reads.push(r.request().url())
    return answer(r,[order])
  })
  await page.route('**'+endpoint,async r=>{
    if(r.request().method()==='GET')return answer(r,order)
    const body=r.request().postDataJSON()
    state.posts.push(body)
    if(state.delayMs)await new Promise(resolve=>setTimeout(resolve,state.delayMs))
    if(state.conflict)return r.fulfill({json:{code:409,msg:'版本已改变，请刷新'}})
    state.receipt={operationId:body.operationId,workorderId:100,serialNo:'100001',time:'2026-12-23T15:30:06',stageId:body.stageId,lotId:45,
      quantity:body.quantity,receivedSets:body.receivedSets,version:8,action:body.action,...state.receiptFields}
    order.version=8
    order.actions=[]
    order.lots=[]
    order.issues=[]
    order.reason='本次办理已完成'
    if(state.interrupt)return r.abort('connectionreset')
    return answer(r,state.receipt)
  })
  await page.route('**'+endpoint+'/receipts/*',r=>{
    state.receipts.push(r.request().url())
    return state.noReceipt?r.fulfill({json:{code:404,msg:'未找到回执'}}):answer(r,state.receipt)
  })
  await page.route('**'+endpoint+'/photos',r=>{
    state.photos.push(r.request().postDataBuffer())
    if(state.dropPhoto && state.photos.length===1)return r.abort('connectionreset')
    return answer(r,{photoId:91,contentUrl:'/mes/routes/orders/100/lots/photos/91'})
  })
  await page.route('**'+endpoint+'/photos/91',r=>r.fulfill({contentType:'image/png',body:sample}))
  return state
}

for (const [code,name,action] of [['FORGEFLOW-N009','电镀回厂','RECEIVE'],['FORGEFLOW-N017','印刷回厂','RECEIVE'],['FORGEFLOW-N011','上色','REPORT']]) {
  test(name+'按当前批次恢复手填数量，回车及返回不产生记录',async({page})=>{
    const receiving=action==='RECEIVE'
    const record={...lot,code,name,quantity:37,actions:[action],state:receiving?'HANDOVER':'WORKING'}
    const state=await setup(page,{lots:[record]})
    await login(page,'/lots?id=100')
    const start=btn(page,receiving?'实收清点':'登记产出')
    await start.click()
    const input=page.getByLabel(receiving?'本次实收数':'本次产出数')
    await expect(input).toHaveValue('37')
    await input.fill('19')
    await input.press('Enter')
    await page.reload()
    await start.click()
    await expect(input).toHaveValue('19')
    const submit=btn(page,receiving?'确认实收清点':'确认登记产出')
    await submit.click()
    const review=page.locator('.smart-review[open]')
    await expect(review).toContainText('少 18 件')
    await expect(review).toContainText('A-25')
    await btn(review,'返回修改').click()
    expect(state.posts).toHaveLength(0)
    expect(state.photos).toHaveLength(0)
    await submit.click()
    await btn(review,'确认提交本批 19 件').click()
    await expect.poll(()=>state.posts.length).toBe(1)
    expect(state.posts[0]).toMatchObject({quantity:19,revision:3,lotId:25,expectedVersion:7})
  })
}

for(const [query,expected] of [
  ['orderNo=WO-FIXTURE-100','orderNo=WO-FIXTURE-100'],['orderNo=000123','orderNo=000123'],['serialNo=100001','search=100001']
]){
  test('T09 冷启动扫码仅定位授权批次，不自动签收 '+query,async({page})=>{
    const state=await setup(page,{orderNo:new URLSearchParams(query).get('orderNo'),lots:[{...lot,state:'HANDOVER',actions:['RECEIVE']}]},['mes:stamping:work'],['stamping_operator'])
    await login(page,'/scan/upload?'+query)
    await expect(btn(page,'实收清点')).toBeVisible()
    await expect(page).toHaveURL(/\/lots\?id=100$/)
    expect(state.reads.map(url=>new URL(url).search)).toEqual(['?'+expected])
    expect(state.posts).toEqual([])
    expect(state.photos).toEqual([])
  })
}
test('T09 手动选择原兼容编号时纯数字也按工单号定位',async({page})=>{
  const state=await setup(page,{orderNo:'000123'})
  await login(page,'/scan/upload')
  await page.locator('.scan-form .el-select__wrapper').click()
  await page.getByRole('option',{name:'原兼容编号'}).click()
  await page.getByRole('textbox',{name:'订单编号'}).fill('000123')
  await btn(page,'查询订单').click()
  await expect(page).toHaveURL(/\/lots\?id=100$/)
  expect(state.reads.map(url=>new URL(url).search)).toEqual(['?orderNo=000123'])
  expect(state.posts).toEqual([])
})
test('T09 旧码无匹配仍走原授权订单定位，不猜批次',async({page})=>{
  const state=await setup(page,{},['mes:route:inspect','mes:pro:workorder:list','mes:pro:workorder:query'])
  await page.route(/\/prod-api\/mes\/routes\/lots(\?.*)?$/,r=>answer(r,[]))
  await page.route('**/prod-api/badge/flow/resolve?*',r=>answer(r,{order:{workorderId:100}}))
  await login(page,'/scan/upload?orderNo=WO-FIXTURE-100')
  await expect(page).toHaveURL(/\/orders\/100/)
  expect(state.posts).toEqual([])
})

for(const [code,name,fields,labels] of [
  ['011','上色',{colorOwner:'上色甲',colorNote:'潘通 185C'},{'上色人员':'上色甲','上色颜色与色号':'潘通 185C'}],
  ['009','电镀品检',{platingFactory:'电镀甲厂',platingColor:'古铜金'},{'指定电镀厂':'电镀甲厂','电镀颜色':'古铜金'}],
  ['017','印刷品检',{printOperator:'示例印刷员',printMethod:'移印',printColorNote:'深蓝 301C'},
    {'实际印刷人':'示例印刷员','印刷工艺':'移印','印刷颜色与色号':'深蓝 301C'}],
  ['020','包装品检',{accessoryRequirements:'双针配蝴蝶扣',packagingRequirements:'单个入袋'},
    {'配件要求':'双针配蝴蝶扣','包装要求':'单个入袋'}],
]){
  test('T21 T23 T26 T28 手机核对生产要求与缺照提示 '+name,async({page},info)=>{
    const printing=code==='017'
    const stage={...lot,code:'FORGEFLOW-N'+code,name,actorName:printing?'登记员甲':null,
      actions:code==='011'?['REPORT']:['CHECK'],state:code==='011'?'WORKING':'WAIT_CHECK'}
    const state=await setup(page,{lots:[stage],instructions:{...fields,craft:'烤漆',notes:'边缘请勿划伤',confirmation:'STAGED',secret:'无关隐私'}})
    await login(page,'/lots?id=100')
    const region=page.getByRole('region',{name:'生产批次'})
    const notes=region.getByLabel('本单生产要求')
    await expect(notes).toContainText('边缘请勿划伤')
    await expect(notes).toContainText('分阶段确认')
    await expect(notes).not.toContainText('无关隐私')
    for(const [label,text] of Object.entries(labels)) {
      await expect(notes).toContainText(label)
      await expect(notes).toContainText(text)
    }
    if(printing){
      await expect(region).toContainText('本厂登记人')
      await expect(region).toContainText('登记员甲')
      await expect(region).toContainText('本批专检照片')
      await expect(region).not.toContainText('上色颜色与色号')
    }
    if(code==='020')await expect(region).toContainText('最终成品照片')
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
    if(printing)await page.screenshot({path:info.outputPath('lot-print-instructions.png')})
    await btn(page,code==='011'?'登记产出':'提交专检').click()
    const dialog=page.getByRole('dialog')
    await dialog.getByText('核对生产要求').click()
    await expect(dialog.getByText('边缘请勿划伤')).toBeVisible()
    if(printing){
      await btn(dialog,'整批 1000 件合格').click()
      await expect(dialog.getByText('请先上传本批专检照片。')).toBeVisible()
      await expect(btn(dialog,'确认提交专检')).toBeDisabled()
    }
    expect(state.posts).toEqual([])
  })
}

test('T09 刷新时不再有权查看，立即收起原批次和操作',async({page})=>{
  const state=await setup(page,{lots:[{...lot,photoId:91}]})
  await login(page,'/lots?id=100')
  await expect(btn(page,'本批专检原图')).toBeVisible()
  await page.route('**'+endpoint,r=>r.fulfill({json:{code:403,msg:'已无权核对本单'}}))
  const region=page.getByRole('region',{name:'生产批次'})
  await btn(region,'刷新').click()
  await expect(region.getByRole('alert')).toContainText('已无权核对本单')
  await expect(btn(page,'本批专检原图')).toHaveCount(0)
  await expect(btn(page,'提交专检')).toHaveCount(0)
  await expect(region).not.toContainText('ART-4')
  expect(state.posts).toEqual([])
})

test('T07 T09 T34 流水号只定位，首次领取填备损计划，断网按原号查回执',async({page})=>{
  const state=await setup(page,{lots:[],actions:['CLAIM']},['mes:stamping:produce:iron'])
  await login(page,'/lots?search=100001')
  await expect(btn(page,'核对批次')).toBeVisible()
  expect(state.reads.at(-1)).toContain('search=100001')
  expect(state.posts).toHaveLength(0)
  await btn(page,'核对批次').click()
  await btn(page,'领取生产').click()
  const send=btn(page,'确认领取生产')
  await expect(page.getByLabel('实收模具套数')).toHaveValue('1')
  await expect(send).toBeDisabled()
  await btn(page,'按本阶段需求填入 1000 件').click()
  await expect(page.getByLabel('计划制件数',{exact:true})).toHaveValue('1000')
  await page.getByLabel('计划制件数',{exact:true}).fill('1100')
  state.interrupt=true
  await send.dblclick()
  await btn(page,'核对原操作').click()
  await expect(page.getByText('本次办理已完成')).toBeVisible()
  await expect(page.locator('.confirmed')).toContainText('100001')
  await expect(page.locator('.confirmed')).toContainText('15:30:06')
  await expect(page.locator('.confirmed')).toContainText('B45')
  await expect(page.locator('.confirmed')).toContainText('实收模具 1 套')
  expect(state.posts).toEqual([{receivedSets:1,quantity:1100,expectedVersion:7,revision:3,stageId:15,attemptNo:2,action:'CLAIM',operationId:expect.any(String)}])
  expect(state.receipts[0]).toContain(state.posts[0].operationId)
})

test('T11 T13 T14 T36 同单分批分站，冲压专检核数与原图逐批对应',async({page},info)=>{
  const other={...lot,lotId:26,stageId:17,batchNo:'B-26',code:'FORGEFLOW-N009',name:'电镀品检',state:'OUTSIDE',actions:[],reason:'待外厂回货'}
  const state=await setup(page,{stageId:17,attemptNo:1,lots:[lot,other,{...other,lotId:44,canRead:false,ownerName:'不可见姓名'}]},
    ['mes:stamping:work'],['stamping_operator'])
  state.dropPhoto=true
  await login(page,'/lots?id=100')
  await expect(page.getByText('待外厂回货')).toBeVisible()
  await expect(page.getByText(/不可见姓名/)).toHaveCount(0)
  await expect(btn(page,'领取生产')).toHaveCount(0)
  await btn(page,'提交专检').click()
  const send=btn(page,'确认提交专检')
  await expect(page.getByLabel('本次实检数',{exact:true})).toHaveValue('1000')
  await page.getByLabel('本次实检数',{exact:true}).fill('600')
  await page.getByLabel('合格数',{exact:true}).fill('580')
  await page.getByLabel('不良数',{exact:true}).fill('19')
  await expect(page.getByText(/之和必须等于/)).toBeVisible()
  await page.getByLabel('不良数',{exact:true}).fill('20')
  await page.getByLabel('办理说明',{exact:true}).fill('划痕')
  await expect(send).toBeDisabled()
  await page.getByLabel('选择专检照片').setInputFiles({name:'sample.png',mimeType:'image/png',buffer:sample})
  await btn(page,'上传专检照片').click()
  await btn(page,'重试原照片上传').click()
  await btn(page,'查看专检照片原图').click()
  await expect(page.getByRole('dialog',{name:'专检照片原图'})).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(page.getByRole('dialog',{name:'专检照片原图'})).not.toBeVisible()
  await expect(send).toBeEnabled()
  await page.screenshot({path:info.outputPath('lot-inspect.png'),fullPage:true})
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await send.click()
  await expect.poll(()=>state.posts.length).toBe(1)
  expect(state.posts[0]).toMatchObject({stageId:15,attemptNo:2,revision:3,expectedVersion:7,lotId:25,
    quantity:600,passed:580,rejected:20,reason:'划痕',photoId:91,action:'CHECK'})
  const part=(buffer,name)=>buffer.toString('latin1').split('name="'+name+'"\r\n\r\n')[1]?.split('\r\n')[0]
  expect(state.photos).toHaveLength(2)
  for(const bytes of state.photos){
    expect(bytes.includes(sample)).toBe(true)
    for(const [key,value] of Object.entries({purpose:'INSPECT',stageId:'15',attemptNo:'2',lotId:'25',revision:'3',expectedVersion:'7'}))
      expect(part(bytes,key)).toBe(value)
  }
  expect(part(state.photos[0],'operationId')).toEqual(part(state.photos[1],'operationId'))
})

test('T10 差异按问题单号补收，原批原因和过期冲突保持可见',async({page})=>{
  const diff={...lot,state:'DIFFERENCE',quantity:20,reason:'交出 600，实收 580',actions:['SUPPLY','CORRECT']}
  const issue={...stage,issueId:778,lotId:25,kind:'DIFFERENCE',status:'OPEN',quantity:20,actions:['SUPPLY','CORRECT']}
  const state=await setup(page,{lots:[diff],issues:[issue]})
  await login(page,'/lots?id=100')
  await expect(page.getByText('交出 600，实收 580')).toBeVisible()
  await btn(page,'补收').click()
  await page.getByLabel('本次补收数').fill('20')
  state.conflict=true
  await btn(page,'确认补收').click()
  await expect(page.getByText(/版本已改变/)).toBeVisible()
  await expect(btn(page,'核对原操作')).toHaveCount(0)
  expect(state.posts).toHaveLength(1)
  expect(state.posts[0]).toMatchObject({lotId:25,stageId:15,attemptNo:2,issueId:778,quantity:20,action:'SUPPLY'})
})

for(const [action,label,received,difference,quantity] of [['APPROVE','批准',95,5,95],['REJECT','驳回',90,10,10]]){
  test('F4 手机主管'+label+'首站实收更正，核对原实收、申请和待补数',async({page})=>{
    const color={stageId:31,attemptNo:2,code:'FORGEFLOW-N011',name:'上色'}
    const first={...color,firstReceipt:true,receivedQuantity:90,correctionMin:1,correctionMax:100}
    const request='复点发现漏记一袋，申请按实物更正'
    const state=await setup(page,{...color,quantity:100,required:100,totals:{planned:100,open:10},
      steps:[color,{stageId:32,attemptNo:1,code:'FORGEFLOW-N026',name:'上色品检'}],
      lots:[
        {...first,lotId:24,batchNo:'B24',state:'WORKING',quantity:90,canRead:true,actions:[]},
        {...first,lotId:25,batchNo:'B25',state:'DIFFERENCE',quantity:10,canRead:true,actions:[]}
      ],
      issues:[
        {...first,issueId:778,lotId:25,kind:'DIFFERENCE',status:'OPEN',quantity:10,reason:'首站短收',actions:[]},
        {...first,issueId:779,lotId:25,kind:'CORRECT',status:'OPEN',quantity:95,reason:request,actions:['APPROVE','REJECT']}
      ]},['mes:route:manage'])
    state.receiptFields={lotId:25,firstReceipt:true,requestedQuantity:95,receivedQuantity:received,differenceQuantity:difference,quantity}
    await login(page,'/lots?id=100')
    const form=page.getByRole('dialog').locator('form.lot-form')
    const note=form.getByLabel('办理说明',{exact:true})
    async function review(decision){
      await btn(page,decision).click()
      await expect(form).toBeVisible()
      await expect(form.locator('.scope')).not.toContainText(/\b10\s*件/)
      for(const text of [/原计划\s*100\s*件/,/原实收\s*90\s*件/,/申请更正为\s*95\s*件/,/批准后还需补收\s*5\s*件/,request])
        await expect(form).toContainText(text,{useInnerText:true})
      await expect(form.locator('input')).toHaveCount(0)
      await expect(note).toHaveValue('')
      await expect(btn(form,'确认'+decision)).toBeDisabled()
    }
    await review('批准')
    if(action==='REJECT'){
      await note.fill('未提交的批准意见')
      await btn(form,'返回').click()
      await expect(form).toHaveCount(0)
      await review('驳回')
    }
    expect(state.posts).toEqual([])
    const reason=action==='APPROVE'?'主管复核实物一致':'请补充复点记录'
    await note.fill(reason)
    const [submission]=await Promise.all([page.waitForRequest('**'+endpoint),btn(form,'确认'+label).click()])
    expect(submission.method()).toBe('POST')
    await expect(form).toHaveCount(0)
    expect(state.posts).toEqual([{action,issueId:779,lotId:25,stageId:31,attemptNo:2,expectedVersion:7,revision:3,
      reason,operationId:expect.stringMatching(/^[a-f0-9-]{36}$/i)}])
    const receipt=page.locator('.confirmed')
    await expect(receipt).toContainText('实收 '+received+' 件',{useInnerText:true})
    await expect(receipt).toContainText('待补 '+difference+' 件',{useInnerText:true})
  })
}

test('T15 T22 责任争议主管判定，电镀缺陷仅退原厂',async({page})=>{
  const current={...lot,state:'DEFECT',code:'FORGEFLOW-N009',stageId:17,name:'电镀品检',actions:[]}
  const issue={issueId:53,lotId:25,kind:'DISPUTE',status:'OPEN',quantity:10,actions:['JUDGE'],stageId:17,attemptNo:2}
  const state=await setup(page,{lots:[current],issues:[issue]},['mes:route:manage'])
  await login(page,'/lots?id=100')
  await btn(page,'主管判定').click()
  await expect(page.getByRole('option',{name:'记损耗'})).toHaveCount(0)
  await page.getByLabel('处理方式',{exact:true}).selectOption('RETURN')
  await page.getByLabel('责任工序',{exact:true}).selectOption('17')
  await page.getByLabel('处理工序',{exact:true}).selectOption('17')
  await page.getByLabel('办理说明',{exact:true}).fill('返原电镀厂复检')
  await btn(page,'确认主管判定').click()
  await expect.poll(()=>state.posts.length).toBe(1)
  expect(state.posts[0]).toMatchObject({action:'JUDGE',issueId:53,mode:'RETURN',responsibleStageId:17,handlingStageId:17})
})

test('T24 样品制胚只允许本阶段件数',async({page})=>{
  const state=await setup(page,{actions:['CLAIM'],lots:[],phase:'SAMPLE',sampleRound:1,required:5,mouldCount:2},['mes:stamping:produce:iron'])
  await login(page,'/lots?id=100')
  await btn(page,'领取生产').click()
  const count=page.getByLabel('计划制件数')
  const sets=page.getByLabel('实收模具套数')
  await expect(sets).toHaveValue('2')
  await sets.fill('0')
  await expect(btn(page,'确认领取生产')).toBeDisabled()
  await sets.fill('3')
  await expect(count).toHaveValue('5')
  await expect(count).not.toBeEditable()
  await btn(page,'确认领取生产').click()
  await expect.poll(()=>state.posts.at(-1)?.quantity).toBe(5)
  expect(state.posts[0].receivedSets).toBe(3)
})

for(const [width,height,delay] of [[320,640,0],[640,320,750]]){
  test('T37 窄屏报工和回执 '+width+'×'+height,async({page},info)=>{
    const state=await setup(page,{lots:[{...lot,quantity:600,state:'WORKING',actions:['REPORT','PAUSE']}]},['mes:stamping:produce:iron'])
    state.delayMs=delay
    await page.setViewportSize({width,height})
    await login(page,'/lots?id=100')
    const start=btn(page,'登记产出')
    await expect(start).toBeVisible()
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
    const began=Date.now()
    await start.click()
    await page.getByLabel('本次产出数').fill('580')
    const send=btn(page,'确认登记产出')
    await expect(send).toBeInViewport()
    await send.click()
    await expect(page.getByText('#100001 · 登记产出已记录')).toBeVisible()
    const elapsed=Date.now()-began
    console.log('T37 '+width+'x'+height+' delayed-response-ms='+delay+' submit-to-receipt-ms='+elapsed)
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
    expect(state.posts).toHaveLength(1)
    expect(state.posts[0].quantity).toBe(580)
    await page.screenshot({path:info.outputPath('report-'+width+'.png')})
  })
}

test('T07 报工可按实际数量分批，已核岗位不重复通用文案',async({page},info)=>{
  const row={...lot,quantity:600,state:'WORKING',actions:['REPORT','PAUSE'],reason:'请由对应岗位核对本批最新状态与负责人'}
  const state=await setup(page,{lots:[row]},['mes:stamping:produce:iron'])
  await login(page,'/lots?id=100')
  await expect(btn(page,'登记产出')).toBeVisible()
  await expect(page.getByText(row.reason)).toHaveCount(0)
  await page.screenshot({path:info.outputPath('lot-production.png'),fullPage:true})
  await btn(page,'登记产出').click()
  const count=page.getByLabel('本次产出数')
  await expect(count).toHaveValue('600')
  await count.fill('580')
  await btn(page,'确认登记产出').click()
  await expect.poll(()=>state.posts.at(-1)?.quantity).toBe(580)
  expect(state.posts[0].final).toBe(false)
})

test('T21 外发直接带出开单指定厂，不提供改厂输入，原回执未到时仅重发原内容',async({page})=>{
  const row={...lot,quantity:580,state:'PASS',actions:['RELEASE'],destination:'甲电镀厂'}
  const state=await setup(page,{lots:[row]})
  await login(page,'/lots?id=100')
  await btn(page,'交出合格品').click()
  await expect(page.getByRole('dialog')).toContainText('甲电镀厂')
  await expect(page.getByLabel('合金外发厂家')).toHaveCount(0)
  state.interrupt=state.noReceipt=true
  await btn(page,'确认交出合格品').click()
  await expect(btn(page,'核对原操作')).toBeVisible()
  await page.reload()
  state.interrupt=false
  await btn(page,'核对原操作').click()
  await expect(page.locator('.confirmed')).toContainText('B45')
  expect(state.posts).toHaveLength(2)
  expect(state.posts[1]).toEqual(state.posts[0])
  expect(state.posts[0]).not.toHaveProperty('supplier')
})

test('T15 T22 包装发现上游问题，切换责任后清除旧处置并默认处理工序',async({page})=>{
  const row={...lot,code:'FORGEFLOW-N020',state:'DEFECT',name:'包装',actions:['DISPOSE']}
  const state=await setup(page,{lots:[row],steps:[stage,{stageId:17,name:'电镀品检',code:'FORGEFLOW-N009'},
    {stageId:18,name:'上色',code:'FORGEFLOW-N011'},{stageId:19,name:'上色品检',code:'FORGEFLOW-N026'}]},['mes:packaging-qc:work'])
  await login(page,'/lots?id=100')
  await btn(page,'处置不良').click()
  const mode=page.getByLabel('处理方式',{exact:true})
  const responsible=page.getByLabel('责任工序',{exact:true})
  await responsible.selectOption('18')
  await mode.selectOption('REPAIR')
  await expect(page.getByText(/修复后.*上色品检/)).toBeVisible()
  await responsible.selectOption('17')
  await expect(page.getByLabel('处理工序',{exact:true})).toHaveValue('17')
  await expect(page.getByRole('option',{name:'记损耗'})).toHaveCount(0)
  await expect(page.getByRole('option',{name:'本厂修复'})).toHaveCount(0)
  await mode.selectOption('RETURN')
  await page.getByLabel('办理说明',{exact:true}).fill('包装发现镀层缺陷')
  await btn(page,'确认处置不良').click()
  await expect.poll(()=>state.posts.length).toBe(1)
  expect(state.posts[0]).toMatchObject({mode:'RETURN',responsibleStageId:17,handlingStageId:17})
})

test('T19 无批次权限人员不访问批次数据',async({page})=>{
  const state=await setup(page,{},['mes:pro:workorder:list'])
  await login(page,'/orders')
  await expect(page.getByRole('link',{name:'批次作业'})).toHaveCount(0)
  await page.goto('/lots')
  await expect(page.getByRole('heading',{name:'批次作业'})).toHaveCount(0)
  expect(state.reads).toEqual([])
})

test('已关单直接展示状态，保留批次与数量，不再提示办理生产',async({page})=>{
  const reason='工单已暂停、结束或取消，请联系主管核对'
  const state=await setup(page,{flowStatus:'CLOSED',reason,lots:[{...lot,reason}]})
  await login(page,'/lots?id=100')
  await expect(page.locator('.overview')).toContainText('已关单')
  await expect(page.getByText(reason)).toHaveCount(0)
  const area=page.getByRole('region',{name:'实物批次'})
  await expect(area).toContainText('A-25')
  await expect(area).toContainText('1000')
  await expect(area.getByRole('button')).toHaveCount(0)
  await expect(area).not.toContainText('需上传')
  await page.getByText('全单数量与路线').click()
  await expect(page.locator('.overview details')).toContainText('冲压品检 → 电镀品检')
  expect(state.posts).toHaveLength(0)
})

test('断网后再开已关单批次只能查回执，未找到时不再提交',async({page})=>{
  const state=await setup(page,{lots:[],actions:['CLAIM']},['mes:stamping:produce:iron'])
  await login(page,'/lots?id=100')
  await btn(page,'领取生产').click()
  await btn(page,'按本阶段需求填入 1000 件').click()
  state.interrupt=true
  await btn(page,'确认领取生产').click()
  await expect(btn(page,'核对原操作')).toBeVisible()
  state.order.flowStatus='CLOSED'
  state.noReceipt=true
  await page.reload()
  await btn(page,'查询历史回执').click()
  await expect(page.getByRole('alert')).toContainText('未查到上次回执')
  state.noReceipt=false
  await btn(page,'查询历史回执').click()
  await expect(page.locator('.confirmed')).toContainText('100001')
  expect(state.receipts).toHaveLength(2)
  expect(state.posts).toHaveLength(1)
})

test('T28 终检 1020 件含留厂备用，批次状态不能表述为已装箱',async({page})=>{
  const packed={...lot,code:'FORGEFLOW-N020',name:'包装品检',quantity:1020,state:'PACKED',actions:[]}
  await setup(page,{lots:[packed],quantity:1000,totals:{qualified:1020,spare:20}},['mes:packaging-qc:work'],['packaging_qc_operator'])
  await login(page,'/lots?id=100')
  const area=page.getByRole('region',{name:'实物批次'})
  await expect(area).toContainText('包装终检已放行')
  await expect(area).toContainText('1020')
  await expect(area).not.toContainText('已装箱')
  await expect(page.getByRole('link',{name:'成品终照与装箱'})).toBeVisible()
})
