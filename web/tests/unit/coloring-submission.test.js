import { afterEach,beforeEach,expect,it,vi } from 'vitest'
import { createSSRApp, reactive } from 'vue'
import { renderToString } from 'vue/server-renderer'
import ColoringWork from '../../src/views/ColoringWorkV2.vue'
import { coloringApi } from '../../src/api'
import { reviewBatch } from '../../src/smart-review'
import { inspectionReceipt } from '../../src/coloring-submission'
import { coloringRetryKey } from '../../src/coloring-retry'

const storage=new Map()
const photo={workshopCode:'FORGEFLOW-N011',workshopName:'上色过程'}
const file=new File(['synthetic'],'photo.png',{type:'image/png'})
const row=id=>({id,serialNo:'49000'+id,reviewVersion:'v1',quantity:100,status:'WAIT_INSPECT',canOperate:true,stepFlags:{canInspect:true},
  inspectionProgress:[{assignment_id:1,worker_name:'模拟甲',quantity:100,remaining:100,inspected:0}]})
vi.mock('vue-router',()=>({useRoute:()=>({query:{}}),useRouter:()=>({})}))
vi.mock('../../src/router',()=>({coloringOnly:()=>true}))
vi.mock('../../src/session',()=>({useSession:()=>reactive({user:{userId:7},roles:['coloring_operator'],can:()=>true})}))
vi.mock('../../src/api',()=>({coloringApi:vi.fn(),api:vi.fn(),label:String}))
vi.mock('../../src/smart-review',()=>({reviewBatch:vi.fn()}))
vi.mock('../../src/use-mobile',()=>({useMobile:()=>false}))
vi.mock('../../src/artwork-store',()=>({pendingFileRequest:(user,scope)=>{
  const key=user+':'+scope
  return {
    read:async()=>storage.get(key),
    prepare:async (fields,operationId=crypto.randomUUID())=>{
      if(storage.has(key))throw new Error('重复')
      const record={...fields,operationId,key,user:String(user),scope}
      storage.set(key,record)
      return record
    },
    clear:async id=>{if(storage.get(key)?.operationId===id)storage.delete(key)}
  }
}}))

let submit,job
beforeEach(()=>{
  reviewBatch.mockReset().mockResolvedValue(true)
  storage.clear()
  job=row
  const session=new Map()
  vi.stubGlobal('sessionStorage',{getItem:key=>session.get(key)??null,setItem:(key,val)=>session.set(key,val),removeItem:key=>session.delete(key)})
  coloringApi.mockReset().mockImplementation(async(path,options)=>{
    if(path==='/task-board')return {data:{rows:[],total:0,pageNum:1,pageSize:12}}
    if(/^\/jobs\/\d+$/.test(path))return {data:job(Number(path.split('/').at(-1)))}
    return submit(path,options)
  })
})
afterEach(()=>vi.unstubAllGlobals())

async function detail(id){
  let view
  const app=createSSRApp({setup(props,ctx){view=ColoringWork.setup(props,ctx);return ()=>null}})
  await renderToString(app)
  view.detailDialog.value={close(){}}
  await view.loadDetail({id})
  return view
}
function selectPhoto(view){
  return view.uploadProgressPhoto(photo,{target:{files:[file]}})
}
it('C02 A 的迟到照片响应不能重置 B 的输入，关闭后只恢复数量和原因，照片由本人重选',async()=>{
  const gate=Promise.withResolvers()
  submit=(path,{body})=>gate.promise.then(()=>({data:{operationId:body.get('operationId'),jobId:1,photoId:11}}))
  const view=await detail(1)
  const work=selectPhoto(view)
  await Promise.resolve()
  view.closeBatch()
  await view.loadDetail({id:2})
  const draft=view.inspectionRows.value[0]
  draft.passedQty='20'
  draft.reason='模拟原因'
  view.addInspectionPhotos(draft,{target:{files:[file]}})
  gate.resolve()
  await work
  expect(view.notice.value).toBe('')
  expect(view.inspectionRows.value[0]).toMatchObject({passedQty:'20',reason:'模拟原因'})
  expect(view.inspectionPhotoTotal()).toBe(1)
  const confirm=vi.fn().mockReturnValueOnce(false).mockReturnValue(true)
  vi.stubGlobal('window',{confirm})
  view.closeBatch()
  expect(confirm).toHaveBeenCalledWith(expect.stringContaining('质检照片需重新选择'))
  expect(view.selected.value.id).toBe(2)
  view.closeBatch()
  await view.loadDetail({id:2})
  expect(view.inspectionRows.value[0]).toMatchObject({passedQty:'20',reason:'模拟原因'})
  expect(view.inspectionPhotoTotal()).toBe(0)
  expect(view.detailError.value).toContain('请重新附上原质检照片')
  view.closeBatch()
})

