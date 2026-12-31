import {test,expect} from '@playwright/test'
import {backend,login,makeOrder} from './fixtures'

test('board shows each order artwork next to its serial and previews multiple images',async({page})=>{
 await backend(page)
 const order=makeOrder()
 await page.route('**/prod-api/badge/flow/board?*',r=>r.fulfill({json:{code:200,data:{rows:[{...order,serialNo:'100001'},{...order,workorderId:101,serialNo:'100002'}],total:2}}}))
 await page.route('**/prod-api/mes/orders/100/artworks',r=>r.fulfill({json:{code:200,data:[{artworkId:7},{artworkId:9}]}}))
 await page.route('**/prod-api/mes/orders/101/artworks',r=>r.fulfill({json:{code:200,data:[]}}))
 await page.route('**/prod-api/mes/orders/100/artworks/*/content*',r=>r.fulfill({contentType:'image/png',body:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=','base64')}))
 await login(page,'/progress/board')
 const row=page.getByRole('row').filter({has:page.getByRole('link',{name:'100001'})})
 const image=row.getByRole('button',{name:'预览图稿，共 2 张'})
 await expect(image).toBeEnabled();await expect(image.getByRole('img',{name:'首张图稿缩略图'})).toBeVisible()
 await expect(page.getByRole('row').filter({has:page.getByRole('link',{name:'100002'})}).getByText('无图稿')).toBeVisible()
 await image.click();await expect(page.getByRole('dialog',{name:'订单图稿'}).getByAltText('第 1 张图稿')).toBeVisible()
 await page.getByRole('button',{name:'下一张'}).click();await expect(page.getByAltText('第 2 张图稿')).toBeVisible()
 await expect(page).toHaveURL(/\/progress\/board$/)
})
