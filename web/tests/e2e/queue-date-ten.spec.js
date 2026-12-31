import {test,expect} from '@playwright/test'
import {backend,login,makeOrder} from './fixtures'
test.use({timezoneId:'America/New_York'})
test('workbench loads ten recent tasks and keeps the actual total',async({page})=>{
 await backend(page);const params=[]
 const rows=Array.from({length:12},(_,i)=>({...makeOrder(),workorderId:100+i,serialNo:String(620817-i),flowStatus:'WAIT_CLOSE',createdAt:'2026-11-02T10:53:28.000+08:00'}))
 await page.route('**/prod-api/badge/flow/my/queue?*',r=>{params.push(new URL(r.request().url()).searchParams.get('pageSize'));return r.fulfill({json:{code:200,data:{rows,total:817}}})})
 await login(page,'/');await expect(page.locator('.management-page .stat').first()).toContainText('817');await expect(page.locator('.management-page .el-table__row')).toHaveCount(10)
 expect(params).toEqual(['10']);await expect(page.getByText('显示最近10条。',{exact:false})).toBeVisible()
 await expect(page.getByRole('cell',{name:'2026-11-02 10:53',exact:true})).toHaveCount(10)
 await expect(page.getByText('最近10条 · 待接收')).toBeVisible()
})
test('board converts timezone-aware timestamps to Shanghai minutes',async({page})=>{
 await backend(page)
 const rows=[{...makeOrder(),serialNo:'100001',flowStatus:'WAIT_CLOSE',createdAt:'2026-11-02T02:53:28.000Z'},{...makeOrder(),workorderId:101,serialNo:'100002',flowStatus:'WAIT_CLOSE',createdAt:'2026-11-03 01:04:59'}]
 await page.route('**/prod-api/badge/flow/board?*',r=>r.fulfill({json:{code:200,data:{rows,total:2}}}));await login(page,'/progress/board')
 await expect(page.getByRole('cell',{name:'2026-11-02 10:53',exact:true})).toBeVisible();await expect(page.getByRole('cell',{name:'2026-11-03 01:04',exact:true})).toBeVisible()
})
