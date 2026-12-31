import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('order dialog keeps page geometry and scroll lock stable',async({page})=>{
 await backend(page);await page.setViewportSize({width:1280,height:650});await login(page,'/orders/100?tab=progress')
 await expect(page.getByRole('button',{name:'接收并开始'})).toBeVisible();await page.waitForTimeout(250)
 await expect(page.getByText('阶段完成比例',{exact:false})).toHaveCount(0)
 const panel=page.locator('.progress-content .panel').first(),before=await panel.boundingBox()
 await page.getByRole('button',{name:'接收并开始',exact:true}).click();const dialog=page.getByRole('dialog');await expect(dialog).toBeVisible()
 await page.evaluate(()=>{document.body.style.width='calc(100% - 17px)'})
 const open=await panel.boundingBox();expect(Math.abs(before.x-open.x)).toBeLessThan(1);expect(Math.abs(before.width-open.width)).toBeLessThan(1)
 await expect.poll(()=>page.evaluate(()=>getComputedStyle(document.body).overflow)).toBe('hidden')
 await dialog.getByRole('button',{name:'返回'}).click();await expect(dialog).toBeHidden();await expect.poll(async()=>Math.abs((await panel.boundingBox()).width-before.width)).toBeLessThan(1)
})
test('order interactions respect reduced motion and preserve tab drafts',async({page})=>{
 await page.emulateMedia({reducedMotion:'reduce'});await backend(page);await login(page,'/orders/100?tab=info')
 await page.getByLabel('备注',{exact:true}).fill('未保存草稿');const content=page.locator('.order-tab-content')
 await expect.poll(()=>content.evaluate(e=>getComputedStyle(e).animationName)).toBe('none')
 await page.getByRole('tab',{name:'生产单',exact:true}).click();await page.getByRole('tab',{name:'订单资料',exact:true}).click();await expect(page.getByLabel('备注',{exact:true})).toHaveValue('未保存草稿')
})
