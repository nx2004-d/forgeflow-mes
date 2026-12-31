import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=', 'base64')
const names = { WAIT_RECEIVE:'RECEIVE', WAIT_INSPECT:'INSPECT', WAIT_REPORT:'REPORT' }

async function coloringFixture(page, status, {brokenTarget=false}={}) {
  const writes = []
  const rows = [11,22].map((id,i)=>({id,kind:'PRODUCTION',key:`production:${id}`,serialNo:`49000${i+1}`,rootSerialNo:`49000${i+1}`,
    workorderId:id+100,orderNo:`WO-${id}`,batchNo:`B-${id}`,quantity:i?37:81,receivedQty:i?37:81,artworkCount:1,artworkId:1000+id,
    status,currentStep:names[status],canOperate:true,assignedQty:status==='WAIT_RECEIVE'?0:i?37:81,
    ...(status==='WAIT_RECEIVE'?{rework:{requestId:id+200,round:i?3:2,status:'WAIT_RECEIVE',canReceive:true,receiverName:'测试员',sourceName:'上色样品品检',reason:'颜色偏差',quantity:i?37:81}}:{}) }))
  function detail(row) {
    const assigned = status==='WAIT_RECEIVE'?0:row.quantity
    const passed = status==='WAIT_REPORT'?row.quantity:0
    const assignments = assigned?[{id:row.id*10,worker_name:`人员${row.id}`,quantity:assigned,voided:0}]:[]
    return {...row,reviewVersion:'version-'+row.id,received_qty:row.quantity,assignmentSummary:{total:row.quantity,assigned,remain:row.quantity-assigned,phase:assigned?'FULL':'UNASSIGNED',assignedFull:!!assigned},
      stepFlags:{canReceive:status==='WAIT_RECEIVE',canInspect:status==='WAIT_INSPECT',canReport:status==='WAIT_REPORT'},assignments,
      inspectionProgress:assignments.map(a=>({assignment_id:a.id,worker_name:a.worker_name,quantity:a.quantity,inspected:passed,remaining:a.quantity-passed,passed,rejected:0,rework:0})),
      inspections:passed?[{inspection_id:row.id*100,assignment_id:row.id*10,passed_qty:passed,rejected_qty:0,rework_qty:0,photos:[]}]:[],reports:[],
      progress:[{workshopCode:'FORGEFLOW-N011',workshopName:'上色过程',available:true,completed:!!assigned,uploadable:false,photos:[]}],feedbacks:[]}
  }
  await page.route('**/prod-api/**',route=>{
    const req=route.request(),path=new URL(req.url()).pathname
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(path.endsWith('/captchaImage'))return route.fulfill({json:{code:200,captchaEnabled:false}})
    if(path.endsWith('/login'))return route.fulfill({json:{code:200,token:'test-token'}})
    if(path.endsWith('/getInfo'))return route.fulfill({json:{code:200,user:{userId:7,userName:'demo_color',nickName:'测试员'},roles:['coloring_operator'],permissions:['mes:coloring:work']}})
    if(path.endsWith('/getRouters'))return ok([])
    if(path.endsWith('/task-board'))return ok({rows,total:2,pageNum:1,pageSize:12})
    const m=path.match(/\/jobs\/(\d+)(.*)$/)
    if(m){
      const row=rows.find(r=>r.id===Number(m[1]))
      if(!row)return route.fulfill({json:{code:404,msg:'unknown job'}})
      if(m[2]==='/artworks')return ok([{artworkId:row.artworkId}])
      if(m[2]===`/artworks/${row.artworkId}/content`)return brokenTarget&&row.id===22?route.fulfill({status:404,contentType:'text/plain',body:'missing'}):route.fulfill({contentType:'image/png',body:png})
      if(req.method()==='GET'&&!m[2])return ok(detail(row))
      if(req.method()==='POST'){
        if (m[2]==='/inspections') {
          const field=name=>req.postData().split('name="'+name+'"\r\n\r\n')[1]?.split('\r\n--')[0]
          const items=JSON.parse(field('items'))
          writes.push({jobId:row.id,action:m[2],payload:items,reviewVersion:field('reviewVersion')})
          return ok({jobId:row.id,operationId:field('operationId'),items,passedQty:35,rejectedQty:2,reworkQty:1})
        }
        const payload=req.postDataJSON()
        writes.push({jobId:row.id,action:m[2],payload})
        return ok({jobId:row.id,operationId:payload.operationId,quantity:row.quantity,flowAdvanced:true})
      }
    }
    return ok({})
  })
  return writes
}

