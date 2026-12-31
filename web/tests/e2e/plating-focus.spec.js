import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

const mobile = process.env.VITE_ENABLE_PLATING_MOBILE === 'true' && process.env.VITE_ENABLE_PLATING_MOBILE_HOME !== 'false'
const orders = Array.from({length:6}, (_,i)=>({
  workorderId:101+i, serialNo:String(460001+i), orderNo:'P-'+(101+i), stageId:10+i,
  platingColor:i%2?'古银':'亮金', sourceBatch:'ST-0'+(i+1), quantity:450+i,
  lane:'RECEIVE', key:'receive-'+i, returnLineId:51+i, pendingInspectionQuantity:450+i
}))

test('标准电镀页面保持原样，独立分批测试地址仍可使用并返回', async ({page})=>{
  test.skip(process.env.VITE_ENABLE_PLATING_MOBILE !== 'true' || process.env.VITE_ENABLE_PLATING_MOBILE_HOME !== 'false',
    '需开启电镀分批功能并保留标准首页')
  await page.setViewportSize({width:390,height:844})
  await backend(page,{permissions:['mes:plating:manage']})
  await page.route('**/prod-api/mes/plating/**',route=>{
    const path = new URL(route.request().url()).pathname.split('/plating/')[1]
    const ok = data=>route.fulfill({json:{code:200,data}})
    if(path==='scope')return ok({stageKeys:['BEFORE','AFTER']})
    if(path==='tasks')return ok({sections:[]})
    if(path==='mobile/tasks')return ok({rows:[],total:0,pageSize:100})
    return ok({rows:[],total:0})
  })
  await login(page,'/plating')
  await expect(page.locator('.plating-workspace')).toBeVisible()
  await expect(page.getByRole('link',{name:'分批交接',exact:true})).toHaveCount(0)
  await page.goto('/plating?workbench=mobile')
  await expect(page.locator('.plm')).toBeVisible()
  await expect(page.getByRole('link',{name:'返回标准待办'})).toBeVisible()
  await page.getByRole('link',{name:'返回标准待办'}).click()
  await expect(page.locator('.plating-workspace')).toBeVisible()
})

