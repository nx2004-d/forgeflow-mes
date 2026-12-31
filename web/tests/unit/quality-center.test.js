import { describe, it, expect } from 'vitest'
import { taskFor, taskGroups, qualityAction, qualitySettings, resumeLocation, qualityRecordId, coloringResume, coloringResumeRow } from '../../src/quality-center'

const repair = { id:1, status:'OPEN', disposition:'REWORK', canRepair:true, rejected:4, targetName:'电镀', stageName:'上色' }
const decide = { id:2, status:'OPEN', disposition:'SCRAP', canDecide:true, targets:[{stageId:3,name:'上色'}] }

describe('质量中心', () => {
  it('只接受唯一正整数记录编号，错误参数不能退回全量查询', () => {
    for (const id of [null,undefined,'','0','01','-1','1e2','2/../3',['2','3'],'9223372036854775808']) {
      expect(() => qualityRecordId(id)).toThrow('编号无效')
    }
    expect(qualityRecordId('9223372036854775807')).toBe('9223372036854775807')
  })
  it('上色原表只定位本人获准的工单和一项分工，保留现场历史实检数', () => {
    const check = {id:8,serialNo:'Q1',resumeStage:'FORGEFLOW-N014',orderId:7,jobId:21,assignmentId:9,
      batchKey:'ASSIGN-9-14',quantity:6,passed:4,rejected:2,source:{reworkQty:1}}
    const {query} = resumeLocation(check)
    expect(coloringResume(query,check)).toBe(check)
    expect(coloringResume(query,{...check,source:{}}).source.reworkQty).toBeUndefined()
    for (const args of [{...query,job:'99'},{...query,serialNo:'Q2'},{...query,resumeCheck:'9'}]) {
      expect(() => coloringResume(args,check)).toThrow('不符')
    }
    for (const change of [{batchKey:'ASSIGN-1-14'},{resumeStage:'FORGEFLOW-N005'},{passed:7},{source:{reworkQty:3}}]) {
      expect(() => coloringResume(query,{...check,...change})).toThrow('不符')
    }
    const row = {assignment_id:9,inspected:3,remaining:10}
    const detail = {id:21,workorderId:7,canOperate:true,stepFlags:{canInspect:true},
      inspectionProgress:[{assignment_id:8,inspected:10,remaining:18},row]}
    expect(coloringResumeRow(detail,check)).toBe(row)
    expect(row.inspected).toBe(3)
    for (const change of [{id:20},{workorderId:8},{inspectionProgress:[]},{inspectionProgress:[row,row]},
      {inspectionProgress:[{...row,remaining:5}]},{inspectionReceiptQuantity:9,inspectionPendingQuantity:4},
      {canOperate:false},{stepFlags:{canInspect:false}}]) {
      expect(() => coloringResumeRow({...detail,...change},check)).toThrow()
    }
  })
  it('先展示本人可处理的记录，保留记录页顺序', () => {
    const rows = [ {...repair, canRepair:false}, decide, {...repair, id:3, status:'REPAIRED', canRecheck:true} ]
    const groups = taskGroups(rows,false)
    expect(groups.map(g => g.rows.map(r => r.id))).toEqual([[2,3],[1]])
    expect(groups[0].rows[1].task).toMatchObject({action:'RECHECK', hint:expect.stringContaining('4 件')})
    expect(taskGroups(rows,true)[0].rows.map(r => r.id)).toEqual([1,2,3])
  })
  it('已完结和未授权的任务不允许提交，不能用返工接口提交复检', () => {
    for (const row of [{...repair,status:'PASS'}, {...decide,status:'CLOSED'}, {...decide,canDecide:false},
      {...repair,status:'REPAIRED',canRecheck:true}, {...repair,canRepair:false}]) {
      expect(() => qualityAction(row,'已完成',3)).toThrow('不可用')
    }
  })
  it('待确认与报废申请转返工仅可指定已有的责任工序，不可直接扣减件数', () => {
    expect(taskFor(decide).hint).toContain('不会自动扣减')
    for (const disposition of ['HOLD','SCRAP']) {
      const row = {...decide,disposition}
      expect(() => qualityAction(row,'处理',9)).toThrow('责任工序')
      expect(qualityAction(row,' 核实并补色 ',3)).toEqual({action:'ASSIGN',remark:'核实并补色',targetStageId:3})
    }
  })
  it('旧轮次、已撤销和已暂停的任务不提供重复办理入口', () => {
    for (const row of [{...repair,archived:true,attemptNo:1,currentAttemptNo:2}, {...repair,origin:'CANCELED'}, {...repair,paused:true}]) {
      expect(taskGroups([row],true)[0].rows[0].choices).toEqual([])
      expect(() => qualityAction(row,'核实',3)).toThrow('不可用')
    }
    expect(taskFor({status:'CLOSED',lotStatus:'待送返镀 3 件'}).label).toBe('待送返镀 3 件')
    expect(taskFor({status:'CLOSED',lotStatus:'待送返镀 3 件',remaining:3}).hint).toContain('核对剩余 3 件')
    expect(taskFor({status:'PASS',lotStatus:'已复检'}).label).toBe('已复检')
    expect(taskFor({status:'CLOSED',disposition:'SCRAP'}).hint).toContain('未放行')
  })
  it('原表续交只返回原工作台，同岗授权和撤销携带原授权版本', () => {
    const row = {...repair,origin:'PENDING',status:'CLOSED',actor:'甲师傅',quantity:30,rejected:3,canHandoff:true,
      canCancel:true,canResume:true,assignee:'乙师傅',resumeStage:'FORGEFLOW-N009',serialNo:'Q1',handoffId:17}
    expect(taskFor(row).hint).toContain('乙师傅')
    expect(taskGroups([row],false)[0].rows[0].choices).toEqual(['RESUME','HANDOFF','CANCEL'])
    expect(resumeLocation(row)).toEqual({path:'/plating',query:{batch:'Q1',resumeCheck:'1'}})
    expect(resumeLocation({...row,resumeStage:'FORGEFLOW-N020'})).toEqual({path:'/packaging-qc',query:{search:'Q1',resumeCheck:'1'}})
    expect(() => qualityAction(row,'续交')).toThrow('不可用')
    const details = {action:'HANDOFF',assigneeId:8,quantity:'30'}
    expect(qualityAction(row,'已核对',null,details)).toEqual({...details,quantity:30,previousHandoffId:17,remark:'已核对'})
    expect(() => qualityAction(row,'已核对',null,{...details,quantity:3})).toThrow('核对本批件数')
    expect(qualityAction(row,'发现数量变化',null,{action:'CANCEL'})).toEqual({action:'CANCEL',remark:'发现数量变化',previousHandoffId:17})
    expect(() => qualityAction({...row,canCancel:false},'已核对',null,{action:'CANCEL'})).toThrow('不可用')
  })
  it('复检授权按上次不良件数核对，实际报废按批准单回填且数量须一致', () => {
    const row = {...repair,status:'REPAIRED',quantity:50,canHandoff:true}
    const details = {action:'HANDOFF',assigneeId:8,quantity:4}
    expect(qualityAction(row,'换班',null,details)).toEqual({...details,remark:'换班'})
    expect(() => qualityAction(row,'换班',null,{...details,quantity:50})).toThrow('核对本批件数')
    const scrap = {...decide,rejected:3,canScrap:true}
    const form = {action:'SCRAP',externalNo:'BF-009',approvedBy:'示例主管',quantity:3}
    expect(qualityAction(scrap,'已处理',null,form)).toEqual({...form,remark:'已处理'})
    expect(() => qualityAction(scrap,'已处理',null,{...form,quantity:4})).toThrow('报废数量')
    expect(() => qualityAction(scrap,'已处理',null,{...form,approvedBy:' '})).toThrow('批准人')
    expect(() => qualityAction({...scrap,disposition:'HOLD'},'已处理',null,form)).toThrow('不可用')
  })
  it('处理说明必填，返工完成不传多余参数', () => {
    expect(() => qualityAction(decide,'  ',3)).toThrow('处理说明')
    expect(() => qualityAction(repair,'件'.repeat(301))).toThrow('300')
    expect(qualityAction(repair,'已返工',9)).toEqual({action:'REPAIR',remark:'已返工'})
  })
  it('设置只上送必要字段并固定关键工序为专检', () => {
    const policies = [{code:'a',mandatory:true,mode:'SELF'}, {code:'b',mode:'PEER',name:'工序'}]
    expect(qualitySettings({enabled:true,strict:false,manager:true,policies})).toEqual({
      enabled:true, strict:false, policies:[{code:'a',mode:'SPECIAL'}, {code:'b',mode:'PEER'}]
    })
  })
})
