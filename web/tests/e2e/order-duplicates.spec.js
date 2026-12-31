import {test,expect} from '@playwright/test'
import {backend,login,fillIdentity} from './fixtures'

test('matching orders require confirmation and a changed customer clears the result',async({page})=>{
 await backend(page)
 await page.route('**/prod-api/mes/orders?*',route=>{
  const url=new URL(route.request().url())
  const rows=url.searchParams.get('clientCode')==='508'?[{workorderId:42,serialNo:'621000',designNo:'D-1',clientCode:'508',quantity:30,orderDate:'2026-11-01'}]:[]
  return route.fulfill({json:{code:200,data:{rows,total:rows.length}}})
 })
 await login(page,'/orders/new')
 await page.getByLabel('图号',{exact:true}).fill('D-1')
 await page.getByLabel('客户',{exact:true}).fill('508')
 await expect(page.getByText('找到 1 条相同图号和客户的订单，请核对是否为续单。')).toBeVisible()
 await expect(page.getByRole('link',{name:'流水号 621000'})).toHaveAttribute('href','/orders/42')
 await page.getByLabel('产品',{exact:true}).fill('徽章')
 await page.getByRole('button',{name:'确认创建',exact:true}).click()
 await expect(page.getByText('请先核对已有订单，并确认继续创建。')).toBeVisible()
 await page.getByLabel('客户',{exact:true}).fill('870042')
 await expect(page.getByText('未找到相同图号和客户的订单，可继续创建。')).toBeVisible()
})

test('query failure remains visible and permits normal creation',async({page})=>{
 const state=await backend(page)
 await page.route('**/prod-api/mes/orders?*',route=>route.fulfill({status:503,json:{code:503,msg:'unavailable'}}))
 await login(page,'/orders/new')
 await page.getByLabel('图号',{exact:true}).fill('D-1')
 await page.getByLabel('客户',{exact:true}).fill('508')
 await page.getByLabel('产品',{exact:true}).fill('徽章')
 await fillIdentity(page)
 await expect(page.getByText('相同订单查询暂不可用，请核对后继续创建。')).toBeVisible()
 await page.getByRole('button',{name:'确认创建',exact:true}).click()
 await expect.poll(()=>state.created).toBe(1)
})
