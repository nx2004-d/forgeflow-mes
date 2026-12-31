import { expect, test } from '@playwright/test'
import { createHash } from 'node:crypto'
import QRCode from 'qrcode'
import { login } from './fixtures'

const people = ['甲','乙','丙','丁','戊'].map((name,i) => ({ id:i+1, name, active:true, pending:1, aliases:[] }))
const taskDefaults = { version:0, type:'SAMPLE', status:'READY', sourceDate:'2026-06-22', overallStatus:'OPEN', screenCount:0, completedQty:0 }
const firstOrder = { assignmentId:1, workorderId:801, designNo:'481208F02', orderNo:'WO-SYNTHETIC-801', serialNo:'480801', orderUploadedOn:'2026-06-10', orderModifiedOn:'2026-06-12', hasArtwork:true, personId:1, personName:'甲' }
const otherOrder = { assignmentId:2, workorderId:802, designNo:'481209E01', orderNo:'WO-SYNTHETIC-802', serialNo:'480802', orderUploadedOn:'2026-06-11', orderModifiedOn:'2026-06-11', hasArtwork:false, personId:3, personName:'丙', notes:'不打样直接大货' }
const tasks = [
  ...['2432','721','7593','4625'].flatMap((color,i) => ['SAMPLE','BULK'].map((type,j) => ({
    ...taskDefaults,...firstOrder,color,colorRaw:color,type,id:i*2+j+1,screenCount:i===0 ? 1 : 0
  }))),
  { ...taskDefaults,...otherOrder,color:'White',colorRaw:'white',id:9,status:'SKIPPED' },
  { ...taskDefaults,...otherOrder,color:'White',colorRaw:'white',id:10,type:'BULK' },
  { ...taskDefaults,...firstOrder,assignmentId:4,workorderId:804,designNo:'481210M01',serialNo:'480804',orderUploadedOn:'2026-06-13',color:'Red',id:11,status:'DONE' },
  { ...taskDefaults,...firstOrder,assignmentId:4,workorderId:804,designNo:'481210M01',serialNo:'480804',orderUploadedOn:'2026-06-13',color:'Red',id:12,type:'BULK',status:'SKIPPED' },
  { ...taskDefaults,...firstOrder,assignmentId:5,workorderId:805,designNo:'481210M02',serialNo:'480805',orderUploadedOn:'2026-06-14',color:'Orange',id:13,status:'DONE' },
  { ...taskDefaults,...firstOrder,assignmentId:6,workorderId:805,designNo:'481210M02',serialNo:'480805',orderUploadedOn:'2026-06-14',color:'Orange',id:14,type:'BULK',status:'EXCEPTION' }
]
const archive = [
  { designNo:firstOrder.designNo, personId:1, personName:'甲', otherPeople:[],
    orders:[firstOrder], sourceNames:['DEMO260622-1-甲.ai'], sourceCount:1, status:'MATCHED' },
  { designNo:otherOrder.designNo, personId:3, personName:'丙', otherPeople:['甲'],
    orders:[otherOrder,{workorderId:803,serialNo:'480803',orderNo:'WO-SYNTHETIC-803',orderUploadedOn:'2026-06-12',orderModifiedOn:'2026-06-13',hasArtwork:true,artworkCount:2}], sourceNames:['DEMO260725-1-丙.ai'], sourceCount:1, status:'MULTIPLE' },
  { designNo:'', personName:'己', personKnown:false, otherPeople:[], orders:[],
    sourceNames:['DEMO260722-1-己.ai'], sourceCount:1, status:'UNREAD' }
]
const duplicateOrder = { workorderId:803,designNo:otherOrder.designNo,serialNo:'480803',orderNo:'WO-SYNTHETIC-803' }
const openTask = task => !['DONE','SKIPPED'].includes(task.status)
const orderStatus = tasks => tasks.some(task=>task.status==='EXCEPTION') ? 'EXCEPTION' : tasks.some(openTask) ? 'OPEN' : tasks.length ? 'DONE' : 'UNASSIGNED'

async function fixture(page, { manage=false, loseReport=false, losePhoto=false, loseCompletion=false, holdArchive, holdFirstPhoto } = {}) {
  const state = { rows:structuredClone(tasks), queries:[], archiveQueries:[], reports:[], reads:[],
    photos:new Map(), photoRequests:[], photoReads:[], photoLists:[], artworkReads:[], recognition:[], targets:[],
    photoTypes:new Map(), photoTypeChanges:[], photoCompletions:[], completionResults:new Map() }
  const workflow = workorderId => {
    const photos = state.photos.get(String(workorderId)) || []
    const history = [...photos].reverse()
    const tasks = state.rows.filter(row=>row.workorderId===Number(workorderId))
    const soleTask = tasks.length===1 ? tasks[0] : null
    const reclassifiableTaskId = soleTask?.status==='READY' && ['SAMPLE','BULK'].includes(soleTask.type)
      && !soleTask.startedAt && !soleTask.completedAt && !soleTask.completedQty ? soleTask.id : null
    return {
      productionType:state.photoTypes.get(String(workorderId)) || history.find(photo=>photo.productionType)?.productionType || null,
      latestPhotoAt:history[0]?.createdAt || null,
      hasSavedPhotos:photos.length>0,
      evidenceTypes:[...new Set(photos.map(photo=>photo.productionType).filter(Boolean))],
      tasks, reclassifiableTaskId, overallStatus:orderStatus(tasks)
    }
  }
  const image = await QRCode.toBuffer('Printing fixture screen')
  await page.route('**/prod-api/**', async route => {
    const request = route.request()
    const url = new URL(request.url())
    const path = url.pathname.slice('/prod-api'.length)
    const query = Object.fromEntries(url.searchParams)
    const personIds = (query.personIds || query.personId)?.split(',').map(Number)
    const matchesPerson = ({personId}) => !personIds || personIds.includes(personId)
    const matchesActivity = order => !query.activityDate || [order.orderUploadedOn,order.orderModifiedOn].includes(query.activityDate)
    const reply = data => route.fulfill({ json:{ code:200,data } })
    if (path==='/captchaImage') return route.fulfill({ json:{ code:200,captchaEnabled:false } })
    if (path==='/login') return route.fulfill({ json:{ code:200,token:'printing-test-session' } })
    if (path==='/getInfo') return route.fulfill({ json:{
      code:200, user:{ userId:8,userName:'fixture' },
      roles:[manage?'admin':'printing_operator'], permissions:manage?['*:*:*']:['mes:printing:work']
    } })
    if (path==='/getRouters') return reply([])
    if (path==='/mes/production-arrivals') return reply({cursor:'0',arrivals:[]})
    if (path==='/mes/printing/dispatch-queue/my-orders') return reply([])
    if (manage && path==='/mes/printing/dispatch-queue') return reply({rows:[],people})
    if (manage && path==='/mes/printing/dispatch-tasks') return reply({rows:[]})
    if (path==='/mes/printing/people') return reply(people)
    const handoff = /^\/mes\/stage-handoffs\/orders\/(\d+)$/.exec(path)
    if (handoff) return reply({orderId:Number(handoff[1]),stages:[],enabled:true})
    const movement = /^\/badge\/flow\/orders\/(\d+)\/allowed-actions$/.exec(path)
    if (movement) return reply({order:{workorderId:Number(movement[1])},allowedActions:[]})
    if (path==='/mes/printing/archive') {
      state.archiveQueries.push(query)
      if (holdArchive) await holdArchive(query)
      const search = query.search?.toLowerCase()
      const assigned = new Set(state.rows.map(task => task.workorderId))
      const rows = archive
        .filter(matchesPerson)
        .map(row => ({...row,orders:row.orders.filter(order => matchesActivity(order) && (!query.unassignedOnly || !assigned.has(order.workorderId)))
          .map(order=>({...order,latestPhotoAt:workflow(order.workorderId).latestPhotoAt}))}))
        .filter(row => (!query.unassignedOnly || row.orders.length) &&
          (!search || [row.designNo,...row.orders.flatMap(order => [order.serialNo,order.orderNo])].some(value => value.toLowerCase().includes(search))))
      return reply({ rows, total:rows.length, page:1, pageSize:20 })
    }
    const artworkPath = /^\/mes\/printing\/orders\/(\d+)\/artwork$/.exec(path)
    if (artworkPath) {
      state.artworkReads.push({workorderId:artworkPath[1],full:query.full,auth:request.headers().authorization,
        ...(query.index ? {index:query.index} : {})})
      return route.fulfill({contentType:'image/png',body:image})
    }

    const photoTools = /^\/mes\/printing\/orders\/(\d+)\/photos\/(recognize|targets)$/.exec(path)
    if (photoTools) {
      const [,workorderId,tool] = photoTools
      const auth = request.headers().authorization
      if (tool==='targets') {
        state.targets.push({workorderId,search:query.search,auth})
        return reply({ rows:[firstOrder,otherOrder,duplicateOrder].filter(order => [order.designNo,order.serialNo].includes(query.search)) })
      }
      const form = await new Response(request.postDataBuffer(),{ headers:{ 'content-type':request.headers()['content-type'] } }).formData()
      const originalName = form.get('file').name
      state.recognition.push({workorderId,originalName,auth})
      if (originalName==='multi-text.png') return reply({ status:'OK',recognizedCount:2,detections:[
        {designNo:firstOrder.designNo,candidates:[firstOrder]}, {designNo:otherOrder.designNo,candidates:[otherOrder,duplicateOrder]}
      ] })
      return reply({ status:'NO_MATCH',recognizedCount:0,detections:[] })
    }

    const photoWorkflow = /^\/mes\/printing\/orders\/(\d+)\/photos\/(workflow|complete)$/.exec(path)
    if (photoWorkflow) {
      const [,workorderId,action] = photoWorkflow
      const context = workflow(workorderId)
      if (request.method()==='GET') return reply(context)
      const body = request.postDataJSON()
      const conflict = msg => route.fulfill({ json:{ code:409,msg } })
      if (action==='workflow') {
        state.photoTypeChanges.push({workorderId,...body})
        if ((body.expectedProductionType ?? null)!==context.productionType) return conflict('生产类型已变更，请重新核对')
        state.photoTypes.set(workorderId,body.productionType)
        return reply(workflow(workorderId))
      }
      state.photoCompletions.push({workorderId,...body})
      if (state.completionResults.has(body.operationId)) return reply(state.completionResults.get(body.operationId))
      const selected = body.items.map(({id,version})=>context.tasks.find(task=>{
        if (task.id!==id || task.version!==version || !openTask(task)) return false
        if (!body.previousProductionType) return task.type===body.productionType
        return body.items.length===1 && task.id===context.reclassifiableTaskId
          && task.type===body.previousProductionType && task.type!==body.productionType
      }))
      if (!context.hasSavedPhotos || context.productionType!==body.productionType || !selected.length || selected.some(task=>!task)) {
        return conflict('需要本订单已上传的照片和对应生产类型的未完成任务')
      }
      for (const task of selected) {
        if (body.previousProductionType) task.type = body.productionType
        task.status = 'DONE'
        task.version++
      }
      const result = {count:selected.length,overallStatus:workflow(workorderId).overallStatus}
      state.completionResults.set(body.operationId,result)
      if (loseCompletion && state.photoCompletions.length===1) return route.abort('connectionreset')
      return reply(result)
    }

    const photoPath = /^\/mes\/printing\/orders\/(\d+)\/photos(?:\/(\d+))?$/.exec(path)
    if (photoPath) {
      const [,workorderId,photoId] = photoPath
      if (!state.photos.has(workorderId)) state.photos.set(workorderId,[])
      const photos = state.photos.get(workorderId)
      const auth = request.headers().authorization
      if (request.method()==='POST') {
        const form = await new Response(request.postDataBuffer(),{ headers:{ 'content-type':request.headers()['content-type'] } }).formData()
        const fields = Object.fromEntries([...form].filter(([name])=>name!=='file'))
        const { operationId,remark,productionType,designMode,targetOrderIds } = fields
        const file = form.get('file'), originalName = file.name
        const digest = createHash('sha256').update(Buffer.from(await file.arrayBuffer())).digest('hex')
        state.photoRequests.push({workorderId,...fields,originalName,digest,auth})
        let photo = [...state.photos.values()].flat().find(item => item.operationId===operationId)
        if (!photo) {
          const ids = targetOrderIds?.split(',') || [workorderId]
          const targets = [firstOrder,otherOrder,duplicateOrder].filter(order=>ids.includes(String(order.workorderId)))
          photo = {id:state.photoRequests.length,originalName,remark,operationId,createdAt:'2026-06-22 10:30:00',operatorName:'实际员工',
            ...(productionType && { productionType,designMode,designCount:new Set(targets.map(order=>order.designNo)).size,
              targetOrders:targets,backupStatus:'VERIFIED',recognizedDesignNos:originalName==='multi-text.png'?[firstOrder.designNo,otherOrder.designNo]:[] }) }
          for (const id of ids) {
            if (!state.photos.has(id)) state.photos.set(id,[])
            state.photos.get(id).push(photo)
          }
        }
        if (losePhoto && state.photoRequests.length===1) return route.abort('connectionreset')
        if (holdFirstPhoto && state.photoRequests.length===1) await holdFirstPhoto
        return reply({photoSaved:true,progressApplied:false,photo})
      }
      if (photoId) {
        state.photoReads.push({workorderId,photoId,auth})
        return route.fulfill({contentType:'image/png',body:image})
      }
      state.photoLists.push({workorderId,auth})
      return reply(photos)
    }
    if (path==='/mes/printing/tasks') {
      state.queries.push(query)
      const eligible = task => matchesPerson(task)
        && (!query.type || query.type===task.type)
        && (!query.search || [task.designNo,task.orderNo,task.serialNo,task.color,task.rootSerialNo,task.rootOrderNo,task.batchCode].some(value => String(value ?? '').toLowerCase().includes(query.search.toLowerCase())))
      if (query.groupByOrder==='1') {
        const groups = new Map()
        for (const task of state.rows) {
          if (!groups.has(task.workorderId)) groups.set(task.workorderId,[])
          groups.get(task.workorderId).push(task)
        }
        const matching = [...groups.values()].filter(group => matchesActivity(group[0]) && group.some(eligible))
          .map(group => ({ group, overallStatus:orderStatus(group) }))
          .filter(({overallStatus})=>query.status==='ALL' || overallStatus===query.status)
        return reply({rows:matching.flatMap(({group,overallStatus})=>group.map(task=>({...task,overallStatus,latestPhotoAt:workflow(task.workorderId).latestPhotoAt}))),total:matching.length,page:1,pageSize:20})
      }
      const matches = state.rows.filter(task => eligible(task)
        && (query.status==='ALL' || (query.status==='OPEN' ? openTask(task) : query.status===task.status)))
      const ids = new Set(matches.map(task => task.assignmentId))
      return reply({ rows:state.rows.filter(task=>ids.has(task.assignmentId)), total:ids.size, page:1,pageSize:20 })
    }
    if (path==='/mes/printing/report') {
      const body = request.postDataJSON()
      state.reports.push(body)
      if (loseReport && state.reports.length===1) return route.abort('connectionreset')
      for (const item of body.items) {
        const task = state.rows.find(row=>row.id===item.id)
        task.status = body.status
        task.version++
      }
      return reply({ count:body.items.length })
    }
    if (/^\/mes\/printing\/tasks\/\d+\/screens$/.test(path)) return reply([{ id:70,name:'Synthetic.ai',active:true,version:1,previewable:true,pages:1 }])
    if (path.endsWith('/70')) {
      state.reads.push({path,authorization:request.headers().authorization})
      return route.fulfill({ contentType:'image/png',body:image })
    }
    if (path.endsWith('/history')) {
      return reply([{ id:407,oldStatus:'READY',newStatus:'DONE',eventType:'REPORT',operatorName:'实际员工',personName:'甲',quantity:1,occurredAt:'2026-06-22 10:30:00' }])
    }
    return route.fulfill({ json:{ code:404,msg:'Unexpected endpoint '+path } })
  })
  return state
}