for (const width of [390,1346]) test('电镀换单与原批次操作 '+width, async ({page},testInfo)=>{
  await page.setViewportSize({width,height:width===390?844:883})
  await backend(page,{permissions:['mes:plating:manage']})
  await page.route('**/prod-api/mes/{stage-handoffs,flow-trial}/plating-orders?**',
    route=>route.fulfill({json:{code:200,data:{rows:[],total:0}}}))
  await page.route('**/prod-api/mes/plating/**',route=>{
    const url = new URL(route.request().url())
    const path = url.pathname.split('/plating/')[1]
    const ok = data=>route.fulfill({json:{code:200,data}})
    if(path==='scope')return ok({stageKeys:['BEFORE','AFTER']})
    if(path==='tasks'){
      const rows=orders.filter(row=>row.serialNo.includes(url.searchParams.get('search')||''))
        .map(row=>({returnId:row.workorderId,lines:[row],supplierName:'测试电镀厂'}))
      return ok({sections:[{stageKey:'BEFORE',lane:'INSPECTION',rows,total:rows.length}]})
    }
    if(path==='mobile/tasks')return ok({rows:orders,total:orders.length,pageSize:100})
    if(path.endsWith('/artworks'))return ok([{artworkId:1}])
    if(path.endsWith('/artwork')){
      expect(path.startsWith(mobile?'mobile/orders/':'eligible-orders/')).toBe(true)
      const digit = path.split('/').at(-2).slice(-1)
      const svg = '<svg viewBox="0 0 120 120" xmlns="http://www.w3.org/2000/svg"><circle cx="60" cy="60" r="51" stroke="#c69238" fill="#075744" stroke-width="6"/><text x="60" y="80" fill="#f5d179" text-anchor="middle" font-size="60">'+digit+'</text></svg>'
      return route.fulfill({contentType:'image/svg+xml',body:svg})
    }
    if(path==='mobile/orders/102')return ok({rows:[orders[1]],batches:[],records:[]})
    return route.fallback()
  })
  await login(page,'/plating')
  const focus=page.getByRole('region',{name:'当前电镀任务'})
  const queue=page.locator(mobile?'.plm-line':'.task-order')
  const toggle=page.getByRole('button',{name:'单笔查看',exact:true})
  await expect(queue.first()).toBeVisible()
  await expect(focus).toBeHidden()
  await expect(queue.first().locator('.plate-art img')).toBeVisible()
  expect((await queue.first().boundingBox()).height).toBeLessThan(width===390?115:95)
  await page.screenshot({path:testInfo.outputPath('plating-list-'+width+'.png')})
  if(width===390){
    await page.setViewportSize({width:320,height:680})
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
    await page.screenshot({path:testInfo.outputPath('plating-list-320.png')})
    await page.setViewportSize({width,height:844})
  }
  await toggle.click()
  await expect(queue.first()).toBeHidden()
  await expect(focus.locator('.plm-title strong')).toHaveText('460001')
  await expect(focus.locator('.plm-hero img')).toBeVisible()
  if(width===390){
    const rail=focus.locator('.plm-rail')
    await expect(rail.locator('img')).toHaveCount(6)
    expect(await rail.evaluate(el=>[...el.children].filter(tile=>tile.offsetLeft+tile.offsetWidth<=el.clientWidth+1).length)).toBe(4)
    await rail.getByRole('button',{name:/切换至 460002/}).click()
  }else{
    await focus.getByRole('button',{name:'下一单'}).click()
    const image=await focus.locator('.plm-hero').boundingBox()
    expect(image.x+image.width).toBeLessThan((await focus.locator('.plm-data').boundingBox()).x)
  }
  await expect(focus.locator('.plm-title strong')).toHaveText('460002')
  await expect(focus).toContainText('451 件')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
  await page.screenshot({path:testInfo.outputPath('plating-'+width+'.png')})
  const original = page.waitForRequest(req=>req.url().includes('/artwork?') && new URL(req.url()).searchParams.get('full')==='true')
  await focus.getByRole('button',{name:'放大当前图稿'}).click()
  expect((await original).url()).toContain(mobile?'/102/artwork':'/460002/artwork')
  const preview=page.getByRole('dialog',{name:'订单图稿'})
  await expect(preview.locator('img')).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(preview).toBeHidden()
  await focus.locator('.plm-start').click()
  const dialog=page.getByRole('dialog',{name:mobile?'接收':'回货质检',exact:true})
  await expect(dialog).toContainText('460002')
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await page.getByLabel(mobile?'流水号或订单号':'搜索电镀待办').fill('460005')
  if(!mobile)await page.getByRole('button',{name:'查找',exact:true}).click()
  await expect(focus.locator('.plm-title strong')).toHaveText('460005')
  await expect(focus.locator('.plm-rail button')).toHaveCount(1)
  await page.getByRole('button',{name:'返回列表',exact:true}).click()
  await expect(focus).toBeHidden()
  await expect(queue.first()).toContainText('460005')
  await expect(toggle).toBeVisible()
})

async function mockGalleryTasks(page,tasks){
  await backend(page,{permissions:['mes:plating:manage']})
  const writes=[]
  await page.route('**/prod-api/mes/stage-handoffs/plating-orders?**',route=>route.fulfill({json:{code:200,data:{rows:[],total:0}}}))
  await page.route('**/prod-api/mes/plating/**',route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.split('/plating/')[1]
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(path==='scope')return ok({stageKeys:['BEFORE','AFTER']})
    if(path==='tasks')return ok({sections:[{stageKey:'BEFORE',lane:'INSPECTION',total:tasks.length,rows:tasks.map(row=>({returnId:row.returnId,lines:[row],supplierName:'测试厂'}))}]})
    if(path==='mobile/tasks')return ok({rows:tasks,total:tasks.length,pageSize:100})
    if(path.endsWith('/artworks'))return ok([{artworkId:1}])
    if(path.endsWith('/artwork'))return route.fulfill({contentType:'image/svg+xml',body:'<svg viewBox="0 0 120 120" xmlns="http://www.w3.org/2000/svg"><circle cx="60" cy="60" r="51" fill="#075744"/></svg>'})
    if(/^mobile\/orders\/\d+$/.test(path))return ok({rows:tasks.filter(row=>row.workorderId===Number(path.split('/').at(-1))),batches:[],records:[]})
    if(req.method()==='POST'&&(path==='mobile/intake'||/^returns\/\d+\/inspect$/.test(path)||/^dispatches\/\d+\/returns$/.test(path))){writes.push({path,body:req.postDataJSON()});return ok({})}
    return route.fallback()
  })
  return writes
}

