import { expect, test } from '@playwright/test'
import { mockPhoto, sample } from './shipping-photos'
import { backend, login } from './fixtures'

const reply = (route, data) => route.fulfill({ json:{ code:200, data } })

test('T31 T32 发货岗不能直接关单或选择缺件出货', async ({ page }) => {
  await backend(page, { permissions:['mes:shipping:work'],roles:['shipping_operator'],nickname:'测试发货员' })
  await page.route('**/prod-api/mes/shipping/orders?**', route => reply(route,[{
    workorderId:80, serialNo:'480015', attemptNo:1, quantity:1000, version:8, stageStatus:'IN_PROGRESS',
    canShip:true, qualifiedQuantity:980, boxedQuantity:1000, paymentStatus:'PAID', artworks:[]
  }]))
  await login(page,'/shipping')
  await expect(page.locator('.shipping .sheet')).toBeVisible()
  await expect(page.getByRole('button',{ name:/关单/ })).toHaveCount(0)
  await expect(page.getByLabel('缺件',{exact:true})).toHaveCount(0)
  await expect(page.getByRole('button',{ name:'登记发货' })).toBeDisabled()
  await expect(page.locator('.missing-steps')).toContainText('20')
  await expect(page.getByRole('link',{ name:'客户确认与售后' })).toHaveCount(0)
})

const shipped = { workorderId:100, serialNo:'100001', designNo:'DRAW-1', version:12, customerStatus:'PENDING',
  shippedAt:'2026-12-19T01:23:00Z', shippedQuantity:1000, artworkId:12, canConfirm:true,
  canReport:true,canResolve:true,canJudge:false,complaints:[],batches:[{batchRef:'PLATING:12',label:'电镀批 12',qualified:1020,inspections:'9,10',
    inspectionHistory:[{id:9,quantity:1020,qualified:1000,replate:20,defects:0,inspectedAt:'2026-12-15T01:28:00Z'}]}] }
const issue = {id:3,feedback:'成品掉色',photoId:61,batchRef:'PLATING:12',createdAt:'2026-12-19T01:28:00Z',status:'OPEN'}

async function customers(page,order,role='mes:sales:work') {
  await backend(page,{permissions:[role].flat(),nickname:role==='mes:service:judge'?'测试主管':'测试业务员'})
  await page.setViewportSize({width:320,height:760})
  await page.route(/\/prod-api\/mes\/shipping\/customers(\?.*)?$/, route => reply(route,[order]))
  await login(page,'/shipping/customers?search=100001')
  await expect(page.getByRole('heading',{name:/流水号 100001/})).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
}

test('T32 业务员必须逐项核实，超时重试使用原操作号，关闭后仍可登记投诉', async ({page}) => {
  const current = {...shipped}
  const sent = []
  await customers(page,current)
  await page.route('**/prod-api/mes/shipping/customers/100/confirm', route => {
    sent.push(route.request().postDataJSON())
    if (sent.length === 1) return route.abort('connectionreset')
    Object.assign(current,{customerStatus:'CLOSED',version:13,canConfirm:false,confirmedAt:'2026-12-20T06:07:00Z'})
    return reply(route,{operationId:sent[0].operationId,workorderId:100,version:13})
  })
  const confirm = page.getByRole('button',{name:'业务员确认关单'})
  await expect(confirm).toBeDisabled()
  await page.screenshot({path:test.info().outputPath('customer-waiting.png'),fullPage:true})
  await page.getByLabel('客户已确认收货').check()
  await expect(confirm).toBeDisabled()
  await page.getByLabel('客户已确认无质量问题').check()
  await confirm.click()
  await expect(page.getByRole('button',{name:'重试原操作'})).toBeVisible()
  await page.reload()
  await page.getByRole('button',{name:'重试原操作'}).click()
  await expect(page.getByText(/原关单时间 2026-12-20 14:07/)).toBeVisible()
  await expect(confirm).toHaveCount(0)
  await expect(page.getByRole('button',{name:'登记售后'})).toBeVisible()
  expect(sent).toHaveLength(2)
  expect(sent[0]).toMatchObject({operationId:expect.any(String),expectedVersion:12,received:true,noQualityIssue:true})
  expect(sent[1]).toEqual(sent[0])
})