const reportRegion = page => page.getByRole('region',{name:'报工任务',exact:true})
const orderList = page => reportRegion(page).getByRole('list',{name:'印刷订单',exact:true})
const orderCard = (page,serial) => orderList(page).locator('li[data-serial="'+serial+'"]')
const useStatus = (page,label) => reportRegion(page).getByRole('group',{name:'印刷状态'}).getByRole('button',{name:label,exact:true}).click()
const enterBatch = page => reportRegion(page).getByRole('button',{ name:'批量报工',exact:true }).click()
const orderDetail = page => page.getByRole('region',{name:'印刷订单详情',exact:true})

async function openCapture(detail) {
  const capture = detail.getByRole('region',{name:'添加印刷照片',exact:true})
  if (!await capture.isVisible()) await detail.getByRole('button',{name:'＋ 添加照片',exact:true}).click()
  return capture
}

async function choosePhotoType(detail,name) {
  const option = detail.getByRole('button',{name,exact:true})
  await option.click()
  await expect(option).toHaveAttribute('aria-pressed','true')
  const capture = await openCapture(detail)
  await expect(capture.getByRole('button',{name:'从相册选多张',exact:true})).toBeEnabled()
}

async function uploadPhoto(page,name) {
  const add = orderDetail(page)
  const capture = await openCapture(add)
  await expect(capture.getByRole('button',{name:'从相册选多张',exact:true})).toBeEnabled()
  await page.getByLabel('印刷图片相册').setInputFiles({name,mimeType:'image/png',buffer:await QRCode.toBuffer(name)})
  await add.getByRole('button',{name:'保存照片',exact:true}).click()
  await expect(add.getByText('已上传 1 张照片',{exact:true})).toBeVisible()
  await expect(add.getByRole('button',{name:'保存照片',exact:true})).toBeDisabled()
}

test('the merged order card shares exact artwork, reporting, person selection and search',async ({page})=>{
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  await login(page,'/printing/manage')
  await expect(page).toHaveURL(/\/printing$/)
  await expect(page.getByRole('button',{name:'待派送与建任务'})).toHaveCount(0)
  await expect(orderCard(page,'480801').getByText('481208F02',{exact:true})).toBeVisible()
  await expect(orderCard(page,'480801').getByRole('button',{name:'打开订单 480801'})).toBeVisible()
  await expect(orderCard(page,'480801').locator('.order-details')).toHaveCount(0)
  await enterBatch(page)
  await orderCard(page,'480801').locator('.order-details summary').click()
  await expect(orderCard(page,'480801').getByRole('checkbox',{name:/2432 · 打样/})).toBeVisible()
  const picker = page.getByRole('button',{name:'按人查单',exact:true})
  await expect(picker).toBeVisible()
  const search = page.getByRole('searchbox',{name:'图号 / 流水号 / 色号',exact:true})
  await expect(page.getByRole('searchbox')).toHaveCount(1)
  await useStatus(page,'全部状态')
  await expect(orderCard(page,'480803')).toBeVisible()
  await picker.click()
  const dialog = page.getByRole('dialog',{name:'按人查单'})
  for (const name of ['甲','乙','丙','丁','戊']) await expect(dialog.getByRole('button',{name,exact:true})).toBeVisible()
  await dialog.getByRole('button',{name:'丙',exact:true}).click()
  await dialog.getByRole('button',{name:'完成',exact:true}).click()
  await expect(dialog).toBeHidden()
  await expect(page).toHaveURL(/\/printing\?personId=3$/)
  await expect.poll(() => state.archiveQueries.at(-1)).toMatchObject({personId:'3',unassignedOnly:'true'})
  await expect.poll(() => state.queries.at(-1)).toMatchObject({personId:'3',groupByOrder:'1'})
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(2)
  await expect(orderCard(page,'480802').getByText('开单图稿待核对')).toBeVisible()
  await expect(orderCard(page,'480802').getByRole('button',{name:'查看图稿 480802'})).toHaveCount(0)
  const unassigned = orderCard(page,'480803')
  await expect(unassigned.getByText(/^丙\s*·\s*06\/12$/)).toBeVisible()
  await expect(unassigned).toContainText('报工待确认')
  await expect(unassigned).not.toContainText('WO-SYNTHETIC-803')
  await expect(unassigned.getByRole('button',{name:'打开订单 480803'})).toBeVisible()
  await expect(unassigned.locator('.order-details')).toHaveCount(0)
  const artwork = unassigned.getByRole('button',{name:'查看图稿 480803'})
  await expect(artwork.locator('img')).toBeVisible()
  expect(state.artworkReads).toContainEqual({workorderId:'803',full:undefined,auth:'Bearer printing-test-session'})
  expect(state.artworkReads.some(read=>read.workorderId==='802')).toBeFalsy()
  await artwork.click()
  const preview = page.getByRole('dialog',{name:'订单图稿'})
  await expect(preview.locator('.gallery-viewport img')).toBeVisible()
  await expect(preview.getByRole('heading')).toContainText('480803')
  expect(state.artworkReads).toContainEqual({workorderId:'803',full:'true',auth:'Bearer printing-test-session'})
  const viewport = preview.locator('.gallery-viewport')
  const zoomOut = preview.getByRole('button',{name:'缩小',exact:true})
  const zoomIn = preview.getByRole('button',{name:'放大',exact:true})
  await expect(zoomOut).toBeDisabled()
  await zoomIn.click()
  await expect(preview.getByRole('button',{name:'恢复原始大小'})).toHaveText('150%')
  await expect.poll(()=>viewport.locator('img').evaluate(element=>element.style.transform.includes('scale(1.5)'))).toBe(true)
  await zoomOut.click()
  await expect(preview.getByRole('button',{name:'恢复原始大小'})).toHaveText('100%')
  await expect.poll(()=>viewport.locator('img').evaluate(element=>element.style.transform.includes('scale(1)'))).toBe(true)
  await zoomIn.click()
  await preview.getByRole('button',{name:'下一张',exact:true}).click()
  await expect(preview.locator('.gallery-pages output')).toHaveText('2 / 2')
  await expect(preview.getByRole('button',{name:'恢复原始大小'})).toHaveText('100%')
  expect(state.artworkReads).toContainEqual({workorderId:'803',full:'true',index:'2',auth:'Bearer printing-test-session'})
  await preview.getByRole('button',{name:'上一张',exact:true}).click()
  await expect(preview.locator('.gallery-pages output')).toHaveText('1 / 2')
  await expect(preview.locator('.gallery-viewport img')).toBeVisible()
  await preview.getByRole('button',{name:'关闭',exact:true}).click()
  await expect(preview).toBeHidden()
  await unassigned.locator('summary').click()
  await expect(unassigned.getByText('DEMO260725-1-丙.ai',{exact:true})).toBeVisible()
  await search.fill('#' + firstOrder.serialNo)
  await expect.poll(()=>state.queries.at(-1)).toMatchObject({personId:'3',search:firstOrder.serialNo})
  await expect(orderCard(page,'480801')).toHaveCount(0)
  await search.fill('p' + otherOrder.designNo)
  await expect.poll(()=>state.archiveQueries.at(-1)).toMatchObject({personId:'3',search:otherOrder.designNo})
  await expect(orderCard(page,'480802')).toBeVisible()
  await expect(orderCard(page,'480803')).toBeVisible()
  await page.getByRole('button',{name:'查看全部',exact:true}).click()
  await expect(page).toHaveURL(/\/printing$/)
  await expect(search).toHaveValue('')
  await search.fill('7593')
  await expect.poll(()=>state.queries.at(-1)?.search).toBe('7593')
  await expect(orderCard(page,'480801')).toBeVisible()
  await expect(orderCard(page,'480802')).toHaveCount(0)
  expect(state.reports).toHaveLength(0)
})

