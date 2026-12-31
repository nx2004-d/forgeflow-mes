import { describe, expect, it } from 'vitest'
import { caseStatus, compareTasks, countValid, ownTask, permitted, positiveId, submissionError } from '../../src/coordination'

describe('督办与收发核对', () => {
  const pair = (send,receive) => ({
    role:'SUPERVISOR',type:'CHECK',tasks:[
      { side:'RECEIVE',status:'SUBMITTED',qty:receive },
      { side:'SEND',status:'SUBMITTED',qty:send }
    ]
  })
  it('收发数量均有有效回执才能反馈结果，明确标出差额', () => {
    const sendOnly=pair(800,null)
    sendOnly.tasks[0].status='ACCEPTED'
    expect(compareTasks(sendOnly).message).toContain('等待收货方')
    expect(compareTasks(pair(800,790)).message).toContain('相差 10 件')
    expect(compareTasks(pair(0,0)).matched).toBe(true)
    for(const data of [sendOnly,pair(null,null),pair(800,790),pair(undefined,0)]) {
      expect(submissionError('done',{note:'复点完成'},compareTasks(data))).not.toBe('')
    }
    expect(submissionError('done',{note:'复点完成'},compareTasks(pair(800,800)))).toBe('')
    expect(submissionError('progress',{note:'已通知双方'},compareTasks(sendOnly))).toBe('')
    expect(compareTasks({type:'FOLLOW'})).toBeNull()
  })
  it('仅对本人任务开放接收和实点，不提供其他员工回执比较', () => {
    const task={...pair(800,790),role:'SEND',actions:['count','assign','done']}
    expect(compareTasks(task)).toBeNull()
    expect(ownTask(task).qty).toBe(800)
    expect(caseStatus(task)).toBe('已提交')
    expect(permitted(task,'count')).toBe(true)
    expect(permitted(task,'assign')).toBeFalsy()
    expect(permitted(task,'done')).toBeFalsy()
    expect(permitted({...task,role:'ADMIN'},'assign')).toBeFalsy()
    expect(permitted({...task,role:'SUPERVISOR'},'count')).toBeFalsy()
    expect(permitted({...task,role:'SUPERVISOR'},'take')).toBeFalsy()
  })
  it('数量只允许非负整数，工单标识只允许正数', () => {
    for(const bad of [null,undefined,'','  ','1.5','-1','2e3','2147483648']) expect(countValid(bad)).toBe(false)
    for(const good of [0,1,'007','2147483647']) expect(countValid(good)).toBe(true)
    for(const bad of [['1'],'','0','001','-1','1/2','1?']) expect(positiveId(bad)).toBe(false)
    expect(positiveId('123')).toBe(true)
  })
  it('派发需双方不同，所有说明不能为空，接手和接收除外', () => {
    expect(submissionError('assign',{senderId:5,receiverId:'5',note:'核对'})).toContain('不同')
    expect(submissionError('create',{stageId:2,note:'核对'})).toContain('主管')
    for(const key of ['progress','done','intervene','escalate'])expect(submissionError(key,{note:'  '})).not.toBe('')
    expect(submissionError('accept',{})).toBe('')
    expect(submissionError('take',{})).toBe('')
  })
  it('只有获准的本单主管能改派，须指定一方、新人和原因', () => {
    const item={...pair(0,null),actions:['reassign']}
    expect(permitted(item,'reassign')).toBe(true)
    for (const role of ['SEND','RECEIVE','ADMIN']) expect(permitted({...item,role},'reassign')).toBeFalsy()
    expect(permitted({...item,actions:['assign']},'reassign')).toBeFalsy()
    const fields={side:'RECEIVE',userId:19,note:'原人员无法到岗'}
    expect(submissionError('reassign',fields)).toBe('')
    expect(submissionError('reassign',{...fields,side:'BOTH'})).toContain('一方')
    expect(submissionError('reassign',{...fields,userId:''})).toContain('新的核对人员')
    expect(submissionError('reassign',{...fields,note:'  '})).toContain('改派原因')
  })
})
