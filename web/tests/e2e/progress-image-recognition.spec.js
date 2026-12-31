import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
import {createHash} from 'node:crypto'
import {readFileSync} from 'node:fs'
test.skip(process.env.VITE_ENABLE_PROGRESS_IMAGES==='false','图片识别需启用 VITE_ENABLE_PROGRESS_IMAGES')
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jV2kAAAAASUVORK5CYII=','base64')
const originalOperation='ba68b723-6abc-4c02-9c90-8cb4d754f690'
const file={name:'correct.png',mimeType:'image/png',buffer:png}

test('knowledge review requires separate consent and never reports production',async({page})=>{
 await backend(page);let reviews=0,legacyPosts=0
 await page.route('**/prod-api/mes/orders/progress-image',route=>{legacyPosts++;return route.fulfill({json:{code:500,msg:'must not report'}})})
 await page.route('**/prod-api/mes/orders/progress-image/preview',route=>{
  const searchScope=route.request().postDataBuffer().toString().includes('name="searchScope"\r\n\r\nALL')?'ALL':'RECENT'
  const order=searchScope==='RECENT'
    ? {workorderId:100,serialNo:'100001',designNo:'D1',referenceEvidenceId:12}
    : {workorderId:101,serialNo:'100002',designNo:'D2',referenceEvidenceId:13}
  return route.fulfill({json:{code:200,data:{progressApplied:false,order,candidates:[order],searchScope}}})
 })
 await page.route('**/prod-api/mes/orders/100/progress-image/knowledge-review',route=>{reviews++;expect(route.request().postDataBuffer().toString()).toContain('name="externalProcessingConsent"');return route.fulfill({json:{code:200,data:{progressApplied:false,manualConfirmation:true,initialRecognition:{reason:'工序不明'},knowledgeReviewStatus:'REVIEW_REQUIRED',knowledgeSuggestion:{stageName:'模具',reason:'可见轮廓'},knowledgeSources:[{source:'培训资料',location:'第 1 段',excerpt:'模具资料'}]}}})})
 await login(page,'/orders');await page.getByRole('button',{name:'上传图片并识别',exact:true}).click();await page.getByLabel('模具照片原图',{exact:true}).setInputFiles(file)
 await page.getByRole('button',{name:'开始识别',exact:true}).click()
 const review=page.getByRole('button',{name:'识别工序并在不确定时复核'});await expect(review).toBeDisabled();expect(reviews).toBe(0)
 await page.getByLabel(/我同意将选中的照片/).check();await review.click()
 await expect(page.getByText(/知识复核建议：模具/)).toBeVisible();await page.getByText('查看参考资料来源').click();await expect(page.getByText(/培训资料 · 第 1 段/)).toBeVisible()
 await page.getByRole('button',{name:'搜索全部图稿',exact:true}).click()
 await expect(page.getByText('候选匹配流水号 100002',{exact:true})).toBeVisible()
 await expect(page.getByText(/知识复核建议：模具/)).toHaveCount(0)
 expect(reviews).toBe(1);expect(legacyPosts).toBe(0)
})
async function legacyPending(page){
 await page.evaluate(async({op,pixels})=>{
  const db=await new Promise((resolve,reject)=>{const r=indexedDB.open('forgeflow-order-artwork-staging',1);r.onupgradeneeded=()=>r.result.createObjectStore('files',{keyPath:'key'});r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error)})
  const bytes=Uint8Array.from(atob(pixels),c=>c.charCodeAt(0))
  await new Promise((resolve,reject)=>{const tx=db.transaction('files','readwrite');tx.objectStore('files').put({key:'7:'+op,user:'7',scope:'progress-image:global',operationId:op,file:new File([bytes],'wrong.png',{type:'image/png'}),createdAt:Date.now()});tx.oncomplete=resolve;tx.onerror=()=>reject(tx.error)});db.close()
 },{op:originalOperation,pixels:png.toString('base64')})
}

