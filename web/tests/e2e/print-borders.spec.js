import {test,expect} from '@playwright/test'
import {PNG} from 'pngjs'
import fs from 'node:fs'
import {backend,login} from './fixtures'

const image=(()=>{const png=new PNG({width:600,height:360});for(let y=0;y<png.height;y++)for(let x=0;x<png.width;x++){const i=(y*png.width+x)*4;const mark=((x-300)**2/30000+(y-180)**2/16000)<1;png.data[i]=mark?35:235;png.data[i+1]=mark?105:242;png.data[i+2]=mark?75:237;png.data[i+3]=255}return PNG.sync.write(png)})()

test('A4 print sections span the table and remain on one page',async({page})=>{
 const state=await backend(page)
 await page.route('**/prod-api/mes/orders/100/production-sheet',route=>route.fulfill({json:{code:200,data:{workorderId:100,serialNo:'100001',orderNo:state.order.orderNo,qrPayload:state.order.qrPayload,productionSheet:{designNo:'D-TEST-001',quantity:100,clientCode:'TEST',productName:'测试产品',orderDate:'2026-10-30',requestDate:'2026-11-10',platingRequirements:'亮镍',productionInstructions:'测试说明：请按图稿制作。'},artworks:[{artworkId:1,originalName:'synthetic.png'}]}}}))
 await page.route('**/prod-api/mes/orders/100/artworks/1/content',route=>route.fulfill({body:image,contentType:'image/png'}))
 await login(page,'/orders/100/print')
 await expect(page.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled()
 const top=page.locator('header.topbar')
 await expect(top.getByRole('heading',{name:'生产单打印预览'})).toBeVisible()
 await expect(top.getByRole('link',{name:'返回订单详情'})).toBeVisible()
 await expect(top.getByRole('button',{name:'打印生产单',exact:true})).toBeEnabled()
 await expect(page.locator('.core-breadcrumb')).toHaveCount(0)
 await expect(page.getByText('多张图稿按顺序排入当前页', {exact:false})).toHaveCount(0)
 await page.setViewportSize({width:390,height:840})
 expect(await top.evaluate(e=>e.scrollWidth-e.clientWidth)).toBe(0)
 await expect(top.getByRole('button',{name:'打印生产单',exact:true})).toBeVisible()
 await page.setViewportSize({width:1280,height:720})
 await page.emulateMedia({media:'print'})
 const loc=selector=>page.locator('.print-page '+selector)
 const header=await loc('.excel-header').boundingBox(),tracking=await loc('.sheet-tracking').boundingBox(),notes=await loc('.sheet-explanation').boundingBox(),art=await loc('.sheet-artwork').boundingBox(),paper=await loc('.production-paper').boundingBox()
 if(process.env.PRINT_BASELINE!=='1'){
  const firstRow=await loc('.excel-header tr:first-child').boundingBox(),serial=await loc('.serial-panel').boundingBox()
  expect(Math.abs(firstRow.y+firstRow.height-(serial.y+serial.height))).toBeLessThan(2)
  expect(Math.abs(header.y+header.height-notes.y)).toBeLessThan(2)
  expect(Math.abs(tracking.y+tracking.height-notes.y)).toBeLessThan(2)
  for(const area of [notes,art]){expect(Math.abs(area.x-paper.x)).toBeLessThan(2);expect(Math.abs(area.x+area.width-(paper.x+paper.width))).toBeLessThan(2)}
  expect(Math.abs(notes.y+notes.height-art.y)).toBeLessThan(2)
  await expect(loc('.handwritten-blank')).toHaveCount(3)
  const strokes=await page.locator('.production-paper,.excel-header th,.excel-header td,.sheet-tracking,.serial-panel,.sheet-explanation').evaluateAll(nodes=>
   [...new Set(nodes.flatMap(el=>['Top','Right','Bottom','Left'].map(side=>getComputedStyle(el)['border'+side+'Width'])).filter(w=>w!=='0px'))])
  expect(strokes).toEqual(['1px']) // 0.75pt at 96 CSS px/in
 }
 const pdf=await page.pdf({format:'A4',printBackground:true,preferCSSPageSize:true})
 expect((pdf.toString('latin1').match(/\/Type\s*\/Page\b/g)||[]).length).toBe(1)
 const noBackground=await page.pdf({format:'A4',printBackground:false,preferCSSPageSize:true})
 expect((noBackground.toString('latin1').match(/\/Type\s*\/Page\b/g)||[]).length).toBe(1)
 if(process.env.PRINT_EVIDENCE){fs.mkdirSync(process.env.PRINT_EVIDENCE,{recursive:true});fs.writeFileSync(process.env.PRINT_EVIDENCE+'/sheet.pdf',pdf);fs.writeFileSync(process.env.PRINT_EVIDENCE+'/sheet-no-background.pdf',noBackground);fs.writeFileSync(process.env.PRINT_EVIDENCE+'/geometry.json',JSON.stringify({header,tracking,notes,art,paper},null,2))}
})
