import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
import fs from 'node:fs'

const labels=['生产流水号','产品','业务员','客户','图号','数量','类型','下单','交期','工艺','背面','抛光','电镀要求','配件','包装','尺寸','材料','厚度','说明']
test('compact fields retain order and responsive layout without overflow',async({page})=>{
 await backend(page);await login(page,'/orders/new')
 const card=page.locator('.order-form-card')
 await expect(card.getByRole('heading',{name:'生产订单信息'})).toBeVisible()
 await expect(page.getByRole('heading',{name:'工艺与生产路线'})).toHaveCount(0)
 await expect(card.getByLabel('主工艺',{exact:true})).toBeVisible()
 await expect(card.locator('.switch')).toHaveCount(5)
 await expect(card.locator('.execution-preview')).toContainText('填写产品后自动预览')
 await expect(card.getByLabel('说明',{exact:true})).toBeHidden()
 await card.getByRole('button',{name:/展开生产单补充项/}).click()
 expect((await card.locator('.field > span').allTextContents()).map(x=>x.trim())).toEqual(labels.map(x=>['生产流水号','产品','业务员'].includes(x)?x+' *':x))
 for(const [width,columns] of [[1440,3],[1280,3],[768,2],[390,2]]){
  await page.setViewportSize({width,height:900})
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  expect(await card.locator('.fields').first().evaluate(el=>getComputedStyle(el).gridTemplateColumns.split(' ').length)).toBe(columns)
  const info=await card.boundingBox(), description=await card.locator('.order-instructions .field-control').boundingBox()
  // The instruction field shares its full-width row with the dictionary picker.
  expect(description.width).toBeGreaterThan(info.width-65)
  const editor=await page.getByLabel('说明',{exact:true}).boundingBox()
  expect(editor.width).toBeGreaterThan(description.width-50)
  if(process.env.FORGEFLOW_COMPACT_SCREEN_DIR){fs.mkdirSync(process.env.FORGEFLOW_COMPACT_SCREEN_DIR,{recursive:true});await page.screenshot({path:`${process.env.FORGEFLOW_COMPACT_SCREEN_DIR}/layout-${width}.png`,fullPage:true})}
 }
 const long='长工艺说明包含多行及细节。'.repeat(24)
 await page.getByLabel('工艺',{exact:true}).fill(long)
 await page.getByLabel('说明',{exact:true}).fill('保留草稿与长文字')
 await page.reload()
 await expect(card.locator('.more-fields')).toContainText('已填 2 项 · 工艺、说明')
 await card.getByRole('button',{name:/展开生产单补充项/}).click()
 await expect(page.getByLabel('工艺',{exact:true})).toHaveValue(long)
 await expect(page.getByLabel('说明',{exact:true})).toHaveValue('保留草稿与长文字')
 await page.getByLabel('说明',{exact:true}).focus()
 const input=await page.getByLabel('说明',{exact:true}).boundingBox(),footer=await page.locator('.create-actions').boundingBox()
 expect(input.y+input.height).toBeLessThanOrEqual(footer.y)
})

test('清空产品后撤下旧路线，空白表单不发送预览请求',async({page})=>{
 await backend(page)
 const products=[]
 await page.route('**/mes/orders/execution/preview',route=>{
   products.push(route.request().postDataJSON().productionSheet.productName)
   return route.fallback()
 })
 await login(page,'/orders/new')
 const card=page.locator('.order-form-card')
 const product=card.getByLabel('产品',{exact:true})
 await expect(card.getByLabel('业务员',{exact:true})).toBeVisible()
 await expect(page.getByLabel('上传下单资料并识别')).toBeHidden()
 await product.fill('测试徽章')
 await expect(card.locator('.rt-path')).toBeVisible()
 await product.clear()
 await expect(card.locator('.rt-path')).toHaveCount(0)
 await expect(card.locator('.execution-preview')).toContainText('填写产品后自动预览')
 expect(products).toEqual(['测试徽章'])
})
