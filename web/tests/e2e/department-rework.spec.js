import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

for (const path of ['/coordination','/coloring','/']) {
  test('部门主管从工作台入口处理并跟踪整单返工 '+path, async({page})=>{
    await page.clock.install()
    await page.setViewportSize({width:375,height:812})
    await backend(page)
    const color=path==='/coloring'
    await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:22},
      roles:[color?'coloring_operator':'coordination_member','route_department_review'],
      permissions:color?['mes:coloring:work']:[]}}))
    await page.route('**/prod-api/api/coloring/task-board*',r=>r.fulfill({json:{code:200,data:{rows:[],total:0,pageNum:1,pageSize:12}}}))
    await page.route('**/prod-api/mes/coordination/**',r=>r.fulfill({json:{code:200,data:{supervisor:true,rows:[],total:0}}}))
    let status='PENDING', receiverId=42, version=4
    const receiverChanges=[]
    const decisions=[]
    const listQueries=[]
    await page.route('**/prod-api/mes/routes/rework-workbench/counts',r=>r.fulfill({json:{code:200,data:{pending:status==='PENDING'?1:0}}}))
    await page.route(/\/prod-api\/mes\/routes\/rework-workbench(?:\?.*)?$/,r=>{
      const rows=[
      {workorderId:21,requestId:7,serialNo:'430001',stageId:20,currentStageId:status==='WAIT_RECEIVE'?17:20,expectedVersion:version,sourceName:'上色样品品检',targetName:'上色过程',
        status,quantity:60,canReview:status==='PENDING',reason:'颜色不符',receiverRequired:true,
        canReassign:['WAIT_RETURN','WAIT_RECEIVE'].includes(status), receiverChanges,receiverId:status==='PENDING'?null:receiverId,
        candidates:[{userId:42,nickName:'上色作业员'},{userId:43,nickName:'上色管理员'}],receiverName:status==='PENDING'?null:receiverId===42?'上色作业员':'上色管理员',workInstruction:status==='PENDING'?'':'校对颜色后重做',
        affectedStages:[{stageId:17,name:'上色过程',status:'DONE'},{stageId:18,name:'上色打样过程',status:'DONE'},{stageId:19,name:'上色打样样品',status:'DONE'},{stageId:20,name:'上色样品品检',status:'ROUTE_HOLD'}]},
      {workorderId:22,requestId:8,serialNo:'430002',sourceName:'上色过程',targetName:'电镀前',status:'PENDING',canReview:false}
      ]
      const counts=Object.fromEntries([...new Set(rows.map(row=>row.status))].map(s=>[s,rows.filter(row=>row.status===s).length]))
      const query=new URL(r.request().url()).searchParams
      const filter=query.get('status')||'ALL'
      listQueries.push(filter)
      const states={TRANSFER:['WAIT_RETURN','WAIT_RECEIVE'],WORK:['IN_PROGRESS','WAIT_REINSPECT'],HISTORY:['DONE','REJECTED','CANCELED']}
      const filtered=rows.filter(row=>(filter==='ALL'||(states[filter]||[filter]).includes(row.status)) && (query.get('mine')!=='true'||row.canReview))
      return r.fulfill({json:{code:200,data:{canManage:false,counts,pending:status==='PENDING'?1:0,total:filtered.length,rows:filtered}}})
    })
    await page.route('**/prod-api/mes/routes/rework-workbench/21',r=>{
      const body=r.request().postDataJSON()
      decisions.push(body)
      if(body.action==='REASSIGN_RECEIVER'){
        receiverChanges.push({beforeName:'上色作业员',afterName:'上色管理员',reason:body.reason,operatorName:'主管',changedAt:'2026-12-22 13:00:00'})
        receiverId=body.receiverId
      }else status='WAIT_RETURN'
      version++
      return r.fulfill({json:{code:200,data:{ok:true}}})
    })
    await login(page,path)
    const panel=page.locator('.dept-rework')
    await expect(panel).toContainText('1 项待处理')
    await panel.getByRole('link',{name:'查看异常任务 ›'}).click()
    await expect(page).toHaveURL(/\/rework$/)
    const card=page.locator('.rw-card').filter({hasText:'430001'})
    await expect(card).toContainText('待审批')
    await expect(card.locator('.rw-scope')).toContainText('本次返工涉及工序（4）')
    await expect(card.locator('.rw-scope li')).toHaveCount(4)
    await expect(card.locator('.rw-scope li').first()).toContainText('待重新作业')
    await expect(page.locator('.rw-card').filter({hasText:'430002'}).getByRole('button',{name:'处理申请'})).toHaveCount(0)
    await card.getByRole('button',{name:'处理申请'}).click()
    const approve=card.getByRole('button',{name:'批准并安排返工'})
    await expect(approve).toBeDisabled()
    await card.getByLabel('审批意见').fill('核实同意')
    await expect(approve).toBeDisabled()
    await card.getByLabel('返工接收人员').selectOption({label:'上色作业员'})
    await card.getByLabel('返工要求').fill('')
    await expect(approve).toBeDisabled()
    await card.getByLabel('返工要求').fill('校对颜色后重做')
    await approve.click()
    await expect(card).toContainText('请上色样品品检核对实物并确认退回')
    await expect(card).toContainText('上色作业员')
    expect(decisions).toMatchObject([{requestId:7,stageId:20,expectedVersion:4,action:'APPROVE',reason:'核实同意',receiverId:42,workInstruction:'校对颜色后重做'}])
    await expect(card.locator('.rw-progress [aria-current=step]')).toContainText('实物退回')
    // A second delayed query after approval can disable the receiver button mid-click.
    await page.clock.fastForward(300)
    status='WAIT_RECEIVE'
    await page.getByRole('button',{name:'刷新',exact:true}).click()
    await expect(card.locator('.rw-progress [aria-current=step]')).toContainText('返工签收')
    expect(listQueries).toEqual(['PENDING','TRANSFER','TRANSFER'])
    await card.getByRole('button',{name:'重新指定接收人'}).click()
    const reassign=card.getByRole('button',{name:'确认更换接收人'})
    await expect(reassign).toBeDisabled()
    await card.getByLabel('新的接收人员').selectOption({label:'上色作业员'})
    await card.getByLabel('调整原因').fill('原接收人员调岗')
    await expect(reassign).toBeDisabled()
    await card.getByLabel('新的接收人员').selectOption({label:'上色管理员'})
    await reassign.click()
    await expect(card).toContainText('上色管理员')
    expect(decisions[1]).toMatchObject({requestId:7,stageId:17,expectedVersion:5,action:'REASSIGN_RECEIVER',reason:'原接收人员调岗',receiverId:43})
    await card.getByText('申请、审批与交接记录',{exact:true}).click()
    await expect(card.locator('.rw-changes')).toContainText('上色作业员 → 上色管理员')
    status='IN_PROGRESS'
    await page.getByRole('button',{name:'刷新',exact:true}).click()
    await page.getByRole('button',{name:/返工处理中/}).click()
    await expect(card).toContainText('返工中')
    status='DONE'
    await page.getByRole('button',{name:'刷新',exact:true}).click()
    await page.getByRole('button',{name:/历史记录/}).click()
    await page.getByLabel('具体状态').selectOption('DONE')
    await expect(card).toContainText('本轮返工已完成')
    status='CANCELED'
    await page.getByRole('button',{name:'刷新',exact:true}).click()
    await page.getByLabel('具体状态').selectOption('CANCELED')
    await expect(card).toContainText('本轮返工已终止')
    await expect(card.getByRole('button',{name:'处理申请'})).toHaveCount(0)
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  })
}