test('T33 业务员附问题原图登记售后，未处理前不能关单', async ({page}) => {
  const current = {...shipped,artworkUrl:'/mes/shipping/customers/100/artwork'}
  await customers(page,current)
  let sent
  await page.route('**/prod-api/mes/shipping/customers/100/complaints', route => {
    sent = route.request().postDataJSON()
    Object.assign(current,{customerStatus:'AFTER_SALES',version:13,canConfirm:false,complaints:[issue]})
    return reply(route,{operationId:sent.operationId,workorderId:100,version:13})
  })
  await page.getByRole('button',{name:'登记售后'}).click()
  await page.getByLabel('客户反馈').fill('成品掉色')
  await page.getByLabel('问题批次').selectOption('PLATING:12')
  await expect(page.getByRole('button',{name:'提交售后'})).toBeDisabled()
  await mockPhoto(page,100,'问题照片','COMPLAINT',12,true)
  await page.getByRole('button',{name:'提交售后'}).click()
  await expect(page.getByText(/待主管判责/).first()).toBeVisible()
  await expect(page.getByRole('button',{name:'业务员确认关单'})).toBeDisabled()
  await expect(page.getByRole('button',{name:'提交判责'})).toHaveCount(0)
  await expect(page.locator('.customer-order')).toContainText('电镀批 12')
  expect(sent).toMatchObject({expectedVersion:12,feedback:'成品掉色',batchRef:'PLATING:12',photoId:61})
  await expect(page.getByRole('button',{name:'查看发货时核对的原稿'})).toHaveCount(0)
  await page.getByText('查看本批检验历史').click()
  await expect(page.getByText(/实检 1020 件/)).toContainText('返镀 20 件')
  await page.screenshot({path:test.info().outputPath('customer-after-sales.png'),fullPage:true})
  await page.getByRole('button',{name:'查看问题照片原图'}).click()
  const image = page.getByRole('dialog',{name:'问题照片原图'}).getByRole('img',{name:'问题照片原图'})
  await expect(image).toBeVisible()
  expect(await image.evaluate(async img => Array.from(new Uint8Array(await (await fetch(img.src)).arrayBuffer())))).toEqual([...sample])
})

test('T33 T35 仅在有图稿读取权且原稿地址属于本单时读取原图', async ({page}) => {
  const current = {...shipped,artworkUrl:'/mes/shipping/customers/101/artwork'}
  await customers(page,current,['mes:sales:work','mes:order:artwork:read'])
  const view = page.getByRole('button',{name:'查看发货时核对的原稿'})
  await expect(view).toHaveCount(0)
  current.artworkUrl = '/mes/shipping/customers/100/artwork'
  await page.route('**/prod-api'+current.artworkUrl, route => route.fulfill({contentType:'image/png',body:sample}))
  await page.reload()
  await view.click()
  const image = page.getByRole('img',{name:'发货时核对的原稿'})
  await expect(image).toBeVisible()
  expect(await image.evaluate(async img => Array.from(new Uint8Array(await (await fetch(img.src)).arrayBuffer())))).toEqual([...sample])
})