test('dispatch picker combines selected people and toggles off a person with one tap',async ({page})=>{
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  await login(page,'/printing?personIds=1,3')
  await expect(page).toHaveURL(/\/printing\?personIds=1,3$/)
  await useStatus(page,'全部状态')
  await expect(orderCard(page,'480801')).toBeVisible()
  await expect(orderCard(page,'480803')).toBeVisible()
  const picker = page.getByRole('button',{name:'按人查单',exact:true})
  const dialog = page.getByRole('dialog',{name:'按人查单'})
  await picker.click()
  const firstPerson = dialog.getByRole('button',{name:'甲',exact:true})
  const thirdPerson = dialog.getByRole('button',{name:'丙',exact:true})
  const fourthPerson = dialog.getByRole('button',{name:'丁',exact:true})
  await expect(firstPerson).toHaveAttribute('aria-pressed','true')
  await expect(thirdPerson).toHaveAttribute('aria-pressed','true')
  await fourthPerson.click()
  await firstPerson.click()
  await expect(firstPerson).toHaveAttribute('aria-pressed','false')
  await expect(dialog).toBeVisible()
  await expect.poll(()=>state.queries.at(-1)?.personIds).toBe('3,4')
  await expect.poll(()=>state.archiveQueries.at(-1)?.personIds).toBe('3,4')
  await dialog.getByRole('button',{name:'完成',exact:true}).click()
  await expect(orderCard(page,'480801')).toHaveCount(0)
  await expect(orderCard(page,'480802')).toBeVisible()
  await expect(orderCard(page,'480803')).toBeVisible()
  await expect(page.getByText('只看 丙、丁',{exact:true})).toBeVisible()

  await picker.click()
  await thirdPerson.click()
  await expect(thirdPerson).toHaveAttribute('aria-pressed','false')
  await fourthPerson.click()
  await expect(fourthPerson).toHaveAttribute('aria-pressed','false')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('button',{name:'完成',exact:true}).click()
  await expect(page).toHaveURL(/\/printing$/)
  await expect(orderCard(page,'480801')).toBeVisible()
  await expect(orderCard(page,'480803')).toBeVisible()
  expect(state.queries.at(-1)).not.toHaveProperty('personIds')
  expect(state.archiveQueries.at(-1)).not.toHaveProperty('personIds')
})

test('all four statuses share the person picker and keep selected people when switching',async ({page})=>{
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  state.rows.push(
    {...taskDefaults,...otherOrder,id:21,assignmentId:21,workorderId:806,serialNo:'480806',color:'White',status:'DONE'},
    {...taskDefaults,...otherOrder,id:22,assignmentId:22,workorderId:807,serialNo:'480807',color:'White',status:'EXCEPTION'}
  )
  await login(page,'/printing')
  const picker = reportRegion(page).getByRole('button',{name:'按人查单',exact:true})
  const dialog = page.getByRole('dialog',{name:'按人查单',exact:true})
  const firstPerson = dialog.getByRole('button',{name:'甲',exact:true})
  const thirdPerson = dialog.getByRole('button',{name:'丙',exact:true})
  const close = dialog.getByRole('button',{name:'完成',exact:true})
  const cases = [
    ['印刷待办','OPEN','480801','480802'],
    ['已完成','DONE','480804','480806'],
    ['有异常','EXCEPTION','480805','480807'],
    ['全部状态','ALL','480801','480803']
  ]
  for (const [label,status,firstPersonOrder,thirdPersonOrder] of cases) {
    await useStatus(page,label)
    await picker.click()
    await expect(thirdPerson).toHaveAttribute('aria-pressed','false')
    if (status === 'OPEN') await firstPerson.click()
    await expect(firstPerson).toHaveAttribute('aria-pressed','true')
    await thirdPerson.click()
    await expect(thirdPerson).toHaveAttribute('aria-pressed','true')
    await close.click()
    await expect.poll(()=>state.queries.at(-1)).toMatchObject({status,personIds:'1,3'})
    await expect(orderCard(page,firstPersonOrder)).toBeVisible()
    await expect(orderCard(page,thirdPersonOrder)).toBeVisible()

    await picker.click()
    await thirdPerson.click()
    await expect(thirdPerson).toHaveAttribute('aria-pressed','false')
    await close.click()
    await expect.poll(()=>state.queries.at(-1)).toMatchObject({status,personId:'1'})
    await expect(orderCard(page,firstPersonOrder)).toBeVisible()
    await expect(orderCard(page,thirdPersonOrder)).toHaveCount(0)
  }
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
})

test('order cards display the MES order upload date across all statuses',async ({page})=>{
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  Object.assign(state.rows.find(task=>task.id===11),{completedAt:'2026-06-22T09:00:00'})
  Object.assign(state.rows.find(task=>task.id===12),{status:'DONE',completedAt:'2026-06-23T17:40:00Z'})
  Object.assign(state.rows.find(task=>task.id===13),{completedAt:'2026-06-25T10:15:00'})
  Object.assign(state.rows.find(task=>task.id===10),{status:'DONE',completedAt:'2026-06-25T10:30:00'})
  state.photos.set('802',[{id:1,productionType:'BULK',createdAt:'2026-06-21 14:00:00'}])
  await login(page,'/printing')
  await useStatus(page,'全部状态')
  for (const [serial,day] of [['480801','10'],['480802','11'],['480803','12'],['480804','13'],['480805','14']]) {
    const badge = orderCard(page,serial).locator('time')
    await expect(badge).toHaveText('· 06/'+day)
    await expect(badge).toHaveAttribute('datetime','2026-06-'+day)
    await expect(badge).toHaveAttribute('title','订单上传 2026-06-'+day)
  }
  for (const task of state.rows.filter(task=>task.workorderId===802)) task.orderUploadedOn = null
  await useStatus(page,'已完成')
  await expect(orderCard(page,'480804').locator('time')).toHaveAttribute('datetime','2026-06-13')
  await expect(orderCard(page,'480802').getByText('已完成',{exact:true})).toBeVisible()
  await expect(orderCard(page,'480802').locator('time')).toHaveCount(0)
  await useStatus(page,'有异常')
  await expect(orderCard(page,'480805').locator('time')).toHaveAttribute('datetime','2026-06-14')
  await useStatus(page,'印刷待办')
  await expect(orderCard(page,'480801').locator('time')).toHaveAttribute('datetime','2026-06-10')
})

test('one mobile date filter matches uploads and modifications across printing queues',async ({page})=>{
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  await login(page,'/printing')
  await useStatus(page,'全部状态')
  const dateButton = reportRegion(page).getByRole('button',{name:'筛选',exact:true})
  const dialog = page.getByRole('dialog',{name:'印刷筛选',exact:true})
  const search = page.getByRole('searchbox',{name:'图号 / 流水号 / 色号',exact:true})
  const day = dialog.getByLabel('上传或修改日期',{exact:true})
  const viewDate = async (value, sort) => {
    await dateButton.click()
    await day.fill(value)
    if (sort) await dialog.getByRole('combobox',{name:'日期排序',exact:true}).selectOption(sort)
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
    await dialog.getByRole('button',{name:'查看',exact:true}).click()
    await expect(dialog).toBeHidden()
  }

  await viewDate('2026-06-10','asc')
  await expect.poll(()=>state.queries.at(-1)).toMatchObject({activityDate:'2026-06-10',status:'ALL',sort:'asc',page:'1'})
  await expect.poll(()=>state.archiveQueries.at(-1)).toMatchObject({activityDate:'2026-06-10',page:'1',unassignedOnly:'true'})
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(1)
  await expect(orderCard(page,'480801').locator('time')).toHaveAttribute('title','订单上传 2026-06-10')

  await viewDate('2026-06-11')
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(1)
  await expect(orderCard(page,'480802')).toHaveCount(1)
  await expect(orderCard(page,'480802').locator('time')).toHaveAttribute('title','订单上传 2026-06-11')

  await viewDate('2026-06-12')
  await expect(orderCard(page,'480801').locator('time')).toHaveAttribute('title','订单修改 2026-06-12')
  await expect(orderCard(page,'480803').locator('time')).toHaveAttribute('title','订单上传 2026-06-12')
  await useStatus(page,'印刷待办')
  await expect.poll(()=>state.queries.at(-1)).toMatchObject({activityDate:'2026-06-12',status:'OPEN'})
  await expect(orderCard(page,'480803')).toHaveCount(0)
  await useStatus(page,'全部状态')

  await viewDate('2026-06-13')
  await expect(orderCard(page,'480804').locator('time')).toHaveAttribute('title','订单上传 2026-06-13')
  await expect(orderCard(page,'480803').locator('time')).toHaveText('· 改 06/13')
  await reportRegion(page).getByRole('button',{name:'按人查单',exact:true}).click()
  const personDialog = page.getByRole('dialog',{name:'按人查单',exact:true})
  await personDialog.getByRole('button',{name:'丙',exact:true}).click()
  await personDialog.getByRole('button',{name:'完成',exact:true}).click()
  await search.fill('480803')
  await expect.poll(()=>state.queries.at(-1)).toMatchObject({activityDate:'2026-06-13',personId:'3',search:'480803'})
  await expect.poll(()=>state.archiveQueries.at(-1)).toMatchObject({activityDate:'2026-06-13',personId:'3',search:'480803'})
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(1)
  await expect(orderCard(page,'480803')).toBeVisible()

  await dateButton.click()
  await expect(day).toHaveValue('2026-06-13')
  await dialog.getByRole('button',{name:'全部日期',exact:true}).click()
  await expect(dateButton).toHaveText('筛选')
  await dateButton.click()
  await expect(dialog.getByRole('combobox',{name:'日期排序',exact:true})).toHaveValue('asc')
  await dialog.getByRole('button',{name:'查看',exact:true}).click()
  await search.fill('')
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(2)
  expect(state.queries.at(-1)).not.toHaveProperty('activityDate')
  expect(state.archiveQueries.at(-1)).not.toHaveProperty('activityDate')
})

