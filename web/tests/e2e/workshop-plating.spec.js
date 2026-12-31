import {expect,test} from '@playwright/test'
import {backend,login} from './fixtures'
import {destination} from '../../src/workshop'

test.use({viewport:{width:375,height:812},serviceWorkers:'block'})

const serialNo='406012'
const target={handoffId:43,handoffLineId:1003,workorderId:90,serialNo,quantity:27,sourceBatch:'原交接批次'}
function link(kind,refId,code='FORGEFLOW-N008'){
  const {name,query}=destination({kind,refId,code,serialNo,orderId:90,handoffLineId:1003},()=>true)
  return '/'+name+'?'+new URLSearchParams(query)
}
async function open(page,path,rows,{permissions=['mes:plating:manage'],conflict=false,stageKeys=['BEFORE','AFTER']}={}){
  await backend(page,{permissions})
  const posts=[],reads=[]
  await page.route('**/prod-api/mes/plating/**',route=>{
    const request=route.request()
    const url=new URL(request.url())
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(request.method()==='POST'){
      posts.push({path:url.pathname,body:request.postDataJSON()})
      rows=[]
      return conflict?route.fulfill({json:{code:409,msg:'原记录已变化，请核实。'}}):ok({})
    }
    if(url.pathname.endsWith('/assigned-receipts'))return ok({rows})
    if(url.pathname.endsWith('/scope'))return ok({stageKeys})
    if(url.pathname.endsWith('/workbench')){
      const query=Object.fromEntries(url.searchParams)
      reads.push(query)
      const pageNum=Number(query.pageNum)
      return ok({rows:rows.slice(pageNum-1,pageNum),total:rows.length,pageSize:1,pageNum})
    }
    return route.fallback()
  })
  await login(page,path)
  return {posts,reads}
}

test('签收仅显示原交接单和指定行，同号其他批次不能代签',async({page})=>{
  const {posts}=await open(page,link('RECEIPT',43),[
    {...target,handoffId:42,handoffLineId:1001,sourceBatch:'其他交接单'},
    {...target,handoffLineId:1002,sourceBatch:'同单另一行'},target
  ],{permissions:['badge:flow:receive']})
  const inbox=page.getByRole('region',{name:'电镀待签收'})
  await expect(inbox.locator('.incoming-row')).toHaveCount(1)
  await expect(inbox).toContainText('原交接批次')
  await inbox.getByRole('button',{name:'核对签收'}).click()
  await page.getByLabel('实收件数').fill('27')
  await page.getByRole('button',{name:'确认实收'}).click()
  await expect(inbox).toContainText('H-1003 已签收，实收 27 件')
  expect(posts).toEqual([{path:'/prod-api/mes/plating/handoffs/43/confirm',
    body:{operationId:expect.any(String),lines:[{handoffLineId:1003,receivedQuantity:27}]}}])
})

test('已改派的签收链接不切换到其他交接单',async({page})=>{
  const {posts}=await open(page,link('RECEIPT',43),[{...target,handoffId:44},{...target,workorderId:91}],
    {permissions:['badge:flow:receive']})
  await expect(page.getByRole('alert')).toContainText('已改派')
  await expect(page.getByRole('button',{name:'核对签收'})).toHaveCount(0)
  expect(posts).toHaveLength(0)
})

test('车间少收核对在电镀后跨页匹配原交接明细，提交冲突关闭旧表单',async({page})=>{
  const line={...target,dispatchId:51,receivedQuantity:25,handoffReviewQuantity:2}
  const {reads,posts}=await open(page,link('DIFFERENCE',1003,'FORGEFLOW-N009'),
    [{...line,handoffLineId:1002},line],{conflict:true})
  const card=page.locator('.plating-card')
  await expect(card).toHaveCount(1)
  await expect(card).toContainText('H-1003')
  expect(reads.at(-1)).toMatchObject({stageKey:'AFTER',lane:'HANDOFF_REVIEW',search:serialNo,pageNum:'2'})
  await card.getByRole('button',{name:'记录差额核对'}).click()
  await page.getByLabel('核对记录',{exact:true}).fill('现场核对少两件')
  await page.getByRole('button',{name:'保存核对记录'}).click()
  await expect(page.getByText('原记录已变化，请核实。')).toBeVisible()
  await expect(page.getByRole('button',{name:'保存核对记录'})).toHaveCount(0)
  await expect(card).toHaveCount(0)
  expect(posts).toEqual([{path:'/prod-api/mes/plating/handoff-lines/1003/review',
    body:{operationId:expect.any(String),note:'现场核对少两件'}}])
})