async function switchToSecond(page, fromDetail) {
  if(fromDetail){
    await page.getByRole('button',{name:'490001',exact:true}).click()
    await page.locator('.coloring-detail[open] .detail-identity').getByRole('button',{name:/预览图稿/}).click()
  }else{
    await page.getByRole('button',{name:'单笔查看'}).click()
    await page.locator('.color-focus .cf-image').click()
  }
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.getByRole('heading')).toContainText('490001')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('490002')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await expect.poll(()=>gallery.locator('.gallery-viewport img').evaluate(img=>img.complete&&img.naturalWidth>0)).toBe(true)
  await gallery.getByRole('button',{name:'关闭'}).click()
  if(!fromDetail){
    await expect(page.locator('.color-focus .cf-title strong')).toHaveText('490002')
    await page.locator('.color-focus .cf-primary').click()
  }
  await expect(page.locator('#coloring-batch-title')).toHaveText('490002')
}

async function confirmColoring(page,writes,id,inspection=false) {
  const review=page.locator('dialog.smart-review[open]')
  await expect(review).toContainText(id===22?'490002':'490001')
  await expect(review).toContainText('B-'+id)
  await expect(review).toContainText('人员'+id)
  await expect(review).not.toContainText(id===22?'490001':'490002')
  await expect(review).not.toContainText('人员'+(id===22?11:22))
  expect(writes).toEqual([])
  const action=inspection ? '确认提交质检 37 件' : '确认提交本批 '+(id===22?37:81)+' 件'
  await review.getByRole('button',{name:action,exact:true}).click()
}

for(const status of ['WAIT_RECEIVE','WAIT_INSPECT','WAIT_REPORT']) {
  test(`跨订单预览后${names[status]}只提交目标订单的ID`,async({page})=>{
    await page.setViewportSize({width:1024,height:800})
    const writes=await coloringFixture(page,status)
    await login(page,'/coloring')
    await switchToSecond(page,status!=='WAIT_RECEIVE')
    expect(writes).toEqual([])
    if(status==='WAIT_RECEIVE'){
      await expect(page.locator('.coloring-detail[open]')).toContainText('第3轮')
      await expect(page.locator('[data-step="RECEIVE"] input')).toHaveValue('37')
      await page.getByRole('button',{name:'确认收料',exact:true}).click()
      await expect.poll(()=>writes.length).toBe(1)
      expect(writes[0]).toMatchObject({jobId:22,action:'/receive',payload:{receivedQty:37}})
    } else if(status==='WAIT_INSPECT'){
      await expect(page.getByLabel('人员22 合格数量')).toHaveValue('')
      await expect(page.getByLabel('人员22 不合格数量')).toHaveValue('')
      await expect(page.getByLabel('人员22 待返工数量')).toHaveValue('')
      await expect(page.getByLabel('人员11 合格数量')).toHaveCount(0)
      await page.getByLabel('人员22 合格数量').fill('35')
      await page.getByLabel('人员22 不合格数量').fill('2')
      await page.getByLabel('人员22 待返工数量').fill('1')
      await page.getByLabel('人员22 质检原因').fill('色差')
      await page.getByRole('button',{name:'确认质检',exact:true}).click()
      await confirmColoring(page,writes,22,true)
      await expect.poll(()=>writes.length).toBe(1)
      expect(writes[0]).toEqual({jobId:22,action:'/inspections',reviewVersion:'version-22',payload:[{assignmentId:220,passedQty:35,rejectedQty:2,reworkQty:1,reason:'色差'}]})
    } else {
      await page.getByRole('button',{name:'确认报工',exact:true}).click()
      await confirmColoring(page,writes,22)
      await expect.poll(()=>writes.length).toBe(1)
      expect(writes[0]).toMatchObject({jobId:22,action:'/reports',payload:{inspectionId:2200,reviewVersion:'version-22'}})
    }
  })
}