test('whole-order status buckets stay exclusive across multiple assignments',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/printing')
  await expect(orderCard(page,'480802')).toBeVisible()
  await expect(orderCard(page,'480805')).toHaveCount(0)
  await useStatus(page,'已完成')
  await expect(orderCard(page,'480804')).toBeVisible()
  await expect(orderCard(page,'480805')).toHaveCount(0)
  await expect(orderCard(page,'480802')).toHaveCount(0)
  await enterBatch(page)
  const batchHint = reportRegion(page).locator('.printing-footer .action-reason')
  await expect(batchHint).toContainText('当前列表没有可报任务')
  await reportRegion(page).getByRole('button',{name:'退出批量报工'}).click()
  await useStatus(page,'有异常')
  await expect(orderCard(page,'480805')).toHaveCount(1)
  await enterBatch(page)
  await expect(batchHint).toContainText('勾选本次任务')
  await orderCard(page,'480805').locator('.order-details summary').click()
  await expect(orderCard(page,'480805').getByRole('button',{name:/打样.*已完成.*查看报工历史/})).toBeVisible()
  await expect(orderCard(page,'480805').getByRole('checkbox',{name:/大货/})).toBeVisible()
  await useStatus(page,'全部状态')
  await expect(orderList(page).locator('li.printing-order')).toHaveCount(5)
  expect(state.queries.every(query=>query.groupByOrder==='1')).toBe(true)
})

test('a delayed archive search cannot replace a newer result for the selected person',async ({page})=>{
  let releaseOlderSearch
  const olderSearch = new Promise(resolve => { releaseOlderSearch = resolve })
  const state = await fixture(page,{holdArchive:query=>query.search===firstOrder.serialNo ? olderSearch : undefined})
  await login(page,'/printing?personId=3')
  await useStatus(page,'全部状态')
  const search = page.getByRole('searchbox',{name:'图号 / 流水号 / 色号',exact:true})
  try {
    await search.fill('#' + firstOrder.serialNo)
    await expect.poll(()=>state.archiveQueries.at(-1)).toMatchObject({personId:'3',search:firstOrder.serialNo})
    await search.fill('p' + otherOrder.designNo)
    await expect.poll(()=>state.archiveQueries.at(-1)).toMatchObject({personId:'3',search:otherOrder.designNo})
    await expect(orderCard(page,'480803')).toBeVisible()
    const olderResponse = page.waitForResponse(response=>{
      const url = new URL(response.url())
      return url.pathname.endsWith('/archive') && url.searchParams.get('search')===firstOrder.serialNo
    })
    releaseOlderSearch()
    await (await olderResponse).finished()
    await page.evaluate(()=>new Promise(requestAnimationFrame))
    await expect(orderCard(page,'480803')).toBeVisible()
    await expect(search).toHaveValue('p' + otherOrder.designNo)
  } finally { releaseOlderSearch() }
})

test('printing login opens the order list from a former reference link',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/printing?personId=3&source=reference')
  await expect(page).toHaveURL(/\/printing\?personId=3$/)
  await expect(orderCard(page,'480802')).toBeVisible()
  await expect(orderCard(page,'480801')).toHaveCount(0)
  await expect.poll(()=>state.queries.at(-1)?.personId).toBe('3')
})

test('ordinary printing can scan, filter, save a photo, and read the acknowledged receipt at 390 pixels',async ({page})=>{
  await page.setViewportSize({width:390,height:844})
  const state = await fixture(page)
  state.rows.find(task=>task.id===10).targetQty = 100
  await login(page,'/printing')
  const queue = reportRegion(page)
  await expect(queue.getByRole('button',{name:'印刷待办',exact:true})).toHaveAttribute('aria-pressed','true')
  await expect(queue.getByRole('button',{name:'有异常',exact:true})).toBeVisible()
  await queue.getByRole('button',{name:'筛选',exact:true}).click()
  const filters = page.getByRole('dialog',{name:'印刷筛选',exact:true})
  await filters.getByLabel('上传或修改日期',{exact:true}).fill('2026-06-11')
  await filters.getByRole('combobox',{name:'印刷类型',exact:true}).selectOption('BULK')
  await filters.getByRole('button',{name:'查看',exact:true}).click()
  await expect.poll(()=>state.queries.at(-1)).toMatchObject({activityDate:'2026-06-11',type:'BULK'})
  await expect(orderCard(page,'480802').getByText('大货 剩余 100 件',{exact:true})).toBeVisible()
  await expect(orderCard(page,'480801')).toHaveCount(0)
  await page.getByRole('button',{name:'扫码',exact:true}).click()
  const [chooser] = await Promise.all([page.waitForEvent('filechooser'),
    page.getByRole('dialog',{name:'扫码方式'}).getByRole('button',{name:'从相册选择'}).click()])
  expect(await chooser.element().getAttribute('capture')).toBeNull()
  await chooser.setFiles({name:'print-order.png',mimeType:'image/png',
    buffer:await QRCode.toBuffer('http://mes.example.test/scan/upload?orderNo='+otherOrder.orderNo)})
  const add = orderDetail(page)
  await expect(add.getByText('#480802',{exact:true})).toBeVisible()
  await choosePhotoType(add,'大货')
  await uploadPhoto(page,'workshop.jpg')
  await expect(add.getByText('照片已保存，工序未完工',{exact:true})).toBeVisible()
  expect(state.photoCompletions).toHaveLength(0)
  await expect(add.getByText('已收到完工回执',{exact:false})).toHaveCount(0)
  await add.getByRole('spinbutton',{name:'本次每项完成数量'}).fill('100')
  await add.getByRole('button',{name:'完工',exact:true}).click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:'查看报工回执',exact:true}).click()
  const receipt = page.getByRole('dialog',{name:'报工回执',exact:true})
  await expect(receipt.getByText('待印刷 → 已完成')).toBeVisible()
  expect(state.photoCompletions).toHaveLength(1)
  expect(state.photoRequests).toHaveLength(1)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390)
})

test('original order QR offers explicit choices when multiple printing batches exist',async ({page})=>{
  const state = await fixture(page)
  state.rows.push(...[901,902].map((id,index)=>({ ...taskDefaults,...firstOrder,id,workorderId:id,assignmentId:id,
    orderNo:'RP'+id,serialNo:String(id),rootOrderNo:'WO-PARTIAL-ORIGINAL',rootSerialNo:'481001',
    batchCode:'481001-B'+id,batchQuantity:index?3:7,partialBatchState:'ACTIVE' })))
  await login(page,'/printing?qr=WO-PARTIAL-ORIGINAL')
  const choices = page.getByRole('region',{name:'选择印刷批次'})
  await expect(choices.getByRole('button',{name:'481001-B901 · 7 件 · 901'})).toBeVisible()
  await expect(choices.getByRole('button',{name:'481001-B902 · 3 件 · 902'})).toBeVisible()
  await expect(orderDetail(page)).toHaveCount(0)
  await choices.getByRole('button',{name:'481001-B902 · 3 件 · 902'}).click()
  await expect(orderDetail(page)).toBeVisible()
  await expect(choices).toHaveCount(0)
})

