import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('detail reads each thumbnail once and opens the original only on demand',async({page})=>{
 await backend(page)
 const reads=[]
 await page.route('**/prod-api/mes/orders/100',r=>r.fulfill({json:{code:200,data:{
   workorderId:100,serialNo:'100001',productionSheet:{},orderInfo:{},permissions:['mes:order:artwork:read','mes:order:artwork:upload'],
   artworks:[{artworkId:3,originalName:'A'},{artworkId:5,originalName:'B'}]
 }}}))
 await page.route('**/prod-api/mes/orders/100/artworks/*/content*',r=>{
   const u=new URL(r.request().url());reads.push([u.pathname.split('/').at(-2),u.searchParams.get('thumbnail')])
   return r.fulfill({contentType:'image/png',body:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=','base64')})
 })
 await login(page,'/orders/100?tab=sheet')
 await expect(page.locator('.artwork-figure img')).toHaveCount(2)
 expect(reads.slice().sort()).toEqual([['3','true'],['5','true']])
 await page.getByRole('button',{name:'放大',exact:true}).first().click()
 await expect.poll(()=>reads.filter(read=>read[1]===null)).toEqual([['3',null]])
 await expect(page.getByRole('dialog')).toBeVisible()
})
