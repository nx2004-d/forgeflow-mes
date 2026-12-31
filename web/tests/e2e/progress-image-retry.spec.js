import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test.skip(process.env.VITE_ENABLE_PROGRESS_IMAGES==='false','图片识别需启用 VITE_ENABLE_PROGRESS_IMAGES')
const photo={name:'original.png',mimeType:'image/png',buffer:Buffer.from('synthetic original bytes')}

test('per-order pending photo survives reload and cannot be replaced by another file',async({page})=>{
 await backend(page)
 const payloads=[]
 await page.route('**/prod-api/mes/orders/100/progress-image',async route=>{
  payloads.push(route.request().postDataBuffer().toString())
  if(payloads.length===1)return route.abort('connectionreset')
  return route.fulfill({json:{code:200,data:{progressApplied:false,confidence:.5,stageName:null}}})
 })
 await login(page,'/orders/100?tab=progress')
 const input=page.locator('.progress-image-upload input')
 await input.setInputFiles(photo)
 await expect(page.getByRole('button',{name:'重试原照片',exact:true})).toBeVisible()
 await page.reload()
 await expect(page.getByRole('button',{name:'重试原照片',exact:true})).toBeVisible()
 await page.locator('.progress-image-upload input').setInputFiles({...photo,buffer:Buffer.from('different bytes')})
 await expect(page.getByText(/上一张照片的处理结果尚未确认/)).toBeVisible()
 expect(payloads).toHaveLength(1)
 await page.getByRole('button',{name:'重试原照片',exact:true}).click()
 await expect(page.getByRole('button',{name:'重试原照片',exact:true})).toHaveCount(0)
 expect(payloads).toHaveLength(2)
 const operation=body=>body.match(/name="operationId"\r\n\r\n([^\r]+)/)[1]
 expect(operation(payloads[1])).toBe(operation(payloads[0]))
 expect(payloads[1]).toContain('synthetic original bytes')
})
