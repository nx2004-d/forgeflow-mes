import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test.skip(process.env.VITE_ENABLE_PROGRESS_IMAGES==='false','图片识别需启用 VITE_ENABLE_PROGRESS_IMAGES')

test('progress image upload works when Web Crypto digest is unavailable',async({page})=>{
  await page.addInitScript(()=>Object.defineProperty(window.crypto,'subtle',{value:undefined,configurable:true}))
  await backend(page)
  let previews=0, reports=0
  await page.route('**/prod-api/mes/orders/progress-image',route=>{reports++;return route.fulfill({json:{code:500,msg:'must not report'}})})
  await page.route('**/prod-api/mes/orders/progress-image/preview',route=>{previews++;return route.fulfill({json:{code:200,data:{progressApplied:false,candidates:[],progressApplyReason:'照片已识别'}}})})
  await login(page,'/orders')
  await page.getByRole('button',{name:'上传图片并识别',exact:true}).click()
  await page.getByLabel('模具照片原图',{exact:true}).setInputFiles({name:'test.png',mimeType:'image/png',buffer:Buffer.from('synthetic upload')})
  await expect(page.getByText(/当前照片无法预览/)).toBeVisible()
  await page.getByRole('button',{name:'开始识别',exact:true}).click()
  await expect(page.getByText('照片已识别',{exact:true})).toBeVisible()
  expect(previews).toBe(1)
  expect(reports).toBe(0)
})
