import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('order identity and return action appear in the top bar',async({page})=>{
 await backend(page,{})
 await login(page,'/orders/100')
 const header=page.locator('header.topbar')
 await expect(header.getByRole('heading',{name:'订单 100001'})).toBeVisible()
 await expect(header.locator('.detail-status')).toBeVisible()
 await expect(header.getByRole('link',{name:'返回订单列表'})).toBeVisible()
 await expect(page.getByRole('button',{name:'读取最新数据'})).toHaveCount(0)
 await expect(page.locator('.core-breadcrumb')).toHaveCount(0)
 await expect(page.getByText('打印仅使用服务器已保存的数据和图稿')).toHaveCount(0)
 await expect(page.getByText('图稿保存于 MES 服务器私有目录')).toHaveCount(0)
 await page.setViewportSize({width:390,height:840})
 await expect(header.getByRole('link',{name:'返回订单列表'})).toBeVisible()
 expect(await header.evaluate(e=>e.scrollWidth-e.clientWidth)).toBe(0)
 await header.getByRole('link',{name:'返回订单列表'}).click()
 await expect(page).toHaveURL(/\/orders$/)
})