test('replacement retains a legacy unknown request and uses a fresh preview without any automatic reporting',async({page})=>{
 await backend(page);const previews=[],queries=[];let legacyPosts=0
 await page.route('**/prod-api/mes/orders/progress-image',route=>{legacyPosts++;return route.fulfill({json:{code:500,msg:'legacy reporting endpoint must not be called'}})})
 await page.route('**/prod-api/mes/orders/progress-image/operations/*',route=>{queries.push(route.request().method());return route.fulfill({json:{code:200,data:{status:'UNKNOWN',message:'旧请求仍待核对，不代表未执行'}}})})
 await page.route('**/prod-api/mes/orders/progress-image/preview',route=>{previews.push(route.request().postDataBuffer().toString());return route.fulfill({json:{code:200,data:{progressApplied:false,candidates:[],progressApplyReason:'仅识别，未更新生产状态'}}})})
 await login(page,'/orders');await legacyPending(page)
 await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await expect(page.getByText('原照片的处理结果尚未确认，旧请求可能已更新订单。', {exact:false})).toBeVisible()
 await page.getByRole('button',{name:'多件同框？前往框选识别',exact:true}).click()
 const regionDialog=page.getByRole('dialog',{name:'资料识别与人工审核',exact:true})
 await expect(regionDialog.getByRole('button',{name:'选择图片或视频'})).toBeEnabled()
 await expect(regionDialog.getByText('未选择文件',{exact:true})).toBeVisible()
 await regionDialog.locator('.el-dialog__headerbtn').click()
 await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await page.getByRole('button',{name:'查询原请求结果',exact:true}).click()
 await expect(page.getByText('旧请求仍待核对，不代表未执行',{exact:true})).toBeVisible()
 await page.getByLabel('我知道换图不会撤销旧请求，旧请求可能已经生效').check()
 await page.getByRole('button',{name:'重新上传图片',exact:true}).click()
 await page.getByLabel('模具照片原图',{exact:true}).setInputFiles(file)
 await expect(page.getByRole('button',{name:'仅识别新照片（不报工）',exact:true})).toBeVisible()
 expect(previews).toHaveLength(0)
 await page.reload();await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await page.getByRole('button',{name:'仅识别新照片（不报工）',exact:true}).click()
 await expect(page.getByText('仅识别，未更新生产状态',{exact:true})).toBeVisible()
 await page.locator('.photo-request-history summary').click()
 await expect(page.locator('.photo-request-history').getByText(originalOperation,{exact:true})).toBeVisible()
 await expect(page.locator('.photo-request-history').getByText('wrong.png',{exact:true})).toBeVisible()
 expect(previews).toHaveLength(1);expect(queries).toEqual(['GET']);expect(legacyPosts).toBe(0)
 const replacementOperation=previews[0].match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
 expect(replacementOperation).not.toBe(originalOperation)
 await page.reload();await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await expect(page.getByText('仅识别，未更新生产状态',{exact:true})).toBeVisible()
 expect(previews).toHaveLength(1);expect(legacyPosts).toBe(0)
})

test('the first global image is preview-only and an uncertain preview retries the original UUID',async({page})=>{
 await backend(page);const requests=[];let legacyPosts=0
 await page.route('**/prod-api/mes/orders/progress-image',route=>{legacyPosts++;return route.fulfill({json:{code:500,msg:'unsafe endpoint'}})})
 await page.route('**/prod-api/mes/orders/progress-image/preview',route=>{
  const payload=route.request().postDataBuffer()
  const operationId=payload.toString().match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
  expect(payload.toString()).toContain('filename="correct.png"')
  expect(payload.includes(png)).toBe(true)
  requests.push(operationId)
  if(requests.length===1)return route.abort('connectionreset')
  return route.fulfill({json:{code:200,data:{progressApplied:false,candidates:[],progressApplyReason:'预览完成，无报工'}}})
 })
 await login(page,'/orders');await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 const input=page.getByLabel('模具照片原图',{exact:true})
 const start=page.getByRole('button',{name:'开始识别',exact:true})
 await input.setInputFiles({...file,name:'retake.png'})
 await expect(page.getByAltText('待上传的模具原图',{exact:true})).toBeVisible()
 await expect(page.getByText(/图片分辨率较低/)).toBeVisible()
 await page.getByRole('button',{name:'多件同框？前往框选识别',exact:true}).click()
 const regionDialog=page.getByRole('dialog',{name:'资料识别与人工审核',exact:true})
 await expect(regionDialog).toBeVisible()
 await expect(regionDialog.getByAltText('当前图片或视频帧')).toBeVisible()
 await regionDialog.locator('.el-dialog__headerbtn').click()
 await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await expect(page.getByText('retake.png · 待确认上传',{exact:true})).toBeVisible()
 await page.getByRole('button',{name:'取消选择',exact:true}).click()
 await expect(start).toHaveCount(0)
 await input.setInputFiles(file)
 await expect(start).toBeEnabled()
 expect(requests).toHaveLength(0)
 await start.click()
 await expect(page.getByRole('button',{name:'仅识别新照片（不报工）',exact:true})).toBeVisible()
 await page.getByRole('button',{name:'仅识别新照片（不报工）',exact:true}).click()
 await expect(page.getByText('预览完成，无报工',{exact:true})).toBeVisible()
 expect(requests).toHaveLength(2);expect(requests[1]).toBe(requests[0]);expect(legacyPosts).toBe(0)
})

