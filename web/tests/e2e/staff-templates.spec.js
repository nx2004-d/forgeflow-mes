import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

async function staffBackend(page) {
  await backend(page)
  await page.route('**/prod-api/getInfo', route=>route.fulfill({json:{
    code:200,user:{userId:1,userName:'fixture-admin',nickName:'模拟管理员'},roles:['admin'],permissions:['*:*:*']
  }}))
  const catalog={
    departments:[
      {code:'ORDER',name:'开单部',enabled:true,sort:10,workshopCodes:[],employeeCount:0,version:1},
      {code:'PLATING',name:'电镀部',enabled:true,sort:60,workshopCodes:['FORGEFLOW-N008','FORGEFLOW-N009'],employeeCount:1,version:1}
    ],
    templates:[
      {id:50,departmentCode:'PLATING',name:'电镀员',enabled:true,roleIds:[2,3],workshopIds:[8,9],employeeCount:1,version:4},
      {id:51,departmentCode:'PLATING',name:'电镀主管',enabled:true,roleIds:[2,4],workshopIds:[8,9],employeeCount:0,version:2}
    ],
    roles:[
      {id:2,key:'plating_operator',name:'电镀人员',permissions:['mes:plating:work'],enabled:true,selectable:true},
      {id:3,key:'receipt',name:'本人交接签收',permissions:['badge:flow:receive'],enabled:true,selectable:true},
      {id:4,key:'plating_manager',name:'电镀总管理员',permissions:['mes:plating:manage','mes:plating:work'],enabled:true,selectable:true},
      {id:99,key:'old',name:'历史角色',permissions:[],enabled:false,selectable:false}
    ],
    workshops:[
      {id:8,code:'FORGEFLOW-N008',name:'电镀前',enabled:true},
      {id:9,code:'FORGEFLOW-N009',name:'电镀后',enabled:true},
      {id:99,code:'OLD',name:'旧工序',enabled:false}
    ]
  }
  const list=[
    {userId:23,userName:'legacy_staff',nickName:'旧员工',status:'1',departmentCode:null,templateId:null,templateName:null,mode:'LEGACY',roleIds:[99],workshopIds:[99],version:'legacy-v1'},
    {userId:24,userName:'plate_staff',nickName:'电镀员工',status:'0',departmentCode:'PLATING',templateId:50,templateName:'电镀员',mode:'DEFAULT',roleIds:[2,3],workshopIds:[8,9],version:'default-v1'}
  ]
  const writes=[], previews=[], queries=[], accountWrites=[]
  let failNextSave=false
  let accountFailure=null,accountRevision=0
  await page.route('**/prod-api/mes/staff/**',async route=>{
    const req=route.request(),url=new URL(req.url()),part=url.pathname.replace('/prod-api/mes/staff',''),method=req.method()
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(part==='/catalog')return ok(catalog)
    if(part==='/employees'&&method==='GET'){
      queries.push(Object.fromEntries(url.searchParams))
      const dep=url.searchParams.get('departmentCode'),job=url.searchParams.get('templateId'),word=url.searchParams.get('keyword'),status=url.searchParams.get('status')
      const matches=list.filter(row=>(!dep||(dep==='UNCLASSIFIED'?!row.departmentCode:row.departmentCode===dep))
        && (!job||String(row.templateId)===job) && (!word||row.userName.includes(word)||row.nickName.includes(word))
        && (status==null||row.status===status))
      const size=Number(url.searchParams.get('pageSize')||10),start=(Number(url.searchParams.get('pageNum')||1)-1)*size
      return ok({rows:matches.slice(start,start+size),total:matches.length})
    }
    if(/^\/employees\/\d+$/.test(part)&&method==='GET')return ok(list.find(row=>row.userId===Number(part.split('/').at(-1))))
    if(/^\/employees\/\d+\/(rename|reset-password)$/.test(part)&&method==='POST'){
      const body=req.postDataJSON(),row=list.find(item=>item.userId===Number(part.split('/')[2]))
      accountWrites.push({part,body})
      if(accountFailure){const result=accountFailure;accountFailure=null;return route.fulfill({json:result})}
      if(body.version!==row.version)return route.fulfill({json:{code:409,msg:'员工资料已变化'}})
      if(part.endsWith('/rename'))row.userName=body.userName
      row.version='account-v'+(++accountRevision)
      return ok(row)
    }
    if(part==='/employees'&&method==='POST'||/^\/employees\/\d+$/.test(part)&&method==='PUT'){
      const body=req.postDataJSON()
      writes.push({part,method,body})
      if(failNextSave){failNextSave=false;return route.fulfill({json:{code:409,msg:'员工资料或授权已变化，请刷新后重试'}})}
      const old=method==='POST'?null:list.find(row=>row.userId===Number(part.split('/').at(-1)))
      const job=catalog.templates.find(item=>String(item.id)===String(body.templateId))
      const row={...old,userId:old?.userId??30,userName:body.userName,nickName:body.nickName,status:body.status,
        departmentCode:body.departmentCode,templateId:job?.id??null,templateName:job?.name??null,
        mode:body.mode==='KEEP'?old.mode:body.mode,
        roleIds:body.mode==='KEEP'?old.roleIds:body.mode==='DEFAULT'?job.roleIds:body.roleIds.map(Number),
        workshopIds:body.mode==='KEEP'?old.workshopIds:body.mode==='DEFAULT'?job.workshopIds:body.workshopIds.map(Number),version:'server-next'}
      if(old)Object.assign(old,row);else list.push(row)
      return ok(row)
    }
    if(/^\/templates\/\d+\/preview$/.test(part)){
      const body=req.postDataJSON()
      previews.push(body)
      return ok({rows:[{...list[1],changed:true}]})
    }
    if(/^\/templates\/\d+$/.test(part)&&method==='PUT'){
      const body=req.postDataJSON(),job=catalog.templates.find(item=>item.id===Number(part.split('/').at(-1)))
      writes.push({part,method,body})
      Object.assign(job,{...body,roleIds:body.roleIds.map(Number),workshopIds:body.workshopIds.map(Number),version:job.version+1})
      return ok(job)
    }
    if(part==='/departments'&&method==='POST'){
      const body=req.postDataJSON();writes.push({part,method,body});catalog.departments.push({...body,employeeCount:0,version:1});return ok(body)
    }
    return route.fulfill({json:{code:404,msg:'Unexpected staff endpoint '+part}})
  })
  return {writes,previews,queries,list,catalog,accountWrites,failNextSave:()=>{failNextSave=true},failAccount:response=>{accountFailure=response}}
}

