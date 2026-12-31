import { expect, test } from '@playwright/test'
import { backend, fillIdentity, login } from './fixtures'

const prefix='**/prod-api/mes/orders'
const send=(route,data)=>route.fulfill({json:{code:200,data}})
test('同号回执只匹配原单，入单资料和暂存图稿留在本机',async({page})=>{
  await backend(page)
  const writes=[]
  await page.route(prefix,route=>{
    if(route.request().method()!=='POST')return route.fallback()
    const body=route.request().postDataJSON()
    writes.push(body)
    return send(route,{workorderId:100,serialNo:'100001',intakeReceipt:{outcome:'MATCHED',receiptId:91,workorderId:100,operationId:body.createOperationId}})
  })
  await login(page,'/orders/new')
  await page.getByLabel('产品',{exact:true}).fill('同号回执')
  await fillIdentity(page)
  await page.getByRole('button',{name:'确认创建',exact:true}).click()
  await expect(page.getByText(/已匹配原单 100001/)).toBeVisible()
  await expect(page.getByRole('link',{name:'核对原单'})).toHaveAttribute('href','/orders/100?tab=sheet')
  expect(writes).toHaveLength(1)
  expect(await page.evaluate(()=>!!sessionStorage.getItem('forgeflow-order-draft:7'))).toBe(true)
  await page.getByLabel('生产流水号',{exact:true}).fill('100002')
  await expect(page.getByRole('link',{name:'核对原单'})).toHaveCount(0)
})
test('入单回执不一致时冻结请求，按原号重查后再打开订单',async({page})=>{
  await backend(page)
  const writes=[]
  await page.route(prefix,route=>{
    if(route.request().method()!=='POST')return route.fallback()
    const body=route.request().postDataJSON()
    writes.push(body)
    return send(route,{workorderId:100,serialNo:'100001',intakeReceipt:{outcome:'CREATED',receiptId:91,workorderId:100,
      operationId:writes.length===1?'unrelated':body.createOperationId}})
  })
  await login(page,'/orders/new')
  await page.getByLabel('产品',{exact:true}).fill('回执核对')
  await fillIdentity(page)
  await page.getByRole('button',{name:'确认创建',exact:true}).click()
  await expect(page.getByText(/入单回执与本次提交不符/)).toBeVisible()
  await expect(page.getByLabel('生产流水号',{exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'重试原建单请求'}).click()
  await expect(page).toHaveURL(/orders\/100\?tab=sheet/)
  expect(writes[1]).toEqual(writes[0])
})
test('手机可按批次查入单异常、核对审批及回执，不越权泄露其他行',async({page})=>{
  await page.setViewportSize({width:320,height:710})
  await backend(page)
  const queries=[]
  await page.route(prefix+'/intake/receipts**',route=>{
    const query=Object.fromEntries(new URL(route.request().url()).searchParams)
    queries.push(query)
    if(query.batchId==='77')return route.fulfill({json:{code:403,msg:'无权查看本批次'}})
    const rows=[{receiptId:18,workorderId:100,serialNo:'128',actor:7,source:'EXCEL',batchId:20,rowNo:2,sheetName:'开单',
      outcome:'REVIEW',issue:'数量、交期需核对',reviewStatus:'REJECTED',decidedBy:8,lastAction:'reject'},
      {receiptId:19,actor:7,source:'EXCEL',batchId:20,rowNo:3,sheetName:'开单',outcome:'PARSE_ERROR',issue:'流水号无效'}]
    return send(route,{rows:query.review==='true'?rows.slice(1):rows,more:false})
  })
  await login(page,'/orders')
  await page.getByRole('button',{name:'入单回执'}).click()
  const dialog=page.getByRole('dialog',{name:'入单回执'})
  await expect(dialog).toContainText('已驳回变更')
  await expect(dialog).toContainText('审核人 #8')
  await expect(dialog).toContainText('批次 20 · 开单 第 3 行')
  await dialog.getByLabel('导入批次号').fill('20')
  await dialog.getByRole('checkbox').check()
  await expect(dialog).toContainText('解析异常')
  await expect(dialog).not.toContainText('已驳回变更')
  expect(queries.at(-1)).toEqual({batchId:'20',review:'true'})
  await dialog.getByLabel('导入批次号').fill('77')
  await dialog.getByRole('button',{name:'查询回执'}).click()
  await expect(dialog.getByRole('alert')).toContainText('无权查看')
  await expect(dialog).not.toContainText('流水号无效')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
})
test('只有普通列表权限的账号不请求入单回执',async({page})=>{
  const state=await backend(page,{permissions:['mes:pro:workorder:list']})
  await login(page,'/orders')
  await expect(page.getByRole('heading',{name:'订单列表'})).toBeVisible()
  await expect(page.getByRole('button',{name:'入单回执'})).toHaveCount(0)
  expect(state.requests.some(item=>item.path.includes('/intake/'))).toBe(false)
})

test('整表原件按经办人手动下载，旧来源缺原件和其他人回执不显示下载',async({page})=>{
  await backend(page,{permissions:['mes:pro:workorder:list','mes:pro:workorder:add','mes:order:approve']})
  const raw=Buffer.from('PK\x03\x04synthetic workbook response')
  const row={receiptId:18,workorderId:100,serialNo:'128',actor:7,source:'EXCEL',batchId:20,rowNo:2,sheetName:'开单',outcome:'MATCHED'}
  const files=[]
  await page.route(prefix+'/intake/receipts**',route=>send(route,{rows:[
    row,{...row,actor:8,receiptId:19,batchId:21},{...row,receiptId:20,batchId:null,rowNo:null,sheetName:null}
  ],more:false}))
  await page.route(prefix+'/intake/batches/**',async route=>{
    files.push(new URL(route.request().url()).pathname)
    if(files.length===2)return route.fulfill({json:{code:403,msg:'请核对开单权限'}})
    return route.fulfill({contentType:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',body:raw})
  })
  await login(page,'/orders')
  await page.getByRole('button',{name:'入单回执'}).click()
  const dialog=page.getByRole('dialog',{name:'入单回执'})
  await expect(dialog).toContainText('未关联留存原件')
  await expect(dialog).toContainText('仅具备查单和开单权限的原经办人可下载整表')
  const download=dialog.getByRole('button',{name:/整表原件/})
  await expect(download).toHaveCount(1)
  expect(files).toEqual([])
  const [event]=await Promise.all([page.waitForEvent('download'),download.click()])
  expect(event.suggestedFilename()).toBe('intake-20.xlsx')
  const chunks=[]
  for await(const chunk of await event.createReadStream())chunks.push(chunk)
  expect(Buffer.concat(chunks)).toEqual(raw)
  expect(files).toEqual(['/prod-api/mes/orders/intake/batches/20/original'])
  await download.click()
  await expect(dialog.getByRole('alert')).toContainText('请核对开单权限')
})

test('经办人失去开单权限后即使有审批权仍不可下载整表',async({page})=>{
  await backend(page,{permissions:['mes:pro:workorder:list','mes:order:approve']})
  await page.route(prefix+'/intake/receipts**',route=>send(route,{rows:[{
    receiptId:33,workorderId:100,serialNo:'128',actor:7,source:'EXCEL',batchId:20,rowNo:2,sheetName:'开单',outcome:'REVIEW'
  }],more:false}))
  await login(page,'/orders')
  await page.getByRole('button',{name:'入单回执'}).click()
  const dialog=page.getByRole('dialog',{name:'入单回执'})
  await expect(dialog).toContainText('批次 20 · 开单 第 2 行')
  await expect(dialog.getByRole('button',{name:/整表原件/})).toHaveCount(0)
})