test('同一来源两次外发的图稿标明各自批次，切换后只登记第二笔回货',async({page})=>{
  test.skip(process.env.VITE_ENABLE_PLATING_MOBILE!=='true','需要启用分批电镀')
  await page.setViewportSize({width:390,height:844})
  const tasks=[1,2].map(n=>({workorderId:101,serialNo:'460101',orderNo:'W-101',stageId:201,stageKey:'BEFORE',sourceBatch:'ST-01',
    batchNo:n,dispatchId:500+n,dispatchNo:'D-'+n,dispatchLineId:700+n,quantity:n===1?81:37,
    platingColor:'亮金',supplierName:'测试厂',key:'RETURN-'+(700+n),lane:'RETURN',reviewVersion:'r-'+n}))
  const writes=await mockGalleryTasks(page,tasks)
  await login(page,'/plating?workbench=mobile')
  await page.getByRole('button',{name:'单笔查看',exact:true}).click()
  const focus=page.getByRole('region',{name:'当前电镀任务'})
  await focus.getByRole('button',{name:'放大当前图稿'}).click()
  const gallery=page.getByRole('dialog',{name:'订单图稿'})
  for(const n of [1,2]){
    if(n===2)await gallery.getByRole('button',{name:'下一张'}).click()
    await expect(gallery.getByRole('heading')).toContainText(`460101 · 第 ${n} 批 · 外发明细 #${700+n} · 外发单 D-${n} · 批次 ST-01`)
    await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  }
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(focus).toContainText('外发单 D-2')
  await focus.locator('.plm-start').click()
  const dialog=page.getByRole('dialog',{name:'回货',exact:true})
  await expect(dialog.getByLabel('本次件数')).toHaveValue('37')
  expect(writes).toHaveLength(0)
  await dialog.getByRole('button',{name:'确认回货 37 件'}).click()
  await expect(page.locator('.smart-review')).toContainText('D-2')
  await page.keyboard.press('Enter')
  await page.getByRole('button',{name:'返回修改'}).click()
  expect(writes).toHaveLength(0)
  await dialog.getByLabel('本次件数').fill('17')
  await dialog.getByRole('button',{name:'确认回货 17 件'}).click()
  await expect(page.locator('.smart-review')).toContainText('剩余 20 件')
  await page.locator('.smart-review .commit').click()
  await expect.poll(()=>writes.length).toBe(1)
  expect(writes[0]).toMatchObject({path:'dispatches/502/returns',body:{lines:[{dispatchLineId:702,sourceBatch:'ST-01',quantity:17,reviewVersion:'r-2'}]}})
})

for(const mobileWorkbench of [false,true])test(`电镀图稿跨批次后${mobileWorkbench?'分批接收':'标准质检'}只提交目标批次`,async({page})=>{
  test.skip(!mobileWorkbench && mobile,'标准质检需要标准电镀首页')
  test.skip(mobileWorkbench && process.env.VITE_ENABLE_PLATING_MOBILE!=='true','需要启用分批电镀')
  await page.setViewportSize({width:1024,height:800})
  const tasks=[101,102].map((id,i)=>({workorderId:id,serialNo:'46010'+(i+1),orderNo:'W-'+id,stageId:201+i,stageVersion:6+i,attemptNo:i+1,stageKey:'BEFORE',sourceBatch:'SOURCE-'+id,
    batchKind:'BULK',quantity:i?37:81,platingColor:'亮金',supplierName:'测试厂',returnId:id+1000,returnLineId:id+2000,dispatchLineId:id+3000,
    reviewVersion:'i-'+id,pendingInspectionQuantity:i?37:81,key:'receive-'+id,lane:'RECEIVE'}))
  const writes=await mockGalleryTasks(page,tasks)
  await login(page,mobileWorkbench?'/plating?workbench=mobile':'/plating')
  const focus=page.getByRole('region',{name:'当前电镀任务'})
  await page.getByRole('button',{name:'单笔查看',exact:true}).click()
  await expect(focus.locator('.plm-title strong')).toHaveText('460101')
  await focus.getByRole('button',{name:'放大当前图稿'}).click()
  const gallery=page.getByRole('dialog',{name:'订单图稿'})
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'下一张'}).click()
  await expect(gallery.getByRole('heading')).toContainText('460102')
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(focus.locator('.plm-title strong')).toHaveText('460102')
  await focus.locator('.plm-start').click()
  expect(writes).toHaveLength(0)
  if(mobileWorkbench){
    const dialog=page.getByRole('dialog',{name:'接收',exact:true})
    await expect(dialog).toContainText('460102')
    await dialog.getByRole('button',{name:'仅接收'}).click()
    await dialog.getByRole('button',{name:'确认接收 37 件'}).click()
    await expect.poll(()=>writes.length).toBe(1)
    expect(writes[0]).toMatchObject({path:'mobile/intake',body:{workorderId:102,stageId:202,stageVersion:7,attemptNo:2,sourceBatch:'SOURCE-102',quantity:37,decision:'ACCEPT'}})
  }else{
    const dialog=page.getByRole('dialog',{name:'回货质检',exact:true})
    await expect(dialog).toContainText('460102')
    await dialog.getByRole('spinbutton',{name:'不合格',exact:true}).fill('2')
    await expect(dialog.getByRole('spinbutton',{name:'合格',exact:true})).toHaveValue('35')
    await dialog.getByLabel('不合格原因').fill('色差')
    await dialog.getByRole('button',{name:'保存质检结果',exact:true}).click()
    await page.locator('.smart-review .commit').click()
    await expect.poll(()=>writes.length).toBe(1)
    expect(writes[0]).toMatchObject({path:'returns/1102/inspect',body:{lines:[{returnLineId:2102,quantity:37,qualifiedQuantity:35,replateQuantity:2,defectQuantity:0}]}})
  }
})