test('ordinary printing route preserves an exact native order QR without opening a partial match',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/scan/upload?orderNo='+otherOrder.orderNo.slice(0,-1))
  await expect(page.getByRole('alert')).toContainText('找不到可上传图片的对应印刷订单')
  await expect(orderDetail(page)).toHaveCount(0)
  await page.goto('/scan/upload?orderNo='+otherOrder.orderNo)
  await expect(page).toHaveURL(/\/printing\?qr=WO-SYNTHETIC-802$/)
  await expect(orderDetail(page).getByText('#480802',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(0)
})

for (const width of [320,375,390,430,667,768]) {
  test('printing order rows and detail fit ' + width + 'px',async ({page})=>{
    await page.setViewportSize({width,height:780})
    const state = await fixture(page)
    for (const id of [806,807]) {
      state.rows.push({...taskDefaults,...firstOrder,id,assignmentId:id,workorderId:id,
        serialNo:'980'+id,designNo:'481209E0'+(id-800),type:'BULK',targetQty:1000,hasArtwork:false})
    }
    await login(page,'/printing')
    const list = orderList(page)
    await expect(list).toBeVisible()
    const cards = list.locator(':scope > .printing-order')
    await expect(cards).toHaveCount(4)
    const positions = await cards.evaluateAll(elements => elements.map(element => {
      const bounds = element.getBoundingClientRect()
      return { x:bounds.x, y:bounds.y }
    }))
    expect(new Set(positions.map(({x})=>x)).size).toBe(1)
    expect(new Set(positions.map(({y})=>y)).size).toBe(4)
    const quantityCard = orderCard(page,'480806')
    await expect(quantityCard.getByText('#480806',{exact:true})).toBeVisible()
    await expect(quantityCard.getByText('大货 剩余 1000 件',{exact:true})).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    const row = orderCard(page,'480801')
    const artwork = row.getByRole('button',{name:'查看图稿 480801',exact:true})
    const serial = row.getByText('#480801',{exact:true})
    const upload = row.getByRole('button',{name:'打开订单 480801',exact:true})
    const art = await artwork.boundingBox()
    const number = await serial.boundingBox()
    const {x,y,width:buttonWidth,height:buttonHeight} = await upload.boundingBox()
    expect(art.width).toBeGreaterThanOrEqual(56)
    expect(art.width).toBe(art.height)
    expect(art.x + art.width).toBeLessThan(number.x)
    expect(number.x + number.width).toBeLessThan(x)
    expect(Math.abs(art.y + art.height / 2 - y - buttonHeight / 2)).toBeLessThan(1)
    await expect(serial).toHaveCSS('font-size','18px')
    await expect(row.locator('time')).toHaveText('· 06/10')
    expect(buttonWidth).toBeGreaterThanOrEqual(44)
    expect(buttonHeight).toBeGreaterThanOrEqual(44)
    await upload.click()
    const dialog = orderDetail(page)
    await expect(dialog).toBeVisible()
    await expect(dialog.getByRole('button',{name:'样品',exact:true})).toBeVisible()
    await expect(dialog.getByRole('button',{name:'大货',exact:true})).toBeVisible()
    await expect(dialog.getByRole('heading',{name:'481208F02',exact:true})).toBeVisible()
    await expect(dialog.getByText('#480801',{exact:true})).toBeVisible()
    await expect(dialog.getByRole('heading',{name:'报工明细',exact:true})).toBeVisible()
    await expect(dialog.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
    const capture = await openCapture(dialog)
    await expect(capture.getByRole('button',{name:'保存照片',exact:true})).toBeDisabled()
    await expect(page.getByRole('dialog',{name:'添加印刷照片',exact:true})).toHaveCount(0)
    await expect(page.getByLabel('印刷图片相机')).toHaveAttribute('capture','environment')
    await expect(page.getByLabel('印刷图片相册')).toHaveAttribute('multiple','')
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    await expect.poll(()=>state.photoLists).toEqual([{workorderId:'801',auth:'Bearer printing-test-session'}])
    expect(state.reports).toHaveLength(0)
  })
}

test('retries original photos for an exact unassigned archive order after reload',async ({page})=>{
  await page.setViewportSize({width:390,height:780})
  const state = await fixture(page,{losePhoto:true})
  await login(page,'/printing')
  await useStatus(page,'全部状态')
  const choice = page.getByRole('button',{name:'打开订单 480803',exact:true})
  await choice.click()
  const add = orderDetail(page)
  await openCapture(add)
  await expect(add.getByRole('button',{name:'保存照片',exact:true})).toBeDisabled()
  await choosePhotoType(add,'样品')
  await page.getByLabel('备注（选填）').fill('印刷样件')
  const png = await QRCode.toBuffer('synthetic printing photo')
  await page.getByLabel('印刷图片相册').setInputFiles([
    {name:'first.png',mimeType:'image/png',buffer:png},
    {name:'later.png',mimeType:'image/png',buffer:await QRCode.toBuffer('second synthetic printing photo')}
  ])
  await expect(add.getByText('已选 2 张照片',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(0)
  await add.getByRole('button',{name:'保存照片',exact:true}).click()
  await expect(add.getByRole('button',{name:'重试原照片',exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  await page.reload()
  await useStatus(page,'全部状态')
  await choice.click()
  await expect(add.getByText('2 张照片等待上传确认',{exact:true})).toBeVisible()
  await expect(add.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
  await add.getByRole('button',{name:'重试原照片',exact:true}).click()
  await expect(add.getByText('已上传 2 张照片',{exact:true})).toBeVisible()
  await expect(add.getByText('暂无报工任务',{exact:true})).toBeVisible()
  await expect(add.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
  expect(state.photoRequests).toHaveLength(3)
  expect(state.photoRequests[0]).toEqual(state.photoRequests[1])
  expect(state.photoRequests[0]).toMatchObject({workorderId:'803',designNo:'481209E01',remark:'印刷样件',originalName:'first.png',auth:'Bearer printing-test-session',
    productionType:'SAMPLE',designMode:'SINGLE',targetOrderIds:'803',digest:createHash('sha256').update(png).digest('hex')})
  expect(state.photoRequests[2]).toMatchObject({workorderId:'803',targetOrderIds:'803',originalName:'later.png'})
  expect(state.photoRequests[2].operationId).not.toBe(state.photoRequests[0].operationId)
  expect(state.photoRequests[0].operationId).toMatch(/^[0-9a-f-]{36}$/)
  expect(state.photoRequests[0].captureBatchId).toMatch(/^[0-9a-f-]{36}$/)
  expect(state.photoRequests[2].captureBatchId).toBe(state.photoRequests[0].captureBatchId)
  expect(state.recognition).toHaveLength(0)
  expect(state.targets).toHaveLength(0)
  await page.getByRole('button',{name:'预览第 1 张印刷照片',exact:true}).click()
  const viewer = page.getByRole('region',{name:'印刷照片预览'})
  await expect(viewer.getByRole('img',{name:'first.png'})).toBeVisible()
  await expect(viewer.getByText('样品',{exact:true})).toBeVisible()
  await expect(viewer.getByText('单图号',{exact:true})).toHaveCount(0)
  await expect(viewer.getByText('已备份',{exact:true})).toBeVisible()
  await viewer.getByRole('button',{name:'放大',exact:true}).click()
  await expect(viewer.getByRole('img',{name:'first.png'})).toHaveClass('enlarged')
  expect(state.photoReads.some(({workorderId,auth})=>workorderId==='803'&&auth==='Bearer printing-test-session')).toBeTruthy()
  await viewer.getByRole('button',{name:'收起预览',exact:true}).click()
  await orderDetail(page).getByRole('button',{name:/返回订单/}).click()
  const unassigned = orderCard(page,'480803')
  await expect(unassigned.getByText('报工待确认',{exact:true})).toBeVisible()
  await expect(unassigned.locator('time')).toHaveAttribute('datetime','2026-06-12')
  expect(state.reports).toHaveLength(0)
  expect(state.photoCompletions).toHaveLength(0)
  expect(state.photos.get('802')).toBeUndefined()
})

test('photo upload keeps the order date and explicit completion moves only that order to done',async ({page})=>{
  await page.setViewportSize({width:390,height:780})
  const state = await fixture(page)
  await login(page,'/printing')
  const card = orderCard(page,'480802')
  const upload = card.getByRole('button',{name:'打开订单 480802',exact:true})
  const add = orderDetail(page)
  const complete = add.getByRole('button',{name:'完工',exact:true})
  await expect(card.locator('time')).toHaveAttribute('datetime','2026-06-11')
  await upload.click()
  await expect(add.getByRole('heading',{name:'报工明细',exact:true})).toBeVisible()
  await choosePhotoType(add,'大货')
  await expect(complete).toBeDisabled()
  await uploadPhoto(page,'bulk.png')
  await expect(complete).toBeEnabled()
  await page.getByLabel('印刷图片相册').setInputFiles({
    name:'extra-draft.png',mimeType:'image/png',buffer:await QRCode.toBuffer('extra draft')
  })
  await expect(complete).toBeEnabled()
  await add.getByRole('button',{name:'移除照片 1',exact:true}).click()
  await expect(complete).toBeEnabled()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoRequests[0]).toMatchObject({workorderId:'802',productionType:'BULK',designMode:'SINGLE',targetOrderIds:'802'})
  expect(state.reports).toHaveLength(0)
  expect(state.photoCompletions).toHaveLength(0)
  expect(state.rows.find(row=>row.id===10).status).toBe('READY')
  expect(state.photoTypeChanges).toEqual([{workorderId:'802',productionType:'BULK',expectedProductionType:null}])
  await complete.click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:/返回订单/}).click()
  await expect(reportRegion(page).getByRole('button',{name:'已完成',exact:true})).toHaveAttribute('aria-pressed','true')
  await expect(card).toBeVisible()
  await expect(card.getByText('已完成',{exact:true})).toBeVisible()
  await expect(card.locator('time')).toHaveAttribute('datetime','2026-06-11')
  await expect(card.getByText(/丙\s*·\s*06\/11/)).toBeVisible()
  expect(state.photoCompletions).toHaveLength(1)
  expect(state.photoCompletions[0]).toMatchObject({workorderId:'802',productionType:'BULK',items:[{id:10,version:0}]})
  expect(state.rows.find(row=>row.id===9).status).toBe('SKIPPED')
  expect(state.rows.find(row=>row.id===1).status).toBe('READY')
  await useStatus(page,'印刷待办')
  await expect(card).toHaveCount(0)
})

test('corrects a mismatched type with the draft intact and waits for upload acknowledgement before completing',async ({page})=>{
  await page.setViewportSize({width:390,height:780})
  let acknowledgePhoto
  const holdFirstPhoto = new Promise(resolve => { acknowledgePhoto = resolve })
  const state = await fixture(page,{holdFirstPhoto})
  state.rows.find(task=>task.id===9).status = 'READY'
  state.rows.find(task=>task.id===10).status = 'SKIPPED'
  state.photoTypes.set('802','BULK')
  await login(page,'/printing')
  const card = orderCard(page,'480802')
  const add = orderDetail(page)
  const complete = add.getByRole('button',{name:'完工',exact:true})
  const change = page.getByRole('dialog',{name:'更改生产类型',exact:true})
  await card.getByRole('button',{name:'打开订单 480802',exact:true}).click()
  await expect(add.getByRole('button',{name:'大货',exact:true})).toHaveAttribute('aria-pressed','true')
  await openCapture(add)
  await expect(add.getByRole('button',{name:'从相册选多张',exact:true})).toBeEnabled()
  await page.getByLabel('印刷图片相册').setInputFiles({name:'sample-draft.png',mimeType:'image/png',buffer:await QRCode.toBuffer('sample draft')})
  await expect(add.getByText(/本单待报工的是/)).toHaveCount(0)
  await expect(add.getByRole('button',{name:'切换到样品',exact:true})).toHaveCount(0)
  await expect(complete).toHaveCount(0)

  const switchType = add.getByRole('button',{name:'样品',exact:true})
  await switchType.click()
  await change.getByRole('button',{name:'取消',exact:true}).click()
  await expect(add.getByRole('button',{name:'大货',exact:true})).toHaveAttribute('aria-pressed','true')
  expect(state.photoTypeChanges).toHaveLength(0)
  await expect(add.getByText('已选 1 张照片',{exact:true})).toBeVisible()
  await switchType.click()
  await change.getByRole('button',{name:'确认更改',exact:true}).click()
  await expect(add.getByRole('button',{name:'样品',exact:true})).toHaveAttribute('aria-pressed','true')
  await expect(add.getByText('已选 1 张照片',{exact:true})).toBeVisible()
  await add.getByRole('spinbutton',{name:'本次每项完成数量'}).fill('10')
  await expect(complete).toBeEnabled()
  expect(state.photoTypeChanges).toEqual([{workorderId:'802',productionType:'SAMPLE',expectedProductionType:'BULK'}])

  try {
    await complete.click()
    await expect.poll(()=>state.photoRequests).toHaveLength(1)
    expect(state.photoCompletions).toHaveLength(0)
    expect(state.rows.find(task=>task.id===9).status).toBe('READY')
    await expect(add).toBeVisible()
  } finally {
    acknowledgePhoto()
  }
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:/返回订单/}).click()
  await expect(reportRegion(page).getByRole('button',{name:'已完成',exact:true})).toHaveAttribute('aria-pressed','true')
  await expect(card.getByText('已完成',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoRequests[0]).toMatchObject({workorderId:'802',productionType:'SAMPLE',originalName:'sample-draft.png'})
  expect(state.photoCompletions).toHaveLength(1)
  expect(state.photoCompletions[0]).toMatchObject({workorderId:'802',productionType:'SAMPLE',items:[{id:9,version:0}]})
})

test('does not submit completion after an uncertain upload and allows the original photo to be retried',async ({page})=>{
  const state = await fixture(page,{losePhoto:true})
  await login(page,'/printing')
  const card = orderCard(page,'480802')
  const add = orderDetail(page)
  const complete = add.getByRole('button',{name:'完工',exact:true})
  await card.getByRole('button',{name:'打开订单 480802',exact:true}).click()
  await choosePhotoType(add,'大货')
  await page.getByLabel('印刷图片相册').setInputFiles({name:'unconfirmed.png',mimeType:'image/png',buffer:await QRCode.toBuffer('unconfirmed')})
  await expect(complete).toBeEnabled()
  await complete.click()
  const retry = add.getByRole('button',{name:'重试原照片',exact:true})
  await expect(retry).toBeEnabled()
  await expect(complete).toBeDisabled()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoCompletions).toHaveLength(0)
  expect(state.rows.find(task=>task.id===10).status).toBe('READY')

  await retry.click()
  await expect(add.getByText('已上传 1 张照片',{exact:true})).toBeVisible()
  await expect(complete).toBeEnabled()
  expect(state.photoRequests).toHaveLength(2)
  expect(state.photoRequests[0]).toEqual(state.photoRequests[1])
  expect(state.photoCompletions).toHaveLength(0)
  await complete.click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:/返回订单/}).click()
  await expect(card.getByText('已完成',{exact:true})).toBeVisible()
  expect(state.photoCompletions).toHaveLength(1)
})

test('reopens the order detail and retries the exact report after losing its response',async ({page})=>{
  const state = await fixture(page,{loseCompletion:true})
  await login(page,'/printing')
  const card = orderCard(page,'480802')
  const upload = card.getByRole('button',{name:'打开订单 480802',exact:true})
  const add = orderDetail(page)
  await upload.click()
  await choosePhotoType(add,'大货')
  await uploadPhoto(page,'bulk-retry.png')
  await add.getByRole('button',{name:'完工',exact:true}).click()
  const retry = add.getByRole('button',{name:'重试原报工',exact:true})
  await expect(retry).toBeEnabled()
  expect(state.photoCompletions).toHaveLength(1)
  await page.reload()
  await useStatus(page,'已完成')
  await upload.click()
  await expect(retry).toBeEnabled()
  await retry.click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:/返回订单/}).click()
  await expect(card.getByText('已完成',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoCompletions).toHaveLength(2)
  expect(state.photoCompletions[0]).toEqual(state.photoCompletions[1])
})

test('first selection survives reload and changing type requires confirmation before reporting selected work',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/printing')
  const card = orderCard(page,'480801')
  const upload = card.getByRole('button',{name:'打开订单 480801',exact:true})
  const add = orderDetail(page)
  const workspace = orderDetail(page)
  const sample = add.getByRole('button',{name:'样品',exact:true})
  const bulk = add.getByRole('button',{name:'大货',exact:true})
  const change = page.getByRole('dialog',{name:'更改生产类型',exact:true})
  await upload.click()
  await choosePhotoType(add,'样品')
  await expect.poll(()=>state.photoTypeChanges).toEqual([{workorderId:'801',productionType:'SAMPLE',expectedProductionType:null}])
  expect(state.photoRequests).toHaveLength(0)
  await page.reload()
  await upload.click()
  await expect(sample).toHaveAttribute('aria-pressed','true')
  expect(state.photoTypeChanges).toHaveLength(1)
  await bulk.click()
  await expect(change).toBeVisible()
  await change.getByRole('button',{name:'取消',exact:true}).click()
  await expect(sample).toHaveAttribute('aria-pressed','true')
  expect(state.photoTypeChanges).toHaveLength(1)

  await bulk.click()
  await change.getByRole('button',{name:'确认更改',exact:true}).click()
  await expect(bulk).toHaveAttribute('aria-pressed','true')
  await expect.poll(()=>state.photoTypeChanges.at(-1)).toEqual({workorderId:'801',productionType:'BULK',expectedProductionType:'SAMPLE'})
  await uploadPhoto(page,'partial.png')
  await expect(add.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
  const task = add.getByRole('checkbox',{name:/2432 · 大货/})
  await task.check()
  await expect(add.getByText('还有其他报工任务待完成。',{exact:true})).toBeVisible()
  await expect(add.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
  await add.getByRole('button',{name:'所选任务完工',exact:true}).click()
  await expect.poll(()=>state.photoCompletions).toHaveLength(1)
  expect(state.photoCompletions[0]).toMatchObject({workorderId:'801',productionType:'BULK',items:[{id:2,version:0}]})
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  expect(state.rows.find(row=>row.id===1).status).toBe('READY')
  expect(state.rows.find(row=>row.id===4).status).toBe('READY')
  await workspace.getByRole('button',{name:/返回订单/}).click()
  await expect(card.getByText('待完成',{exact:true})).toBeVisible()
})

test('confirmed type switch reuses the same order photo without changing its original type',async ({page})=>{
  await page.setViewportSize({width:390,height:844})
  const state = await fixture(page)
  state.rows.find(task=>task.id===9).status = 'READY'
  await login(page,'/printing')
  const card = orderCard(page,'480802')
  const upload = card.getByRole('button',{name:'打开订单 480802',exact:true})
  const add = orderDetail(page)
  const sample = add.getByRole('button',{name:'样品',exact:true})
  const bulk = add.getByRole('button',{name:'大货',exact:true})
  const change = page.getByRole('dialog',{name:'更改生产类型',exact:true})

  await upload.click()
  await choosePhotoType(add,'样品')
  await uploadPhoto(page,'existing-sample.png')
  await add.getByRole('button',{name:'所选任务完工',exact:true}).click()
  await expect(add.getByRole('alert')).toHaveText('请填写本次每项完成数量')
  expect(state.photoCompletions).toHaveLength(0)
  await add.getByRole('spinbutton',{name:'本次每项完成数量'}).fill('1')
  await add.getByRole('button',{name:'所选任务完工',exact:true}).click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  expect(state.rows.find(task=>task.id===10).status).toBe('READY')

  await bulk.click()
  await expect(change.getByText('已上传的照片仍可用于本订单报工。',{exact:true})).toBeVisible()
  await change.getByRole('button',{name:'取消',exact:true}).click()
  await expect(sample).toHaveAttribute('aria-pressed','true')
  expect(state.photoTypeChanges).toHaveLength(1)

  await bulk.click()
  await change.getByRole('button',{name:'确认更改',exact:true}).click()
  await expect(bulk).toHaveAttribute('aria-pressed','true')
  const complete = add.getByRole('button',{name:'完工',exact:true})
  await expect(complete).toBeEnabled()
  await complete.click()
  await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  await expect(orderDetail(page).locator('.photo-item').getByText('样品',{exact:true})).toBeVisible()
  await add.getByRole('button',{name:/返回订单/}).click()
  await expect(reportRegion(page).getByRole('button',{name:'已完成',exact:true})).toHaveAttribute('aria-pressed','true')
  await expect(card.getByText('已完成',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photos.get('802')).toHaveLength(1)
  expect(state.photos.get('802')[0].productionType).toBe('SAMPLE')
  expect(state.photoCompletions[0].quantity).toBe(1)
  expect(state.photoCompletions.map(({productionType,items})=>({productionType,items}))).toEqual([
    {productionType:'SAMPLE',items:[{id:9,version:0}]},
    {productionType:'BULK',items:[{id:10,version:0}]}
  ])

  await upload.click()
  await expect(bulk).toHaveAttribute('aria-pressed','true')
  await expect(orderDetail(page).locator('.photo-item').getByText('样品',{exact:true})).toBeVisible()
})

for (const [previousType, nextType, previousLabel, nextLabel, saved] of [
  ['SAMPLE','BULK','样品','大货',true],
  ['BULK','SAMPLE','大货','样品',false]
]) {
  test(`completes a single unstarted task after switching ${previousType} to ${nextType}`,async ({page})=>{
    await page.setViewportSize({width:390,height:844})
    const state = await fixture(page)
    state.rows = state.rows.filter(task=>task.id!==10)
    const task = state.rows.find(task=>task.id===9)
    Object.assign(task,{type:previousType,status:'READY'})
    await login(page,'/printing')
    const card = orderCard(page,'480802')
    const add = orderDetail(page)
    const complete = add.getByRole('button',{name:'完工',exact:true})
    const change = page.getByRole('dialog',{name:'更改生产类型',exact:true})
    const name = 'switch-production.png'

    await card.getByRole('button',{name:'打开订单 480802',exact:true}).click()
    await choosePhotoType(add,previousLabel)
    if (saved) {
      await uploadPhoto(page,name)
    } else {
      await page.getByLabel('印刷图片相册').setInputFiles({name,mimeType:'image/png',buffer:await QRCode.toBuffer(name)})
    }

    const option = add.getByRole('button',{name:nextLabel,exact:true})
    await option.click()
    await change.getByRole('button',{name:'确认更改',exact:true}).click()
    await expect(option).toHaveAttribute('aria-pressed','true')
    if (!saved) await expect(add.getByText('已选 1 张照片',{exact:true})).toBeVisible()
    expect(task).toMatchObject({type:previousType,status:'READY',version:0})
    expect(state.photoCompletions).toHaveLength(0)

    if (nextType==='SAMPLE') await add.getByRole('spinbutton',{name:'本次每项完成数量'}).fill('1')
    await expect(complete).toBeEnabled()
    await complete.click()
    await expect(add.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
    await add.getByRole('button',{name:/返回订单/}).click()
    await expect(reportRegion(page).getByRole('button',{name:'已完成',exact:true})).toHaveAttribute('aria-pressed','true')
    await expect(card.getByText('已完成',{exact:true})).toBeVisible()
    expect(state.photoRequests).toHaveLength(1)
    expect(state.photos.get('802')[0]).toMatchObject({originalName:name,productionType:saved ? previousType : nextType})
    expect(state.photoCompletions).toHaveLength(1)
    expect(state.photoCompletions[0]).toMatchObject({workorderId:'802',productionType:nextType,
      previousProductionType:previousType,items:[{id:9,version:0}]})
    expect(task).toMatchObject({type:nextType,status:'DONE',version:1})
    await useStatus(page,'印刷待办')
    await expect(card).toHaveCount(0)
  })
}

test('legacy unclassified pending photo sends its original multipart fields',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/printing')
  const bytes = [...await QRCode.toBuffer('legacy staged photo')]
  await page.evaluate(bytes=>new Promise((resolve,reject)=>{
    const request = indexedDB.open('forgeflow-order-artwork-staging',1)
    request.onupgradeneeded = () => request.result.createObjectStore('files',{keyPath:'key'})
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const tx = request.result.transaction('files','readwrite')
      const operationId = '43ea1362-f4c7-4a40-901f-ccf238f01266'
      tx.objectStore('files').put({ key:'8:'+operationId,user:'8',scope:'printing-photo:801',operationId,
        designNo:'481208F02',caption:'旧待传',file:new File([new Uint8Array(bytes)],'legacy.png',{type:'image/png'}) })
      tx.oncomplete = () => { request.result.close(); resolve() }
      tx.onerror = () => reject(tx.error)
    }
  }),bytes)
  await page.getByRole('button',{name:'打开订单 480801',exact:true}).click()
  const add = orderDetail(page)
  await add.getByRole('button',{name:'重试原照片',exact:true}).click()
  await expect(add.getByText('已上传 1 张照片',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoRequests[0]).toMatchObject({workorderId:'801',operationId:'43ea1362-f4c7-4a40-901f-ccf238f01266',
    originalName:'legacy.png',designNo:'481208F02',remark:'旧待传'})
  expect(state.photoRequests[0]).not.toHaveProperty('productionType')
  expect(state.photoRequests[0]).not.toHaveProperty('captureBatchId')
})

test('a local batch staging failure preserves the confirmed photos and queues no partial capture',async ({page})=>{
  const state = await fixture(page)
  await login(page,'/printing')
  await page.getByRole('button',{name:'打开订单 480801',exact:true}).click()
  const add = orderDetail(page)
  await choosePhotoType(add,'样品')
  const names = ['valid.png','temporarily-rejected.png']
  await page.getByLabel('印刷图片相册').setInputFiles(await Promise.all(names.map(async name=>({name,mimeType:'image/png',buffer:await QRCode.toBuffer(name)}))))
  await page.evaluate(()=>{
    const original = IDBObjectStore.prototype.put
    window.__restorePrintingTestStore = () => { IDBObjectStore.prototype.put = original }
    IDBObjectStore.prototype.put = function(value, ...keys) {
      if (value.file?.name==='temporarily-rejected.png') throw new DOMException('Test local staging failure','DataCloneError')
      return original.call(this,value,...keys)
    }
  })
  const save = add.getByRole('button',{name:'保存照片',exact:true})
  await save.click()
  await expect(add.getByText(/本地暂存失败/)).toBeVisible()
  await expect(add.getByText('已选 2 张照片',{exact:true})).toBeVisible()
  await expect(add.getByRole('button',{name:'完工',exact:true})).toHaveCount(0)
  expect(state.photoRequests).toHaveLength(0)
  const localCount = await page.evaluate(()=>new Promise((resolve,reject)=>{
    window.__restorePrintingTestStore()
    const request = indexedDB.open('forgeflow-order-artwork-staging',1)
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const tx = request.result.transaction('files','readonly')
      const rows = tx.objectStore('files').getAll()
      tx.oncomplete = () => { request.result.close(); resolve(rows.result.length) }
      tx.onabort = () => reject(tx.error)
    }
  }))
  expect(localCount).toBe(0)
  await save.click()
  await expect(add.getByText('已上传 2 张照片',{exact:true})).toBeVisible()
  expect(state.photoRequests.map(row=>row.originalName)).toEqual(names)
})

for (const width of [320,375,390,430]) {
  test(`operator compact queue fits ${width}px and reads five configured people`,async ({ page }) => {
    await page.setViewportSize({ width,height:760 })
    const state = await fixture(page)
    await login(page,'/printing/manage')
    await expect(page).toHaveURL(/\/printing$/)
    const report = page.getByRole('region',{name:'报工任务',exact:true})
    const picker = page.getByRole('button',{name:'按人查单',exact:true})
    const choices = page.getByRole('dialog',{name:'按人查单',exact:true})
    await useStatus(page,'全部状态')
    await expect(page).toHaveURL(/\/printing$/)
    await expect(report.getByText('481208F02',{exact:true})).toBeVisible()
    await enterBatch(page)
    const details = orderCard(page,'480802').locator('.order-details')
    await details.locator('summary').click()
    await expect(details.getByText('无需执行',{exact:true})).toBeVisible()
    await expect(orderCard(page,'480802').getByRole('list',{name:'生产类型和剩余件数'})).toContainText('样品 无需执行')
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    await picker.click()
    await expect(choices.getByRole('button',{name:/^[甲乙丙丁戊]$/})).toHaveCount(5)
    for (const person of people) {
      const choice = choices.getByRole('button',{name:person.name,exact:true})
      await choice.click()
      await expect.poll(() => state.queries.at(-1)?.personId).toBe(String(person.id))
      await expect.poll(() => state.archiveQueries.at(-1)?.personId).toBe(String(person.id))
      if (person !== people.at(-1)) await choice.click()
    }
    await choices.getByRole('button',{name:'完成',exact:true}).click()
    await page.getByRole('button',{name:'查看全部',exact:true}).click()
    await page.getByRole('searchbox',{name:'图号 / 流水号 / 色号',exact:true}).fill('7593')
    await expect.poll(() => state.queries.at(-1)?.search).toBe('7593')
    await expect(report.getByText('481208F02',{exact:true})).toBeVisible()
    await expect(report.getByText('481209E01',{exact:true})).toHaveCount(0)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
    await expect(page.getByRole('navigation',{ name:'主导航' })).toHaveCount(0)
  })
}

test('preserves selected colors and stages, reads task preview, retries the identical report after reload',async ({ page }) => {
  await page.setViewportSize({ width:390,height:780 })
  const state = await fixture(page,{ loseReport:true })
  await login(page,'/printing?view=report')
  await enterBatch(page)
  await orderCard(page,'480801').locator('.order-details summary').click()
  await orderCard(page,'480802').locator('.order-details summary').click()
  await page.getByRole('button',{ name:'查看网版',exact:true }).click()
  const artwork = page.getByRole('dialog',{ name:'印刷网版' })
  await artwork.getByRole('button',{ name:'查看',exact:true }).click()
  const preview = artwork.getByRole('img',{ name:'Synthetic.png' })
  await expect(preview).toBeVisible()
  await artwork.getByRole('button',{ name:'放大',exact:true }).click()
  await expect(preview).toHaveClass('enlarged')
  await expect.poll(()=>state.reads[0]?.authorization).toBe('Bearer printing-test-session')
  await artwork.getByRole('button',{ name:'关闭此对话框' }).click()
  await page.getByRole('button',{ name:/2432 · 打样.*查看报工历史/ }).click()
  const history = page.getByRole('dialog',{ name:'报工历史' })
  await expect(history.getByText('待印刷 → 已完成')).toBeVisible()
  await expect(history.getByText(/实际员工 · 2026-06-22 10:30/)).toBeVisible()
  await history.getByRole('button',{ name:'关闭此对话框' }).click()

  await page.getByRole('checkbox',{ name:/2432 · 打样/ }).check()
  await page.getByRole('checkbox',{ name:/White · 大货/ }).check()
  await page.getByRole('button',{ name:'提交报工',exact:true }).click()
  const dialog = page.getByRole('dialog',{ name:'确认印刷报工' })
  await expect(dialog.getByText(/2432 · 打样/)).toBeVisible()
  await expect(dialog.getByText(/White · 大货/)).toBeVisible()
  await dialog.getByRole('button',{ name:'确认提交' }).click()
  await expect(dialog.getByRole('button',{ name:'重试原提交' })).toBeVisible()
  await page.reload()
  await page.getByRole('button',{ name:'重试原提交' }).click()
  await expect(page.getByText('已提交 2 项报工',{ exact:true })).toBeVisible()
  expect(state.reports).toHaveLength(2)
  expect(state.reports[0]).toEqual(state.reports[1])
  expect(state.reports[0].items).toEqual([{id:1,version:0},{id:10,version:0}])
  expect(state.rows.find(row=>row.id===2).status).toBe('READY')
  expect(state.rows.find(row=>row.id===9).status).toBe('SKIPPED')
})

test('legacy management links return to printing orders without opening dispatch or old actions',async ({ page }) => {
  await fixture(page,{ manage:true })
  await login(page,'/printing/manage?tab=dispatch&arrivals=480801')
  await expect(page).toHaveURL(/\/printing$/)
  await expect(page.getByRole('button',{name:'待派送与建任务'})).toHaveCount(0)
  await expect(page.getByRole('region',{name:'印刷派送'})).toHaveCount(0)
  await expect(orderCard(page,'480801')).toBeVisible()
})

test('worker sees one assigned order, retries receipt and opens that exact order despite old filters', async ({ page }) => {
  await page.setViewportSize({width:320,height:760})
  const state = await fixture(page)
  const receipts = [], adminReads = []
  let waiting = true
  const assigned = {workorderId:801,serialNo:'480801',designNo:firstOrder.designNo,stageId:503,attemptNo:2,
    personName:'甲、乙',personIds:'1,2'}
  await page.route(/\/prod-api\/mes\/printing\/dispatch-/, route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith('/my-orders')) return route.fulfill({json:{code:200,
      data:[{...assigned,stageStatus:waiting?'WAIT_RECEIVE':'IN_PROGRESS'}]}})
    if (path.endsWith('/receive')) {
      receipts.push(request.postDataJSON())
      if (receipts.length===1) return route.fulfill({json:{code:409,msg:'收料失败，请核对后重试'}})
      waiting = false
      return route.fulfill({json:{code:200}})
    }
    adminReads.push(path)
    return route.fulfill({json:{code:403}})
  })
  await login(page,'/printing?personId=3')
  await expect(orderCard(page,'480802')).toBeVisible()
  const assignedCard = orderCard(page,'480801')
  await expect(assignedCard).toHaveCount(0)
  await page.getByRole('button',{name:'查看全部',exact:true}).click()
  await expect(assignedCard.getByText('甲、乙',{exact:true})).toBeVisible()
  await expect(assignedCard).toHaveCount(1)
  await expect(page.getByRole('button',{name:'选人派送'})).toHaveCount(0)
  await expect(page.getByText('#480801',{exact:true})).toHaveCount(1)
  await expect(assignedCard.getByRole('button',{name:'查看图稿 480801'})).toBeVisible()
  await useStatus(page,'全部状态')
  await expect(assignedCard).toHaveCount(1)
  await expect(assignedCard.getByRole('button',{name:'确认收料'})).toBeVisible()
  await useStatus(page,'印刷待办')
  await enterBatch(page)
  await expect(orderCard(page,'480801').locator('.order-details')).toBeVisible()
  await reportRegion(page).getByRole('button',{name:'退出批量报工'}).click()
  await expect(assignedCard).toHaveCount(1)
  await expect(assignedCard.locator('.order-details')).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  const receive = assignedCard.getByRole('button',{name:'确认收料'})
  await receive.click()
  await expect(reportRegion(page).getByRole('alert')).toContainText('收料失败')
  await expect(orderDetail(page)).toHaveCount(0)
  await receive.click()
  await expect(orderDetail(page).getByText('#480801',{exact:true})).toBeVisible()
  await expect(orderDetail(page).getByRole('button',{name:'确认收料'})).toHaveCount(0)
  await expect(orderDetail(page).getByText('先选样品或大货，再添加照片')).toBeVisible()
  expect(adminReads).toEqual([])
  expect(receipts).toEqual(Array(2).fill({workorderId:801,stageId:503,attemptNo:2}))
  expect(state.queries.some(q=>q.search==='480801')).toBe(false)
  await expect.poll(()=>state.photoLists.some(item=>item.workorderId==='801')).toBe(true)
})

