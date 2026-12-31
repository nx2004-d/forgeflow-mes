import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'
for (const width of [1440,1280,768,390]) {
  test(`creation layout at ${width}px`,async({page})=>{
    await page.setViewportSize({width,height:950});const errors=[];page.on('pageerror',e=>errors.push(e.message));await backend(page);await login(page,'/orders/new');
    await expect(page.getByRole('heading',{name:'创建订单',exact:true})).toBeVisible();await expect(page.getByRole('heading',{name:'生产订单信息'})).toBeVisible();
    const hasOverflow=await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth);expect(hasOverflow).toBe(false)
    await page.screenshot({path:`test-results/create-${width}.png`,fullPage:true})
    await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page.getByText('请填写产品名称').first()).toBeVisible();await expect(page.getByLabel('产品',{exact:true})).toHaveAttribute('aria-invalid','true');
    await page.getByLabel('产品',{exact:true}).fill('测试产品');await expect(page.getByText('请填写产品名称',{exact:true})).toHaveCount(0);expect(errors).toEqual([])
  })
}
test('storage failure is reported rather than claiming a saved draft',async({page})=>{
  await page.addInitScript(()=>{const original=Storage.prototype.setItem;Storage.prototype.setItem=function(key,value){if(key.startsWith('forgeflow-order-draft:'))throw new Error('storage unavailable');return original.call(this,key,value)}})
  await backend(page);await login(page,'/orders/new');await page.getByLabel('产品',{exact:true}).fill('测试产品')
  await expect(page.getByText('草稿无法保存到本机，请检查浏览器存储后重试。').first()).toBeVisible()
  await expect(page.getByText('草稿未保存',{exact:true})).toBeVisible()
})
test('artwork storage failure is visible',async({page})=>{
  await page.addInitScript(()=>{IDBFactory.prototype.open=function(){throw new Error('blocked')}})
  await backend(page);await login(page,'/orders/new')
  await expect(page.getByText('无法读取浏览器暂存图稿，请检查浏览器存储权限')).toBeVisible()
  await page.getByLabel('插入图稿').setInputFiles({name:'test.png',mimeType:'image/png',buffer:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')})
  await expect(page.getByText('图稿暂存失败，请检查浏览器存储并保留原图后重试')).toBeVisible()
})
