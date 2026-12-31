import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('new order uses the company day, due date stays empty and edited date survives reload',async({page})=>{
 await page.clock.setFixedTime(new Date('2026-11-02T16:05:00Z'))
 await backend(page);await login(page,'/orders/new')
 const date=page.getByLabel('下单',{exact:true})
 await expect(date).toHaveValue('2026-11-03')
 await expect(page.getByLabel('交期',{exact:true})).toHaveValue('')
 await date.fill('2026-10-29');await date.press('Enter')
 await page.reload();await expect(date).toHaveValue('2026-10-29')
})
test('both order date columns alternate sort on each click',async({page})=>{
 await backend(page);const queries=[]
 await page.route('**/prod-api/mes/orders?*',route=>{queries.push(new URL(route.request().url()).searchParams);return route.fallback()})
 await login(page,'/orders')
 for(const [name,key] of [['下单日期','orderDate'],['交期','requestDate']]){
  const header=page.getByRole('columnheader').filter({has:page.getByRole('button',{name:'按 '+name+' 排序'})})
  for(const dir of ['asc','desc','asc']){
   await header.click()
   await expect.poll(()=>[queries.at(-1)?.get('sort'),queries.at(-1)?.get('direction')]).toEqual([key,dir])
  }
 }
})
