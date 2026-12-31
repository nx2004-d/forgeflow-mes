import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

test('select both production sheet dates from calendars and reload saved dates',async({page})=>{
 const state=await backend(page)
 state.sheet={productName:'测试产品',orderDate:'2026-11-02',requestDate:'2026-11-03'}
 await login(page,'/orders/100?tab=sheet')
 for(const [name,day] of [['下单日期','12'],['交期','23']]){
  const input=page.getByLabel(name,{exact:true})
  await input.click()
  await page.locator('.el-picker-panel:visible td.available').getByText(day,{exact:true}).click()
  await expect(input).toHaveValue('2026-11-'+day)
  await expect(page.locator('.el-picker-panel:visible')).toHaveCount(0)
 }
 await page.getByRole('button',{name:'保存生产单',exact:true}).click()
 await expect.poll(()=>state.sheet.requestDate).toBe('2026-11-23')
 await page.reload()
 await expect(page.getByLabel('下单日期',{exact:true})).toHaveValue('2026-11-12')
 await expect(page.getByLabel('交期',{exact:true})).toHaveValue('2026-11-23')
})