test('arrival link opens by workorder ID when the serial is shared by two records', async ({ page }) => {
  const state = await fixture(page)
  state.rows.unshift({...state.rows[0],workorderId:899,designNo:'WRONG',id:891})
  await page.route('**/prod-api/mes/printing/dispatch-queue/my-orders', route => route.fulfill({json:{
    code:200,data:[{workorderId:801,serialNo:'480801',designNo:firstOrder.designNo,stageId:789,attemptNo:1,
      stageStatus:'IN_PROGRESS',personIds:'1',personName:'甲'}]}}))
  await login(page,'/printing?arrivalKind=PRINTING_ASSIGNED&arrivals=480801&personId=2')
  await page.getByRole('button',{name:'查看报工',exact:true}).click()
  await expect(orderDetail(page).getByText('#480801',{exact:true})).toBeVisible()
  await expect(orderDetail(page)).toContainText(firstOrder.designNo)
  await expect(orderDetail(page)).not.toContainText('WRONG')
})

test('incoming order event refreshes the inbox and duplicate taps dispatch the current attempt once', async ({ page }) => {
  await page.setViewportSize({width:320,height:740})
  await fixture(page,{manage:true})
  const fresh = {workorderId:817,stageId:29,serialNo:'480817',designNo:'481217L01',attemptNo:2,stageStatus:'WAIT_RECEIVE'}
  const sent = []
  let rows = [], failed = false
  await page.route('**/prod-api/mes/printing/dispatch-queue', route=>{
    if (route.request().method()==='POST') {
      sent.push(route.request().postDataJSON())
      rows = []
    }
    if (failed) return route.fulfill({json:{code:503,msg:'待派送读取失败'}})
    return route.fulfill({json:{code:200,data:{rows,people}}})
  })
  await login(page,'/printing')
  await expect(orderCard(page,'480801')).toBeVisible()
  const queue = orderCard(page,'480817')
  await expect(queue).toHaveCount(0)
  rows = [fresh]
  failed = true
  await page.evaluate(()=>window.dispatchEvent(new CustomEvent('forgeflow-production-arrivals',
    {detail:[{stageCode:'FORGEFLOW-N015',kind:'PRINTING_DISPATCH'}]})))
  const error = reportRegion(page).getByRole('alert')
  await expect(error).toContainText('待派送读取失败')
  await expect(orderCard(page,'480801')).toBeVisible()
  failed = false
  await error.getByRole('button',{name:'重新读取',exact:true}).click()
  await expect(queue.getByText('#480817')).toBeVisible()
  await queue.getByRole('button',{name:'选人派送'}).click()
  const picker = page.getByRole('dialog',{name:'选人派送 #480817'})
  await expect(picker.getByRole('button',{name:/派给/})).toHaveCount(5)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(320)
  await picker.getByRole('button',{name:'派给丙'}).evaluate(button=>{button.click(); button.click()})
  await expect(page.getByText('#480817 已派给丙')).toBeVisible()
  expect(sent).toEqual([{workorderId:817,stageId:29,attemptNo:2,personId:3}])
  await expect(queue).toHaveCount(0)
})

