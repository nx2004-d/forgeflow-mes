import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
const photoContent = url => /^\/prod-api\/mes\/orders\/100\/stage-photos\/\d+\/content$/.test(url.pathname)
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jV2kAAAAASUVORK5CYII=','base64')

test('gallery query opens current-round stage pictures without using an old-round photo',async({page})=>{
 const state=await backend(page),reads=[]
 state.order.stages.push({stageId:18,seqNo:5,workshopCodeSnapshot:'FORGEFLOW-N018',workshopNameSnapshot:'大货照片',attemptNo:1,stageStatus:'DONE'})
 await page.route('**/prod-api/mes/orders/100/stage-photos',route=>route.fulfill({json:{code:200,data:[{photoId:8,stageId:1,attemptNo:1,originalFilename:'current.png',contentUrl:'/mes/orders/100/stage-photos/8/content',createdAt:'2026-11-18 10:00:00'},{photoId:9,stageId:1,attemptNo:2,originalFilename:'other-round.png',contentUrl:'/mes/orders/100/stage-photos/9/content',createdAt:'2026-11-18 11:00:00'}]}}))
 await page.route(photoContent,route=>{reads.push(new URL(route.request().url()));return route.fulfill({contentType:'image/png;charset=UTF-8',body:png})})
 await login(page,'/orders/100?tab=progress&gallery=1')
 const gallery=page.getByRole('dialog',{name:'全流程进度图与工序照片',exact:true})
 await expect(gallery).toBeVisible()
 await expect(gallery.locator('[data-stage-id="18"]')).toHaveCount(0)
 await expect(gallery.locator('[data-stage-id="1"] img')).toBeVisible()
 await expect(gallery.locator('[data-stage-id="1"] img')).toHaveJSProperty('naturalWidth',1)
 await expect(gallery.getByText('current.png',{exact:false})).toBeVisible()
 await expect(gallery.getByText('other-round.png',{exact:false})).toHaveCount(0)
 await expect(gallery.locator('[data-stage-id="2"]')).toContainText('本轮暂无照片')
 await gallery.getByRole('button',{name:'放大制模第1轮照片',exact:true}).click()
 await expect(page.getByRole('dialog',{name:'制模 · 第1轮',exact:true})).toBeVisible()
 expect(reads.some(url=>url.searchParams.get('thumbnail')==='true')).toBe(true)
 expect(reads.every(url=>url.pathname.endsWith('/8/content'))).toBe(true)
 expect(state.actionBodies).toHaveLength(0);expect(state.order.version).toBe(0)
})

test('stage photo binding needs explicit upload confirmation and never advances production',async({page})=>{
 const state=await backend(page),photos=[],uploads=[]
 await page.route('**/prod-api/mes/orders/100/stage-photos',route=>{
  if(route.request().method()==='GET')return route.fulfill({json:{code:200,data:photos}})
  const body=route.request().postDataBuffer().toString();uploads.push(body)
  const photo={photoId:91,stageId:2,attemptNo:1,originalFilename:'stage.png',kind:'MANUAL_STAGE_PHOTO',contentUrl:'/mes/orders/100/stage-photos/91/content',createdAt:'2026-11-18 12:00:00'}
  photos.push(photo);return route.fulfill({json:{code:200,data:photo}})
 })
 await page.route(photoContent,route=>route.fulfill({contentType:'image/png',body:png}))
 await login(page,'/orders/100?tab=progress&gallery=1')
 const gallery=page.getByRole('dialog',{name:'全流程进度图与工序照片',exact:true})
 await gallery.locator('[data-stage-id="2"]').getByRole('button',{name:'上传此工序照片',exact:true}).click()
 const bind=page.getByRole('dialog',{name:'绑定工序照片',exact:true})
 await expect(bind).toContainText('胚件')
 await bind.getByLabel('此工序照片',{exact:true}).setInputFiles({name:'stage.png',mimeType:'image/png',buffer:png})
 expect(uploads).toHaveLength(0)
 await bind.getByRole('button',{name:'确认上传并绑定此工序',exact:true}).click()
 await expect(bind).toHaveCount(0)
 await expect(gallery.locator('[data-stage-id="2"]')).toContainText('stage.png')
 expect(uploads).toHaveLength(1)
 expect(uploads[0]).toContain('name="stageId"\r\n\r\n2')
 expect(uploads[0]).toContain('name="attemptNo"\r\n\r\n1')
 expect(state.actionBodies).toHaveLength(0);expect(state.order.version).toBe(0)
})

test('mould pictures show every current category picture, previous labels and unclassified photos on desktop',async({page})=>{
 const state=await backend(page), reads=[]
 const photo=(photoId,slot,attemptNo=1)=>({photoId,stageId:1,attemptNo,slot,originalFilename:photoId+'.png',contentUrl:'/mes/orders/100/stage-photos/'+photoId+'/content',createdAt:'2026-11-18 10:00:00'})
 const evidence=[photo(6,'top-front'),photo(8,'top-front'),photo(9,'bottom-back'),photo(12,null),photo(14,'top-back',2),photo(16,'upper'),photo(18,'upper'),photo(20,'front')]
 await page.route('**/prod-api/mes/orders/100/stage-photos',route=>route.fulfill({json:{code:200,data:evidence}}))
 await page.route(photoContent,route=>{reads.push(new URL(route.request().url()).pathname);return route.fulfill({contentType:'image/png',body:png})})
 await login(page,'/orders/100?tab=progress&gallery=1')
 const gallery=page.getByRole('dialog',{name:'全流程进度图与工序照片',exact:true})
 const current=gallery.locator('[data-stage-id="1"]')
 await expect(current.getByRole('img')).toHaveCount(6)
 await expect(current.getByText('上件',{exact:true})).toHaveCount(2)
 await expect(current.getByText('正模',{exact:true})).toBeVisible()
 for(const title of ['上件 · 正模','下件 · 背模','未分类照片']) await expect(current.getByText(title,{exact:true})).toBeVisible()
 await current.getByRole('button',{name:'放大下件 · 背模照片',exact:true}).click()
 await expect(page.getByRole('dialog',{name:'下件 · 背模 · 第1轮',exact:true})).toBeVisible()
 expect(reads.every(url=>/\/(8|9|12|16|18|20)\/content$/.test(url))).toBe(true)
 expect(state.actionBodies).toEqual([])
})
