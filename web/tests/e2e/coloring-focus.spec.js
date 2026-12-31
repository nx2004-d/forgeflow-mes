import { test, expect } from '@playwright/test'
import { login } from './fixtures'
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')

async function focusFixture(page, rows) {
  const writes=[]
  await page.route('**/prod-api/**',route=>{
    const req=route.request(), path=new URL(req.url()).pathname
    const reply=fields=>route.fulfill({json:{code:200,...fields}})
    if(path.endsWith('/captchaImage'))return reply({captchaEnabled:false})
    if(path.endsWith('/login'))return reply({token:'fixture-token'})
    if(path.endsWith('/getInfo'))return reply({user:{userId:7,userName:'测试员'},roles:['coloring_operator'],permissions:['mes:coloring:work']})
    if(path.endsWith('/getRouters'))return reply({data:[]})
    if(req.method()!=='GET')writes.push(path)
    if(path.endsWith('/task-board'))return reply({data:{rows,total:rows.length,pageNum:1,pageSize:12}})
    if(path.endsWith('/artworks'))return reply({data:[{artworkId:10}]})
    if(path.endsWith('/content'))return route.fulfill({contentType:'image/png',body:png})
    const match=path.match(/\/jobs\/(\d+)$/)
    if(match)return reply({data:{...rows[Number(match[1])-1],canOperate:true,stepFlags:{canReceive:true},assignments:[],photos:[],reports:[],inspections:[]}})
    return reply({data:{}})
  })
  return writes
}

test('上色单笔视图在电脑和手机换单后按当前任务打开，先核对再保存', async ({page},testInfo)=>{
  const rows = ['雪山','海浪','星月','露营','松树'].map((name,i)=>({
    kind:'PRODUCTION',key:'production:'+(i+1),id:i+1,serialNo:String(620086-i),styleName:name+'徽章',
    orderNo:'WO-'+(i+1),batchNo:'01',currentStep:'RECEIVE',quantity:1200-100*i,
    status:'WAIT_RECEIVE',todo:'待收料',artworkCount:i===2?0:1,artworkId:i===2?null:10+i
  }))
  const writes=await focusFixture(page,rows)
  await page.setViewportSize({width:1346,height:883})
  await login(page,'/coloring')
  const focus=page.locator('.color-focus')
  const list=page.locator('.task-card-grid')
  const toggle=page.getByRole('button',{name:'单笔查看'})
  await expect(list).toBeVisible()
  await expect(focus).toBeHidden()
  const first=await list.locator('li').first().boundingBox()
  expect(first.height).toBeLessThan(90)
  expect((await list.locator('li').nth(1).boundingBox()).y).toBeGreaterThan(first.y)
  await page.screenshot({path:testInfo.outputPath('coloring-list.png')})
  await toggle.click()
  await expect(list).toBeHidden()
  const serial=focus.locator('.cf-title strong')
  await expect(serial).toHaveText('620086')
  await expect(focus.locator('.cf-image img')).toBeVisible()
  await focus.locator('.cf-image').click()
  const preview=page.getByRole('dialog',{name:'订单图稿'})
  await expect(preview.locator('img')).toBeVisible()
  await preview.getByRole('button',{name:'关闭'}).click()
  await page.screenshot({path:testInfo.outputPath('coloring-focus.png')})
  await focus.getByLabel('预填实收件数').fill('0')
  await expect(focus.locator('.cf-primary')).toBeDisabled()
  await focus.getByRole('button',{name:'下一单'}).click()
  await expect(serial).toHaveText('620085')
  await focus.getByRole('button',{name:'下一单'}).click()
  await expect(focus.locator('.cf-image')).toContainText('暂无图稿')
  expect((await focus.locator('.cf-image').boundingBox()).height).toBeLessThan(65)
  await page.getByRole('button',{name:'返回列表',exact:true}).click()
  await expect(list).toBeVisible()
  await expect(focus).toBeHidden()
  await page.setViewportSize({width:390,height:844})
  await page.screenshot({path:testInfo.outputPath('coloring-mobile.png')})
  await toggle.click()
  await expect(focus.locator('.cf-strip button')).toHaveCount(5)
  await focus.locator('.cf-strip button').last().click()
  await expect(serial).toHaveText('620082')
  await expect(focus.locator('.cf-fact b')).toHaveText('800 件')
  await page.setViewportSize({width:320,height:710})
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await expect(focus.getByLabel('预填实收件数')).toHaveValue('800')
  await focus.getByLabel('预填实收件数').fill('798')
  await focus.locator('.cf-primary').click()
  await expect(page.locator('dialog[open] [data-step="RECEIVE"] input')).toHaveValue('798')
  expect(writes).toEqual([])
})

test('返工单笔工作区只允许指定人预填收料，并在切换后展示本轮负责人',async({page})=>{
  const rework={requestId:81,round:2,status:'WAIT_RECEIVE',sourceName:'上色样品品检',
    reason:'颜色偏差',workInstruction:'重新核对颜色',receiverName:'上色员甲',quantity:60}
  const rows=[
    {kind:'PRODUCTION',key:'production:1',id:1,serialNo:'100100',status:'WAIT_RECEIVE',todo:'待收料',quantity:60,
      currentStep:'RECEIVE',rework:{...rework,canReceive:false},artworkCount:0},
    {kind:'INTAKE',key:'intake:2',id:2,serialNo:'100101',status:'WAIT_RECEIVE',todo:'待收料',quantity:60,
      rework:{...rework,canReceive:false},artworkCount:0},
    {kind:'PRODUCTION',key:'production:3',id:3,serialNo:'100102',status:'WAIT_RECEIVE',todo:'待收料',quantity:60,
      currentStep:'RECEIVE',rework:{...rework,receiverName:'测试员',canReceive:true},artworkCount:0}
  ]
  const writes=await focusFixture(page,rows)
  await page.setViewportSize({width:1346,height:883})
  await login(page,'/coloring')
  const focus=page.locator('.color-focus')
  await page.getByRole('button',{name:'单笔查看'}).click()
  await expect(focus.locator('.cf-rework')).toContainText('整单返工 · 第2轮')
  await expect(focus.locator('.cf-rework')).toContainText('待收料 · 上色员甲')
  await expect(focus.locator('.cf-rework')).toContainText('请由指定签收人 上色员甲 确认返工收料。')
  await expect(focus.getByLabel('预填实收件数')).toHaveCount(0)
  await expect(focus.getByRole('button',{name:'当前工单 · 查看详情'})).toBeVisible()
  await focus.getByRole('button',{name:'下一单'}).click()
  await expect(focus.locator('.cf-title strong')).toHaveText('100101')
  await expect(focus.locator('.cf-primary')).toHaveCount(0)
  await expect(focus.locator('.cf-rework')).toContainText('请由指定签收人 上色员甲 确认返工收料。')
  await page.setViewportSize({width:390,height:844})
  await focus.locator('.cf-strip button').last().click()
  await expect(focus.locator('.cf-title strong')).toHaveText('100102')
  await expect(focus.locator('.cf-rework')).toContainText('待收料 · 测试员')
  await expect(focus.getByLabel('预填实收件数')).toHaveValue('60')
  await expect(focus.getByRole('button',{name:'当前工单 · 核对收料'})).toBeEnabled()
  await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await focus.locator('.cf-primary').click()
  await expect(page.getByRole('region',{name:'返工任务信息'})).toContainText('重新核对颜色')
  await expect(page.getByRole('button',{name:'确认收料',exact:true})).toBeVisible()
  expect(writes).toEqual([])
})