test('department list and new employee apply exact default then explicit individual adjustments',async({page})=>{
  const state=await staffBackend(page)
  await login(page,'/users')
  await page.locator('.staff-dept-row').filter({hasText:'电镀部'}).click()
  await expect(page.locator('.staff-table tbody tr')).toHaveCount(1)
  await expect(page.locator('.staff-table')).toContainText('电镀员工')
  await page.getByRole('button',{name:'＋ 新增员工'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByLabel('所属部门')).toHaveValue('PLATING')
  await expect(dialog.getByLabel('工作岗位')).toHaveValue('50')
  await expect(dialog.getByRole('button',{name:'修改登录账号'})).toHaveCount(0)
  await expect(dialog.getByRole('button',{name:'重置密码'})).toHaveCount(0)
  await expect(dialog.locator('.staff-auth-preview')).toContainText('电镀人员')
  await expect(dialog.locator('.staff-auth-preview')).toContainText('电镀前')
  await dialog.getByLabel('姓名',{exact:true}).fill('新增测试员工')
  await dialog.getByLabel('登录账号').fill('new_staff')
  await dialog.getByLabel('初始密码').fill('fixture-test-pw')
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[0].body).toMatchObject({mode:'DEFAULT',departmentCode:'PLATING',templateId:'50',templateVersion:4})
  expect(state.writes[0].body.roleIds).toBeUndefined()
  await page.locator('.staff-table tbody tr').filter({hasText:'新增测试员工'}).getByRole('button',{name:'编辑 ›'}).click()
  await expect(dialog.getByRole('radio',{name:'保留当前授权'})).toBeChecked()
  await dialog.getByRole('radio',{name:'自定义权限'}).check()
  await dialog.locator('.staff-role-check').filter({hasText:'本人交接签收'}).getByRole('checkbox').uncheck()
  await dialog.locator('.staff-role-check').filter({hasText:'电镀总管理员'}).getByRole('checkbox').check()
  await expect(dialog.getByText('取消角色：本人交接签收')).toBeVisible()
  await expect(dialog.getByText('新增角色：电镀总管理员')).toBeVisible()
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[1].body).toMatchObject({mode:'CUSTOM',roleIds:['2','4'],workshopIds:['8','9'],version:'server-next',templateVersion:4})
  await expect(page.locator('.staff-table tbody tr').filter({hasText:'新增测试员工'})).toContainText('自定义')
})

