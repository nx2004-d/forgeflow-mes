import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test('主管在手机改派未提交的一方，超时重试使用原请求并保留对侧回执', async ({page}) => {
  await page.setViewportSize({width:375,height:812})
  await backend(page)
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:22},roles:['coordination_member'],permissions:[]}}))
  await page.route('**/prod-api/mes/coordination/summary',r=>r.fulfill({json:{code:200,data:{admin:false,supervisor:true,pending:1}}}))
  const item={
    id:7,orderId:45,workorderCode:'TEST-45',department:'包装品检',type:'CHECK',role:'SUPERVISOR',supervisorName:'本单主管',
    status:'ACTIVE',round:2,version:15,actions:['reassign','progress','escalate'],events:[],
    tasks:[
      {side:'SEND',name:'原发货人',status:'SUBMITTED',qty:0,note:'已清点，未发出'},
      {side:'RECEIVE',name:'原收货人',status:'ACCEPTED',unavailable:true}
    ],senders:[],receivers:[{userId:41,name:'新收货人',department:'包装品检'}]
  }
  const attempts=[]
  await page.route('**/prod-api/mes/coordination/cases/7',r=>r.fulfill({json:{code:200,data:item}}))
  await page.route('**/prod-api/mes/coordination/cases/7/reassign',r=>{
    attempts.push(r.request().postDataJSON())
    if(attempts.length===1) return r.fulfill({status:504,json:{code:504,msg:'等待确认'}})
    item.version++
    item.tasks[1]={side:'RECEIVE',name:'新收货人',status:'NEW'}
    item.events=[{action:'reassignReceive',round:2,name:'本单主管',note:'原收货人改派给新收货人 · 原人员已调岗'}]
    item.receivers=[]
    return r.fulfill({json:{code:200,data:item}})
  })
  await login(page,'/coordination?id=7')
  const form=page.locator('.co-actions')
  const side=form.getByLabel('改派哪一方')
  await expect(page.locator('.co-pair')).toContainText('该账号当前无法办理')
  await expect(side).toHaveValue('RECEIVE')
  await expect(side.locator('option[value="SEND"]')).toHaveCount(0)
  const submit=form.locator('button[type=submit]')
  await expect(submit).toBeDisabled()
  await form.getByLabel('新的核对人员').selectOption('41')
  await expect(form.locator('.co-warning')).toContainText('请填写改派原因')
  await form.getByLabel('改派原因').fill('原人员已调岗')
  await submit.click()
  await page.getByRole('button',{name:'重试原操作'}).click()
  await expect(page.locator('.co-events')).toContainText('改派收货方 · 第 2 轮')
  await expect(page.locator('.co-pair')).toContainText('新收货人')
  await expect(page.locator('.co-pair')).toContainText('已清点，未发出')
  expect(attempts).toHaveLength(2)
  expect(attempts[0]).toEqual({side:'RECEIVE',userId:41,version:15,note:'原人员已调岗',requestId:expect.any(String)})
  expect(attempts[1]).toEqual(attempts[0])
  await form.getByRole('button',{name:'改派核对人员'}).click()
  await expect(form.locator('.co-warning')).toContainText('暂无其他可办理的收货方人员')
  await expect(submit).toBeDisabled()
})
