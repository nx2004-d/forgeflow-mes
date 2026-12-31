import { describe, it, expect } from 'vitest'
import { planningIssue, calendarIssue, factoryDay, batchDraft, batchIssue, onTimeLabel, reviewIssue } from '../../src/production-operations'
const order = { quantity:100, flowStatus:'ACTIVE', state:'ACTIVE' }
const device = { capacity:480, nominal:480, used:60, kind:'MACHINE' }
const person = { capacity:180, used:120, kind:'PERSON' }
const stage = { remaining:50, planned:20, scheduledFromToday:0, status:'IN_PROGRESS' }
const batch = { reviewBase:4, reviewBasis:'a7'.repeat(32) }

describe('生产统筹排产和外协复核',()=>{
  it('同一计划只核算一次件数，设备和人员都受实际余量约束',()=>{
    expect(planningIssue(order,stage,device,60,50,false,person)).toBe('')
    expect(planningIssue(order,stage,device,61,50,false,person)).toContain('人员产能不足')
    expect(planningIssue(order,stage,device,60,51,false,person)).toContain('待加工')
    expect(planningIssue(order,stage,{...device,capacity:0},60,1)).toContain('停工')
    expect(planningIssue({...order,state:'CHANGE_PENDING'},stage,device,10,1)).toContain('变更')
  })
  it('历史计划不挤占额度，今日起的预约和新增量合计同时受剩余量和订量限制',()=>{
    const booked={...stage,planned:100,scheduledFromToday:'20'}
    expect(planningIssue(order,{...booked,scheduledFromToday:0},device,60,50)).toBe('')
    expect(planningIssue(order,booked,device,60,30)).toBe('')
    expect(planningIssue(order,booked,device,60,31)).toContain('最多可再排 30 件')
    expect(planningIssue(order,{...booked,remaining:120},device,60,80)).toBe('')
    expect(planningIssue(order,{...booked,remaining:120},device,60,81)).toContain('最多可再排 80 件')
    expect(planningIssue(order,{...booked,remaining:10},device,60,1)).toContain('最多可再排 0 件')
  })
  it('旧接口缺少今日起的件数时按本轮累计校验，预约数据损坏时提示刷新',()=>{
    const legacy={remaining:50,planned:20,status:'IN_PROGRESS'}
    expect(planningIssue(order,legacy,device,60,30)).toBe('')
    expect(planningIssue(order,legacy,device,60,31)).toContain('超过')
    expect(planningIssue(order,{...legacy,planned:null},device,60,1)).toContain('刷新')
    expect(planningIssue(order,{...legacy,scheduledFromToday:-1},device,60,1)).toContain('刷新')
    expect(planningIssue(order,{...stage,remaining:null},device,60,1)).toContain('刷新')
    expect(planningIssue(order,{...stage,remaining:undefined},device,60,1)).toContain('刷新')
  })
  it('停工为零分钟，缺少确认与已有预约不能当作零',()=>{
    const day=factoryDay()
    expect(calendarIssue({...device,used:0},day,day,0)).toBe('')
    expect(calendarIssue(device,day,day,0)).toContain('已有排产')
    expect(calendarIssue(device,day,day,'')).toContain('实际班次')
    expect(calendarIssue(device,day,day,481)).toContain('实际班次')
    expect(calendarIssue(device,day,'2000-01-01',80)).toContain('先后')
  })
  it('未判责件次可部分核定，不得分摊超量',()=>{
    const form={...batchDraft(batch,'reviewBatch'),supplierQty:1,internalQty:2,transportQty:0,note:'已核对签收差异'}
    expect(batchIssue(batch,'reviewBatch',form)).toBe('')
    expect(batchIssue(batch,'reviewBatch',{...form,internalQty:4})).toContain('超过')
    expect(batchIssue(batch,'reviewBatch',{...form,internalQty:''})).toContain('核实')
    expect(batchIssue(batch,'reviewBatch',{...form,note:''})).toContain('依据')
  })
  it('原样提交责任依据，缺失、格式不对或来源变更必须刷新',()=>{
    const form={...batchDraft(batch,'reviewBatch'),supplierQty:0,internalQty:0,transportQty:0,note:'核对后仍待判'}
    expect(form.reviewBasis).toBe(batch.reviewBasis)
    for(const reviewBasis of [undefined,null,'',batch.reviewBasis.toUpperCase(),'g'.repeat(64),'a'.repeat(63),'a'.repeat(65),batch.reviewBasis+' ']){
      const invalid={...batch,reviewBasis}
      expect(reviewIssue(invalid)).toContain('刷新')
      expect(batchIssue(invalid,'reviewBatch',form)).toContain('刷新')
    }
    expect(batchIssue({...batch,reviewBasis:'0'.repeat(64)},'reviewBatch',form)).toContain('已变化')
    expect(batchIssue({...batch,reviewBase:5},'reviewBatch',form)).toContain('已变化')
  })
  it('同一依据保留明确的零件数，旧分配失效后一律重新填写',()=>{
    const reviewed={...batch,reviewedSupplier:3,reviewedTransport:0,reviewedInternal:1,reviewId:11}
    expect(batchDraft(reviewed,'reviewBatch')).toMatchObject({supplierQty:3,transportQty:0,internalQty:1})
    const stale={...reviewed,reviewStale:true,reviewBasis:'8'.repeat(64)}
    const form=batchDraft(stale,'reviewBatch')
    expect(form).toEqual({reviewBase:4,reviewBasis:stale.reviewBasis,supplierQty:'',transportQty:'',internalQty:'',note:''})
    expect(batchIssue(stale,'reviewBatch',form)).toContain('核实')
    expect(batchIssue(stale,'reviewBatch',{...form,supplierQty:0,transportQty:2,internalQty:0,note:'重新核对'})).toBe('')
  })
  it('尚未到期和资料待核分别显示，已计入准时率的零值仍显示',()=>{
    const future={notYetDue:true}
    expect(onTimeLabel({batches:1},[future])).toBe('尚未到期')
    expect(onTimeLabel({batches:2},[future,{}])).toBe('待核')
    expect(onTimeLabel({batches:2},[future])).toBe('待核')
    expect(onTimeLabel({batches:2,onTimeRate:0},[future,{onTime:false}])).toBe('0%')
  })
  it('只对仍在外的批次允许预计回厂，不回填过去日期',()=>{
    expect(batchDraft({...batch,expectedAt:'2099-01-01 10:00:00'},'returnPlan')).toEqual({expectedAt:'2099-01-01T10:00',note:''})
    const form={expectedAt:'2099-01-01T10:00',note:'供应商已确认'}
    expect(batchIssue({pending:1},'returnPlan',form)).toBe('')
    expect(batchIssue({pending:0},'returnPlan',form)).toContain('待回数量')
    expect(batchIssue({pending:1},'returnPlan',{...form,expectedAt:'2020-01-01T08:00'})).toContain('北京时间')
  })
})
