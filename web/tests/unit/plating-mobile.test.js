import {describe, expect, it, vi} from 'vitest'
import {platingEntry, saveEntry} from '../../src/plating-review'
import {buildOperation, loadPlatingResume, matchingReceipts, receiptOperation, validCount, sendOperation, intakeIssue} from '../../src/plating-mobile'
import {operationJournal} from '../../src/operations'

const batch = {workorderId:12, stageId:6, stageVersion:3, attemptNo:1, sourceBatch:'ST-A', quantity:60,
  returnId:23, returnLineId:27, supplierName:'试用厂', platingColor:'亮银', dispatchId:3, dispatchLineId:7}
describe('电镀回厂核对', () => {
  it('外发与返镀带回当前核对版本，质检只带人工确认的原因', () => {
    const row = {...batch,reviewVersion:'version-1'}
    for (const lane of ['RETURN','REPLATE_RETURN']) {
      const [,data] = buildOperation({...row,lane,replateDispatchId:45},{qty:19})
      expect(data.lines[0]).toMatchObject({reviewVersion:'version-1',dispatchLineId:7,quantity:19})
    }
    for (const bad of [0,2]) {
      const [,data] = buildOperation({...row,lane:'INSPECTION'},{qty:19,bad,remark:'色差'})
      expect(data.lines[0]).toMatchObject({reviewVersion:'version-1',remark:bad?'色差':'',qualifiedQuantity:19-bad})
    }
  })

  it('仅手改保存，空白不重填，变化须重核，换人换批换轮均隔离', () => {
    const saved = new Map()
    vi.stubGlobal('sessionStorage',{getItem:key=>saved.get(key),setItem:(key,value)=>saved.set(key,value),removeItem:key=>saved.delete(key)})
    try {
      const row = {...batch,reviewVersion:'version-1'}
      const open = (changes={},user=1,expected=6,inspect=false)=>platingEntry(user,{...row,...changes},expected,inspect)
      const first = open()
      expect(first.quantity).toBe(6)
      expect(saved.size).toBe(0)
      first.quantity = ''
      saveEntry(first)
      expect(open()).toMatchObject({quantity:'',restored:true})
      first.quantity = 4
      saveEntry(first)
      expect(open()).toMatchObject({quantity:4,restored:true})
      expect(open({reviewVersion:'changed'})).toMatchObject({quantity:6,changed:true})
      expect(open({},1,5)).toMatchObject({quantity:5,changed:true})
      for (const other of [open({},2),open({workorderId:44}),open({dispatchLineId:28}),
        open({attemptNo:2}),open({replateDispatchId:19}),open({},1,6,true)]) {
        expect(other).toMatchObject({quantity:6,rejectedQuantity:'',qualifiedQuantity:'',restored:false})
      }
      first.draft.clear()
      expect(saved.size).toBe(0)
    } finally { vi.unstubAllGlobals() }
  })
})

