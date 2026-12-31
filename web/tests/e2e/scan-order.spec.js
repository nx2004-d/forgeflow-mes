import {test,expect} from '@playwright/test'
import QRCode from 'qrcode'
import { PNG } from 'pngjs'
import { backend,login } from './fixtures'

async function file(...payloads) {
  const canvas=new PNG({width:240*payloads.length,height:240})
  canvas.data.fill(255)
  for (const [index,code] of payloads.entries()) {
    const image=PNG.sync.read(await QRCode.toBuffer(code,{width:220}))
    PNG.bitblt(image,canvas,0,0,220,220,10+index*240,10)
  }
  return {name:'label.png',mimeType:'image/png',buffer:PNG.sync.write(canvas)}
}
async function setup(page,path) {
  await page.setViewportSize({width:320,height:710})
  await backend(page,{permissions:['mes:route:inspect']})
  const state={reads:[],writes:[],lost:false}
  page.on('request',r=>{if(r.method()==='POST' && !r.url().endsWith('/login'))state.writes.push(r.url())})
  await page.route(/\/prod-api\/mes\/routes\/lots(\?.*)?$/,r=>{
    const query=new URL(r.request().url()).search
    if (query) state.reads.push(query)
    if (query && state.lost) return r.abort('connectionreset')
    return r.fulfill({json:{code:200,data:query?[{workorderId:100,serialNo:'100001',orderNo:'WO-100',name:'冲压品检',designNo:'A-2',required:12,
      artworkUrl:'/mes/routes/orders/100/lots/artwork',lots:[{lotId:1,canRead:true,batchNo:'B1',state:'WAIT_CHECK',quantity:12,name:'冲压品检',actions:['CHECK']}]}]:[]}})
  })
  await page.route('**/prod-api/mes/routes/orders/100/lots/artwork?thumbnail=true',async r=>r.fulfill({contentType:'image/png',body:(await file('ART-2')).buffer}))
  await login(page,path)
  return state
}
for (const path of ['/scan/upload','/lots']) {
  test('手机扫码多码不查单，单码只核对缩略图和批次 '+path,async({page})=>{
    const state=await setup(page,path)
    await expect(page.getByRole('button',{name:'扫码查单'})).toBeEnabled()
    const input=page.locator('input[aria-label="二维码图片"]')
    await input.setInputFiles(await file('WO-100','WO-101'))
    await expect(page.getByText(/检测到多个二维码/)).toBeVisible()
    expect(state.reads).toEqual([])
    await page.getByRole('button',{name:'扫码查单'}).click()
    const [chooser]=await Promise.all([page.waitForEvent('filechooser'),page.getByRole('button',{name:'拍照',exact:true}).click()])
    await chooser.setFiles(await file('WO-100'))
    const card=page.getByRole('region',{name:'扫码核对'})
    await expect(card).toContainText('批次 B1 · 冲压品检 · 12 件')
    await expect(card).toContainText('提交专检')
    await expect(card.getByRole('img',{name:'当前核定图稿'})).toBeVisible()
    expect(state.reads).toEqual(['?orderNo=WO-100'])
    expect(state.writes).toEqual([])
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
    if(path==='/lots'){
      await page.getByRole('button',{name:'刷新',exact:true}).click()
      await expect(card).toContainText('批次 B1')
      expect(state.reads).toEqual(['?orderNo=WO-100','?orderNo=WO-100'])
    }
    const before=state.reads.length
    await input.setInputFiles(await file('WO-100','WO-101','WO-102'))
    await expect(page.getByText(/检测到多个二维码|未识别到唯一有效/)).toBeVisible()
    await expect(card).toHaveCount(0)
    await expect(page.getByLabel(path==='/lots'?'生产流水号':'订单编号',{exact:true})).toHaveValue('')
    expect(state.reads).toHaveLength(before)
  })
}
test('批次扫码断网重查只重发查询',async({page})=>{
  const state=await setup(page,'/lots')
  state.lost=true
  await page.locator('input[aria-label="二维码图片"]').setInputFiles(await file('100001'))
  await expect(page.getByRole('alert')).toContainText('网络中断')
  state.lost=false
  await page.getByRole('button',{name:'重新查询'}).click()
  await expect(page.getByRole('region',{name:'扫码核对'})).toContainText('100001')
  expect(state.reads).toEqual(['?search=100001','?search=100001'])
  expect(state.writes).toEqual([])
})

for (const [name,query,reply,reason] of [
  ['多候选','orderNo=WO-100',{code:200,data:[{workorderId:1,orderNo:'WO-100'},{workorderId:2,orderNo:'WO-100'}]},'多个'],
  ['跨类型同号','orderNo=100001',{code:200,data:[{workorderId:1,serialNo:'100001',orderNo:'OTHER'}]},'编号不一致'],
  ['流水号误配','serialNo=100001',{code:200,data:[{workorderId:1,serialNo:'100002',orderNo:'100001'}]},'编号不一致'],
  ['无权','serialNo=100001',{code:403,msg:'拒绝访问'},'无权限'],
  ['入口混号','serialNo=100001&orderNo=100001',null,'不唯一'],
  ['编号重复','serialNo=100001&serialNo=100001',null,'不唯一']
]){
  test('冷启动扫码遇到'+name+'不退回旧单',async({page})=>{
    const state=await backend(page,{permissions:['mes:route:inspect','mes:pro:workorder:list']})
    const calls=[]
    await page.route('**/prod-api/mes/routes/lots?*',r=>{
      calls.push(r.request().url())
      return r.fulfill({json:reply||{code:200,data:[]}})
    })
    await login(page,'/scan/upload?'+query)
    await expect(page.getByRole('alert')).toContainText(reason)
    expect(calls).toHaveLength(reply?1:0)
    expect(state.requests.filter(r=>r.path.includes('resolve'))).toEqual([])
  })
}
