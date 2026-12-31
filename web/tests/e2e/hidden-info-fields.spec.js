import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('removed columns are hidden and unrelated saved values remain intact',async({page})=>{
 const state=await backend(page);state.info={purchaseOrderNo:'PO-OLD',businessProcessNote:'保留工序',remark:'原备注'}
 await login(page,'/orders');for(const title of ['进度日期','进度明细','工序'])await expect(page.getByRole('columnheader',{name:title,exact:true})).toHaveCount(0)
 await page.goto('/orders/100?tab=info');for(const title of ['进度日期','进度明细','工序'])await expect(page.getByLabel(title,{exact:true})).toHaveCount(0)
 await page.getByLabel('备注',{exact:true}).fill('修改备注');await page.getByRole('button',{name:'保存业务资料'}).click();await expect(page.getByText('业务资料已保存',{exact:true})).toBeVisible()
 const patch=state.requests.find(r=>r.method==='PATCH'&&r.path==='/mes/orders/100');expect(patch.body.orderInfo).toEqual({remark:'修改备注'});expect(state.info.businessProcessNote).toBe('保留工序');expect(state.requests.filter(r=>r.method==='PATCH'&&r.path.includes('historical-progress'))).toHaveLength(0)
})
