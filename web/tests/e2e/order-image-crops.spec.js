import {test,expect} from '@playwright/test'
import {PNG} from 'pngjs'
import {createHash} from 'node:crypto'
import {backend,login,fillIdentity} from './fixtures'
const source=new PNG({width:220,height:180})
for(let y=0;y<source.height;y++)for(let x=0;x<source.width;x++){const i=(y*source.width+x)*4;source.data[i]=x;source.data[i+1]=y;source.data[i+2]=(x*y)%256;source.data[i+3]=255}
const bytes=PNG.sync.write(source),sha=createHash('sha256').update(bytes).digest('hex')
const sourceFile={name:'source-order.png',mimeType:'image/png',buffer:bytes}
const data={fields:{designNo:'ART-TEST',productName:'图片产品',orderDate:'2026-10-30',materialDescription:'锌合金'},review:[{field:'quantity',rawValue:'150+',value:null,status:'uncertain',reason:'加号含义需员工确认'},{field:'orderDate',rawValue:'2026-10-30',value:'2026-10-30',status:'recognized'}],image:{width:220,height:180,orientationApplied:true,sha256:sha},regions:[{id:'front',x:10,y:30,width:60,height:70,label:'正面',kind:'front',uncertain:false},{id:'back',x:120,y:40,width:70,height:60,label:'背面',kind:'back',uncertain:true}],possibleOmissions:['请检查是否需要补截连接环或尺寸。']}
async function staged(page){return page.evaluate(()=>new Promise((resolve,reject)=>{const request=indexedDB.open('forgeflow-order-artwork-staging',1);request.onerror=()=>reject(request.error);request.onsuccess=()=>{const db=request.result,tx=db.transaction('files','readonly'),rows=tx.objectStore('files').getAll();rows.onsuccess=async()=>{const values=await Promise.all(rows.result.map(async row=>({key:row.key,operationId:row.operationId,origin:row.origin,regionId:row.regionId,position:row.position,cropBox:row.cropBox,name:row.file.name,bytes:Array.from(new Uint8Array(await row.file.arrayBuffer()))})));db.close();resolve(values)};rows.onerror=()=>reject(rows.error)}}))}

test('multiple crops use original pixels and survive refresh/lost creation without duplicate attachments',async({page})=>{
 const state=await backend(page,{loss:true}),uploads=[];let recognitionCalls=0
 await page.route('**/mes/orders/recognize-order-image',async route=>{recognitionCalls++;expect(route.request().postDataBuffer().toString()).toContain('externalProcessingConsent');return route.fulfill({json:{code:200,data}})})
 await page.route('**/prod-api/mes/orders/100/artworks',route=>{uploads.push(route.request().postDataBuffer().toString());return route.fulfill({json:{code:200,data:{artworkId:uploads.length}}})})
 await login(page,'/orders/new')
 await page.getByLabel('产品',{exact:true}).fill('员工产品')
 await page.getByRole('button',{name:/展开下单资料识别/}).click()
 await page.getByRole('checkbox',{name:/我确认已获授权外发本图/}).check()
 await page.getByLabel('上传下单资料并识别',{exact:true}).setInputFiles(sourceFile)
 await expect(page.getByRole('img',{name:'截图预览2',exact:true})).toBeVisible()
 await expect(page.getByLabel('产品',{exact:true})).toHaveValue('员工产品')
 await expect(page.getByLabel('数量',{exact:true})).toHaveValue('')
 await expect(page.getByText('150+',{exact:false})).toHaveCount(0)
 await expect(page.getByText('待核对：数量。请查看原图后填写。')).toBeVisible()
 await expect(page.getByText(/已找到资料，已填入/)).toBeVisible()
 await expect(page.getByLabel('图号',{exact:true})).toHaveValue('ART-TEST')
 await expect(page.getByLabel('下单',{exact:true})).toHaveValue('2026-10-30')
 expect(state.createBodies).toHaveLength(0)
 expect(await staged(page)).toHaveLength(0)
 await page.reload()
 await expect(page.getByRole('img',{name:'截图预览2',exact:true})).toBeVisible()
 await page.getByRole('button',{name:'采用所选图稿（2）',exact:true}).click()
 await expect(page.locator('.artwork-card .artworks figure')).toHaveCount(2)
 const first=await staged(page)
 for(const crop of first){
  const image=PNG.sync.read(Buffer.from(crop.bytes))
  expect(image.width).toBe(crop.cropBox.width)
  expect(image.height).toBe(crop.cropBox.height)
  const stride=image.width*4
  for(let y=0;y<image.height;y++){
   const offset=((crop.cropBox.y+y)*source.width+crop.cropBox.x)*4
   expect(image.data.subarray(y*stride,(y+1)*stride)).toEqual(source.data.subarray(offset,offset+stride))
  }
 }
 await page.locator('.crop-card').first().getByRole('button',{name:'下移',exact:true}).click()
 await page.getByRole('button',{name:'采用所选图稿（2）',exact:true}).click()
 await expect.poll(async()=>((await staged(page)).find(row=>row.regionId==='back')?.position)).toBe(0)
 const reordered=await staged(page)
 expect(reordered.map(row=>row.operationId).sort()).toEqual(first.map(row=>row.operationId).sort())
 expect(reordered.find(row=>row.regionId==='back').position).toBe(0)
 await page.getByLabel('插入图稿',{exact:true}).setInputFiles({...sourceFile,name:'manual-art.png'})
 await expect(page.locator('.artwork-card .artworks figure')).toHaveCount(3)
 await fillIdentity(page)
 await page.getByRole('button',{name:'确认创建',exact:true}).click()
 await expect(page.getByText('请从已选图稿中指定本单黑白稿。')).toBeVisible()
 await page.getByRole('radio',{name:'本单黑白稿'}).first().check()
 await page.getByRole('button',{name:'确认创建',exact:true}).click()
 await expect(page.getByRole('button',{name:'重试原建单请求',exact:true})).toBeVisible()
 await page.reload()
 await page.getByRole('button',{name:'重试原建单请求',exact:true}).click()
 await expect(page).toHaveURL(/\/orders\/100\?tab=sheet/)
 await expect.poll(()=>uploads.length).toBe(3)
 expect(state.created).toBe(1);expect(state.createBodies).toHaveLength(2);expect(state.createBodies[0]).toEqual(state.createBodies[1]);expect(recognitionCalls).toBe(1)
 expect(state.createBodies[0].productionSheet.quantity).toBeNull()
 expect(uploads.filter(body=>body.includes('filename="source-order.png"'))).toHaveLength(0)
})