test('手机管理员详情滑图返回后保持目标任务并报工',async({page})=>{
 await page.setViewportSize({width:390,height:844})
 await page.addInitScript(()=>Object.defineProperty(navigator,'maxTouchPoints',{get:()=>1}))
 const writes=await coloringFixture(page,'WAIT_REPORT')
 await login(page,'/coloring')
 await page.getByRole('button',{name:'490001',exact:true}).click()
 await page.locator('.coloring-detail[open] .detail-identity').getByRole('button',{name:/预览图稿/}).click()
 const gallery=page.locator('.gallery-dialog[open]')
 await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
 await gallery.press('ArrowRight')
 await expect(gallery.locator('h3')).toContainText('490002')
 await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
 await gallery.getByRole('button',{name:'关闭'}).click()
 await expect(page.locator('#coloring-batch-title')).toHaveText('490002')
 await page.getByRole('button',{name:'确认报工',exact:true}).click()
 await confirmColoring(page,writes,22)
 await expect.poll(()=>writes.length).toBe(1)
 expect(writes[0]).toMatchObject({jobId:22,action:'/reports',payload:{inspectionId:2200,reviewVersion:'version-22'}})
})

test('上色质检已有草稿时图片仅允许查看当前订单',async({page})=>{
  await page.setViewportSize({width:1024,height:800})
  const writes=await coloringFixture(page,'WAIT_INSPECT')
  await login(page,'/coloring')
  await page.getByRole('button',{name:'490001',exact:true}).click()
  await page.getByLabel('人员11 合格数量').fill('80')
  await page.locator('.coloring-detail[open] .detail-identity').getByRole('button',{name:/预览图稿/}).click()
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await expect(gallery.getByRole('button',{name:'下一张'})).toHaveCount(0)
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(page.locator('#coloring-batch-title')).toHaveText('490001')
  await expect(page.getByLabel('人员11 合格数量')).toHaveValue('80')
  expect(writes).toEqual([])
})


test('跨单图片读取失败后原订单仍然是操作对象',async({page})=>{
  await page.setViewportSize({width:1024,height:800})
  const writes=await coloringFixture(page,'WAIT_REPORT',{brokenTarget:true})
  await login(page,'/coloring')
  await page.getByRole('button',{name:'490001',exact:true}).click()
  await page.locator('.coloring-detail[open] .detail-identity').getByRole('button',{name:/预览图稿/}).click()
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('button',{name:'重新加载'})).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(page.locator('#coloring-batch-title')).toHaveText('490001')
  await page.getByRole('button',{name:'确认报工',exact:true}).click()
  await confirmColoring(page,writes,11)
  await expect.poll(()=>writes.length).toBe(1)
  expect(writes[0]).toMatchObject({jobId:11,action:'/reports',payload:{inspectionId:1100,reviewVersion:'version-11'}})
})

test('主管跨单图稿后只审批目标返工申请和版本',async({page})=>{
  await page.setViewportSize({width:1024,height:800})
  await backend(page)
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:1,userName:'admin'},roles:['admin'],permissions:['*:*:*']}}))
  const rows=[21,22].map((id,i)=>({workorderId:id,requestId:70+id,serialNo:'43000'+(i+1),stageId:200+id,currentStageId:200+id,expectedVersion:40+id,
    sourceName:'上色样品品检',targetName:'上色过程',status:'PENDING',quantity:30+i*7,canReview:true,reason:'色差',receiverRequired:true,
    candidates:[{userId:70+id,nickName:'上色作业员'+id}],affectedStages:[{stageId:200+id,name:'上色样品品检',status:'ROUTE_HOLD'}]}))
  const decisions=[]
  await page.route('**/prod-api/mes/orders/*/artworks',r=>{
    const id=Number(new URL(r.request().url()).pathname.split('/').at(-2))
    return r.fulfill({json:{code:200,data:[{artworkId:id+1000}]}})
  })
  await page.route('**/prod-api/mes/orders/*/artworks/*/content*',r=>r.fulfill({contentType:'image/png',body:png}))
  await page.route('**/prod-api/mes/routes/rework-workbench/counts',r=>r.fulfill({json:{code:200,data:{pending:2-decisions.length}}}))
  await page.route(/\/prod-api\/mes\/routes\/rework-workbench(?:\?.*)?$/,r=>r.fulfill({json:{code:200,data:{canManage:true,counts:{PENDING:2-decisions.length,WAIT_RETURN:decisions.length},pending:2-decisions.length,total:2,rows}}}))
  await page.route(/\/prod-api\/mes\/routes\/rework-workbench\/\d+$/,r=>{
    const id=Number(new URL(r.request().url()).pathname.split('/').at(-1))
    decisions.push({id,body:r.request().postDataJSON()});rows.find(row=>row.workorderId===id).status='WAIT_RETURN'
    return r.fulfill({json:{code:200,data:{ok:true}}})
  })
  await login(page,'/rework')
  const first=page.locator('.rw-card').filter({hasText:'430001'})
  const second=page.locator('.rw-card').filter({hasText:'430002'})
  await first.getByRole('button',{name:/预览图稿/}).click()
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.getByRole('heading')).toContainText('430001')
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('430002')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(second).toHaveAttribute('data-gallery-selected','true')
  await second.getByRole('button',{name:'处理申请'}).click()
  await second.getByLabel('审批意见').fill('核实同意')
  await second.getByLabel('返工接收人员').selectOption({label:'上色作业员22'})
  await second.getByLabel('返工要求').fill('第二单重新匹配颜色')
  await second.getByRole('button',{name:'批准并安排返工'}).click()
  await expect.poll(()=>decisions.length).toBe(1)
  expect(decisions[0]).toMatchObject({id:22,body:{requestId:92,stageId:222,expectedVersion:62,action:'APPROVE',receiverId:92,workInstruction:'第二单重新匹配颜色'}})
})

