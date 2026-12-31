import { describe, expect, it } from 'vitest'
import { countText, destination, elapsed, rate, threshold, workerLanes, taskTitle, instruction } from '../../src/workshop'
import { traceModel } from '../../src/workshop-trace'

describe('车间任务', () => {
  const dest = (kind, code='FORGEFLOW-N009', props={}) => destination({
    kind, code, refId:777, serialNo:'001123', orderId:32, ...props
  }, () => true)
  it('四类任务按实际授权打开原工作台', () => {
    expect(workerLanes.map(lane=>lane[1])).toEqual(['待接收','生产中','待派单','异常处理'])
    expect(destination({kind:'RECEIPT'},()=>false)).toBeNull()
    expect(destination({kind:'RESUME'},name=>name==='order')).toBeNull()
    expect(dest('RECHECK').query).toEqual({search:'001123',checkId:'777'})
    expect(dest('PLATING').query).toEqual({lane:'HANDOFF',inspectionId:'777'})
    expect(dest('RECEIPT','FORGEFLOW-N011',{handoffLineId:27})).toEqual({
      name:'production-routes',query:{receipt:'777',receiptOrder:'32',receiptLine:'27'}
    })
    expect(dest('SHORTAGE').query).toMatchObject({lane:'SHORTAGE',dispatchLineId:'777',stage:'FORGEFLOW-N009'})
    expect(dest('DIFFERENCE').query).toMatchObject({lane:'HANDOFF_REVIEW',handoffLineId:'777',serialNo:'001123'})
    expect(dest('STAGE','FORGEFLOW-N025',{stageId:6,attemptNo:2}).query).toEqual({
      id:'32',scope:'alloy',arrivals:'001123',arrivalSteps:'6.2'
    })
    expect(dest('STAGE','FORGEFLOW-N026').query.scope).toBe('sample')
    expect(dest('COLOR_REWORK','FORGEFLOW-N014').query.job).toBe(777)
  })
  it('区分待核对、实际为零及可靠的不良率', () => {
    expect(countText(null)).toBe('待核对')
    expect(countText(0)).toBe('0')
    expect(rate({inspected:30,rejected:3,unverified:0})).toBe('10.00%')
    expect(rate({inspected:53,rejected:3,unverified:3})).toBe('待核对')
    expect(rate({inspected:0,rejected:0})).toBe('—')
    expect(elapsed(null)).toBe('时间待核对')
    expect(elapsed(59)).toBe('59 分钟')
    expect(elapsed(61)).toBe('1 小时 1 分')
    expect(elapsed(1500)).toBe('1 天 1 小时')
    for(const input of [0,721,'1e2','1.5',-1,'']) expect(threshold(input)).toBeNull()
    expect(threshold('1')).toBe(1)
    expect(threshold(720)).toBe(720)
  })
  it('整单返工各阶段直达本次申请，普通路线申请仍走原入口', () => {
    for (const [status,label] of [['PENDING','待审批'],['WAIT_RETURN','待退回'],['WAIT_RECEIVE','待签收'],['IN_PROGRESS','返工中'],['WAIT_REINSPECT','待复检']]) {
      const row={kind:'ROUTE',refId:777,serialNo:'001123',orderId:32,reworkStatus:status,stageName:'上色过程'}
      expect(taskTitle(row,'ISSUE')).toBe('整单返工 · '+label)
      expect(destination(row,()=>true)).toEqual({name:'rework',query:{status,search:'001123',requestId:'777'}})
      expect(destination(row,name=>name==='production-routes')).toEqual({name:'production-routes',query:{id:'32'}})
    }
    expect(dest('ROUTE')).toEqual({name:'production-routes',query:{id:'32'}})
    expect(taskTitle({kind:'ROUTE'},'ISSUE')).toBe('路线申请待审批')
    expect(instruction({kind:'ROUTE',reworkStatus:'WAIT_RECEIVE',receiverName:'甲班'})).toContain('甲班')
  })
  it('仅按路线申请返回的名单显示审批人，区分无人可审、历史申请及实际审批人',()=>{
    const request={stageId:2,type:'ROUTE_REQUEST',actor:'示例人员己'}
    const [,step]=traceModel({
      stages:[{stageId:1,name:'上色过程'},{stageId:2,name:'上色样品品检'}],
      events:[
        {...request,remark:'申请返工至上色过程，色差',reviewerNames:['示例人员甲','示例人员乙']},
        {...request,type:'ROUTE_REJECT',actor:'示例人员乙',remark:'重新核对'},
        {...request,type:'ROUTE_APPROVE',actor:'示例人员甲',reviewerNames:['示例人员乙']},
        {...request,remark:'申请增加印刷，申请返工至上色过程，色差',reviewerNames:['示例人员甲']},
        {...request,remark:'申请返工至旧工序，色差'},
        {...request,remark:null,reviewerNames:[]}
      ]
    })
    const [rework,rejected,approved,add,old,empty]=step.entries
    expect(rework).toMatchObject({actor:'示例人员己',summary:'申请返工至上色过程，色差',reviewerNames:['示例人员甲','示例人员乙']})
    expect(rejected).toMatchObject({actor:'示例人员乙',title:'驳回路线申请'})
    expect(approved).toMatchObject({actor:'示例人员甲',title:'批准路线申请'})
    expect(add.reviewerNames).toEqual(['示例人员甲'])
    expect(old).toMatchObject({routeRequest:true,actor:'示例人员己'})
    for(const entry of [old,approved,rejected])expect(entry.reviewerNames).toBeUndefined()
    expect(empty.reviewerNames).toEqual([])
  })
  it('分批派单保留第一位收件人，跨工序两次改派与最终实收能用交接编号核对',()=>{
    const rows=traceModel({
      stages:[{stageId:5},{stageId:6,code:'FORGEFLOW-N009',status:'BLOCKED',attemptNo:1},{stageId:7}],
      checks:[{stageId:6,attemptNo:1,currentAttempt:1,origin:'NATIVE',quantity:30,rejected:3}],
      shifts:[{stageId:7,handoffId:90,fromPerson:'甲',toPerson:'乙'},{stageId:7,handoffId:90,fromPerson:'乙',toPerson:'丙'}],
      receipts:[{stageId:5,handoffId:90,receiver:'丙',quantity:27,received:27,atTime:'08:00',receivedAt:'09:00'}]
    })
    expect(rows[0].entries[0].summary).toContain('H-90 · 原派给 甲 · 27 件 · 已改派')
    expect(rows[0].entries[1]).toMatchObject({actor:'丙',summary:'H-90 · 实收 27 件'})
    expect(rows[1].progressNote).toBe('已有质检记录，待整单交接')
    expect(rows[2].entries.map(e=>e.summary)).toEqual(['H-90 · 甲 → 乙','H-90 · 乙 → 丙'])
  })
  it('同秒记录先展示本轮返工，再显示下轮复检和交接，保留独立处置记录',()=>{
    const stage={stageId:2,attemptNo:1,atTime:'2026-12-16 08:00:00'}
    const [row]=traceModel({
      stages:[stage],
      events:['HANDOFF_READY','ROUTE_PASS','STAGE_COMPLETED'].map(type=>({...stage,type})),
      checks:[{...stage,id:8,roundNo:1,quantity:50,rejected:3,status:'CLOSED'},
        {...stage,id:15,roundNo:2,quantity:3,rejected:0,status:'PASS'}],
      decisions:[{...stage,checkId:8,type:'REPAIR'},{...stage,checkId:99,type:'CANCEL',atTime:'2026-12-16 08:00:01'}]
    })
    expect(row.entries.map(e=>e.title)).toEqual(['移交待接收','初检 · 已关闭','完成返工','复检 · 合格','工序交接','部门完工','撤销待提交记录'])
  })
  it('按工序与时间排列，保留历史轮次、交接人、原报废申请和未归属的订单记录', () => {
    const stage={stageId:5,attemptNo:2}
    const rows=traceModel({
      stages:[stage],
      checks:[{stageId:5,attemptNo:1,id:12,hasPhoto:true,status:'CLOSED',quantity:30,rejected:3,atTime:'2026-12-16 08:00:00'}],
      shifts:[{...stage,fromPerson:'甲',toPerson:'乙',atTime:'2026-12-16 10:00:00'}],
      decisions:[{stageId:5,type:'ASSIGN',originalDisposition:'SCRAP',atTime:'2026-12-16 09:00:00'}],
      receipts:[{...stage,receiver:'丙',quantity:27,received:26,atTime:'2026-12-16 11:00:00',receivedAt:'2026-12-16 11:15:00'}],
      printing:[{worker:'丁',printType:'SAMPLE'}]
    })
    expect(rows[0].entries.map(item=>item.title)).toEqual(['初检 · 历史轮次','转为返工','值班交接','电镀派单','签收电镀批次'])
    expect(rows[0].entries[0].photo).toEqual({checkId:12})
    expect(rows[0].entries[1].summary).toContain('报废申请')
    expect(rows[0].entries[2].summary).toContain('甲 → 乙')
    expect(rows[0].entries[4].summary).toContain('实收 26 件')
    expect(rows[1]).toMatchObject({name:'订单记录',entries:[{title:'印刷样品'}]})
    expect(stage.entries).toBeUndefined()
  })
})

it('样品批次、返镀和实发分开显示，余量不作为实发', () => {
  const [stage] = traceModel({
    stages:[{stageId:21}],
    events:[{stageId:21,type:'LOT_RELEASE',phase:'SAMPLE',sampleRound:2,remark:'B7 · 5 件'}],
    shipped:[{stageId:21,recordedQuantity:1000,quantity:1020,spareQuantity:20}]
  })
  expect(stage.entries[0].title).toContain('交出合格品')
  expect(stage.entries[0].summary).toContain('样品第 2 轮')
  expect(stage.entries[1].summary).toContain('备用 20 件')
  expect(stage.entries[1].summary).not.toContain('1020')
})