test('printing detail shows report first and one pair of handoff actions with an explicit stage picker', async ({ page }) => {
  test.skip(process.env.VITE_ENABLE_STAGE_HANDOFF!=='true','Requires stage handoff')
  await fixture(page)
  const stages = ['印刷样品','去印刷','印刷回'].map((workshopName,i)=>({
    stageId:15+i,seqNo:15+i,workshopCode:'FORGEFLOW-N0'+(15+i),workshopName,attemptNo:1,
    isFirstStage:false,stageStatus:i?'BLOCKED':'IN_PROGRESS',canViewMakeup:true,canViewExceptionReceive:true
  }))
  await page.route('**/prod-api/mes/stage-handoffs/orders/801',route=>route.fulfill({json:{
    code:200,data:{enabled:true,orderId:801,stages,exceptionReceipts:[]}}}))
  await login(page,'/printing')
  await orderCard(page,'480801').getByRole('button',{name:'打开订单 480801'}).click()
  const detail = orderDetail(page)
  const actions = detail.getByRole('group',{name:'印刷交接操作'})
  await expect(actions.getByRole('button')).toHaveCount(2)
  await expect(detail.getByRole('button',{name:'异常收货'})).toHaveCount(1)
  await expect(detail.getByRole('button',{name:'补报审批'})).toHaveCount(1)
  const types = detail.getByRole('button',{name:'样品',exact:true})
  await expect(types).toBeVisible()
  expect((await types.boundingBox()).y).toBeLessThan((await actions.boundingBox()).y)
  for (const label of ['异常收货','补报审批']) {
    await actions.getByRole('button',{name:label}).click()
    const dialog = page.getByRole('dialog',{name:label})
    for (const stage of stages) await expect(dialog.getByRole('button',{name:stage.workshopName})).toBeVisible()
    await dialog.getByRole('button',{name:'去印刷'}).click()
    await expect(dialog.getByRole('button',{name:'重选工序'})).toBeVisible()
    await dialog.getByRole('button',{name:'关闭此对话框'}).click()
    await expect(dialog).toBeHidden()
  }
})

