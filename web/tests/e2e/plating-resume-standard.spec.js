import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

test.skip(process.env.VITE_ENABLE_PLATING_MOBILE === 'true', '仅验证标准电镀接口')
test.use({viewport:{width:390,height:844},serviceWorkers:'block'})

for (const found of [true,false]) {
  test(found?'标准工作台按回货行和已检数续交原表':'标准工作台缺少实检历史时禁止续交',async({page})=>{
    await backend(page,{permissions:['mes:plating:manage']})
    const ok=(route,data)=>route.fulfill({json:{code:200,data}})
    const posted=[],requests=[]
    const lot={reviewVersion:'r1',workorderId:12,serialNo:'460012',dispatchId:31,dispatchLineId:32,returnId:51,returnLineId:52,
      sourceBatch:'测试批',supplierName:'模拟电镀厂',platingColor:'亮镍',quantity:30}
    await page.route('**/prod-api/mes/quality/checks/78/resume',route=>ok(route,{
      id:78,orderId:12,serialNo:'460012',stageId:5,attemptNo:1,batchKey:'RETURN-52-10',quantity:30,passed:27,rejected:3,
      source:{replateQuantity:3,defectQuantity:0,remark:'原表备注'}
    }))
    await page.route('**/prod-api/mes/plating/**',route=>{
      const req=route.request(),url=new URL(req.url())
      const path=url.pathname.split('/mes/plating/')[1]
      requests.push(path)
      if(path==='scan'){
        expect(Object.fromEntries(url.searchParams)).toEqual({stageKey:'BEFORE',lane:'INSPECTION',batch:'R-52'})
        return ok(route,{status:'MATCH',matches:[lot]})
      }
      if(path==='dispatches/31')return ok(route,{returns:[{returnId:51,lines:[{
        ...lot,quantity:40,pendingInspectionQuantity:30,inspections:found?[{quantity:10}]:undefined
      }]}]})
      if(path==='returns/51/inspect'){
        posted.push(req.postDataJSON().lines)
        return ok(route,{})
      }
      if(path==='scope')return ok(route,{stageKeys:['BEFORE']})
      return ok(route,{rows:[],total:0})
    })
    await login(page,'/plating?batch=460012&resumeCheck=78')
    if(!found){
      await expect(page.getByRole('alert')).toContainText('新版电镀工作台')
      await expect(page.getByRole('dialog')).toHaveCount(0)
      expect(posted).toEqual([])
    }else{
      const sheet=page.getByRole('dialog',{name:'质检'})
      const confirm=sheet.getByRole('button',{name:'确认续交原质检单'})
      await expect(sheet).toContainText('实检 30 件，合格 27 件，不合格 3 件')
      await expect(confirm).toBeDisabled()
      await sheet.getByRole('checkbox').check()
      expect(posted).toEqual([])
      await confirm.click()
      await page.locator('.smart-review .commit').click()
      await expect.poll(()=>posted).toEqual([[{reviewVersion:'r1',returnLineId:52,quantity:30,qualifiedQuantity:27,replateQuantity:3,defectQuantity:0,remark:'原表备注',resumeCheckId:78}]])
    }
    expect(requests.some(path=>path.startsWith('mobile/'))).toBe(false)
  })
}
