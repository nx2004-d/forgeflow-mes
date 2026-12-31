import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('detail tabs keep the same header, order request and unsaved input',async({page})=>{
 await backend(page);let reads=0
 page.on('request',r=>{if(r.method()==='GET'&&new URL(r.url()).pathname==='/prod-api/mes/orders/100')reads++})
 await login(page,'/orders/100?tab=info')
 const note=page.getByLabel('备注',{exact:true})
 await note.fill('尚未保存的测试备注')
 const tab=page.getByRole('tab',{name:'订单资料'}),origin=await tab.boundingBox()
 for(const [name,key] of [['生产单','sheet'],['生产进度','progress'],['订单资料','info']]){
  await page.getByRole('tab',{name,exact:true}).click()
  await expect(page).toHaveURL(new RegExp('tab='+key))
  await expect(tab).toBeVisible()
  const box=await tab.boundingBox()
  expect(Math.abs(box.x-origin.x)).toBeLessThan(1);expect(Math.abs(box.y-origin.y)).toBeLessThan(1)
 }
 await expect(note).toHaveValue('尚未保存的测试备注')
 expect(reads).toBe(1)
})