test('old employee classification keeps disabled legacy grants and retries conflict safely', async({page})=>{
  const state=await staffBackend(page)
  await login(page,'/users')
  await page.locator('.staff-dept-row').filter({hasText:'未归类'}).click()
  await expect(page.locator('.staff-table')).toContainText('旧工序')
  await page.locator('.staff-table tbody tr').filter({hasText:'旧员工'}).getByRole('button',{name:'编辑 ›'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByRole('radio',{name:'保留当前授权'})).toBeChecked()
  await expect(dialog.locator('.staff-auth-preview')).toContainText('历史角色')
  await dialog.getByLabel('所属部门').selectOption('PLATING')
  await dialog.getByLabel('工作岗位').selectOption('50')
  await dialog.getByLabel('姓名',{exact:true}).fill('旧员工改名')
  state.failNextSave()
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog.getByRole('alert')).toContainText('授权已变化')
  await expect(dialog.getByLabel('姓名',{exact:true})).toHaveValue('旧员工改名')
  await dialog.getByRole('button',{name:'取消'}).click()
  await expect(dialog).toBeHidden()
  state.list[0].version='legacy-v2'
  await page.locator('.staff-table tbody tr').filter({hasText:'旧员工'}).getByRole('button',{name:'编辑 ›'}).click()
  await dialog.getByLabel('所属部门').selectOption('PLATING')
  await dialog.getByLabel('工作岗位').selectOption('50')
  await dialog.getByLabel('姓名',{exact:true}).fill('旧员工改名')
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog).toBeHidden()
  const body=state.writes.at(-1).body
  expect(body).toMatchObject({mode:'KEEP',departmentCode:'PLATING',templateId:'50',status:'1',version:'legacy-v2'})
  expect(body.roleIds).toBeUndefined();expect(body.workshopIds).toBeUndefined()
  expect(state.list[0].roleIds).toEqual([99]);expect(state.list[0].workshopIds).toEqual([99])
})