test('旧单图区分无原图、无权和缩略图异常，重试与查看原图只操作所选批次',async({page},testInfo)=>{
  await page.setViewportSize({width:360,height:820})
  const writes=await mockGalleryTasks(page,orders)
  const requests=[]
  const attempts=new Map()
  await page.route('**/prod-api/mes/plating/**/artwork*',route=>{
    const url=new URL(route.request().url())
    const key=url.pathname.split('/').at(-2)
    const index=orders.findIndex(o=>String(mobile?o.workorderId:o.serialNo)===key)+1
    const list=url.pathname.endsWith('/artworks')
    const full=url.searchParams.get('full')==='true'
    requests.push({index,list,full})
    const fail=code=>route.fulfill({json:{code,msg:code===404?'暂无图稿':'读取异常'}})
    const image=()=>route.fulfill({contentType:'image/svg+xml',body:'<svg viewBox="0 0 40 40" xmlns="http://www.w3.org/2000/svg"><circle cx="20" cy="20" r="15" fill="green"/></svg>'})
    if(list){
      if(index===6)return fail(404)
      return route.fulfill({json:{code:200,data:index===1?[]:[{artworkId:index}]}})
    }
    if(full)return image()
    attempts.set(index,(attempts.get(index)||0)+1)
    if([1,4,6].includes(index))return fail(404)
    if(index===2)return route.fulfill({status:403})
    if(index===3&&attempts.get(index)===1)return route.abort('connectionreset')
    if(index===5&&attempts.get(index)===1)return route.fulfill({contentType:'image/png',body:'invalid'})
    return image()
  })
  await login(page,'/plating')
  const queue=page.locator(mobile?'.plm-line':'.task-order')
  const row=n=>queue.filter({hasText:'46000'+n})
  const thumb=n=>row(n).locator('.plate-art')
  await expect(thumb(1)).toHaveText('暂无原图')
  await expect(thumb(1)).toBeDisabled()
  await expect(row(1)).toContainText('请开单员核对并补传图稿')
  await expect(thumb(2)).toBeDisabled()
  await expect(row(2)).toContainText('请联系主管核对授权')
  for(const n of [3,5,6]){
    await expect(thumb(n)).toHaveText('读取失败')
    await expect(thumb(n)).toBeEnabled()
    await expect(row(n)).not.toContainText('暂无原图')
  }
  await expect(thumb(4)).toHaveText('查看原图')
  expect(requests.filter(req=>req.list).map(req=>req.index).sort()).toEqual([1,4,6])
  expect(requests.some(req=>req.full)).toBe(false)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('plating-art-360.png'),fullPage:true})
  await thumb(5).click()
  await expect(thumb(5).locator('img')).toBeVisible()
  await page.getByRole('button',{name:'单笔查看',exact:true}).click()
  const focus=page.getByRole('region',{name:'当前电镀任务'})
  const tile=n=>focus.getByRole('button',{name:new RegExp('切换至 46000'+n)})
  const hero=focus.locator('.plm-hero')
  await expect(hero).toBeDisabled()
  await expect(hero).toContainText('暂无原图')
  await expect(tile(1)).toContainText('暂无原图')
  await tile(2).click()
  await expect(hero).toBeDisabled()
  await expect(hero).toContainText('无权查看')
  await expect(focus).toContainText('请联系主管核对授权')
  await expect(focus.getByRole('button',{name:'放大当前图稿'})).toHaveCount(0)
  await tile(3).click()
  await expect(hero).toContainText('读取失败')
  await hero.click()
  await expect(hero.locator('img')).toBeVisible()
  await expect(focus.locator('.plm-title strong')).toHaveText('460003')
  expect(attempts.get(3)).toBe(2)
  expect(attempts.get(2)).toBe(1)
  expect(requests.some(req=>req.full)).toBe(false)
  await hero.click()
  const gallery=page.getByRole('dialog',{name:'订单图稿'})
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await expect(gallery.getByRole('heading')).toContainText('460003')
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(focus.locator('.plm-title strong')).toHaveText('460003')
  expect(requests.filter(req=>req.index===2)).toHaveLength(1)
  await tile(4).click()
  await expect(hero).toContainText('查看原图')
  await hero.click()
  await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
  await expect(gallery.getByRole('heading')).toContainText('460004')
  await gallery.getByRole('button',{name:'关闭'}).click()
  await expect(focus.locator('.plm-title strong')).toHaveText('460004')
  expect(requests.filter(req=>req.full).map(req=>req.index)).toEqual([3,4])
  expect(writes).toEqual([])
})

