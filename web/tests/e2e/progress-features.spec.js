import { expect,test } from '@playwright/test'
import { backend,login } from './fixtures'

const batch=process.env.VITE_ENABLE_BATCH_PROGRESS!=='false'
const images=process.env.VITE_ENABLE_PROGRESS_IMAGES!=='false'

test('手机端按开关显示批量报工和进度图片入口，关闭时可按工序手动操作',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  const state=await backend(page)
  await login(page,'/orders')
  await expect(page.getByRole('link',{name:/100001.*FIXTURE-DRAWING/})).toBeVisible()
  for(const title of ['黑白稿批量报工','模具照片报工','上传图片并识别']){
    const enabled=title==='上传图片并识别'?images:batch
    const button=page.getByRole('button',{name:title,exact:true})
    if(enabled)await expect(button).toBeEnabled()
    else await expect(button).toHaveCount(0)
  }
  const guidance=page.getByText(/未启用.*请在订单的生产进度中按工序办理/)
  if(batch&&images)await expect(guidance).toHaveCount(0)
  else {
    await expect(guidance).toBeVisible()
    if(!batch)await expect(guidance).toContainText('批量报工')
    if(!images)await expect(guidance).toContainText('进度图片识别')
  }
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.goto('/orders/100?tab=progress')
  await expect(page.getByRole('button',{name:'接收并开始',exact:true})).toBeEnabled()
  await expect(page.locator('.progress-image-upload input')).toHaveCount(images?1:0)
  expect(state.requests.filter(r=>/batch-progress|progress-image/.test(r.path)&&r.method==='POST')).toEqual([])
})
test('没有图片上传权限的员工看不到图片和批量入口或开关提示',async({page})=>{
  await backend(page,{permissions:['mes:pro:workorder:list','mes:pro:workorder:query']})
  await login(page,'/orders')
  await expect(page.getByRole('heading',{name:/订单列表/}).first()).toBeVisible()
  await expect(page.getByRole('button',{name:/黑白稿批量报工|模具照片报工|上传图片并识别/})).toHaveCount(0)
  await expect(page.getByText(/未启用.*请在订单的生产进度中按工序办理/)).toHaveCount(0)
})
