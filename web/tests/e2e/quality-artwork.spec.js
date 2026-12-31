import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'
import { sample } from './shipping-photos'

const ok=(route,data)=>route.fulfill({json:{code:200,data}})
const button=(page,name)=>page.getByRole('button',{name,exact:true})
const base='/prod-api/mes/quality/artwork'
const rule={scope:'current-lot',ruleId:10,phase:'BULK',revision:2,artworkId:73,designNo:'D-2',
  productName:'合成徽章',craft:'烤漆',items:[{name:'颜色',standard:'按核定色号'},{name:'位置',standard:'按核定左缘位置'}]}
const stage={stageId:15,attemptNo:2,code:'FORGEFLOW-N005',name:'冲压品检'}
test.use({viewport:{width:360,height:800},hasTouch:true,isMobile:true})

test('主管精确查单，看到换版提示后逐项核实并保存当前版本',async({page})=>{
  await backend(page)
  await page.route('**/prod-api/mes/quality/center**',r=>ok(r,{manager:true,policies:[],rows:[],pageSize:30,total:0,stats:[],reasons:[]}))
  const records=[]
  await page.route('**'+base+'**',r=>{
    if(r.request().method()==='POST'){
      records.push(r.request().postDataJSON())
      return ok(r,{ruleId:11})
    }
    expect(new URL(r.request().url()).searchParams.get('query')).toBe('100001')
    return ok(r,{...rule,serialNo:'100001',orderNo:'WO-100001',orderId:100,originals:[{artworkId:73}],
      stages:[{...stage,enabled:true,artworkId:55,review:true,items:rule.items,snapshot:'version2'}],history:[]})
  })
  await login(page,'/quality')
  await button(page,'质检设置').click()
  await page.getByLabel('图稿质检工单号或流水号').fill('100001')
  await button(page,'核对图稿').click()
  await page.getByLabel('检查工序').selectOption('15')
  await expect(page.getByText(/原稿 #55 的检查标准/)).toBeVisible()
  await button(page,'＋尺寸').click()
  await expect(button(page,'保存本工序检查项')).toBeDisabled()
  await expect(page.getByText(/补齐第 3 项/)).toBeVisible()
  await page.getByLabel('第3项标准').fill('核对厚度')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await button(page,'保存本工序检查项').click()
  await expect(page.getByText(/检查项已保存/)).toBeVisible()
  expect(records).toEqual([{orderId:100,stageId:15,artworkId:73,snapshot:'version2',enabled:true,operationId:expect.any(String),
    items:[...rule.items,{name:'尺寸',standard:'核对厚度'}]}])
})

test('本批检查原图标记与证据照片同时送出，整批合格不会代替检查项',async({page})=>{
  await backend(page,{permissions:['mes:route:inspect']})
  const path='/mes/routes/orders/100/lots'
  const lot={...stage,lotId:25,batchNo:'B25',quantity:10,state:'WAIT_CHECK',actions:['CHECK'],canRead:true,artCheck:rule}
  const order={...stage,workorderId:100,serialNo:'100001',designNo:'D-2',quantity:10,required:10,material:'铁',
    version:7,revision:2,phase:'BULK',steps:[stage],lots:[lot],issues:[],actions:[],totals:{planned:10,produced:10,open:10},
    artworkUrl:path+'/artwork'}
  const posts=[]
  await page.route('**/prod-api'+path,r=>{
    if(r.request().method()==='GET')return ok(r,order)
    const payload=r.request().postDataJSON()
    posts.push(payload)
    order.version=8
    order.lots=[]
    return ok(r,{operationId:payload.operationId,workorderId:100,serialNo:'100001',time:'2026-12-30T14:12:00',
      stageId:15,lotId:30,quantity:10,version:8,action:'CHECK'})
  })
  await page.route('**/prod-api'+path+'/artwork',r=>r.fulfill({contentType:'image/png',body:sample}))
  await page.route('**/prod-api'+path+'/photos',r=>ok(r,{photoId:54,contentUrl:path+'/photos/54'}))
  await page.route('**/prod-api'+path+'/photos/54',r=>r.fulfill({contentType:'image/png',body:sample}))
  await login(page,'/lots?id=100')
  await button(page,'提交专检').click()
  const dialog=page.getByRole('dialog')
  await button(dialog,'整批 10 件合格').click()
  const submit=button(dialog,'确认提交专检')
  await expect(submit).toBeDisabled()
  await expect(dialog.getByText(/请核对「颜色」/)).toBeVisible()
  await button(dialog,'颜色合格').click()
  await button(dialog,'位置不良').click()
  const image=dialog.getByAltText('当前版本图稿')
  await image.tap()
  await expect(dialog.locator('.pin')).toHaveText('2')
  await dialog.getByLabel('合格数',{exact:true}).fill('9')
  await dialog.getByLabel('不良数',{exact:true}).fill('1')
  await dialog.getByLabel('位置标注说明').fill('中心偏移')
  await dialog.getByLabel('办理说明').fill('位置不良')
  await expect(submit).toBeDisabled()
  await dialog.getByLabel('选择专检照片').setInputFiles({name:'evidence.png',mimeType:'image/png',buffer:sample})
  await button(dialog,'上传专检照片').click()
  await expect(submit).toBeEnabled()
  expect(await dialog.evaluate(e=>e.scrollWidth<=e.clientWidth+1)).toBe(true)
  await submit.click()
  await expect.poll(()=>posts.length).toBe(1)
  const {artCheck,photoId,lotId}=posts[0]
  expect([photoId,lotId]).toEqual([54,25])
  expect(artCheck).toMatchObject({scope:rule.scope,verdicts:[{item:0,pass:true},{item:1,pass:false,note:'中心偏移'}]})
  for(const axis of ['x','y'])expect(Math.abs(artCheck.verdicts[1][axis]-5000)).toBeLessThan(100)
})

test('主管复核历史标注时使用记录原图，旧版不能替代当前检查',async({page})=>{
  await backend(page)
  await page.route('**/prod-api/mes/quality/center**',r=>ok(r,{manager:true,policies:[],rows:[],pageSize:30,total:0,stats:[],reasons:[]}))
  const record={...rule,artworkId:44,revision:1,verdicts:[{item:0,pass:false,x:2300,y:3700,note:'颜色不同'},{item:1,pass:true}]}
  await page.route('**'+base+'**',r=>ok(r,{...rule,orderId:100,serialNo:'100001',orderNo:'WO-100001',canRead:true,
    stages:[],originals:[{artworkId:73}],history:[{id:8,stageName:'冲压品检',batchKey:'B25',attemptNo:1,roundNo:1,
      quantity:10,rejected:2,artCheck:record}]}))
  await page.route('**/prod-api/mes/orders/100/artworks/44/content',r=>r.fulfill({contentType:'image/png',body:sample}))
  await login(page,'/quality')
  await button(page,'质检设置').click()
  await page.getByLabel('图稿质检工单号或流水号').fill('100001')
  await button(page,'核对图稿').click()
  await page.getByText(/本单最近 1 笔图稿检查/).click()
  await button(page,'在原稿上查看标记').click()
  const pin=page.locator('.art-board .pin')
  await expect(pin).toBeVisible()
  expect(await pin.evaluate(el=>[el.style.left,el.style.top])).toEqual(['23%','37%'])
  await expect(page.locator('.quality-art')).toContainText('第 1 版')
  await expect(button(page,'颜色合格')).toHaveCount(0)
})

test('原工序 460 票据携带当前检查项，全部逐项确认才重放报工',async({page})=>{
  const state=await backend(page)
  state.qualityConfirmation=true
  state.order.currentStage.stageStatus='IN_PROGRESS'
  let sent=0
  const checks=[]
  await page.route('**/badge/flow/**/complete',r=>{
    if(++sent!==1)return r.fallback()
    return r.fulfill({json:{code:460,data:{ticket:'test-ticket',checkKey:'batch',orderNo:'WO-TEST',serialNo:'100001',
      stageId:1,stageName:'制模',mode:'SELF',quantity:12,batchKey:'S1',targets:[],artCheck:{...rule,phase:'LEGACY'}}}})
  })
  await page.route('**'+base+'/original',r=>{
    expect(r.request().postDataJSON()).toEqual({ticket:'test-ticket'})
    return r.fulfill({contentType:'image/png',body:sample})
  })
  await page.route('**/mes/quality/checks',async r=>{
    const req=r.request()
    const data=await new Response(req.postDataBuffer(),{headers:{'Content-Type':req.headers()['content-type']}}).formData()
    checks.push(JSON.parse(data.get('artCheck')))
    return ok(r,{passed:true})
  })
  await login(page,'/orders/100?tab=progress')
  await button(page,'质检并完成本部门').click()
  const submit=button(page,'全部合格并继续')
  await button(page,'颜色合格').click()
  await expect(submit).toBeDisabled()
  await button(page,'位置合格').click()
  await submit.click()
  await expect.poll(()=>sent).toBe(2)
  expect(checks).toEqual([{scope:rule.scope,verdicts:[{item:0,pass:true},{item:1,pass:true}]}])
})