test('T33 兼任主管的业务员只可判责其他人登记的投诉', async ({page}) => {
  const reason = '本人登记的售后不能自行判责，请另一名有判责权限的主管核实。'
  const order = {...shipped,canReport:false,canResolve:false,canConfirm:false,canJudge:true,customerStatus:'AFTER_SALES',complaints:[
    {...issue,createdBy:7,canJudge:false,judgeBlockedReason:reason},
    {...issue,id:4,createdBy:12,canJudge:true},
  ]}
  await customers(page,order,['mes:sales:work','mes:service:judge'])
  const own = page.locator('.customer-order > section').filter({has:page.getByRole('heading',{name:/售后 #3/})})
  await expect(own.getByRole('button',{name:'提交判责'})).toBeDisabled()
  await expect(own.locator('.action-reason')).toHaveText(reason)
  await expect(own.getByLabel('判责意见')).toHaveCount(0)
  await page.getByLabel('责任工序').fill('电镀')
  await page.getByLabel('判责意见').fill('已独立核实另一名业务员登记的批次')
  await expect(page.getByRole('button',{name:'提交判责'}).last()).toBeEnabled()
})

test('T33 改派后的兼岗人员不能判责本单或自行解决判过的投诉，另一条可核实并重试', async ({page}) => {
  const judgeReason='您是本单当前业务员，不能判责。请另一名有判责权限的主管核实。'
  const resolveReason='本条售后由您判责，不能自行确认解决。请主管将本单改派给另一名业务员核实处理结果。'
  const current={...shipped,canConfirm:false,customerStatus:'AFTER_SALES',complaints:[
    {...issue,createdBy:12,canJudge:false,judgeBlockedReason:judgeReason},
    {...issue,id:4,createdBy:12,status:'JUDGED',decision:'已核实印刷问题',judgedBy:7,canResolve:false,resolveBlockedReason:resolveReason},
    {...issue,id:5,createdBy:7,status:'JUDGED',decision:'已核实包装问题',judgedBy:21,canResolve:true}
  ]}
  await customers(page,current,['mes:sales:work','mes:service:judge'])
  const section=id=>page.locator('.customer-order > section').filter({has:page.getByRole('heading',{name:new RegExp('售后 #'+id)})})
  await expect(section(3).getByRole('button',{name:'提交判责'})).toBeDisabled()
  await expect(section(3).locator('.action-reason')).toHaveText(judgeReason)
  await expect(section(4).getByRole('button',{name:'确认售后已解决'})).toBeDisabled()
  await expect(section(4).locator('.action-reason')).toHaveText(resolveReason)
  await expect(section(4).getByLabel('处理结果')).toHaveCount(0)
  const requests=[]
  await page.route('**/prod-api/mes/shipping/customers/100/complaints/**',route=>{
    requests.push({path:new URL(route.request().url()).pathname,body:route.request().postDataJSON()})
    if(requests.length===1)return route.abort('connectionreset')
    current.version++
    Object.assign(current.complaints[2],{status:'RESOLVED',result:requests[1].body.result,canResolve:false})
    return reply(route,{workorderId:100,operationId:requests[1].body.operationId,version:current.version})
  })
  await section(5).getByLabel('处理结果').fill('已补寄并收到确认')
  await section(5).getByRole('button',{name:'确认售后已解决'}).click()
  await page.getByRole('button',{name:'重试原操作'}).click()
  await expect(section(5).getByRole('heading')).toContainText('已解决')
  await expect(section(5)).toContainText('已补寄并收到确认')
  await expect(section(4).getByRole('button',{name:'确认售后已解决'})).toBeDisabled()
  await expect(page.getByRole('button',{name:'业务员确认关单'})).toBeDisabled()
  expect(requests).toHaveLength(2)
  expect(requests[0].path).toBe('/prod-api/mes/shipping/customers/100/complaints/5/resolve')
  expect(requests[1]).toEqual(requests[0])
})

test('T33 主管判责后业务员在原单登记解决结果，保留原关单时间', async ({ page }) => {
  const current = {...shipped,canReport:false,canConfirm:false,canResolve:false,canJudge:true,customerStatus:'AFTER_SALES',
    confirmedAt:'2026-12-19T01:26:00Z',complaints:[{...issue}]}
  await customers(page,current,'mes:service:judge')
  const sent = []
  await page.route('**/prod-api/mes/shipping/customers/100/complaints/3/*', route => {
    const body = route.request().postDataJSON()
    sent.push(body)
    current.version++
    Object.assign(current.complaints[0],body)
    if (body.result) current.customerStatus = 'CLOSED'
    return reply(route,{workorderId:100,operationId:body.operationId,version:current.version})
  })
  await expect(page.getByRole('button',{name:'业务员确认关单'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'登记售后'})).toHaveCount(0)
  await page.getByLabel('责任工序').fill('电镀')
  await page.getByLabel('判责意见').fill('复核电镀批次后确认')
  await page.getByRole('button',{name:'提交判责'}).click()
  await expect(page.getByText(/判责已保存/)).toBeVisible()
  await expect(page.getByRole('button',{name:'确认售后已解决'})).toHaveCount(0)
  Object.assign(current,{canReport:true,canResolve:true,canJudge:false})
  await page.route('**/prod-api/getInfo',route => route.fulfill({json:{code:200,user:{userId:24,userName:'sales'},roles:['sales'],permissions:['mes:sales:work']}}))
  await page.reload()
  await page.getByLabel('处理结果').fill('已退回原厂修复并复验')
  await page.getByRole('button',{name:'确认售后已解决'}).click()
  await expect(page.getByText(/已保存售后处理结果/)).toBeVisible()
  await expect(page.getByText(/原关单时间 2026-12-19 09:26/)).toBeVisible()
  await expect(page.getByRole('button',{name:'业务员确认关单'})).toHaveCount(0)
  expect(sent[0]).toMatchObject({expectedVersion:12,responsibility:'电镀',decision:'复核电镀批次后确认'})
  expect(sent[1]).toMatchObject({expectedVersion:13,result:'已退回原厂修复并复验'})
})

test('T38 历史关单不出现客户已确认或补关单', async ({page}) => {
  await customers(page,{...shipped,customerStatus:'LEGACY',shippedQuantity:null,canConfirm:false})
  await expect(page.locator('.customer-order')).toContainText('历史关单，客户确认记录待核')
  await expect(page.getByRole('button',{name:'业务员确认关单'})).toHaveCount(0)
  await expect(page.getByText(/客户已确认收货/)).toHaveCount(0)
})


test('T33 T35 共享手机允许超时后本人重试，换人和主动退出清除敏感表单及待上传照片', async ({page}) => {
  await customers(page,shipped)
  const seed = user => page.evaluate(async user => {
    sessionStorage.setItem('forgeflow-shipping-ship:'+user+':100:1', JSON.stringify({address:'合成地址'}))
    sessionStorage.setItem('forgeflow-shipping-close:'+user+':100:1', JSON.stringify({trackingNo:'旧单号'}))
    sessionStorage.setItem('forgeflow-v3-operation:'+user+':customer:100', JSON.stringify({
      url:'/mes/shipping/customers/100/complaints',body:{operationId:'test',feedback:'合成反馈'}}))
    sessionStorage.setItem('forgeflow-v3-operation:'+user+':order:100','keep')
    sessionStorage.setItem('forgeflow-v3-operation:'+user+':costs:100','pending')
    await new Promise((resolve,reject) => {
      const request = indexedDB.open('forgeflow-order-artwork-staging',1)
      request.onupgradeneeded = () => request.result.createObjectStore('files',{keyPath:'key'})
      request.onerror = () => reject(request.error)
      request.onsuccess = () => {
        const tx = request.result.transaction('files','readwrite')
        for (const scope of ['progress-image:shipping:100:COMPLAINT:12','order:100']) {
          tx.objectStore('files').put({key:user+':'+scope,user:String(user),scope,file:new Blob(['test'])})
        }
        tx.oncomplete = () => { request.result.close(); resolve() }
        tx.onabort = () => reject(tx.error)
      }
    })
  },user)
  const check = async (user,retained) => {
    const values = await page.evaluate(async user => {
      const files = await new Promise((resolve,reject) => {
        const request = indexedDB.open('forgeflow-order-artwork-staging',1)
        request.onerror = () => reject(request.error)
        request.onsuccess = () => {
          const keys = request.result.transaction('files').objectStore('files').getAllKeys()
          keys.onsuccess = () => { request.result.close(); resolve(keys.result) }
          keys.onerror = () => reject(keys.error)
        }
      })
      return [sessionStorage.getItem('forgeflow-shipping-ship:'+user+':100:1') !== null,
        sessionStorage.getItem('forgeflow-shipping-close:'+user+':100:1') !== null,
        sessionStorage.getItem('forgeflow-v3-operation:'+user+':customer:100') !== null,
        sessionStorage.getItem('forgeflow-v3-operation:'+user+':costs:100') !== null,
        files.includes(user+':progress-image:shipping:100:COMPLAINT:12'),
        sessionStorage.getItem('forgeflow-v3-operation:'+user+':order:100'),files.includes(user+':order:100')]
    },user)
    expect(values).toEqual([retained,retained,retained,retained,retained,'keep',true])
  }
  const expire = async () => {
    await page.evaluate(() => window.dispatchEvent(new Event('forgeflow-session-expired')))
    await expect(page).toHaveURL(/\/login/)
  }
  await seed(7)
  await expire()
  await login(page,'/shipping/customers')
  await expect(page.getByRole('button',{name:'重试原操作'})).toBeVisible()
  await check(7,true)
  await expire()
  await page.route('**/prod-api/getInfo', route => route.fulfill({json:{code:200,user:{userId:70,userName:'sales'},roles:['sales'],permissions:['mes:sales:work']}}))
  await login(page,'/shipping/customers')
  await expect(page.getByRole('heading',{name:/流水号 100001/})).toBeVisible()
  await expect(page.getByRole('button',{name:'重试原操作'})).toHaveCount(0)
  await check(7,false)
  await seed(70)
  await page.route('**/prod-api/logout', route => route.abort('connectionreset'))
  await page.getByRole('button',{name:'退出登录'}).click()
  await expect(page).toHaveURL(/\/login/)
  await check(70,false)
})