test('template changes preview employees before saving without editing their real authorizations',async({page})=>{
  const state=await staffBackend(page)
  await login(page,'/staff-positions?department=PLATING')
  await expect(page.locator('.staff-position-main h2')).toContainText('电镀员')
  await page.locator('.staff-role-check').filter({hasText:'电镀总管理员'}).getByRole('checkbox').check()
  await page.getByRole('button',{name:'预览影响的 1 人 ›'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog).toContainText('授权有差异 1 人')
  await expect(dialog).toContainText('增加角色 电镀总管理员')
  expect(state.previews[0]).toEqual({roleIds:['2','3','4'],workshopIds:['8','9'],version:4})
  expect(state.writes).toHaveLength(0)
  await dialog.getByRole('button',{name:'返回'}).click()
  await page.getByRole('button',{name:'保存岗位模板'}).click()
  await expect.poll(()=>state.writes.length).toBe(1)
  expect(state.writes[0].part).toBe('/templates/50')
  expect(state.list[1].roleIds).toEqual([2,3])
  await page.getByRole('button',{name:'查看员工'}).click()
  await expect(page).toHaveURL(/\/users\?department=PLATING&template=50/)
  await expect(page.locator('.staff-table')).toContainText('电镀员工')
})

test('mobile narrow layout keeps filters, department creation and employee editor usable',async({page})=>{
  const state=await staffBackend(page)
  await page.setViewportSize({width:320,height:680})
  await login(page,'/users')
  await expect(page.getByLabel('部门筛选').locator('option[value="PLATING"]')).not.toContainText('停用')
  await page.getByLabel('部门筛选').selectOption('PLATING')
  await expect(page.locator('.staff-employee-card')).toContainText('电镀员工')
  await page.getByRole('button',{name:'＋ 新增员工'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByRole('button',{name:'保存员工'})).toBeInViewport()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await dialog.getByRole('radio',{name:'自定义权限'}).check()
  await expect(dialog.locator('.staff-role-check').filter({hasText:'电镀人员'}).getByRole('checkbox')).toBeChecked()
  await dialog.getByRole('button',{name:'取消'}).click()
  await page.getByRole('button',{name:'部门管理'}).click()
  await page.getByRole('dialog').getByRole('button',{name:'＋ 新增部门'}).click()
  await page.getByRole('dialog').getByLabel('部门名称').fill('测试部门')
  await page.getByRole('dialog').getByLabel('部门标识').fill('DEMO_DEPT')
  await page.getByRole('dialog').getByRole('button',{name:'保存部门'}).click()
  await expect.poll(()=>state.writes.length).toBe(1)
  expect(state.writes[0].body).toMatchObject({name:'测试部门',code:'DEMO_DEPT',workshopCodes:[]})
  await page.getByRole('button',{name:'岗位默认权限 ›'}).click()
  await expect(page).toHaveURL(/\/staff-positions/)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await expect(page.getByLabel('岗位筛选')).toHaveValue('50')
})

test('department change hides previous employees and count while loading and preserves pagination',async({page})=>{
  const state=await staffBackend(page)
  for(let number=1;number<=11;number++)state.list.push({...state.list[1],userId:100+number,userName:'plate_'+number,nickName:'电镀测试'+number})
  await login(page,'/users')
  await expect(page.locator('.staff-subheading')).toContainText('共 13 人')
  await expect(page.locator('.staff-table')).toContainText('旧员工')
  let release
  const gate=new Promise(resolve=>{release=resolve})
  await page.route('**/prod-api/mes/staff/employees?*',async route=>{
    if(new URL(route.request().url()).searchParams.get('departmentCode')==='PLATING')await gate
    await route.fallback()
  })
  try{
    await page.locator('.staff-dept-row').filter({hasText:'电镀部'}).click()
    await expect(page.locator('.staff-loading')).toContainText('正在读取员工')
    await expect(page.locator('.staff-loading')).not.toHaveClass(/action-reason/)
    await expect(page.locator('.staff-subheading')).toContainText('加载中')
    await expect(page.locator('.staff-table tbody')).toHaveCount(0)
    await expect(page.locator('.staff-pagination')).toHaveCount(0)
  }finally{release()}
  await expect(page.locator('.staff-subheading')).toContainText('共 12 人')
  await expect(page.locator('.staff-table')).not.toContainText('旧员工')
  await expect(page.locator('.staff-table tbody tr')).toHaveCount(10)
  await page.locator('.staff-pagination .btn-next').click()
  await expect(page.locator('.staff-pagination .el-pager .is-active')).toHaveText('2')
  await expect(page.locator('.staff-table tbody tr')).toHaveCount(2)
  await expect(page.locator('.staff-table')).toContainText('电镀测试11')
})

test('account rename and password reset save independently and keep the unsaved employee draft',async({page})=>{
  const state=await staffBackend(page)
  await login(page,'/users')
  await page.locator('.staff-table tbody tr').filter({hasText:'电镀员工'}).getByRole('button',{name:'编辑 ›'}).click()
  const dialog=page.getByRole('dialog')
  await dialog.getByLabel('姓名',{exact:true}).fill('尚待保存的姓名')
  await dialog.getByRole('radio',{name:'自定义权限'}).check()
  await dialog.locator('.staff-role-check').filter({hasText:'本人交接签收'}).getByRole('checkbox').uncheck()
  await dialog.getByRole('button',{name:'修改登录账号',exact:true}).click()
  const rename=dialog.getByRole('region',{name:'修改登录账号'})
  await expect(dialog.getByRole('button',{name:'保存员工'})).toBeDisabled()
  await rename.getByLabel('新登录账号').fill('!')
  await rename.getByRole('button',{name:'确认修改账号'}).click()
  await expect(rename.getByRole('alert')).toContainText('登录账号须为')
  expect(state.accountWrites).toHaveLength(0)
  await rename.getByLabel('新登录账号').fill('cancelled_name')
  await rename.getByRole('button',{name:'取消',exact:true}).click()
  await expect(rename).toHaveCount(0)
  await expect(dialog.getByLabel('登录账号',{exact:true})).toHaveValue('plate_staff')
  await dialog.getByRole('button',{name:'修改登录账号',exact:true}).click()
  state.failAccount({code:409,msg:'登录账号已存在'})
  await rename.getByLabel('新登录账号').fill('taken_name')
  await rename.getByRole('button',{name:'确认修改账号'}).click()
  await expect(rename.getByRole('alert')).toContainText('登录账号已存在')
  await expect(rename.getByLabel('新登录账号')).toHaveValue('taken_name')
  await rename.getByLabel('新登录账号').fill('plate_renamed')
  await rename.getByRole('button',{name:'确认修改账号'}).click()
  await expect(rename).toHaveCount(0)
  expect(state.accountWrites.at(-1)).toEqual({part:'/employees/24/rename',body:{version:'default-v1',userName:'plate_renamed'}})
  await expect(dialog.getByLabel('登录账号',{exact:true})).toHaveValue('plate_renamed')
  expect(state.list[1].nickName).toBe('电镀员工')
  expect(state.list[1].roleIds).toEqual([2,3])
  expect(state.writes).toHaveLength(0)
  await dialog.getByRole('button',{name:'重置密码',exact:true}).click()
  const reset=dialog.getByRole('region',{name:'重置密码'})
  await reset.getByLabel('新密码',{exact:true}).fill('fixture-mismatch-a')
  await reset.getByLabel('确认新密码',{exact:true}).fill('fixture-mismatch-b')
  await reset.getByRole('button',{name:'确认重置密码'}).click()
  await expect(reset.getByRole('alert')).toContainText('不一致')
  expect(state.accountWrites).toHaveLength(2)
  await reset.getByRole('button',{name:'取消',exact:true}).click()
  await dialog.getByRole('button',{name:'重置密码',exact:true}).click()
  await expect(reset.getByLabel('新密码',{exact:true})).toHaveValue('')
  await expect(reset.getByLabel('确认新密码',{exact:true})).toHaveValue('')
  await reset.getByLabel('新密码',{exact:true}).fill('fixture-new-pass')
  await reset.getByLabel('确认新密码',{exact:true}).fill('fixture-new-pass')
  await reset.getByRole('button',{name:'确认重置密码'}).click()
  await expect(reset).toHaveCount(0)
  expect(state.accountWrites.at(-1)).toEqual({part:'/employees/24/reset-password',body:{version:'account-v1',password:'fixture-new-pass'}})
  await expect(dialog.getByLabel('姓名',{exact:true})).toHaveValue('尚待保存的姓名')
  await expect(dialog.getByRole('radio',{name:'自定义权限'})).toBeChecked()
  await expect(dialog.locator('.staff-role-check').filter({hasText:'本人交接签收'}).getByRole('checkbox')).not.toBeChecked()
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[0].body).toMatchObject({userName:'plate_renamed',nickName:'尚待保存的姓名',mode:'CUSTOM',roleIds:['2'],version:'account-v2'})
  await expect(page.locator('.staff-table')).toContainText('plate_renamed')
})

test('320px password reset error clears both passwords and cancel leaves existing employee intact',async({page})=>{
  const state=await staffBackend(page)
  await page.setViewportSize({width:320,height:680})
  await login(page,'/users')
  await page.locator('.staff-employee-card').filter({hasText:'旧员工'}).getByRole('button',{name:'编辑 ›'}).click()
  const dialog=page.getByRole('dialog')
  await dialog.getByRole('button',{name:'修改登录账号',exact:true}).click()
  const rename=dialog.getByRole('region',{name:'修改登录账号'})
  await rename.getByRole('button',{name:'确认修改账号'}).scrollIntoViewIfNeeded()
  await expect(rename.getByRole('button',{name:'确认修改账号'})).toBeInViewport()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await rename.getByRole('button',{name:'取消',exact:true}).click()
  await dialog.getByRole('button',{name:'重置密码',exact:true}).click()
  const reset=dialog.getByRole('region',{name:'重置密码'})
  await reset.getByLabel('新密码',{exact:true}).fill('fixture-reset-pass')
  await reset.getByLabel('确认新密码',{exact:true}).fill('fixture-reset-pass')
  const confirm=reset.getByRole('button',{name:'确认重置密码'})
  await confirm.scrollIntoViewIfNeeded()
  await expect(confirm).toBeInViewport()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  state.failAccount({code:409,msg:'员工资料或授权已变化'})
  await confirm.click()
  await expect(reset.getByRole('alert')).toContainText('员工资料或授权已变化')
  await expect(reset.getByLabel('新密码',{exact:true})).toHaveValue('')
  await expect(reset.getByLabel('确认新密码',{exact:true})).toHaveValue('')
  await reset.getByRole('button',{name:'取消',exact:true}).click()
  await expect(dialog.getByRole('button',{name:'保存员工'})).toBeInViewport()
  await dialog.getByRole('button',{name:'取消',exact:true}).click()
  await expect(dialog).toBeHidden()
  expect(state.accountWrites).toHaveLength(1)
  expect(state.writes).toHaveLength(0)
  expect(state.list[0]).toMatchObject({userName:'legacy_staff',roleIds:[99],workshopIds:[99],version:'legacy-v1'})
})

test('simplified system management shows five direct links and grouped workshops without altering existing grants',async({page})=>{
  const state=await staffBackend(page)
  const workshops=[
    {workshopId:8,workshopCode:'FORGEFLOW-N008',workshopName:'电镀前',attr3:8,enableFlag:'Y',remark:'原备注'},
    {workshopId:9,workshopCode:'FORGEFLOW-N009',workshopName:'电镀后',attr3:9,enableFlag:'Y'},
    {workshopId:99,workshopCode:'OLD',workshopName:'旧工序',attr3:99,enableFlag:'N'}
  ]
  const edits=[]
  await page.route('**/prod-api/mes/md/workshop/list?*',r=>r.fulfill({json:{code:200,rows:workshops,total:workshops.length}}))
  await page.route('**/prod-api/mes/md/workshop/8',r=>r.fulfill({json:{code:200,data:workshops[0]}}))
  await page.route('**/prod-api/mes/md/workshop',async r=>{
    if(r.request().method()!=='PUT')return r.fallback()
    edits.push(r.request().postDataJSON());return r.fulfill({json:{code:200}})
  })
  await page.route('**/prod-api/mes/staff/workshops/impact',r=>r.fulfill({json:{code:200,data:[{workshopId:8,relatedOrders:4,unfinishedOrders:3}]}}))
  await login(page,'/system-management')
  for(const title of ['部门与员工','岗位默认权限','角色权限','生产工序','开单词典']){
    await expect(page.locator('.system-entry-grid').getByRole('link',{name:new RegExp(title)})).toBeVisible()
  }
  await page.locator('.system-entry-grid').getByRole('link',{name:/生产工序/}).click()
  await page.locator('.staff-dept-row').filter({hasText:'电镀'}).click()
  await expect(page.locator('.workshop-config-row')).toHaveCount(2)
  await expect(page.locator('.staff-main')).not.toContainText('旧工序')
  await page.getByRole('button',{name:'检查在途影响'}).click()
  const impact=page.getByRole('dialog')
  await expect(impact).toContainText('在途关联 4 单 · 未完成 3 单')
  await expect(impact).toContainText('电镀后')
  await impact.getByRole('button',{name:'返回'}).click()
  await page.locator('.workshop-config-row').filter({hasText:'电镀前'}).getByRole('button',{name:'编辑工序'}).click()
  const dialog=page.getByRole('dialog')
  await expect(dialog.getByLabel('工序编码')).toBeDisabled()
  await expect(dialog.getByLabel('工序名称')).toHaveValue('电镀前')
  await dialog.getByLabel('工序名称').fill('电镀前测试')
  await dialog.getByRole('button',{name:'保存工序'}).click()
  await expect.poll(()=>edits.length).toBe(1)
  expect(edits[0]).toMatchObject({workshopId:8,workshopCode:'FORGEFLOW-N008',workshopName:'电镀前测试',attr3:8,enableFlag:'Y',remark:'原备注'})
  await page.locator('.staff-dept-row').filter({hasText:'历史及停用'}).click()
  await expect(page.locator('.workshop-config-row')).toHaveCount(1)
  await expect(page.locator('.workshop-config-row')).toContainText('旧工序')
  await page.setViewportSize({width:320,height:700})
  await page.getByLabel('生产环节筛选').selectOption('PLATING')
  await expect(page.locator('.workshop-config-row')).toHaveCount(2)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  expect(state.writes).toHaveLength(0)
})
