import { fillIdentity } from './fixtures'
import { test,expect } from '@playwright/test'
import { backend,login } from './fixtures'
import fs from 'node:fs'
const output=process.env.FORGEFLOW_SCREEN_DIR||'test-results'
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
test.beforeAll(()=>fs.mkdirSync(output,{recursive:true}))
test('responsive layout and fixed action bar',async({page})=>{
 await backend(page);await login(page,'/orders/new')
 for(const width of [1440,1280,768,390]){
  await page.setViewportSize({width,height:900});await expect(page.getByRole('button',{name:'确认创建',exact:true})).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.screenshot({path:`${output}/layout-${width}.png`,fullPage:true})
  if(width===390){await page.screenshot({path:`${output}/mobile-bottom-bar.png`});const footer=await page.locator('.create-actions').boundingBox();expect(footer.y+footer.height).toBeLessThanOrEqual(901);expect((await page.getByRole('button',{name:'确认创建',exact:true}).boundingBox()).height).toBeGreaterThanOrEqual(44)}
 }
})
test('focus validation and date formatting',async({page})=>{
 const state=await backend(page);await login(page,'/orders/new');await page.getByLabel('产品',{exact:true}).focus();await page.screenshot({path:`${output}/focus.png`})
 await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page.getByText('请填写产品名称').first()).toBeVisible();await page.screenshot({path:`${output}/error.png`})
 await page.getByLabel('产品',{exact:true}).fill('测试产品');const date=page.getByLabel('下单',{exact:true});await date.fill('2026-10-30');await date.press('Tab');await expect(date).toHaveValue('2026-10-30');await expect(page.getByLabel('客户',{exact:true})).toBeVisible();await fillIdentity(page);await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page).toHaveURL(/orders\/100\?tab=sheet/);expect(state.createBodies[0].productionSheet.orderDate).toBe('2026-10-30')
})
test('drag multiple, preview, remove and recover draft',async({page})=>{
 await backend(page);await login(page,'/orders/new');await page.getByLabel('产品',{exact:true}).fill('拖拽测试')
 const box=page.locator('.upload-box'),dt=await page.evaluateHandle((bytes)=>{const data=new DataTransfer();for(const n of ['design-a.png','design-b.png'])data.items.add(new File([new Uint8Array(bytes)],n,{type:'image/png'}));return data},[...png])
 await box.dispatchEvent('dragenter',{dataTransfer:dt});await box.dispatchEvent('dragover',{dataTransfer:dt});await expect(box).toHaveClass(/is-dragging/);await box.dispatchEvent('dragleave',{dataTransfer:dt});await expect(box).not.toHaveClass(/is-dragging/);await box.dispatchEvent('dragenter',{dataTransfer:dt});await box.dispatchEvent('drop',{dataTransfer:dt});
 await expect(page.getByRole('img',{name:'design-a.png'})).toBeVisible();await expect(page.getByRole('img',{name:'design-b.png'})).toBeVisible();await page.screenshot({path:`${output}/multiple-artwork.png`,fullPage:true});await page.reload();await expect(page.getByLabel('产品',{exact:true})).toHaveValue('拖拽测试');await expect(page.getByRole('img',{name:'design-a.png'})).toBeVisible()
 await page.getByRole('button',{name:'预览 design-a.png'}).click();await expect(page.getByRole('dialog',{name:'图稿预览'})).toBeVisible();await page.screenshot({path:`${output}/artwork-preview.png`});await page.getByRole('button',{name:'关闭此对话框'}).click();await page.getByRole('button',{name:'移除 design-a.png'}).click();await expect(page.getByRole('img',{name:'design-a.png'})).toHaveCount(0);await expect(page.getByRole('img',{name:'design-b.png'})).toBeVisible();await page.screenshot({path:`${output}/artwork-removed.png`,fullPage:true})
})
test('creation is loading and disabled during request',async({page})=>{
 await backend(page);await page.route('**/prod-api/mes/orders',async route=>{if(route.request().method()==='POST')await new Promise(r=>setTimeout(r,1600));await route.fallback()});await login(page,'/orders/new');await page.getByLabel('产品',{exact:true}).fill('加载测试');await fillIdentity(page);await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page.getByRole('button',{name:'正在创建…',exact:true})).toBeDisabled();await page.screenshot({path:`${output}/loading-disabled.png`});await expect(page).toHaveURL(/orders\/100\?tab=sheet/)
})
test('artwork upload failure preserves its operation ID for retry',async({page})=>{
 await backend(page);const ids=[];await page.route('**/prod-api/mes/orders/100/artworks',async route=>{const body=route.request().postData();ids.push(body.match(/name="operationId"\r\n\r\n([^\r]+)/)?.[1]);if(ids.length===1)await route.abort('connectionreset');else await route.fulfill({json:{code:200,data:{artworkId:1}}})})
 await login(page,'/orders/new');await page.getByLabel('产品',{exact:true}).fill('重试图稿');await page.getByLabel('插入图稿').setInputFiles({name:'retry.png',mimeType:'image/png',buffer:png});await expect(page.getByRole('img',{name:'retry.png'})).toBeVisible();await fillIdentity(page);await page.getByRole('button',{name:'确认创建',exact:true}).click();await expect(page).toHaveURL(/orders\/100\?tab=sheet/);await expect(page.getByText('原图和上传编号已保留',{exact:false})).toBeVisible();await page.getByRole('button',{name:'重试原图稿上传'}).click();await expect.poll(()=>ids.length).toBe(2);expect(ids[0]).toBeTruthy();expect(ids[0]).toBe(ids[1]);await expect(page.getByRole('button',{name:'重试原图稿上传'})).toHaveCount(0)
})
test('mobile focused input remains above the action bar',async({page})=>{
 await page.setViewportSize({width:390,height:844});await backend(page);await login(page,'/orders/new');await page.getByRole('button',{name:/展开生产单补充项/}).click();const field=page.getByLabel('说明',{exact:true});await field.focus();await expect(field).toBeFocused();const a=await field.boundingBox(),b=await page.locator('.create-actions').boundingBox();expect(a.y+a.height).toBeLessThanOrEqual(b.y)
})