test.describe('手机真实触摸滑动',()=>{
  test.use({viewport:{width:390,height:844},hasTouch:true,isMobile:true})
  test('触摸滑动返工签收只使用新订单数量',async({page})=>{
    const writes=await coloringFixture(page,'WAIT_RECEIVE')
    await login(page,'/coloring')
    await page.getByRole('button',{name:'单笔查看'}).click()
    await page.locator('.color-focus .cf-image').click()
    const gallery=page.locator('.gallery-dialog[open]')
    await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
    const client=await page.context().newCDPSession(page)
    const box=await gallery.locator('.gallery-viewport').boundingBox()
    const y=box.y+box.height*.5
    await client.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x:box.x+box.width*.83,y,id:1}]})
    await client.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:box.x+box.width*.17,y,id:1}]})
    await client.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]})
    await client.detach()
    await expect(gallery.getByRole('heading')).toContainText('490002')
    await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
    await page.goBack()
    await expect(gallery).toHaveCount(0)
    await expect(page.locator('.color-focus .cf-title strong')).toHaveText('490002')
    await page.locator('.color-focus .cf-primary').click()
    await expect(page.locator('#coloring-batch-title')).toHaveText('490002')
    await page.getByRole('button',{name:'确认收料',exact:true}).click()
    await expect.poll(()=>writes.length).toBe(1)
    expect(writes[0]).toMatchObject({jobId:22,action:'/receive',payload:{receivedQty:37}})
  })
})

test('包装品检跨单实际图稿后提交目标工单的本轮品检且隔离原草稿',async({page})=>{
  await page.setViewportSize({width:1024,height:800})
  await backend(page,{permissions:['mes:packaging-qc:work']})
  const rows=[100,101].map((id,i)=>({workorderId:id,serialNo:'44000'+(i+1),attemptNo:i+1,quantity:i?37:81,remainingExpected:i?37:81,
    mouldReceived:true,canReview:true,stageStatus:'IN_PROGRESS',packagingRequirements:'每袋5件',photos:[{photoId:String(id+1000)}],batches:[]}))
  const writes=[]
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/packaging-qc/orders',r=>ok(r,rows))
  await page.route('**/prod-api/mes/packaging-qc/orders/*/photos/*',r=>r.fulfill({contentType:'image/png',body:png}))
  await page.route('**/prod-api/mes/packaging-qc/orders/*/reviews',r=>{
    const id=Number(new URL(r.request().url()).pathname.split('/').at(-2)),body=r.request().postDataJSON()
    writes.push({id,body})
    return ok(r,{...rows.find(row=>row.workorderId===id),remainingExpected:0,batches:[body]})
  })
  await login(page,'/packaging-qc')
  await page.getByRole('navigation',{name:'包装品检订单列表'}).getByRole('button').filter({hasText:'440001'}).click()
  const expected=page.getByRole('spinbutton',{name:/本批应检数/})
  await expected.fill('80')
  await page.getByRole('button',{name:'放大订单图稿 1'}).click()
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.getByRole('heading')).toContainText('440001')
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('440002')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(page.getByRole('article',{name:'当前包装品检订单'})).toContainText('440002')
  await expect(expected).toHaveValue('')
  await expected.fill('37')
  await page.getByRole('group',{name:'实物包装判定'}).getByRole('button',{name:'通过',exact:true}).click()
  await page.getByRole('group',{name:'数量判定'}).getByRole('button',{name:'通过',exact:true}).click()
  await page.getByRole('button',{name:'保存品检结果'}).click()
  await expect.poll(()=>writes.length).toBe(1)
  expect(writes[0]).toMatchObject({id:101,body:{attemptNo:2,expected:37,actual:37,photoPass:true,quantityPass:true}})
  const select=page.getByRole('combobox',{name:'选择包装品检订单'})
  await select.selectOption('100')
  await expect(expected).toHaveValue('80')
  expect(writes).toHaveLength(1)
})

