import { expect, it } from 'vitest'
import { actionBody, actionChoices, actionProblem, correctionReviewText, correctionReceiptText, initialLotForm, locateLot, needsInspectionPhoto, mergeCandidates, dispositionModes, receiptMatches, lotStates, targetStages, restartSummary } from '../../src/lot-actions'

it('T09 数字工单号保留前导零，无类型的纯数字仍按流水号定位',async()=>{
  const calls=[]
  const get=async(path,query)=>{
    calls.push(query)
    return {data:[query.orderNo ? {workorderId:1,orderNo:'000123'} : {workorderId:2,serialNo:123}]}
  }
  expect(await locateLot(get,'000123','orderNo')).toBe(1)
  expect(await locateLot(get,'000123','serialNo')).toBe(2)
  expect(await locateLot(get,'000123')).toBe(2)
  expect(await locateLot(get,'WO-123','serialNo')).toBeNull()
  expect(calls).toEqual([{orderNo:'000123'},{search:'000123'},{search:'000123'}])
})

it('T09 相邻的 18 位流水号按原文定位，拒绝串单和已丢精度的响应',async()=>{
  const rows=[{workorderId:101,serialNo:'900719925474099300'},{workorderId:102,serialNo:'900719925474099301'}]
  const get=async(path,{search})=>({data:rows.filter(row=>row.serialNo===search)})
  for(const row of rows) expect(await locateLot(get,row.serialNo,'serialNo')).toBe(row.workorderId)
  expect(await locateLot(async()=>({data:[rows[1]]}),rows[0].serialNo,'serialNo')).toBeNull()
  const rounded={...rows[1],serialNo:Number(rows[1].serialNo)}
  expect(await locateLot(async()=>({data:[rounded]}),rows[0].serialNo,'serialNo')).toBeNull()
})

it('T28 含留厂备用的包装放行数量不能当作已装箱量',()=>{
  expect(lotStates.PACKED).toBe('包装终检已放行')
})

const group = {lotId:20,batchNo:'A-1',stageId:305,attemptNo:2,code:'FORGEFLOW-N005',state:'WAIT_CHECK',quantity:1000,actions:['CHECK']}
const ticket = {issueId:88,lotId:20,kind:'PARTIAL',stageId:305,attemptNo:2,actions:['APPROVE','REJECT']}
const order = {workorderId:100,version:4,revision:3,stageId:301,attemptNo:1,phase:'BULK',required:1000,
  actions:['CLAIM'],lots:[group],issues:[ticket],steps:[{stageId:305,code:'FORGEFLOW-N005'},{stageId:309,code:'FORGEFLOW-N009'}]}
const scoped = (action,extra={}) => ({...group,actions:[action],...extra})
const submit = (lot,form={},extra={}) => actionBody({...order,lots:[lot]},lot,lot.actions[0],form,extra)

it('整退按所有来源核数，只可选共同允许的目标，缺失或过期数量阻止提交',()=>{
  const pack=scoped('RESTART',{stageId:320,quantity:600})
  const steps=[{stageId:305,name:'冲压'},{stageId:309,name:'电镀'},{stageId:320,name:'包装'}]
  const scope={...order,lots:[pack],steps,restartQuantity:1000,restartTargetStageIds:[305],
    restartSources:[{stageId:305,quantity:400},{stageId:320,quantity:600}]}
  expect(restartSummary(scope)).toBe('整单退回共 1000 件，涉及冲压 400 件、包装 600 件。')
  expect(targetStages(scope,'RESTART')).toEqual([steps[0]])
  const form={targetStageId:305,reason:'核对尺寸'}
  expect(actionBody(scope,pack,'RESTART',form)).toMatchObject({stageId:320,targetStageId:305,lotId:20})
  expect(actionProblem(scope,pack,'RESTART',{...form,targetStageId:320})).toContain('目标工序')
  for (const fields of [{restartSources:[]},{restartQuantity:600},{restartTargetStageIds:undefined}]){
    expect(actionProblem({...scope,...fields},pack,'RESTART',form)).toBeTruthy()
  }
})

it('主管可从原路线的有效起点补件，不能跳到任意后段',()=>{
  const lot=scoped('MAKEUP')
  const steps=[{stageId:317,name:'印刷'},{stageId:320,name:'包装'}]
  const scope={...order,lots:[lot],steps,makeupTargetStageIds:[317]}
  const form={targetStageId:317,quantity:2,reason:'补齐包装损耗'}
  expect(targetStages(scope,'MAKEUP')).toEqual([steps[0]])
  expect(actionBody(scope,lot,'MAKEUP',form)).toMatchObject({targetStageId:317,quantity:2})
  expect(actionProblem(scope,lot,'MAKEUP',{...form,targetStageId:320})).toContain('目标工序')
  expect(actionProblem({...scope,makeupTargetStageIds:[],makeupReason:'待核实'},lot,'MAKEUP',form)).toBe('待核实')
})