for (const editing of [false,true]) {
  test('arrival notification on an open order ' + (editing?'keeps the photo draft':'goes to the new receipt'), async ({ page }) => {
    await fixture(page)
    const next = {workorderId:'802',serialNo:'480802',designNo:otherOrder.designNo,stageId:'502',attemptNo:1,
      personName:'丙',personIds:'3',stageStatus:'WAIT_RECEIVE',stageCode:'FORGEFLOW-N015',stageName:'印刷',kind:'PRINTING_ASSIGNED'}
    await page.route('**/prod-api/mes/production-arrivals*',route=>route.fulfill({json:{code:200,data:{cursor:'7',arrivals:[next]}}}))
    await page.route('**/prod-api/mes/printing/dispatch-queue/my-orders',route=>route.fulfill({json:{code:200,data:[next]}}))
    await login(page,'/printing')
    await orderCard(page,'480801').getByRole('button',{name:'打开订单 480801'}).click()
    const detail = orderDetail(page)
    await expect(detail.getByText('#480801',{exact:true})).toBeVisible()
    await expect(detail.getByRole('button',{name:'＋ 添加照片'})).toBeEnabled()
    if (editing) await openCapture(detail)
    await page.getByRole('button',{name:'查看待办'}).click()
    if (editing) {
      await expect(detail.getByRole('region',{name:'添加印刷照片'})).toBeVisible()
      await detail.getByRole('button',{name:/返回查看新单 #480802/}).click()
    }
    await expect(detail).toHaveCount(0)
    const inbox = orderCard(page,'480802')
    await expect(inbox.getByText('#480802')).toBeVisible()
    await expect(inbox.getByRole('button',{name:'确认收料'})).toBeVisible()
    await page.getByRole('searchbox',{name:'图号 / 流水号 / 色号'}).fill('480801')
    await expect(inbox).toHaveCount(0)
    await expect(orderCard(page,'480801')).toBeVisible()
  })
}

// The two task IDs are deliberately distinct. Cross-order artwork navigation must change
// the order used for photo capture and the eventual completion request, not just the visible title.
test('图片跨订单切换后印刷照片和完工只提交目标工单',async ({page})=>{
  await page.setViewportSize({width:1024,height:800})
  const state=await fixture(page)
  const first={...state.rows[0],id:81,workorderId:801,artworkCount:1,type:'SAMPLE',status:'READY'}
  const second={...state.rows.find(row=>row.id===10),id:92,workorderId:802,artworkCount:1,hasArtwork:true,type:'BULK',status:'READY'}
  state.rows=[first,second]
  await login(page,'/printing')
  await page.getByRole('button',{name:'单笔查看',exact:true}).click()
  const focus=page.locator('.press-focus')
  await expect(focus.getByRole('button',{name:'查看本单 480801'})).toBeVisible()
  await focus.getByRole('button',{name:'放大图稿'}).click()
  const preview=page.getByRole('dialog',{name:'订单图稿'})
  await expect(preview.getByRole('heading')).toContainText('480801')
  await expect(preview.locator('.gallery-viewport img')).toBeVisible()
  await preview.getByRole('button',{name:'下一张'}).click()
  await expect(preview.getByRole('heading')).toContainText('480802')
  await expect(preview.locator('.gallery-viewport img')).toBeVisible()
  await preview.getByRole('button',{name:'关闭'}).click()
  await expect(focus.getByRole('button',{name:'查看本单 480802'})).toBeVisible()
  await focus.getByRole('button',{name:'办理本单 480802'}).click()
  const detail=orderDetail(page)
  await choosePhotoType(detail,'大货')
  await uploadPhoto(page,'gallery-target-bulk.png')
  await detail.getByRole('button',{name:'完工',exact:true}).click()
  await expect(detail.getByText('已收到完工回执，已完成 1 项报工',{exact:true})).toBeVisible()
  expect(state.photoRequests).toHaveLength(1)
  expect(state.photoRequests[0]).toMatchObject({workorderId:'802',productionType:'BULK',targetOrderIds:'802'})
  expect(state.photoCompletions).toHaveLength(1)
  expect(state.photoCompletions[0]).toMatchObject({workorderId:'802',productionType:'BULK',items:[{id:92,version:0}]})
  expect(state.rows.find(row=>row.id===81).status).toBe('READY')
  expect(state.rows.find(row=>row.id===92).status).toBe('DONE')
  expect(state.reports).toHaveLength(0)
})
