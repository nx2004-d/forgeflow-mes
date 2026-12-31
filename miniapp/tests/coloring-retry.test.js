import test from 'node:test'
import assert from 'node:assert/strict'
import fs from 'node:fs'
import * as assignments from '../../web/src/coloring-assignment.js'

const script=fs.readFileSync(new URL('../src/pages/coloring/index.vue',import.meta.url),'utf8')
  .match(/<script>([\s\S]*?)<\/script>/)[1].replace(/^import .*$/gm,'').replace('export default','return')
function coloring(request,userId=7,storage=new Map()){
 const uni={
  setStorageSync:(k,v)=>storage.set(k,structuredClone(v)),getStorageSync:k=>storage.get(k),removeStorageSync:k=>storage.delete(k)
 }
 const component=Function('getAccess','getUser','coloringRequest','uni',...Object.keys(assignments),script)(
  ()=>({coloringOperate:true}),()=>({userId}),request,uni,...Object.values(assignments))
 const page={...component.data(),...component.methods,onUnload:component.onUnload}
 for(const [name,get] of Object.entries(component.computed)) Object.defineProperty(page,name,{get})
 return page
}
const job=id=>({id,quantity:100,status:'WAIT_ASSIGN',canOperate:true,stepFlags:{canAssign:true}})
test('C04 超时后切单、重启仍用原人员件数和操作号，确认后可主动追加',async()=>{
 const storage=new Map(), ledger=new Map(), writes=[]
 const request=async(path,{data}={})=>{
  if(path==='/jobs')return {data:{rows:[],total:0}}
  if(path==='/jobs/8')return {data:{...job(8),stepFlags:{canAssign:ledger.size!==1||writes.length>1}}}
  assert.equal(path,'/jobs/8/assignments')
  writes.push(data)
  ledger.set(data.operationId,data)
  if(writes.length===1)throw Object.assign(new Error('超时'),{uncertain:true,code:0})
  return {data:{...data,jobId:8}}
 }
 let view=coloring(request,7,storage)
 await view.open(8)
 view.assignForm={workerName:'模拟甲',quantity:'20'}
 await Promise.all([view.assign(),view.assign()])
 assert.equal(writes.length,1)
 assert.match(view.detailError,/未确认/)
 assert.equal(storage.size,1)
 view.onUnload()
 const other=coloring(request,8,storage)
 await other.open(8)
 assert.equal(other.pendingAssignment,null)
 view=coloring(request,7,storage)
 await view.open(8)
 assert.equal(view.pendingAssignment.operationId,writes[0].operationId)
 view.assignForm={workerName:'模拟乙',quantity:'30'}
 await view.assign()
 assert.deepEqual(writes[0],writes[1])
 assert.equal(ledger.size,1)
 assert.match(view.notice,/模拟甲 20 件/)
 assert.equal(storage.size,0)
 view.assignForm={workerName:'模拟甲',quantity:'20'}
 await view.assign()
 assert.notEqual(writes[2].operationId,writes[1].operationId)
 assert.equal([...ledger.values()].reduce((s,row)=>s+row.quantity,0),40)
})
const assignedJob=(assigned=0,worker='模拟甲')=>({
 ...job(8),receivedQty:100,assignmentSummary:{assigned,total:100,remain:100-assigned},
 assignments:assigned?[{id:91,worker_name:worker,quantity:assigned}]:[]
})
for(const code of [403,404,409]) test('C04 未决分工重试和查询收到 '+code+'，恢复后原编号只记一笔',async()=>{
 const ledger=new Map(), storage=new Map(), posts=[]
 const request=async(path,{data}={})=>{
  if(path==='/jobs')return {data:{rows:[],total:0}}
  if(path==='/jobs/8')return {data:assignedJob(ledger.size?20:0)}
  if(path.includes('/receipt/'))throw Object.assign(new Error('查询失败'),{code,uncertain:false})
  posts.push(data)
  if(posts.length===2)throw Object.assign(new Error('重试失败'),{code,uncertain:false})
  ledger.set(data.operationId,data)
  if(posts.length===1)throw Object.assign(new Error('超时'),{code:0,uncertain:true})
  return {data:{...data,jobId:8,summary:{remain:-2}}}
 }
 let page=coloring(request,7,storage)
 await page.open(8)
 page.assignForm={workerName:'模拟甲',quantity:'20'}
 await page.assign()
 assert.equal(posts[0].expectedAssigned,0)
 assert.equal(posts[0].expectedReceived,100)
 await page.assign()
 await page.checkOriginalAssignment()
 assert.equal(storage.size,1)
 assert.deepEqual(page.pendingAssignment,posts[0])
 assert.match(page.detailError,/未确认/)
 page=coloring(request,7,storage)
 await page.open(8)
 await page.assign()
 assert.deepEqual(posts,[posts[0],posts[0],posts[0]])
 assert.equal([...ledger.values()].reduce((s,r)=>s+r.quantity,0),20)
 assert.equal(storage.size,0)
 assert.match(page.notice,/超出总量/)
})
test('C04 同状态实收、分工件数或人员发生改变，不套用旧草稿，允许按最新记录另行追加',async()=>{
 let job=assignedJob()
 const posts=[]
 const page=coloring(async(path,{data}={})=>{
  if(path==='/jobs')return {data:{rows:[],total:0}}
  if(path==='/jobs/8')return {data:job}
  posts.push(data)
  return {data:{...data,jobId:8,overAllocated:true}}
 })
 await page.open(8)
 for(const updated of [assignedJob(90),assignedJob(90,'模拟乙'),{...assignedJob(90,'模拟乙'),receivedQty:101}]) {
  page.assignForm={workerName:'模拟甲',quantity:'55'}
  page.close()
  await page.open(8)
  assert.equal(page.assignForm.quantity,'55')
  page.close()
  job=updated
  await page.open(8)
  assert.equal(page.assignForm.quantity,'')
  assert.match(page.detailError,/原草稿未套用/)
  await page.assign()
  assert.equal(posts.length,0)
 }
 page.assignForm={workerName:'模拟甲',quantity:'55'}
 await page.assign()
 assert.equal(posts[0].expectedAssigned,90)
 assert.equal(posts[0].quantity,55)
 assert.match(page.notice,/超出总量/)
})
test('C04 冲突后再次超时，不能借上次 409 清除原号',async()=>{
 const posts=[]
 const page=coloring(async(path,{data}={})=>{
  if(path==='/jobs/8')return {data:assignedJob(0)}
  if(path.includes('/receipt/'))return {data:{jobId:8,operationId:posts[0].operationId,found:false}}
  posts.push(data)
  if(posts.length===2)throw Object.assign(new Error('冲突'),{code:409,uncertain:false})
  throw Object.assign(new Error('超时'),{code:0,uncertain:true})
 })
 await page.open(8)
 page.assignForm={workerName:'模拟甲',quantity:'20'}
 await page.assign()
 await page.assign()
 await page.assign()
 await page.checkOriginalAssignment()
 assert.deepEqual(page.pendingAssignment,posts[0])
 assert.deepEqual(posts,[posts[0],posts[0],posts[0]])
})
test('C04 新建冲突直接刷新，未决冲突必须匹配原回执并查无记录后才可新建',async()=>{
 let receipt,assigned=0
 const storage=new Map(), posts=[]
 const page=coloring(async(path,{data}={})=>{
  if(path==='/jobs')return {data:{rows:[],total:0}}
  if(path==='/jobs/8')return {data:assignedJob(assigned)}
  if(path.includes('/receipt/'))return {data:receipt}
  posts.push(data)
  assigned=90
  if(posts.length===2)throw Object.assign(new Error('超时'),{code:0,uncertain:true})
  if(posts.length===4)return {data:{...data,jobId:8}}
  throw Object.assign(new Error('分工有变'),{code:409,uncertain:false})
 },7,storage)
 await page.open(8)
 page.assignForm={workerName:'模拟甲',quantity:'55'}
 await page.assign()
 assert.equal(storage.size,0)
 assert.equal(page.assignForm.quantity,'')
 assert.equal(page.detail.assignmentSummary.assigned,90)
 assert.match(page.notice,/核对最新分工/)
 page.assignForm={workerName:'模拟乙',quantity:'10'}
 await page.assign()
 receipt={jobId:8,operationId:posts[1].operationId,found:false}
 await page.checkOriginalAssignment()
 assert.equal(storage.size,1)
 await page.assign()
 assert.deepEqual(posts[2],posts[1])
 const absent=receipt
 for(receipt of [{...absent,jobId:9},{...absent,operationId:'other'},{...absent,found:0},{...absent,found:true}]) {
  await page.checkOriginalAssignment()
  assert.equal(storage.size,1)
 }
 receipt=absent
 await page.checkOriginalAssignment()
 assert.equal(storage.size,0)
 assert.match(page.notice,/确认未入账/)
 assert.equal(page.assignForm.quantity,'')
 page.assignForm={workerName:'模拟乙',quantity:'10'}
 await page.assign()
 assert.notEqual(posts[3].operationId,posts[2].operationId)
})
for(const voided of [true,false]) test('C04 查询到已'+(voided?'作废':'修改')+'的分工只核对记录',async()=>{
 const posts=[]
 const page=coloring(async(path,{data}={})=>{
  if(path==='/jobs')return {data:{rows:[],total:0}}
  if(path==='/jobs/8')return {data:job(8)}
  if(path.includes('/receipt/'))return {data:{...posts[0],jobId:8,found:true,id:22,voided,quantity:8}}
  posts.push(data)
  throw Object.assign(new Error('超时'),{uncertain:true})
 })
 await page.open(8)
 page.assignForm={workerName:'模拟甲',quantity:'20'}
 await page.assign()
 assert.equal('expectedAssigned' in posts[0],false)
 assert.equal('expectedReceived' in posts[0],false)
 await page.checkOriginalAssignment()
 assert.match(page.notice,voided?/已作废/:/已修改为 模拟甲 8 件/)
 assert.equal(page.pendingAssignment,null)
 assert.equal(posts.length,1)
})
test('C04 本地暂存失败不发送',async()=>{
 let sent=0
 const storage=new Map()
 storage.set=()=>{throw new Error('存储不足')}
 const page=coloring(async(path,options)=>{if(options)sent++;return {data:job(11)}},7,storage)
 await page.open(11)
 page.assignForm={workerName:'甲',quantity:'20'}
 await page.assign()
 assert.match(page.detailError,/存储不足/)
 assert.equal(sent,0)
})
test('C07 正序、倒序、关闭和离页后迟到详情不能覆盖新任务或其草稿',async()=>{
 for(const order of [[11,12],[12,11]]){
  const requests={}
  const page=coloring(path=>new Promise(resolve=>{requests[path]=resolve}))
  const pending={11:page.open(11),12:page.open(12)}
  for(const id of order) {
   requests['/jobs/'+id]({data:job(id)})
   await pending[id]
   if(id===12)page.assignForm={workerName:'模拟乙',quantity:'6'}
  }
  assert.equal(page.detail.id,12)
  assert.deepEqual(page.assignForm,{workerName:'模拟乙',quantity:'6'})
  const old=page.open(11)
  page.close()
  requests['/jobs/11']({data:job(11)})
  await old
  assert.equal(page.detail,null)
  const back=page.open(12)
  requests['/jobs/12']({data:job(12)})
  await back
  assert.equal(page.assignForm.quantity,'6')
  const late=page.open(11)
  page.onUnload()
  requests['/jobs/11']({data:job(11)})
  await late
  assert.equal(page.detail,null)
 }
})
test('C08 第 2 页超时或错页后重试同一页，连续点击不会跳页，60 条互不重复',async()=>{
 const attempts=[]
 const page=coloring(async(path,{data})=>{
  attempts.push(data.pageNum)
  if(attempts.length===2) throw new Error('timeout')
  if(attempts.length===3) return {data:{pageNum:3,rows:[{id:999}],total:60}}
  return {data:{rows:Array.from({length:20},(_,i)=>({id:(data.pageNum-1)*20+i+1})),total:60}}
 })
 await page.load(1)
 await page.load(2)
 assert.equal(page.page,1)
 assert.equal(page.failedPage,2)
 assert.equal(page.error,'请求超时，请重试第 2 页。')
 const firstPage=page.rows.slice()
 await page.load(2)
 assert.equal(page.error,'任务页码或列表不符，请重试第 2 页。')
 assert.equal(page.page,1)
 assert.equal(page.failedPage,2)
 assert.deepEqual(page.rows,firstPage)
 await Promise.all([page.load(2),page.load(2)])
 assert.equal(page.error,'')
 assert.equal(page.failedPage,0)
 await page.load(3)
 assert.deepEqual(attempts,[1,2,2,2,3])
 assert.deepEqual(page.rows.map(row=>row.id),Array.from({length:60},(_,i)=>i+1))
 assert.equal(page.pageCount,3)
})
test('C08 新筛选覆盖等待中的旧页，旧响应不再改动列表',async()=>{
 const wait=Promise.withResolvers()
 const page=coloring(async(path,{data})=>data.pageNum===2?wait.promise:
  {data:{rows:[{id:data.status?9:1}],total:40}})
 await page.load(1)
 const old=page.load(2)
 page.filters.status='DONE'
 await page.load(1)
 wait.resolve({data:{rows:[{id:2}],total:40}})
 await old
 assert.equal(page.page,1)
 assert.deepEqual(page.rows,[{id:9}])
})