it('首站实收误录按原合计更正，数量需在已处理和原计划之间',()=>{
  const lot=scoped('CORRECT',{state:'WORKING',firstReceipt:true,receivedQuantity:90,correctionMin:75,correctionMax:100})
  expect(initialLotForm(order,lot,'CORRECT').quantity).toBe(90)
  for (const quantity of [74,90,101]) expect(()=>submit(lot,{quantity,reason:'实物重数'})).toThrow()
  for (const quantity of [75,95,100]) expect(submit(lot,{quantity,reason:'实物重数'})).toMatchObject({quantity})
  expect(actionChoices({...lot,firstReceipt:false})).toEqual([])
})

it('首站更正按原申请总数复核，拒绝批准数据不全或内容已变的申请',()=>{
  const request={...ticket,kind:'CORRECT',firstReceipt:true,receivedQuantity:90,quantity:95,correctionMax:100,reason:'实物复点'}
  const current={...order,issues:[request]}
  expect(correctionReviewText(request,'APPROVE')).toBe('原计划 100 件，原实收 90 件。申请更正为 95 件，批准后还需补收 5 件。')
  expect(correctionReviewText({...request,quantity:100},'REJECT')).toContain('无需补收')
  expect(correctionReviewText({...request,quantity:80},'APPROVE')).toContain('还需补收 20 件')
  expect(correctionReviewText({...request,firstReceipt:false},'APPROVE')).toBe('申请更正实收总数为 95 件。')
  expect(correctionReviewText(ticket,'APPROVE')).toBe('')
  for(const changes of [{quantity:96},{receivedQuantity:91},{reason:'另一份记录'},{kind:'PARTIAL'}]) {
    expect(actionProblem(current,{...request,...changes},'APPROVE',{reason:'确认'})).toContain('已变化')
  }
  for(const changes of [{quantity:101},{correctionMax:null},{receivedQuantity:undefined}]) {
    const bad={...request,...changes}
    expect(actionProblem({...current,issues:[bad]},bad,'APPROVE',{reason:'确认'})).toContain('待核实')
    expect(correctionReviewText(bad,'APPROVE')).not.toMatch(/NaN|undefined/)
  }
})

it('更正回执用审批后的实收和待补数，不用差异批余量替代',()=>{
  expect(correctionReceiptText({action:'APPROVE',quantity:5,receivedQuantity:95,differenceQuantity:5})).toBe('已批准更正，实收 95 件，待补 5 件。')
  expect(correctionReceiptText({action:'REJECT',quantity:10,receivedQuantity:90,differenceQuantity:10})).toBe('已驳回更正，实收 90 件，待补 10 件。')
  expect(correctionReceiptText({action:'APPROVE',receivedQuantity:100,differenceQuantity:0})).toContain('待补 0 件')
  expect(correctionReceiptText({action:'REJECT',quantity:10})).not.toContain('10 件')
  expect(correctionReceiptText({action:'APPROVE',quantity:10})).toBe('')
  expect(correctionReceiptText({action:'RECEIVE',quantity:5})).toBe('')
})

it('已关单时即使返回旧动作也不能领取、专检或审批',()=>{
  const closed={...order,flowStatus:'CLOSED'}
  for (const [row,action] of [[closed,'CLAIM'],[group,'CHECK'],[ticket,'APPROVE']]) {
    expect(actionChoices(row,closed)).toEqual([])
    expect(()=>actionBody(closed,row,action)).toThrow('已关单')
  }
})

it('T07 T09 新单领料没有实物批号，计划制件与订购量独立，未授权动作不能提交',()=>{
  expect(actionBody(order,order,'CLAIM',{quantity:'1100',ownerId:1,expectedVersion:8})).toEqual({
    action:'CLAIM',expectedVersion:4,revision:3,stageId:301,attemptNo:1,quantity:1100})
  expect(actionChoices({actions:['CLAIM','UNKNOWN','CLAIM']})).toEqual(['CLAIM'])
  expect(actionChoices({actions:['RECEIVE'],canRead:false})).toEqual([])
  for(const quantity of [0,'','2.5','-7','1e3',Number.MAX_SAFE_INTEGER+1])expect(actionProblem(order,order,'CLAIM',{quantity})).toBeTruthy()
  expect(()=>actionBody(order,group,'CLAIM',{quantity:1100})).toThrow()
  expect(()=>actionBody(order,{...group,lotId:97},'CHECK',{quantity:1,passed:1,rejected:0,photoId:7})).toThrow()
})

