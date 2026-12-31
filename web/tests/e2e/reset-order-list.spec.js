import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('customer stays searchable without sorting and refresh restores the initial list',async({page})=>{
 await backend(page);const queries=[]
 await page.route('**/prod-api/mes/orders?*',route=>{
  queries.push(new URL(route.request().url()).searchParams)
  return route.fulfill({json:{code:200,data:{rows:[{workorderId:9,serialNo:'100009'}],total:90}}})
 })
 await login(page,'/orders')
 await expect(page.getByRole('columnheader',{name:'客户',exact:true})).toBeVisible()
 for(const name of ['客户','图号','数量']){
  await expect(page.getByRole('columnheader',{name,exact:true})).toHaveCount(1)
  await expect(page.getByRole('button',{name:'按 '+name+' 排序'})).toHaveCount(0)
 }
 await expect(page.getByLabel('客户',{exact:true})).toBeHidden()
 await page.getByLabel('搜索流水号或 PO').fill('100009')
 await page.getByRole('button',{name:'查询',exact:true}).click()
 await expect.poll(()=>queries.at(-1)?.get('keyword')).toBe('100009')
 await page.getByRole('button',{name:'筛选',exact:true}).click()
 await page.getByRole('combobox',{name:'客户',exact:true}).fill('508')
 await page.getByRole('option',{name:/测试客户/}).click()
 await page.getByRole('button',{name:'搜索全部订单'}).click()
 await expect.poll(()=>queries.at(-1)?.get('customerId')).toBe('108')
 await page.getByRole('columnheader').filter({has:page.getByRole('button',{name:'按 下单日期 排序'})}).click()
 await page.locator('.el-pagination .number').filter({hasText:/^2$/}).click()
 await expect.poll(()=>queries.at(-1)?.get('pageNum')).toBe('2')
 expect(queries.every(q=>q.get('pageSize')==='10')).toBe(true)
 await page.getByRole('button',{name:'刷新',exact:true}).click()
 await expect(page.getByLabel('搜索流水号或 PO')).toHaveValue('')
 await expect.poll(()=>['sort','direction','pageNum','pageSize','customerId','keyword'].map(k=>queries.at(-1)?.get(k)||'')).toEqual(['serialNo','desc','1','10','',''])
 await page.getByRole('button',{name:'筛选',exact:true}).click()
 await expect(page.getByRole('combobox',{name:'客户',exact:true})).toHaveValue('')
 await expect(page.getByRole('button',{name:'清除客户筛选'})).toHaveCount(0)
 await expect(page.locator('th.descending').filter({hasText:'流水号'})).toBeVisible()
})
