import { test,expect } from '@playwright/test'
import { PNG } from 'pngjs'
import { backend,login } from './fixtures'
const picture=new PNG({width:960,height:720})
for(let i=0;i<picture.data.length;i+=4){picture.data[i]=30;picture.data[i+1]=110;picture.data[i+2]=78;picture.data[i+3]=255}
const bytes=PNG.sync.write(picture)
for(const width of [1440,390])test(`preview remains visible and accessible at ${width}px`,async({page})=>{
 await page.setViewportSize({width,height:width===390?844:900});const errors=[];page.on('pageerror',e=>errors.push(e.message));await backend(page);await login(page,'/orders/new');await page.getByLabel('插入图稿').setInputFiles({name:'fixture.png',mimeType:'image/png',buffer:bytes})
 const trigger=page.getByRole('button',{name:'预览 fixture.png'});await trigger.focus();await trigger.press('Enter');const dialog=page.getByRole('dialog',{name:'图稿预览'}),img=dialog.getByRole('img',{name:'图稿放大预览'});await expect(dialog).toBeVisible()
 const details=await img.evaluate(async e=>{await e.decode();await Promise.all(document.getAnimations().map(a=>a.finished.catch(()=>{})));const r=e.getBoundingClientRect();return {nw:e.naturalWidth,nh:e.naturalHeight,x:r.x,y:r.y,right:r.right,bottom:r.bottom,vw:innerWidth,vh:innerHeight,top:document.elementFromPoint(r.left+r.width/2,r.top+r.height/2)===e}})
 expect(details.nw).toBe(960);expect(details.nh).toBe(720);expect(details.x).toBeGreaterThanOrEqual(0);expect(details.y).toBeGreaterThanOrEqual(0);expect(details.right).toBeLessThanOrEqual(details.vw);expect(details.bottom).toBeLessThanOrEqual(details.vh);expect(details.top).toBe(true)
 await page.keyboard.press('Tab');await expect(dialog.locator(':focus')).toHaveCount(1);await page.keyboard.press('Escape');await expect(dialog).toBeHidden();await expect(trigger).toBeFocused();await page.getByLabel('产品',{exact:true}).fill('继续编辑');await trigger.click();await expect(dialog).toBeVisible();await dialog.getByRole('button',{name:'关闭此对话框'}).click();await expect(dialog).toBeHidden();await expect(trigger).toBeFocused();expect(errors).toEqual([])
})