it('T07 T10 T24 计划由人决定，样品按核定数领取，实收和报工预填允许按实物调整',()=>{
  expect(initialLotForm(order,order,'CLAIM').quantity).toBe('')
  const sample={...order,phase:'SAMPLE',required:5}
  expect(initialLotForm(sample,sample,'CLAIM')).toMatchObject({quantity:5,lockedQuantity:true})
  expect(actionProblem(sample,sample,'CLAIM',{quantity:6})).toBeTruthy()
  for(const action of ['RECEIVE','REPORT']){
    const row=scoped(action,{quantity:600})
    expect(initialLotForm(order,row,action)).toMatchObject({quantity:600,lockedQuantity:false})
    expect(submit(row,{quantity:580})).toMatchObject({quantity:580})
  }
})

it('T11 T13 T14 按真实批次取工序与轮次，实检平衡，保留未检数量，错误资料不进入待办请求',()=>{
  const form={quantity:600,passed:'580',rejected:'20',reason:'  有划痕 ',photoId:17,supplier:'错误厂家',mode:'LOSS'}
  expect(actionBody(order,group,'CHECK',form)).toEqual({action:'CHECK',expectedVersion:4,revision:3,stageId:305,
    attemptNo:2,lotId:20,quantity:600,passed:580,rejected:20,reason:'有划痕',photoId:17})
  for(const patch of [{quantity:601},{passed:-1},{rejected:''},{reason:' '},{photoId:0},{quantity:1100,passed:1080}])
    expect(actionProblem(order,group,'CHECK',{...form,...patch})).toBeTruthy()
  expect(actionBody(order,ticket,'APPROVE',{reason:'仅批准已合格件',quantity:20})).toEqual({
    action:'APPROVE',expectedVersion:4,revision:3,stageId:305,attemptNo:2,lotId:20,issueId:88,reason:'仅批准已合格件'})
  expect(()=>actionBody(order,ticket,'APPROVE',{})).toThrow()
  expect(()=>actionBody(order,{...ticket,issueId:999},'APPROVE',{reason:'申请号已变'})).toThrow()
})

it('T14 T24 T26 T28 专检照片按当前工序和阶段要求，包装保持独立终照',()=>{
  for(const code of ['FORGEFLOW-N005','FORGEFLOW-N025','FORGEFLOW-N017'])expect(needsInspectionPhoto(order,{code},{})).toBe(true)
  for(const code of ['FORGEFLOW-N009','FORGEFLOW-N026']){
    expect(needsInspectionPhoto(order,{code},{rejected:0})).toBe(false)
    expect(needsInspectionPhoto(order,{code},{rejected:1})).toBe(true)
    expect(needsInspectionPhoto({...order,phase:'SAMPLE'},{code},{rejected:0})).toBe(true)
  }
  expect(needsInspectionPhoto(order,{code:'FORGEFLOW-N020'},{rejected:1})).toBe(false)
})

it('T08 T10 T16 T17 实收、事后补报和更正分别取数，不自动认定全收',()=>{
  const receive=scoped('RECEIVE',{quantity:600})
  expect(submit(receive,{quantity:'580',supplier:'不能改厂'})).toMatchObject({quantity:580,action:'RECEIVE'})
  expect(submit(receive,{quantity:580,supplier:'乙'})).not.toHaveProperty('supplier')
  expect(()=>submit(receive,{})).toThrow()
  expect(()=>submit(receive,{quantity:601})).toThrow()
  for(const action of ['BACKFILL','PROVISIONAL','PARTIAL','REPAIR','WITHDRAW','PAUSE','RESUME']){
    const lot=scoped(action)
    expect(()=>submit(lot,{quantity:1})).toThrow()
    expect(submit(lot,{quantity:1,reason:'核对完成'})).toMatchObject({reason:'核对完成',action})
  }
  for(const action of ['SUPPLY','CORRECT']){
    const issue={...ticket,actions:[action],kind:'DIFFERENCE',quantity:20}
    const target={...order,issues:[issue]}
    const quantity=action==='SUPPLY'?20:580
    expect(actionBody(target,issue,action,{quantity,reason:'查验原记录'})).toMatchObject({quantity,issueId:88,lotId:20})
  }
})

it('T12 T15 T22 批次合并只选同工序本轮合格批，返镀保留原外厂',()=>{
  const lot=scoped('MERGE',{state:'PASS'})
  const sibling={...lot,lotId:21}
  const target={...order,lots:[lot,sibling,{...sibling,lotId:22,attemptNo:1},{...sibling,lotId:23,state:'WAIT_CHECK'},
    {...sibling,lotId:24,stageId:309},{...sibling,lotId:25,canRead:false}]}
  expect(mergeCandidates(target,lot).map(item=>item.lotId)).toEqual([21])
  expect(actionBody(target,lot,'MERGE',{lotIds:[21]}).lotIds).toEqual([20,21])
  for(const lotIds of [[],[22],[21,21],[20]])expect(()=>actionBody(target,lot,'MERGE',{lotIds})).toThrow()
  const defect=scoped('DISPOSE',{state:'DEFECT',code:'FORGEFLOW-N009'})
  expect(dispositionModes(defect,'DISPOSE')).toEqual(['RETURN','DISPUTE'])
  const form={responsibleStageId:305,handlingStageId:309,reason:'返原厂',mode:'RETURN'}
  expect(submit(defect,form)).toMatchObject(form)
  expect(()=>submit(defect,{...form,mode:'LOSS'})).toThrow()
  expect(()=>submit(defect,{...form,responsibleStageId:77})).toThrow()
})

