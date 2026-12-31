import { describe, expect, it } from 'vitest'
import { artBody, artDraft, artIssue, artPoint, ruleProblem } from '../../src/quality-artwork.js'
import { actionBody, actionProblem, initialLotForm, needsInspectionPhoto } from '../../src/lot-actions'
import { qualityBody, qualityIssue, needsPhoto } from '../../src/quality-check'

const items=[{name:'颜色',standard:'色卡 1 号'},{name:'位置',standard:'左侧 5 mm'}]
const rule={scope:'r2-lot21',items}
const lot={lotId:21,stageId:5,attemptNo:2,code:'FORGEFLOW-N020',actions:['CHECK'],quantity:10,artCheck:rule}
const order={workorderId:4,version:9,revision:2,phase:'BULK',lots:[lot]}
function ready() {
  const draft=artDraft(rule)
  draft.ready=true
  draft.verdicts[0].pass=true
  draft.verdicts[1].pass=true
  return draft
}
describe('按本批当前图稿逐项检查',()=>{
  it('标记按实际原图边界归一，屏幕尺寸变化不影响位置，拒绝图片外和未加载位置',()=>{
    expect(artPoint({left:25,top:20,width:200,height:100},75,95)).toEqual({x:2500,y:7500})
    expect(artPoint({left:0,top:0,width:400,height:400},100,300)).toEqual({x:2500,y:7500})
    expect(artPoint({left:0,top:0,width:300,height:150},0,150)).toEqual({x:0,y:10000})
    expect(artPoint({left:0,top:0,width:300,height:150},301,150)).toBeNull()
    expect(artPoint({left:0,top:0,width:0,height:150},0,0)).toBeNull()
  })
  it('主管必须填写有效标准，重复项或过量均拒绝',()=>{
    expect(ruleProblem(items)).toBe('')
    expect(ruleProblem([items[0],{name:' 颜色 ',standard:'色号'}])).toMatch(/重复/)
    expect(ruleProblem([{name:'位置',standard:' '}])).toMatch(/补齐/)
    expect(ruleProblem(new Array(21))).toMatch(/20/)
  })
  it('换版和跨批不可套用，旧的全合格快捷操作仍需逐一确认',()=>{
    const form={...initialLotForm(order,lot,'CHECK'),passed:10,rejected:0}
    expect(actionProblem(order,lot,'CHECK',form)).toContain('加载')
    form.artCheck.ready=true
    expect(actionProblem(order,lot,'CHECK',form)).toContain('颜色')
    form.artCheck=ready()
    expect(actionBody(order,lot,'CHECK',form).artCheck).toEqual({scope:rule.scope,verdicts:[{item:0,pass:true},{item:1,pass:true}]})
    expect(artIssue({...rule,scope:'other'},form.artCheck,0)).toContain('刷新')
    expect(artIssue({issue:'主管核对'},form.artCheck,0)).toBe('主管核对')
    expect(artIssue(undefined,form.artCheck,0)).toContain('变化')
  })
  it('包装不良也须有本批照片、标记及实际不良数，调整为合格不会保留旧标记',()=>{
    const form={quantity:10,passed:9,rejected:1,reason:'偏移',artCheck:ready()}
    expect(needsInspectionPhoto(order,lot,form)).toBe(true)
    expect(actionProblem(order,lot,'CHECK',form)).toMatch(/标记/)
    const answer=form.artCheck.verdicts[1]
    answer.pass=false
    expect(actionProblem(order,lot,'CHECK',form)).toMatch(/位置/)
    Object.assign(answer,{x:0,y:10000,note:' 右下角 '})
    expect(actionProblem(order,lot,'CHECK',form)).toContain('照片')
    expect(artIssue(rule,form.artCheck,0)).toContain('不良件数')
    form.photoId=12
    expect(actionBody(order,lot,'CHECK',form).artCheck.verdicts[1]).toEqual({item:1,pass:false,x:0,y:10000,note:'右下角'})
    answer.pass=true
    expect(artBody(form.artCheck).verdicts[1]).toEqual({item:1,pass:true})
  })
  it('原表、复检和样品退回沿用票据提交，不增加第二个检查动作',()=>{
    const data={mode:'SELF',ticket:'test',quantity:10,artCheck:rule,targets:[{stageId:5}],sourcePhoto:true,existingRejected:1}
    const form={abnormal:true,rejected:1,reason:'色差',disposition:'REWORK',remark:'',targetStageId:5,artCheck:ready()}
    Object.assign(form.artCheck.verdicts[0],{pass:false,x:500,y:8000})
    expect(qualityIssue(data,form)).toContain('照片')
    expect(needsPhoto({...data,recheck:true},true)).toBe(true)
    const body=qualityBody({...data,samplePhotoId:4},form)
    expect(body.get('ticket')).toBe('test')
    expect(body.get('file')).toBeNull()
    expect(JSON.parse(body.get('artCheck'))).toEqual(artBody(form.artCheck))
  })
})