it('质检不预设结果，取消核对保留手填数量，重复点击仅出现一次核对', async()=>{
  const view=await detail(1)
  const draft=view.inspectionRows.value[0]
  expect(draft).toMatchObject({passedQty:'',rejectedQty:'',reworkQty:''})
  draft.passedQty='10'
  await view.submitInspect()
  expect(reviewBatch).not.toHaveBeenCalled()
  Object.assign(draft,{rejectedQty:'2',reworkQty:'1'})
  const gate=Promise.withResolvers()
  reviewBatch.mockReturnValueOnce(gate.promise)
  const work=view.submitInspect()
  await view.submitInspect()
  expect(reviewBatch).toHaveBeenCalledOnce()
  expect(reviewBatch.mock.calls[0][0].rows[0]).toMatchObject({expected:100,actual:12,good:10,bad:2})
  gate.resolve(false)
  await work
  expect(storage.size).toBe(0)
  expect(draft.passedQty).toBe('10')
  expect(coloringApi.mock.calls.filter(([,opts])=>opts?.method==='POST')).toHaveLength(0)
})

it('上色报工只确认已登记合格数量，取消不写入，发送时携带核对版本',async()=>{
  job=id=>({...row(id),stepFlags:{canReport:true},status:'WAIT_REPORT',received_qty:36,color_code:'PMS 123',
    inspections:[{inspection_id:9,passed_qty:15},{inspection_id:10,passed_qty:19}]})
  const view=await detail(1)
  submit=vi.fn(async()=>({data:{}}))
  reviewBatch.mockResolvedValueOnce(false)
  await view.submitReport(9)
  expect(submit).not.toHaveBeenCalled()
  expect(reviewBatch.mock.calls[0][0].rows[0]).toMatchObject({expected:36,actual:34,good:34})
  await view.submitReport(9)
  expect(submit.mock.calls[0][1].body).toMatchObject({inspectionId:9,reviewVersion:'v1'})
  expect(view.detailError.value).toContain('报工回执')
  submit.mockImplementationOnce(async(path,{body})=>({data:{operationId:body.operationId,jobId:1,quantity:34,flowAdvanced:true}}))
  await view.submitReport(9)
  expect(submit.mock.calls[1][1].body).toEqual(submit.mock.calls[0][1].body)
  expect(view.notice.value).toContain('上色报工完成')
})