test('仅有交接签收权限的岗位仍可核对实数，零图稿请求',async({page})=>{
  await page.setViewportSize({width:360,height:820})
  await backend(page,{permissions:['badge:flow:receive']})
  const artwork=[]
  await page.route('**/prod-api/mes/plating/**',route=>{
    const path=new URL(route.request().url()).pathname
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(path.endsWith('/tasks'))return ok({sections:[{stageKey:'BEFORE',lane:'HANDOFF',total:1,
      rows:[{canReceive:true,nextReceiverId:7,lines:[{...orders[0],handoffLineId:15,receivedQuantity:null}]}]}]})
    if(/\/artworks?$/.test(path))artwork.push(path)
    return ok({rows:[],total:0})
  })
  await login(page,'/plating')
  const row=page.locator('.task-order')
  await expect(row).toContainText('无图稿查看权限')
  await expect(row.getByRole('button',{name:'确认接收实数'})).toBeEnabled()
  await expect(row.locator('.plate-art')).toHaveCount(0)
  await expect(page.getByRole('button',{name:'单笔查看'})).toHaveCount(0)
  expect(artwork).toEqual([])
})

test('320 像素旧单详情和接收抽屉的缺图原因与补传提示完整可见',async({page},testInfo)=>{
  test.skip(process.env.VITE_ENABLE_PLATING_MOBILE!=='true','需要启用分批电镀')
  await page.setViewportSize({width:320,height:720})
  const writes=await mockGalleryTasks(page,orders)
  await page.route('**/prod-api/mes/plating/mobile/orders/101/artwork*',route=>{
    const url=new URL(route.request().url())
    if(url.pathname.endsWith('/artworks'))return route.fulfill({json:{code:200,data:[]}})
    expect(url.searchParams.get('full')).toBe('false')
    return route.fulfill({status:404})
  })
  await login(page,'/plating?workbench=mobile')
  await page.getByRole('button',{name:'查看 460001 订单详情',exact:true}).click()
  const checkNotice=async button=>{
    await expect(button).toBeDisabled()
    const reason=button.locator('.action-reason')
    await expect(reason).toContainText('暂无原图')
    await expect(reason).toContainText('请开单员补传')
    expect(await reason.evaluate(el=>{
      const box=el.parentElement.getBoundingClientRect(),text=el.getBoundingClientRect()
      return text.left>=box.left&&text.right<=box.right&&text.top>=box.top&&text.bottom<=box.bottom&&
        el.scrollWidth<=el.clientWidth&&el.scrollHeight<=el.clientHeight
    })).toBe(true)
  }
  await checkNotice(page.locator('.plm-detail .plate-art'))
  await page.locator('.plm-detail button.plm-main').click()
  const dialog=page.getByRole('dialog',{name:'接收',exact:true})
  const art=dialog.locator('.identity .plate-art')
  await checkNotice(art)
  await expect(art).toHaveCSS('width','80px')
  await expect(art).toHaveCSS('height','80px')
  await page.screenshot({path:testInfo.outputPath('plating-art-sheet-320.png')})
  expect(writes).toEqual([])
})