test('电镀挂起件按原检验记录定位，未显示同单其他质检记录',async({page})=>{
  const item={serialNo,dispatchId:71,inspectionId:16,defectQuantity:2,quantity:17,remark:'本批烧焦',receivedAt:'2026-12-16T08:41:19'}
  const {reads}=await open(page,link('DEFECT',16),[{...item,inspectionId:9,remark:'其他批次'},item])
  await expect(page.getByText('电镀前 · 质检记录 16')).toBeVisible()
  await expect(page.getByText(/回厂 2026-12-16 08:41/)).toBeVisible()
  expect((await page.locator('.plating-list > li').boundingBox()).width).toBeGreaterThan(300)
  await expect(page.getByText(/本批烧焦/)).toBeVisible()
  await expect(page.getByText(/其他批次/)).toHaveCount(0)
  expect(reads.at(-1)).toMatchObject({stageKey:'BEFORE',lane:'EXCEPTION',search:serialNo,pageNum:'2'})
})

test('车间首次未回只提交指定外发明细',async({page})=>{
  const line={serialNo,dispatchLineId:12,dispatchId:51,dispatchNo:'DP-51',sentQuantity:27,returnedQuantity:23,pendingReturnQuantity:4}
  const {reads,posts}=await open(page,link('SHORTAGE',12),[{...line,dispatchLineId:11},line])
  const card=page.locator('.plating-card')
  await expect(card).toHaveCount(1)
  await expect(card).toContainText('外发明细 12')
  expect(reads.at(-1)).toMatchObject({stageKey:'BEFORE',lane:'SHORTAGE',search:serialNo,pageNum:'2'})
  await card.getByRole('button',{name:'处理短少'}).click()
  await page.getByLabel('已确认供应商无法补回').check()
  await page.getByPlaceholder('记录确认情况和处理原因').fill('已核对供应商')
  await page.getByRole('button',{name:'提交短少处理'}).click()
  await expect(page.getByText(/操作已记账/)).toBeVisible()
  expect(posts).toEqual([{path:'/prod-api/mes/plating/dispatches/51/shortage-resolution',
    body:{operationId:expect.any(String),dispatchLineId:12,resolutionType:'REMAKE',confirmedNoMoreSupply:true,reason:'已核对供应商'}}])
})

test('无该阶段权限时不查异常明细，不显示其他批次',async({page})=>{
  const {posts,reads}=await open(page,link('SHORTAGE',12),[{serialNo,dispatchLineId:12}],{stageKeys:['AFTER']})
  await expect(page.getByRole('alert')).toContainText('无权处理该阶段')
  await expect(page.locator('.plating-card')).toHaveCount(0)
  expect([...reads,...posts]).toHaveLength(0)
})

test('其他交接单签收结果未确认时，当前链接不能重试另一笔签收',async({page})=>{
  await page.addInitScript(()=>sessionStorage.setItem('forgeflow-v3-operation:7:assigned-plating-confirm',JSON.stringify({
    url:'/mes/plating/handoffs/40/confirm',body:{operationId:'previous',lines:[{handoffLineId:1002,receivedQuantity:3}]}
  })))
  const {posts}=await open(page,link('RECEIPT',43),[target],{permissions:['badge:flow:receive']})
  await expect(page.getByRole('button',{name:'核对签收'})).toBeDisabled()
  await expect(page.getByRole('button',{name:'重试原签收'})).toHaveCount(0)
  await expect(page.getByText(/上一笔签收结果未确认/)).toBeVisible()
  expect(posts).toHaveLength(0)
})

test('同一外发单其他行有未确认请求时，不在指定明细重试',async({page})=>{
  await page.addInitScript(()=>sessionStorage.setItem('forgeflow-v3-operation:7:plating-submission',JSON.stringify({
    url:'/mes/plating/dispatches/51/shortage-resolution',body:{operationId:'previous',dispatchLineId:11}
  })))
  const {posts}=await open(page,link('SHORTAGE',12),[{serialNo,dispatchLineId:12,dispatchId:51,pendingReturnQuantity:4}])
  await expect(page.getByRole('button',{name:'处理短少'})).toBeDisabled()
  await expect(page.getByRole('button',{name:'重试原提交'})).toHaveCount(0)
  await expect(page.getByText(/核对上一笔记录后重试/)).toBeVisible()
  expect(posts).toHaveLength(0)
})

test('指定交接明细原请求重试保留编号，冲突后不可重复提交',async({page})=>{
  await page.addInitScript(()=>sessionStorage.setItem('forgeflow-v3-operation:7:plating-submission',JSON.stringify({
    url:'/mes/plating/handoff-lines/1003/review',body:{operationId:'previous',note:'现场核对少两件'}
  })))
  const {posts}=await open(page,link('DIFFERENCE',1003),[target],{conflict:true})
  const retry=page.getByRole('button',{name:'重试原提交'})
  await retry.click()
  await expect(page.getByText('原记录已变化，请核实。')).toBeVisible()
  await expect(retry).toHaveCount(0)
  await expect(page.locator('.plating-card')).toHaveCount(0)
  expect(posts).toEqual([{path:'/prod-api/mes/plating/handoff-lines/1003/review',
    body:{operationId:'previous',note:'现场核对少两件'}}])
})
