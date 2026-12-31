import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('progress confirmations identify the order by serial number',async({page})=>{
 const state=await backend(page);await login(page,'/orders/100?tab=progress')
 for(const name of ['接收并开始','取消订单']){
  await page.getByRole('button',{name,exact:true}).click()
  const dialog=page.getByRole('dialog');await expect(dialog).toContainText('流水号 100001');await expect(dialog).not.toContainText('WO-FIXTURE-100')
  await dialog.getByRole('button',{name:'返回'}).click()
 }
 expect(state.actionBodies).toHaveLength(0)
 await page.getByRole('button',{name:'接收并开始',exact:true}).click();await page.getByRole('dialog').getByRole('button',{name:'确认操作'}).click();await expect(page.getByRole('dialog')).toBeHidden()
 await page.getByRole('button',{name:'申请返工',exact:true}).click();await expect(page.getByRole('dialog')).toContainText('流水号 100001')
})