test('staged mould photo opens ready for manual region recognition with original bytes',async({page})=>{
 const state=await backend(page)
 const source=readFileSync(new URL('./fixtures/synthetic-image.png',import.meta.url))
 const sourceSha256=createHash('sha256').update(source).digest('hex')
 let requests=0,submitted
 await page.route('**/prod-api/mes/orders/recognition-loop/preview',route=>{
  requests++
  const payload=route.request().postDataBuffer()
  const body=payload.toString()
  const field=name=>body.match(new RegExp(`name="${name}"\\r\\n\\r\\n([^\\r]+)`))?.[1]
  const roi={x:Number(field('roiX')),y:Number(field('roiY')),width:Number(field('roiWidth')),height:Number(field('roiHeight'))}
  submitted={roi,consent:field('externalProcessingConsent'),sameBytes:payload.includes(source),filename:body.includes('filename="mould-source.png"')}
  return route.fulfill({json:{code:200,data:{progressApplied:false,manualConfirmation:true,sourceSha256,analysisSha256:'a'.repeat(64),roi,candidates:[]}}})
 })
 await login(page,'/orders')
 await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await page.getByLabel('模具照片原图',{exact:true}).setInputFiles({name:'mould-source.png',mimeType:'image/png',buffer:source})
 await page.getByRole('button',{name:'多件同框？前往框选识别',exact:true}).click()
 const dialog=page.getByRole('dialog',{name:'资料识别与人工审核',exact:true})
 const image=dialog.getByAltText('当前图片或视频帧')
 await expect(image).toBeVisible()
 await expect(dialog.getByText('mould-source.png',{exact:true})).toBeVisible()
 await expect(dialog.getByLabel(/允许在本地判断不足时/)).not.toBeChecked()
 const preview=dialog.getByRole('button',{name:'识别选中区域',exact:true})
 await expect(preview).toBeDisabled()
 await image.scrollIntoViewIfNeeded()
 const box=await image.boundingBox()
 await page.mouse.move(box.x+box.width*.2,box.y+box.height*.3)
 await page.mouse.down()
 await page.mouse.move(box.x+box.width*.7,box.y+box.height*.8)
 await page.mouse.up()
 await expect(preview).toBeEnabled()
 expect(requests).toBe(0)
 await preview.click()
 await expect(dialog.getByText(/已选区域/)).toBeVisible()
 expect(requests).toBe(1)
 expect(submitted).toMatchObject({consent:'false',sameBytes:true,filename:true})
 for(const [key,value] of Object.entries({x:200,y:300,width:500,height:500})) expect(Math.abs(submitted.roi[key]-value)).toBeLessThan(6)
 expect(state.actionBodies).toHaveLength(0)
})


test('searches recent artwork first and can expand when recent candidates are unsuitable',async({page})=>{
 await backend(page);const requests=[]
 await page.route('**/prod-api/mes/orders/progress-image/preview',async route=>{
  const payload=route.request().postDataBuffer()
  const text=payload.toString()
  const scope=text.match(/name="searchScope"\r\n\r\n([^\r]+)/)?.[1]
  const operationId=text.match(/name="operationId"\r\n\r\n([^\r]+)/)?.[1]
  expect(payload.includes(png)).toBe(true)
  requests.push({scope,operationId})
  const candidates=scope==='RECENT'
    ? [{workorderId:100,serialNo:'100001',designNo:'D1'},{workorderId:101,serialNo:'100002',designNo:'D2'}]
    : []
  await new Promise(resolve=>setTimeout(resolve,2500))
  return route.fulfill({json:{code:200,data:{progressApplied:false,candidates,searchScope:scope,progressApplyReason:'仅供核对'}}})
 })
 await login(page,'/orders');await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
 await page.getByLabel('模具照片原图',{exact:true}).setInputFiles(file)
 await page.getByRole('button',{name:'开始识别',exact:true}).click()
 await expect(page.getByRole('progressbar',{name:'图片匹配进行中'})).toBeVisible()
 await expect(page.getByText(/已等待 1 秒/)).toBeVisible()
 await expect(page.getByText('如果近期候选与照片不符，可以扩大搜索范围。')).toBeVisible()
 expect(requests.map(row=>row.scope)).toEqual(['RECENT'])
 await page.getByRole('button',{name:'搜索全部图稿',exact:true}).click()
 await expect.poll(()=>requests.length).toBe(2)
 await expect(page.getByRole('progressbar',{name:'图片匹配进行中'})).toHaveCount(0)
 expect(requests.map(row=>row.scope)).toEqual(['RECENT','ALL'])
 expect(requests[1].operationId).not.toBe(requests[0].operationId)
})