it('C03 回执未确认时不能改量重报，刷新、查询断网、明确查无记录后沿用原编号和照片',async()=>{
  const posts=[]
  let lookups=0
  submit=async(path,options)=>{
    if(!options) {
      lookups++
      throw Object.assign(new Error('查询失败'),{code:lookups===1?0:404})
    }
    const form=options.body
    const items=JSON.parse(form.get('items'))
    const operationId=form.get('operationId')
    posts.push({items,operationId,version:form.get('reviewVersion'),owners:form.get('photoOwners'),files:form.getAll('photos').map(f=>f.name)})
    if(posts.length===1)throw Object.assign(new Error('超时'),{uncertain:true})
    return {data:{operationId,jobId:1,items,...items[0]}}
  }
  let view=await detail(1)
  const draft=view.inspectionRows.value[0]
  Object.assign(draft,{passedQty:'10',rejectedQty:'0',reworkQty:'0'})
  view.addInspectionPhotos(draft,{target:{files:[file]}})
  await view.submitInspect()
  draft.passedQty='20'
  await view.submitInspect()
  expect(posts).toHaveLength(1)
  view.closeBatch()
  view=await detail(1)
  await view.submitWithReceipt('inspection')
  expect(view.missing.inspection).toBe(false)
  await view.submitWithReceipt('inspection',null,true)
  expect(posts).toHaveLength(1)
  await view.submitWithReceipt('inspection')
  expect(view.missing.inspection).toBe(true)
  await view.submitWithReceipt('inspection',null,true)
  expect(posts[0].items[0].passedQty).toBe(10)
  expect(posts[0].version).toBe('v1')
  expect(posts[0].owners).toBe('[1]')
  expect(posts[0].files).toEqual(['photo.png'])
  expect(posts[1]).toEqual(posts[0])
  expect(view.notice.value).toContain('实记合格 10 件')
  expect(view.pending.inspection).toBeNull()
})
it('C03 已入账后详情刷新失败，旧表单不能再记一笔',async()=>{
  const view=await detail(1)
  let writes=0
  coloringApi.mockImplementation(async(path,options)=>{
    if (path==='/jobs/1') throw new Error('网络超时')
    if (path==='/task-board') return {data:{rows:[],total:0}}
    writes++
    const items=JSON.parse(options.body.get('items'))
    return {data:{items,...items[0],operationId:options.body.get('operationId'),jobId:1}}
  })
  Object.assign(view.inspectionRows.value[0],{passedQty:'10',rejectedQty:'0',reworkQty:'0'})
  await view.submitInspect()
  expect(view.notice.value).toContain('实记合格 10 件')
  expect(view.detailError.value).toContain('质检已入账，详情刷新失败')
  expect(view.selected.value).toBeNull()
  expect(view.inspectionRows.value).toHaveLength(0)
  expect(view.canInspect.value).toBe(false)
  await view.submitInspect()
  expect(writes).toBe(1)
})
for(const kind of ['inspection','photo']) it.each([403,404,460])('C03/C10 '+kind+' 首发超时、查询过早、原号重试 %s 后仍可核对已入账记录',async code=>{
  const posts=[]
  let found=false
  submit=async(path,options)=>{
    if(options) {
      const body=options.body
      posts.push(body.get('operationId'))
      if(posts.length===1)throw Object.assign(new Error('超时'),{code:0,uncertain:true})
      throw Object.assign(new Error('暂时拒绝'),{code,uncertain:false})
    }
    if(!found)throw Object.assign(new Error('查无记录'),{code:404})
    const item={assignmentId:1,passedQty:10,rejectedQty:0,reworkQty:0}
    return {data:{jobId:1,operationId:posts[0],...item,items:[item],photoId:8,workshopCode:photo.workshopCode,removed:false}}
  }
  const view=await detail(1)
  const send=()=>kind==='inspection'?view.submitInspect():selectPhoto(view)
  Object.assign(view.inspectionRows.value[0],{passedQty:'10',rejectedQty:'0',reworkQty:'0'})
  await send()
  await view.submitWithReceipt(kind)
  expect(view.missing[kind]).toBe(true)
  found=true
  await view.submitWithReceipt(kind,null,true)
  expect(view.pending[kind]?.operationId).toBe(posts[0])
  expect(view.detailError.value).toContain('原请求已保留')
  await send()
  await view.submitWithReceipt(kind)
  expect(posts).toEqual([posts[0],posts[0]])
  expect(view.pending[kind]).toBeNull()
  expect(view.notice.value).toContain(kind==='inspection'?'实记合格 10 件':'照片已上传')
})
it('C03 分项、人员或总量不一致不能被标记为成功',()=>{
  const item={assignmentId:11,passedQty:10,rejectedQty:0,reworkQty:0}
  const request={items:[item]}
  for(const receipt of [{...item,items:[{...item,assignmentId:12}]},{...item,items:[{...item,passedQty:20}]},{...item,items:[item],passedQty:20}]){
    expect(inspectionReceipt(receipt,request).matches).toBe(false)
  }
})
const assignmentJob=assigned=>id=>({...row(id),status:'WAIT_ASSIGN',stepFlags:{canAssign:assigned<100},receivedQty:100,
  assignmentSummary:{total:100,assigned,remain:100-assigned}})