test('冲压品检跨单后本批照片上传与品检提交均属新工单的新轮次',async({page})=>{
  await page.setViewportSize({width:1024,height:800})
  await backend(page,{permissions:['mes:stamping:work']})
  const rows=[100,101].map((id,i)=>({workorderId:id,serialNo:'45000'+(i+1),attemptNo:i+1,quantity:i?37:81,remainingExpected:i?37:81,
    mouldReceived:true,canReview:true,stageStatus:'IN_PROGRESS',photos:[{photoId:String(id+1000)}],batches:[]}))
  const uploads=[],writes=[]
  const ok=(route,data)=>route.fulfill({json:{code:200,data}})
  await page.route('**/prod-api/mes/stamping/orders',r=>ok(r,rows))
  await page.route('**/prod-api/mes/stamping/orders/*/photos/*',r=>r.fulfill({contentType:'image/png',body:png}))
  await page.route('**/prod-api/mes/stamping/orders/*/inspection-photos*',r=>{
    const id=Number(new URL(r.request().url()).pathname.split('/').at(-2))
    if(r.request().method()==='GET')return ok(r,[])
    const text=r.request().postDataBuffer().toString()
    const fields=Object.fromEntries(['batchNo','attemptNo'].map(name=>[name,text.match(new RegExp('name="'+name+'"\\r\\n\\r\\n([^\\r]+)'))?.[1]]))
    uploads.push({id,fields})
    return ok(r,{photoId:'1600',mimeType:'image/png',contentUrl:`/mes/stamping/orders/${id}/inspection-photos/1600`})
  })
  await page.route('**/prod-api/mes/stamping/orders/*/inspection-photos/*',r=>r.fulfill({contentType:'image/png',body:png}))
  await page.route('**/prod-api/mes/stamping/orders/*/reviews',r=>{
    const id=Number(new URL(r.request().url()).pathname.split('/').at(-2)),body=r.request().postDataJSON()
    writes.push({id,body})
    return ok(r,{...rows.find(row=>row.workorderId===id),remainingExpected:0,batches:[body]})
  })
  await login(page,'/stamping-inspection')
  await page.getByRole('navigation',{name:'冲压订单列表'}).getByRole('button').filter({hasText:'450001'}).click()
  await page.getByRole('button',{name:'放大刻模实物图 1'}).click()
  const gallery=page.locator('.gallery-dialog[open]')
  await expect(gallery.getByRole('heading')).toContainText('450001')
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('450002')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(page.getByRole('article',{name:'当前冲压订单'})).toContainText('450002')
  await page.getByLabel('选择品检照片').setInputFiles({name:'stamping.png',mimeType:'image/png',buffer:png})
  await page.getByRole('button',{name:'确认上传照片'}).click()
  await expect(page.getByText('已上传 1 张品检照片')).toBeVisible()
  await page.getByRole('spinbutton',{name:/本批应检数/}).fill('37')
  await page.getByRole('group',{name:'照片判定'}).getByRole('button',{name:'通过',exact:true}).click()
  await page.getByRole('group',{name:'数量判定'}).getByRole('button',{name:'通过',exact:true}).click()
  await page.getByRole('button',{name:'保存品检结果'}).click()
  await expect.poll(()=>writes.length).toBe(1)
  expect(uploads).toHaveLength(1)
  expect(uploads[0]).toMatchObject({id:101,fields:{attemptNo:'2'}})
  expect(writes[0]).toMatchObject({id:101,body:{batchNo:uploads[0].fields.batchNo,attemptNo:2,expected:37,actual:37,photoPass:true,quantityPass:true}})
})
