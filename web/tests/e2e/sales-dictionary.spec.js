import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('开单词典人员与开单真实业务员 ID 同步，添加第二人后可选',async({page})=>{
 await backend(page)
 let sales=[{userId:91,name:'阿明'}]
 await page.route('**/prod-api/mes/orders/execution/options',r=>r.fulfill({json:{code:200,data:{sales,mould:[]}}}))
 await login(page,'/order-dict')
 const roster=page.getByRole('region',{name:'业务员开单选项'})
 await expect(roster.getByText('阿明',{exact:true})).toBeVisible()
 sales.push({userId:92,name:'测试业务乙'})
 await roster.getByRole('button',{name:'刷新业务员'}).click()
 await expect(roster.getByText('测试业务乙',{exact:true})).toBeVisible()
 await page.goto('/orders/new')
 const dropdown=page.getByLabel('业务员',{exact:true})
 await expect(dropdown.locator('option')).toHaveText(['请选择','阿明','测试业务乙'])
 await dropdown.selectOption({label:'测试业务乙'})
 await expect(dropdown).toHaveValue('92')
})

test('没有开单权限的词典读者不会请求业务员名单',async({page})=>{
 await backend(page,{permissions:['mes:order-dict:list']})
 let requested=0
 await page.route('**/prod-api/mes/orders/execution/options',r=>{requested++;return r.fulfill({json:{code:403,msg:'无权限'}})})
 await login(page,'/order-dict')
 await expect(page.getByText(/当前账号无开单人员名单查看权限/)).toBeVisible()
 expect(requested).toBe(0)
})