it('T08 T10 T21 T26 指定加工方不会被输入替换，差异只能从对应问题单办理',()=>{
  const stamped={...scoped('SEND'),code:'FORGEFLOW-N025'}
  expect(submit(stamped,{quantity:600,supplier:'合金厂'})).toMatchObject({supplier:'合金厂'})
  for(const code of ['FORGEFLOW-N008','FORGEFLOW-N016']){
    const external={...order,code,actions:['SEND']}
    expect(actionBody(external,external,'SEND',{quantity:1000,supplier:'其他厂'})).not.toHaveProperty('supplier')
  }
  expect(dispositionModes({code:'FORGEFLOW-N025'},'DISPOSE')).toEqual(['REPAIR','RETURN','DISPUTE'])
  expect(dispositionModes({code:'FORGEFLOW-N005'},'DISPOSE')).toEqual(['LOSS','REPAIR','DISPUTE'])
  expect(dispositionModes({code:'FORGEFLOW-N017'},'JUDGE')).toEqual(['LOSS','RETURN'])
  expect(actionChoices({...group,actions:['SUPPLY','CORRECT','PAUSE']})).toEqual(['PAUSE'])
  expect(actionChoices({...ticket,actions:['SUPPLY','CORRECT']})).toEqual(['SUPPLY','CORRECT'])
})

it('T13 只预填本批剩余批准交出数，其他批次不串量',()=>{
  const row=scoped('RELEASE',{state:'PASS',quantity:580})
  const target={...order,lots:[row],issues:[{...ticket,kind:'APPROVED',quantity:200},{...ticket,lotId:30,kind:'APPROVED',quantity:100}]}
  expect(initialLotForm(target,row,'RELEASE').quantity).toBe(200)
  expect(actionProblem(target,row,'RELEASE',{quantity:201})).toContain('批准')
  expect(actionBody(target,row,'RELEASE',{quantity:150}).quantity).toBe(150)
})

it('T15 T22 T27 T28 包装发现上游缺陷，以责任工序决定处置方式，保留处理工序',()=>{
  const row=scoped('DISPOSE',{state:'DEFECT',code:'FORGEFLOW-N020'})
  for(const [code,permitted] of [['FORGEFLOW-N009',['RETURN']],['FORGEFLOW-N025',['REPAIR','RETURN']],
      ['FORGEFLOW-N017',['LOSS','RETURN']],['FORGEFLOW-N011',['LOSS','REPAIR']]]){
    const steps=[{stageId:7,code},{stageId:8,code:'FORGEFLOW-N026'}]
    expect(dispositionModes(row,'JUDGE',steps,7)).toEqual(permitted)
    for(const mode of ['REPAIR','LOSS','RETURN']){
      const draft={mode,responsibleStageId:7,handlingStageId:8,reason:'核对原批次'}
      expect(!actionProblem({...order,steps,lots:[row]},row,'DISPOSE',draft)).toBe(permitted.includes(mode))
    }
  }
})

it('T19 T21 T23 T34 保留点选的上色人和已确认批次号，拒绝串单回执',()=>{
  const lot=scoped('ASSIGN',{code:'FORGEFLOW-N011'})
  const target={...order,lots:[lot],colorUsers:[{userId:81,name:'甲'}]}
  expect(actionBody(target,lot,'ASSIGN',{ownerId:'81',reason:'换班',quantity:600})).toEqual({
    action:'ASSIGN',lotId:20,stageId:305,attemptNo:2,revision:3,expectedVersion:4,ownerId:81,reason:'换班'})
  expect(actionProblem(target,lot,'ASSIGN',{ownerId:82,reason:'换班'})).toBeTruthy()
  expect(submit(scoped('REPORT'),{quantity:600,final:false})).toMatchObject({quantity:600,final:false})
  const operation={operationId:'operation',action:'CHECK',stageId:305}
  const receipt={...operation,workorderId:100,lotId:230,version:5}
  expect(receiptMatches(order,operation,receipt)).toBe(true)
  for(const patch of [{operationId:'other'},{workorderId:101},{action:'RELEASE'},{stageId:301}])
    expect(receiptMatches(order,operation,{...receipt,...patch})).toBe(false)
})