describe('电镀整批接收并外发', () => {
  const source={workorderId:7,stageId:42,stageVersion:8,attemptNo:1,stageKey:'BEFORE',lane:'RECEIVE',
    sourceBatch:'STAMP-EXAMPLE',quantity:40,platingColor:'金',batchKind:null}
  const form={mode:'all',supplier:' 试用厂 ',qty:'',reason:'',hold:false}
  it('一个请求绑定整批、原始版本和颜色，部分外发只改本次外发数量',()=>{
    const [path,body]=buildOperation(source,form)
    expect(path).toBe('/mes/plating/mobile/intake-dispatch')
    expect(body).toMatchObject({workorderId:7,stageId:42,stageVersion:8,attemptNo:1,sourceBatch:source.sourceBatch,
      quantity:40,sentQuantity:40,supplierName:'试用厂',stageKey:'BEFORE',platingColor:'金'})
    expect(body.sentAt).toMatch(/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/)
    expect(buildOperation(source,{...form,mode:'partial',qty:'15'})[1]).toMatchObject({quantity:40,sentQuantity:15})
    expect(buildOperation(source,{...form,mode:'all',qty:'15'})[1].sentQuantity).toBe(40)
  })
  it('仅接收与暂扣不带供应商或外发数量',()=>{
    for(const hold of [true,false]){
      const [path,body]=buildOperation(source,{...form,mode:hold?'all':'receive',supplier:'',hold,reason:hold?'件数不对':''})
      expect(path).toBe('/mes/plating/mobile/intake')
      expect(body).toMatchObject({quantity:40,decision:hold?'HOLD':'ACCEPT'})
      expect(body).not.toHaveProperty('sentQuantity')
      expect(body).not.toHaveProperty('supplierName')
    }
  })
  it('异常实收禁止拆分，单件、原厂、来源、颜色及非整数输入受保护',()=>{
    const partial={...form,mode:'partial',qty:1}
    expect(intakeIssue({...source,quantity:1},partial)).toBeTruthy()
    expect(intakeIssue({...source,provisional:1},partial)).toContain('整批')
    expect(intakeIssue({...source,supplierName:'原厂'},form)).toContain('首次')
    for(const patch of [{sourceBatch:''},{platingColor:''},{quantity:0}])
      expect(()=>buildOperation({...source,...patch},form)).toThrow()
    for(const qty of ['0','-1','3.5','2e1','40','41',''])
      expect(()=>buildOperation(source,{...partial,qty})).toThrow()
    expect(()=>buildOperation(source,{...form,supplier:'   '})).toThrow('电镀厂')
  })
})
describe('电镀质检换班续交', () => {
  const query={resumeCheck:'42',batch:'491120'}
  const check={id:42,orderId:12,serialNo:'491120',stageId:7,attemptNo:1,batchKey:'RETURN-27-10',
    quantity:30,passed:27,rejected:3,source:{replateQuantity:3,defectQuantity:0,remark:'核对颜色'}}
  const row={...batch,serialNo:'491120',lane:'INSPECTION',returnedQuantity:80,inspectedQuantity:10}
  const mock=(record,rows=[row])=>async path=>{
    if(path==='/mes/quality/checks/42/resume')return {data:record}
    if(path==='/mes/plating/mobile/orders/12')return {data:{rows}}
    throw Error('不应请求其他接口')
  }
  it('同一工单多批只定位原回货行，续交沿用原检验数量和备注',async()=>{
    const result=await loadPlatingResume(mock(check,[{...row,returnLineId:28},row,{...row,lane:'REPLATE'}]),query)
    expect(result.row).toBe(row)
    expect(result.resume).toEqual({id:42,quantity:30,passed:27,rejected:3,remark:'核对颜色',legacy:false,mobile:true})
    const [path,body]=buildOperation(row,{qty:result.resume.quantity,bad:result.resume.rejected,remark:result.resume.remark,resumeCheckId:result.resume.id})
    expect(path).toBe('/mes/plating/returns/23/inspect')
    expect(body.lines).toEqual([{returnLineId:27,quantity:30,qualifiedQuantity:27,replateQuantity:3,defectQuantity:0,remark:'核对颜色',resumeCheckId:42}])
  })
  it('旧记录缺少返镀明细时只标记为待人工确认',async()=>{
    const data=await loadPlatingResume(mock({...check,source:{}},[{...row,returnedQuantity:70,inspectedQuantity:undefined}]),query)
    expect(data.resume.legacy).toBe(true)
  })
  it('旧工作台仅查原回货行和外发明细，以历史实检数定位，缺失明细时不允许续交',async()=>{
    const line={returnLineId:27,serialNo:'491120',dispatchLineId:7,quantity:80,pendingInspectionQuantity:60,
      inspections:[{quantity:4},{quantity:6}]}
    const api=async (path,options)=>{
      if(path==='/mes/plating/scan'){
        expect(options.query).toEqual({stageKey:'BEFORE',lane:'INSPECTION',batch:'R-27'})
        return {data:{status:'MATCH',matches:[row]}}
      }
      if(path==='/mes/plating/dispatches/3')return {data:{returns:[{returnId:23,lines:[line]}]}}
      if(path==='/mes/quality/checks/42/resume')return {data:check}
      throw Error('旧工作台不应请求新工作台接口')
    }
    const result=await loadPlatingResume(api,query,false)
    expect(result.resume.mobile).toBe(false)
    expect(result.row.quantity).toBe(60)
    expect(result.row.inspectedQuantity).toBe(10)
    line.inspections=undefined
    await expect(loadPlatingResume(api,query,false)).rejects.toThrow('新版电镀工作台')
  })
  it.each([{id:43},{orderId:'../12'},{serialNo:'491121'},{batchKey:'RETURN-27-9'},{quantity:40},{rejected:4},
    {source:{replateQuantity:2,defectQuantity:1}},{source:{replateQuantity:3}}])('原记录无法匹配时拒绝续交 %o',async change=>{
    await expect(loadPlatingResume(mock({...check,...change}),query)).rejects.toThrow()
  })
  it.each([[],[row,row],[{...row,quantity:20}],[{...row,workorderId:13}],[{...row,lane:'HANDOFF'}]])('批次已变更或无法唯一定位时拒绝续交 %#',async (...rows)=>{
    await expect(loadPlatingResume(mock(check,rows),query)).rejects.toThrow('回货批次')
  })
  it('未获授权时不能读取原工单，也不尝试提交',async()=>{
    const paths=[]
    await expect(loadPlatingResume(async path=>{paths.push(path);throw Error('无权续办')},query)).rejects.toThrow('无权续办')
    expect(paths).toEqual(['/mes/quality/checks/42/resume'])
    await expect(loadPlatingResume(mock(check),{...query,resumeCheck:'../42'})).rejects.toThrow('续办链接')
  })
})
describe('上色接收电镀交接', () => {
  const row = {...batch, serialNo:'491120', orderNo:'WO-12', handoffAt:'2026-12-14 09:30:00', handoffLineId:4, handoffId:3}
  it('最近交接置顶，按流水号、工单、批次或完整交接编号查找', () => {
    const newer = {...row, serialNo:'491121', orderNo:'WO-11', sourceBatch:'ST-B', handoffLineId:40, handoffAt:'2026-12-14 10:20:00'}
    const rows = [row, newer]
    expect(matchingReceipts(rows,'')).toEqual([newer,row])
    for(const term of [' 1120 ', 'wo-12', 'ST-a', 'h-4']) expect(matchingReceipts(rows,term)).toEqual([row])
    expect(matchingReceipts(rows,'unknown')).toEqual([])
  })
  it('普通签收只提交实收明细，允许差额，禁止超收及本人交出自签', () => {
    for(const qty of ['0','59','60']) expect(receiptOperation(row,qty)).toEqual([
      '/mes/plating/handoffs/3/confirm',{lines:[{handoffLineId:4,receivedQuantity:Number(qty)}]}
    ])
    for(const qty of ['','-1','0.1','61']) expect(()=>receiptOperation(row,qty)).toThrow()
    for(const adminOverride of [undefined,false,'true']) {
      expect(()=>receiptOperation({...row,ownHandoff:true,adminOverride},60)).toThrow('本人交出')
    }
  })
  it('只有服务端明确允许代签的交接行才传代签标志', () => {
    expect(receiptOperation({...row,ownHandoff:true,adminOverride:true},60)[1]).toEqual({
      adminOverride:true, lines:[{handoffLineId:4,receivedQuantity:60}]
    })
  })
})

