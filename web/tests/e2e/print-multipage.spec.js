import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
import fs from 'node:fs'
import {PNG} from 'pngjs'
for(const [count,w,h,expected] of [[2,600,260,1],[8,600,1000,4]]){
 test('pack '+count+' original images without cropping or extra sheets',async({page})=>{
  const state=await backend(page),body=PNG.sync.write(new PNG({width:w,height:h}))
  await page.route('**/prod-api/mes/orders/100/production-sheet',r=>r.fulfill({json:{code:200,data:{serialNo:'100001',qrPayload:state.order.qrPayload,productionSheet:{productName:'测试'},artworks:Array.from({length:count},(_,i)=>({artworkId:i+1,originalName:'图'+i}))}}}))
  await page.route('**/prod-api/mes/orders/100/artworks/*/content',r=>r.fulfill({body,contentType:'image/png'}));await login(page,'/orders/100/print')
  await expect(page.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled()
  await page.emulateMedia({media:'print'})
  await expect(page.locator('.print-page')).toHaveCount(expected)
  const pics=page.locator('.artwork-figure img');await expect(pics).toHaveCount(count)
  for(let i=0;i<count;i++){await expect(pics.nth(i)).toHaveAttribute('alt','图'+i);const box=await pics.nth(i).boundingBox();expect(box.width/box.height).toBeCloseTo(w/h,2)}
  const pdf=await page.pdf({preferCSSPageSize:true})
  expect((pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)||[]).length).toBe(expected)
 })
}
test('long notes and multiple images retain print pagination',async({page})=>{
 const state=await backend(page),png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
 await page.route('**/prod-api/mes/orders/100/production-sheet',route=>route.fulfill({json:{code:200,data:{workorderId:100,serialNo:'100001',orderNo:state.order.orderNo,qrPayload:state.order.qrPayload,productionSheet:{productName:'测试产品',productionInstructions:'测试长说明内容'.repeat(30)},artworks:[{artworkId:1,originalName:'a.png'},{artworkId:2,originalName:'b.png'}]}}}))
 await page.route('**/prod-api/mes/orders/100/artworks/*/content',route=>route.fulfill({body:png,contentType:'image/png'}));await login(page,'/orders/100/print');await expect(page.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled();await page.emulateMedia({media:'print'});const pdf=await page.pdf({format:'A4',printBackground:false,preferCSSPageSize:true});expect((pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)||[]).length).toBe(2);if(process.env.MULTI_PDF)fs.writeFileSync(process.env.MULTI_PDF,pdf)
})

test('wrapped header and notes do not push an isolated footer onto an extra physical page',async({page})=>{
 const state=await backend(page),png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
 const productionSheet={designNo:'351017K02',productName:'AUDIT synthetic creation recovery',clientCode:'TEST-CLIENT',orderDate:'2026-11-17',businessOrderType:'New新订',processRequirements:'仿珐琅+印刷',backRequirements:'Backstamp专用背字；共用350324S01背模',polishingRequirements:'徽章',platingRequirements:'gold金',accessoryRequirements:'Rubber Clutches橡胶帽',packagingRequirements:'PVC袋+Bubble Bag气泡袋',sizeDescription:'纵向标注1.5英寸；横向标注45.6mm',materialDescription:'锌合金',thicknessDescription:'1.8 mm',productionInstructions:'按图核对生产要求，保留完整原文、必要尺寸和所有明确说明。'.repeat(14)}
 await page.route('**/prod-api/mes/orders/100/production-sheet',route=>route.fulfill({json:{code:200,data:{workorderId:100,serialNo:'100032',qrPayload:state.order.qrPayload,productionSheet,artworks:[{artworkId:1,originalName:'a.png'},{artworkId:2,originalName:'b.png'},{artworkId:3,originalName:'c.png'}]}}}))
 await page.route('**/prod-api/mes/orders/100/artworks/*/content',route=>route.fulfill({body:png,contentType:'image/png'}))
 await login(page,'/orders/100/print');await expect(page.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled();await page.emulateMedia({media:'print'})
 const expected=await page.locator('.print-page').count();expect(expected).toBeGreaterThan(1)
 const pdf=await page.pdf({format:'A4',preferCSSPageSize:true})
 expect((pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)||[]).length).toBe(expected)
})
