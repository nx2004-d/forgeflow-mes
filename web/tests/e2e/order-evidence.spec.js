import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

const drawing = {kind:'art',recordId:'68',category:'黑白稿',name:'客户原稿.png',revision:1,
  usageLabel:'版本留档',designNo:'P-1',uploader:'开单员',atTime:'2026-12-20 08:00:00'}
const screen = {kind:'screen',recordId:'73',category:'印刷网版',screenVersion:2,pages:0,name:'图稿.cdr'}
const scope = {orderId:'100',serialNo:'100001',designNo:'P-2',entries:[drawing,screen]}
const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=','base64')

test('附件清单按需读图，历史稿明确标识，下载原件另发鉴权请求',async ({page})=>{
  await backend(page)
  const reads=[]
  await page.route('**/prod-api/mes/orders/100/evidence',r=>{
    reads.push('index')
    return r.fulfill({json:{code:200,data:{...scope,canDownload:true}}})
  })
  await page.route('**/prod-api/mes/orders/100/evidence/art/68*',r=>{
    const url=new URL(r.request().url())
    reads.push([url.searchParams.get('download'),!!r.request().headers().authorization])
    return r.fulfill({body:png,contentType:'image/png'})
  })
  await login(page,'/orders/100?tab=sheet')
  const tab=page.getByRole('tab',{name:'附件凭证'})
  await expect(tab).toBeVisible()
  expect(reads).toEqual([])
  await tab.click()
  const region=page.getByRole('region',{name:'订单附件凭证'})
  const first=region.getByRole('listitem').filter({hasText:'版本留档'})
  await expect(first).toContainText('图号 P-1')
  await expect(first).toContainText('订单版本 1')
  await expect(region.getByRole('heading')).toContainText('P-2')
  expect(reads).toEqual(['index'])
  await first.getByRole('button',{name:'预览'}).click()
  await expect(page.getByRole('dialog').locator('img')).toBeVisible()
  await page.getByRole('dialog').getByRole('button',{name:'关闭'}).click()
  await first.getByRole('button',{name:'查看原图'}).click()
  await expect(page.getByRole('dialog').getByRole('heading')).toContainText('原图')
  await expect(page.getByRole('dialog').locator('img')).toBeVisible()
  await page.getByRole('dialog').getByRole('button',{name:'关闭'}).click()
  const download=page.waitForEvent('download')
  await first.getByRole('button',{name:'下载原件'}).click()
  expect((await download).suggestedFilename()).toMatch(/\.png$/)
  expect(reads).toEqual(['index',[null,true],['true',true],['true',true]])
  await page.getByRole('tab',{name:'生产单',exact:true}).click()
  await expect(region).toHaveCount(0)
})

test('同一张原稿的工序质检与批次复检分别显示来源，历史检查留档不冒用订单版次',async ({page})=>{
  await page.setViewportSize({width:320,height:650})
  await backend(page)
  const entries=[
    {kind:'quality',recordId:'32',category:'工序质检',batchNo:'样品申请 8',checkId:32,ruleId:7,artworkId:68,
      roundNo:1,attemptNo:1,designNo:'P-1',usageLabel:'历史留档'},
    {kind:'lot',recordId:'33',category:'批次质检',batchNo:'B123',checkId:44,ruleId:9,artworkId:68,
      roundNo:2,attemptNo:3,sampleRound:2,designNo:'P-1',revision:4}
  ]
  await page.route('**/prod-api/mes/orders/100/evidence',r=>r.fulfill({json:{code:200,data:{...scope,entries,canDownload:false}}}))
  await login(page,'/orders/100?tab=evidence')
  const region=page.getByRole('region',{name:'订单附件凭证'})
  const old=region.getByRole('listitem').filter({hasText:'质检 #32'})
  await expect(old).toContainText('历史留档')
  await expect(old).toContainText('原稿 #68，检查标准 #7')
  await expect(old).toContainText('样品申请 8')
  await expect(old).not.toContainText('订单版本')
  const lot=region.getByRole('listitem').filter({hasText:'质检 #44'})
  await expect(lot).toContainText('订单版本 4，原稿 #68，检查标准 #9')
  await expect(lot).toContainText('批次 B123，工序第 3 轮，打样第 2 轮，批内第 2 轮')
  expect(await region.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBe(true)
})

test('手机端截住其他订单的附件回包，重新读取时按权限隐藏下载',async ({page})=>{
  await page.setViewportSize({width:390,height:844})
  await backend(page)
  let reads=0
  await page.route('**/prod-api/mes/orders/100/evidence',r=>r.fulfill({json:{
    code:200,data:{...scope,orderId:++reads===1?'101':'100',canDownload:false}
  }}))
  await login(page,'/orders/100?tab=evidence')
  const panel=page.getByRole('region',{name:'订单附件凭证'})
  await expect(panel.getByRole('alert')).toContainText('与当前订单不符')
  await expect(panel.getByRole('listitem')).toHaveCount(0)
  await panel.getByRole('button',{name:'刷新'}).click()
  await expect(panel.getByRole('listitem')).toHaveCount(2)
  await expect(panel.getByRole('button',{name:'查看原图'})).toHaveCount(0)
  await panel.getByRole('combobox').selectOption('印刷网版')
  await expect(panel.getByRole('listitem')).toHaveCount(1)
  await expect(panel).toContainText('请由有下载权限的同事核对')
  await expect(panel.getByRole('button',{name:'下载原件'})).toHaveCount(0)
  expect(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1)).toBe(true)
})