describe('电镀分批作业', () => {
  it('只允许上限内的整数，质检允许零件不合格', () => {
    for (const n of [-1, 0, 61, 1.5, '', null, '2e1']) expect(validCount(n,60)).toBe(false)
    expect(validCount(60,60)).toBe(true)
    expect(validCount(0,60,0)).toBe(true)
  })
  it('暂扣、放行始终指向当前整批并留存原因', () => {
    for (const [lane,decision] of [['RECEIVE','HOLD'],['HOLD','RELEASE']]) {
      const [,payload]=buildOperation({...batch,lane},{hold:true,reason:' 核对图稿 ',qty:1})
      expect(payload).toMatchObject({decision,reason:'核对图稿',quantity:60,sourceBatch:'ST-A',stageVersion:3})
    }
  })
  it('合格件和待返镀件合计等于本次回货数', () => {
    for (const bad of [0,3,60]) {
      const [path,payload]=buildOperation({...batch,lane:'INSPECTION'},{qty:60,bad})
      expect(path).toBe('/mes/plating/returns/23/inspect')
      expect(payload.lines[0]).toMatchObject({returnLineId:27,qualifiedQuantity:60-bad,replateQuantity:bad,defectQuantity:0})
      expect(payload.lines[0]).not.toHaveProperty('resumeCheckId')
    }
  })
  it('只能按合格批次余量派给指定候选人，下一工序由工单确定', () => {
    const row={...batch,lane:'HANDOFF',inspectionId:39,qualifiedQuantity:90,nextStageId:62,nextStageName:'包装品检',
      receivers:[{userId:22,nickName:'测试接收员'}]}
    const form={qty:'20',receiverId:22}
    const [url,body]=buildOperation(row,form)
    expect(url).toBe('/mes/plating/returns/23/handoffs')
    expect(body).toEqual({nextReceiverId:22,lines:[{inspectionId:39,quantity:20}],
      handoffAt:expect.stringMatching(/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d$/)})
    for(const qty of [0,61,80,2.5,'2e1'])expect(()=>buildOperation(row,{...form,qty})).toThrow('整数')
    for(const receiverId of [null,3])expect(()=>buildOperation(row,{...form,receiverId})).toThrow('签收人')
    expect(()=>buildOperation({...row,routeIssue:'请主管确认路线'},form)).toThrow('请主管确认路线')
    expect(()=>buildOperation({...row,receivers:[]},form)).toThrow('暂无可签收人员')
    expect(()=>buildOperation({...row,nextStageId:null},form)).toThrow('下一工序未确定')
  })
  it('返镀送出和回货分开登记，回货沿用原批和返镀单', () => {
    const [path,send]=buildOperation({...batch,lane:'REPLATE'},{qty:3})
    expect(path).toBe('/mes/plating/returns/23/replate-dispatches')
    expect(send).toMatchObject({returnLineId:27,quantity:3,targetType:'ORIGINAL_SUPPLIER'})
    const [,back]=buildOperation({...batch,lane:'REPLATE_RETURN',replateDispatchId:19},{qty:2})
    expect(back.lines[0]).toMatchObject({quantity:2,sourceReturnLineId:27,replateDispatchId:19,dispatchLineId:7})
  })
  it('断线重试沿用原始请求、数量和操作号',async()=>{
    let data
    const journal=operationJournal({getItem:()=>data,setItem:(_,v)=>{data=v},removeItem:()=>{data=null}},7,'plating',()=> 'abc')
    journal.prepare('/inspect',{quantity:60})
    await expect(sendOperation(async()=>{throw {uncertain:true}},journal)).rejects.toEqual({uncertain:true})
    journal.prepare('/inspect',{quantity:20})
    await sendOperation(async(url,options)=>{
      expect(options.headers['Idempotency-Key']).toBe('abc')
      expect(options.body).toEqual({operationId:'abc',quantity:60})
    },journal)
    expect(journal.read()).toBeNull()
  })
})