const draft=quantity=>({workerName:'模拟甲',quantity:String(quantity)})
it.each([403,404,409])('C04 分工超时后重试和查询 %s，刷新后原请求仍可同号重试且保留实收和已分件数',async code=>{
  const posts=[],ledger=new Map()
  job=assignmentJob(0)
  submit=async(path,options)=>{
    if(!options)throw Object.assign(new Error('查询被拒绝'),{code,uncertain:false})
    const body=options.body
    posts.push(body)
    if(posts.length===2)throw Object.assign(new Error('暂时拒绝'),{code,uncertain:false})
    ledger.set(body.operationId,body)
    if(posts.length===1)throw Object.assign(new Error('超时'),{code:0,uncertain:true})
    return {data:{...body,jobId:1,summary:{remain:-5}}}
  }
  let view=await detail(1)
  Object.assign(view.assignment,draft(20))
  await view.submitAssignment()
  expect(posts[0]).toMatchObject({workerName:'模拟甲',quantity:20,expectedAssigned:0,expectedReceived:100})
  await view.retryOriginalAssignment()
  await view.checkOriginalAssignment()
  expect(view.pendingAssignment.value).toEqual(posts[0])
  expect(view.detailError.value).toContain('未确认')
  job=assignmentJob(100)
  view=await detail(1)
  expect(view.canAssign.value).toBe(false)
  expect(view.pendingAssignment.value).toEqual(posts[0])
  await view.retryOriginalAssignment()
  expect(posts).toEqual([posts[0],posts[0],posts[0]])
  expect([...ledger.values()].reduce((n,r)=>n+r.quantity,0)).toBe(20)
  expect(view.notice.value).toContain('超出总量')
  expect(view.pendingAssignment.value).toBeNull()
})
it('C04 旧标签页未决分工先迁移再移除，不补猜测的数量或上传本地字段',async()=>{
  job=assignmentJob(80)
  const key=coloringRetryKey({userId:7,jobId:1,path:'assignments',scope:'append'})
  const old={workerName:'模拟甲',quantity:20,operationId:crypto.randomUUID()}
  sessionStorage.setItem(key,old.operationId)
  sessionStorage.setItem(key+':draft',JSON.stringify(old))
  const first=await detail(1)
  expect(first.pendingAssignment.value).toEqual(old)
  expect(sessionStorage.getItem(key)).toBeNull()
  expect(sessionStorage.getItem(key+':draft')).toBeNull()
  expect((await detail(2)).pendingAssignment.value).toBeNull()
  const next=await detail(1)
  expect(next.pendingAssignment.value).toEqual(old)
  const posts=[]
  submit=async(path,{body})=>{posts.push(body);return {data:{...body,jobId:1}}}
  await next.retryOriginalAssignment()
  expect(posts).toEqual([old])
  expect((await detail(1)).pendingAssignment.value).toBeNull()
})
it('C04 同账号双标签同时派工只能新增一个操作，其他标签不能覆盖、换号或重发已确认记录',async()=>{
  job=assignmentJob(0)
  const [first,second]=await Promise.all([detail(1),detail(1)])
  Object.assign(first.assignment,draft(20))
  Object.assign(second.assignment,draft(30))
  const posts=[]
  submit=async(path,{body})=>{
    posts.push(body)
    if(posts.length===1)throw Object.assign(new Error('超时'),{uncertain:true})
    return {data:{...body,jobId:1}}
  }
  await Promise.all([first.submitAssignment(),second.submitAssignment()])
  expect(posts).toHaveLength(1)
  expect(Object.keys(posts[0]).sort()).toEqual(['expectedAssigned','expectedReceived','operationId','quantity','workerName'])
  expect(first.pendingAssignment.value).toEqual(posts[0])
  expect(second.pendingAssignment.value).toEqual(posts[0])
  expect(second.canAssign.value).toBe(false)
  await second.submitAssignment()
  expect(posts).toHaveLength(1)
  await first.retryOriginalAssignment()
  await second.retryOriginalAssignment()
  expect(posts).toEqual([posts[0],posts[0]])
  expect(second.pendingAssignment.value).toBeNull()
  expect(second.notice.value).toContain('其他页面已处理')
})
it('C04 冲突后再次超时不能借上次 409 清除待确认记录，换账号不能查或重提原号',async()=>{
  job=assignmentJob(0)
  const posts=[]
  let queries=0
  submit=async(path,options)=>{
    if(!options) {
      queries++
      return {data:{operationId:posts[0].operationId,jobId:1,found:false}}
    }
    posts.push(options.body)
    if(posts.length===2)throw Object.assign(new Error('冲突'),{code:409,uncertain:false})
    throw Object.assign(new Error('超时'),{code:0,uncertain:true})
  }
  const view=await detail(1)
  Object.assign(view.assignment,draft(20))
  await view.submitAssignment()
  await view.retryOriginalAssignment()
  await view.retryOriginalAssignment()
  await view.checkOriginalAssignment()
  expect(view.pendingAssignment.value).toEqual(posts[0])
  view.session.user.userId=8
  expect(view.viewMode.value).toBe(true)
  await view.checkOriginalAssignment()
  await view.retryOriginalAssignment()
  await view.loadDetail({id:1},true)
  expect(view.pendingAssignment.value).toBeNull()
  expect(view.assignment.quantity).toBe('')
  expect(queries).toBe(1)
  expect(posts).toEqual([posts[0],posts[0],posts[0]])
  view.session.user.userId=7
  await view.loadDetail({id:1})
  expect(view.pendingAssignment.value).toEqual(posts[0])
})
it('C04 同状态分工变化后须重核，首次 409 要刷新，未决分工 409 须查明原号未入账',async()=>{
  const posts=[]
  let receipt
  job=assignmentJob(0)
  submit=async(path,options)=>{
    if(!options)return {data:receipt}
    posts.push(options.body)
    if(posts.length===2)throw Object.assign(new Error('超时'),{uncertain:true})
    if(posts.length===4)return {data:{...options.body,jobId:1}}
    throw Object.assign(new Error('分工变更'),{code:409,uncertain:false})
  }
  const view=await detail(1)
  Object.assign(view.assignment,draft(55))
  job=assignmentJob(90)
  await view.loadDetail({id:1},true)
  expect(view.assignmentReview.value).toBe(true)
  await view.submitAssignment()
  expect(posts).toHaveLength(0)
  view.assignmentReview.value=false
  view.assignment.quantity='10'
  job=assignmentJob(95)
  await view.submitAssignment()
  expect(posts[0].expectedAssigned).toBe(90)
  expect(view.assignmentSummary.value.assigned).toBe(95)
  expect(view.assignment.quantity).toBe('')
  expect(view.notice.value).toContain('核对最新分工')
  Object.assign(view.assignment,draft(5))
  await view.submitAssignment()
  const original=posts[1]
  receipt={operationId:original.operationId,jobId:1,found:false}
  await view.checkOriginalAssignment()
  expect(view.pendingAssignment.value).toEqual(original)
  await view.retryOriginalAssignment()
  expect(posts[2]).toEqual(original)
  receipt.jobId=2
  await view.checkOriginalAssignment()
  expect(view.pendingAssignment.value).toEqual(original)
  receipt.jobId=1
  await view.checkOriginalAssignment()
  expect(view.pendingAssignment.value).toBeNull()
  expect(view.notice.value).toContain('确认未入账')
  Object.assign(view.assignment,draft(5))
  await view.submitAssignment()
  expect(posts[3].operationId).not.toBe(original.operationId)
})
it.each([true,false])('C10 已存照片查回执时不再上传，移除状态 %s',async removed=>{
  const writes=[]
  submit=async(path,options)=>{
    if(options) {
      writes.push(options.body.get('operationId'))
      throw Object.assign(new Error('超时'),{uncertain:true})
    }
    expect(path).toBe('/jobs/2/progress/photos/receipt/'+writes[0])
    return {data:{jobId:2,photoId:31,operationId:writes[0],workshopCode:photo.workshopCode,removed}}
  }
  const view=await detail(2)
  await selectPhoto(view)
  await selectPhoto(view)
  await view.submitWithReceipt('photo')
  expect(writes).toHaveLength(1)
  expect(view.pending.photo).toBeNull()
  expect(view.notice.value).toContain(removed?'已删除或替换':'订单 490002')
  await selectPhoto(view)
  expect(writes[1]).not.toEqual(writes[0])
})