test('consent gates external processing and cropped boxes can be adjusted, supplemented and removed',async({page})=>{
 await backend(page);let calls=0
 await page.route('**/mes/orders/recognize-order-image',route=>{calls++;return route.fulfill({json:{code:200,data}})})
 await login(page,'/orders/new')
 await expect(page.getByLabel('上传下单资料并识别',{exact:true})).toBeHidden()
 await page.getByRole('button',{name:/展开下单资料识别/}).click()
 await expect(page.getByLabel('上传下单资料并识别',{exact:true})).toBeDisabled()
 expect(calls).toBe(0)
 await page.getByRole('checkbox',{name:/我确认已获授权外发本图/}).check()
 await page.getByLabel('上传下单资料并识别',{exact:true}).setInputFiles(sourceFile)
 await expect(page.locator('.crop-card')).toHaveCount(2)
 const thumbnail=page.getByRole('button',{name:'放大上传原图',exact:true})
 await expect(thumbnail).toBeVisible()
 expect((await thumbnail.boundingBox()).height).toBeLessThanOrEqual(100)
 await expect(page.locator('.source-board')).toBeHidden()
 await expect(page.getByText(data.possibleOmissions[0],{exact:true})).toHaveCount(0)
 await thumbnail.click()
 await expect(page.getByRole('dialog',{name:'上传原图',exact:true})).toBeVisible()
 await page.getByRole('button',{name:'关闭原图',exact:true}).click()
 await page.getByLabel('截图左边距',{exact:true}).fill('8');await page.getByLabel('截图宽度',{exact:true}).fill('62');await page.getByLabel('截图宽度',{exact:true}).blur()
 await page.getByRole('button',{name:'补截图稿',exact:true}).click()
 await page.locator('.source-board').scrollIntoViewIfNeeded();const box=await page.locator('.source-board').boundingBox();await page.mouse.move(box.x+box.width*.4,box.y+box.height*.05);await page.mouse.down();await page.mouse.move(box.x+box.width*.6,box.y+box.height*.2);await page.mouse.up()
 await expect(page.locator('.crop-card')).toHaveCount(3)
 await page.getByRole('button',{name:'关闭原图',exact:true}).click()
 await page.locator('.crop-card').last().getByRole('button',{name:'删除截图',exact:true}).click()
 await expect(page.locator('.crop-card')).toHaveCount(2)
 await page.setViewportSize({width:390,height:844})
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})


test('shows honest waiting progress and allows manual input during recognition',async({page})=>{
 await backend(page)
 await page.route('**/mes/orders/recognize-order-image',async route=>{await new Promise(resolve=>setTimeout(resolve,2200));await route.fulfill({json:{code:200,data}})})
 await login(page,'/orders/new')
 await page.getByRole('button',{name:/展开下单资料识别/}).click()
 await page.getByRole('checkbox',{name:/我确认已获授权外发本图/}).check()
 await page.getByLabel('上传下单资料并识别',{exact:true}).setInputFiles(sourceFile)
 await expect(page.getByRole('progressbar',{name:'图片识别进行中'})).toBeVisible()
 await expect(page.getByText('上传并识别图片')).toBeVisible()
 await expect(page.getByText(/已等待 [1-9] 秒/)).toBeVisible({timeout:4000})
 await page.getByLabel('产品',{exact:true}).fill('等待时填写')
 await expect(page.getByRole('progressbar',{name:'图片识别进行中'})).toHaveCount(0)
 await expect(page.getByLabel('产品',{exact:true})).toHaveValue('等待时填写')
})
