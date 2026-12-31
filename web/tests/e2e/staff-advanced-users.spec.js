import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'

async function advancedBackend(page){
  await backend(page)
  await page.route('**/prod-api/getInfo',route=>route.fulfill({json:{code:200,user:{userId:1,userName:'fixture-admin',nickName:'模拟管理员'},roles:['admin'],permissions:['*:*:*']}}))
  const catalog={
    departments:[{code:'PLATING',name:'电镀部',enabled:true,sort:60,workshopCodes:['P1','P2'],employeeCount:11}],templates:[],
    roleCategories:[{code:'PLATING',name:'电镀生产'},{code:'COMMON',name:'通用交接'},{code:'SYSTEM',name:'系统及高级'},{code:'OTHER',name:'其他角色'},{code:'NONE',name:'无角色'}],
    roles:[
      {id:1,key:'admin',name:'超级管理员',categoryCode:'SYSTEM',enabled:true,selectable:false},
      {id:2,key:'plate',name:'电镀操作员',categoryCode:'PLATING',enabled:true,selectable:true},
      {id:3,key:'receipt',name:'工序签收角色',categoryCode:'COMMON',enabled:true,selectable:true},
      {id:8,key:'manager',name:'高级系统维护',categoryCode:'SYSTEM',enabled:true,selectable:false},
      {id:99,key:'old',name:'已停用旧角色',categoryCode:'OTHER',enabled:false,selectable:false},
      {id:404,key:'',name:'孤儿历史角色',categoryCode:'OTHER',enabled:false,selectable:false}
    ],workshops:[{id:8,code:'P1',name:'电镀前',enabled:true},{id:9,code:'P2',name:'电镀后',enabled:true},{id:99,code:'OLD',name:'历史停用工序',enabled:false}]
  }
  const make=(userId,userName,nickName,roleIds,workshopIds,detail={})=>({userId,userName,nickName,roleIds,workshopIds,roleNames:roleIds.map(id=>catalog.roles.find(item=>item.id===id)?.name),productionDeptNames:workshopIds.map(id=>catalog.workshops.find(item=>item.id===id)?.name),status:'0',departmentCode:null,templateId:null,templateName:null,mode:'LEGACY',version:'v-'+userId,...detail})
  const rows=[
    make(1,'fixture-admin','内置管理员',[1],[],{readOnly:true}),
    make(24,'cross_staff','兼岗旧员工',[2,8,99,404],[8,99],{status:'1'}),
    make(25,'no_role','无角色员工',[],[]),
    make(26,'common_only','签收员工',[3],[]),
    ...Array.from({length:11},(_,index)=>make(100+index,'plate_'+index,'模拟电镀'+index,[2],[8],{departmentCode:'PLATING',templateName:'电镀员',templateId:50}))
  ]
  const roleCandidates=catalog.roles.filter(item=>![1,404].includes(item.id)).map(item=>({roleId:item.id,roleKey:item.key,roleName:item.name,status:item.enabled?'0':'1'}))
  const activeWorkshops=[{workshopId:8,workshopName:'电镀前'},{workshopId:9,workshopName:'电镀后'}]
  const queries=[],writes=[],systemIdentityOverrides={}
  await page.route('**/prod-api/mes/staff/**',async route=>{
    const request=route.request(),url=new URL(request.url()),part=url.pathname.replace('/prod-api/mes/staff','')
    const ok=data=>route.fulfill({json:{code:200,data}})
    if(part==='/catalog')return ok(catalog)
    if(part==='/employees'){
      const q=Object.fromEntries(url.searchParams);queries.push(q)
      const found=rows.filter(row=>(q.advanced==='true'||row.userId!==1)
        && (!q.roleCategory|| (q.roleCategory==='NONE'?!row.roleIds.length:row.roleIds.some(id=>catalog.roles.find(role=>role.id===id)?.categoryCode===q.roleCategory)))
        && (!q.roleId||row.roleIds.includes(Number(q.roleId)))
        && (!q.departmentCode||(q.departmentCode==='UNCLASSIFIED'?!row.departmentCode:row.departmentCode===q.departmentCode))
        && (!q.status||row.status===q.status)&&(!q.keyword||row.userName.includes(q.keyword)||row.nickName.includes(q.keyword)))
      const size=Number(q.pageSize||10),offset=(Number(q.pageNum||1)-1)*size
      return ok({rows:found.slice(offset,offset+size),total:found.length})
    }
    if(/^\/employees\/\d+$/.test(part))return ok(rows.find(row=>row.userId===Number(part.split('/').at(-1))))
    return route.fulfill({json:{code:404,msg:'Unexpected staff endpoint'}})
  })
  await page.route('**/prod-api/system/user/**',async route=>{
    const id=Number(new URL(route.request().url()).pathname.split('/').at(-1)),row=rows.find(item=>item.userId===id)
    if(!id)return route.fulfill({json:{code:200,roles:roleCandidates,posts:[{postId:9}]}})
    const data={userId:id,userName:row.userName,nickName:row.nickName,status:row.status,deptId:88,email:'fixture@example.test',remark:'旧组织资料',productionDeptIds:row.workshopIds,...systemIdentityOverrides[id]}
    // The old detail endpoint has no role object for the orphan association.
    return route.fulfill({json:{code:200,data,roles:roleCandidates,roleIds:row.roleIds.filter(id=>id!==404),postIds:[9,10]}})
  })
  await page.route('**/prod-api/mes/md/workshop/listAll',route=>route.fulfill({json:{code:200,data:activeWorkshops}}))
  await page.route('**/prod-api/system/user',async route=>{
    const request=route.request(),body=request.postDataJSON();writes.push({method:request.method(),body})
    const row=rows.find(item=>item.userId===body.userId)
    const updated=make(row?.userId||500,body.userName,body.nickName,body.roleIds,body.productionDeptIds??row?.workshopIds??[],{status:body.status,departmentCode:row?.departmentCode??null,version:'updated-'+writes.length})
    if(row)Object.assign(row,updated);else rows.push(updated)
    return route.fulfill({json:{code:200}})
  })
  return {catalog,rows,queries,writes,systemIdentityOverrides}
}

test('advanced list categorizes real roles, paginates, and filters admin without editing it',async({page})=>{
  const state=await advancedBackend(page)
  await login(page,'/users/advanced')
  await expect(page.locator('.staff-subheading')).toContainText('共 15 人')
  const admin=page.locator('.staff-advanced-table tbody tr').filter({hasText:'内置管理员'})
  await expect(admin).toContainText('内置账号 · 只读')
  await expect(admin.getByRole('button',{name:'分配 / 编辑'})).toHaveCount(0)
  await page.locator('.staff-dept-row').filter({hasText:'电镀生产'}).click()
  await expect(page.locator('.staff-subheading')).toContainText('共 12 人')
  await expect(page.locator('.staff-table tbody tr')).toHaveCount(10)
  await page.locator('.staff-pagination .btn-next').click()
  await expect(page.locator('.staff-table tbody tr')).toHaveCount(2)
  await expect(page.locator('.staff-pagination .el-pager .is-active')).toHaveText('2')
  await page.getByLabel('具体角色').selectOption('2')
  await expect(page.locator('.staff-pagination .el-pager .is-active')).toHaveText('1')
  await page.getByLabel('部门筛选').selectOption('UNCLASSIFIED')
  await page.getByLabel('状态筛选').selectOption('1')
  await page.getByLabel('搜索员工').fill('兼岗')
  await page.getByRole('button',{name:'查询',exact:true}).click()
  await expect(page.locator('.staff-subheading')).toContainText('共 1 人')
  await expect(page.locator('.staff-table')).toContainText('兼岗旧员工')
  expect(state.queries.at(-1)).toMatchObject({advanced:'true',roleCategory:'PLATING',roleId:'2',departmentCode:'UNCLASSIFIED',status:'1',keyword:'兼岗',pageNum:'1'})
  await page.getByLabel('状态筛选').selectOption('')
  await page.getByLabel('搜索员工').fill('')
  await page.getByRole('button',{name:'查询',exact:true}).click()
  await page.locator('.staff-dept-row').filter({hasText:'无角色'}).click()
  await expect(page.getByLabel('具体角色')).toHaveCount(0)
  await expect(page.locator('.staff-table')).toContainText('无角色员工')
  await expect(page.locator('.staff-table')).not.toContainText('兼岗旧员工')
})

test('advanced editor retains cross-category history, system roles, posts and scope after filtered edit',async({page})=>{
  const state=await advancedBackend(page)
  await login(page,'/users/advanced')
  await page.locator('.staff-dept-row').filter({hasText:'系统及高级'}).click()
  await expect(page.locator('.staff-subheading')).toContainText('共 2 人')
  await page.locator('.staff-table tbody tr').filter({hasText:'兼岗旧员工'}).getByRole('button',{name:'分配 / 编辑'}).click()
  const dialog=page.getByRole('dialog',{name:'编辑员工与授权'})
  const selected=dialog.getByLabel('已选角色')
  await expect(selected).toContainText('电镀操作员')
  await expect(selected).toContainText('高级系统维护')
  await expect(selected).toContainText('孤儿历史角色')
  await expect(dialog.getByLabel('已选工序')).toContainText('历史停用工序')
  await dialog.getByRole('button',{name:/电镀生产/}).click()
  await expect(selected).toContainText('电镀操作员')
  await dialog.getByRole('button',{name:/通用交接/}).click()
  await dialog.getByRole('checkbox',{name:'工序签收角色'}).check()
  await expect(selected).toContainText('工序签收角色')
  await expect(dialog.getByText('增加角色：工序签收角色')).toBeVisible()
  await dialog.getByRole('button',{name:'保存员工'}).click()
  const confirm=page.locator('.el-message-box')
  await expect(confirm).toContainText('增加角色：工序签收角色')
  await confirm.getByRole('button',{name:'继续编辑'}).click()
  expect(state.writes).toHaveLength(0)
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await confirm.getByRole('button',{name:'确认保存'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[0]).toMatchObject({method:'PUT',body:{userId:24,userName:'cross_staff',roleIds:[2,8,99,404,3],postIds:[9,10],deptId:88,remark:'旧组织资料'}})
  expect(state.writes[0].body.productionDeptIds).toBeUndefined()
  expect(state.writes[0].body.password).toBeUndefined()
  await expect(page.locator('.staff-table')).toContainText('工序签收角色')
})

test('advanced profile-only save writes exact existing grants and stale edits are rejected',async({page})=>{
  const state=await advancedBackend(page)
  state.systemIdentityOverrides[24]={userName:'old_before_rename'}
  await login(page,'/users/advanced')
  const row=page.locator('.staff-table tbody tr').filter({hasText:'兼岗旧员工'})
  await row.getByRole('button',{name:'分配 / 编辑'}).click()
  const dialog=page.getByRole('dialog',{name:'编辑员工与授权'})
  await expect(dialog.getByLabel('登录账号',{exact:true})).toHaveValue('cross_staff')
  await dialog.getByLabel('姓名',{exact:true}).fill('兼岗旧员工改名')
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[0].body).toMatchObject({userName:'cross_staff',roleIds:[2,8,99,404],postIds:[9,10],deptId:88,nickName:'兼岗旧员工改名'})
  expect(state.writes[0].body.productionDeptIds).toBeUndefined()
  await page.locator('.staff-table tbody tr').filter({hasText:'兼岗旧员工改名'}).getByRole('button',{name:'分配 / 编辑'}).click()
  state.rows.find(row=>row.userId===24).version='newer-version'
  await dialog.getByLabel('姓名',{exact:true}).fill('不得覆盖')
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await expect(dialog.getByRole('alert')).toContainText('实际授权已变化')
  expect(state.writes).toHaveLength(1)
})

test('advanced mobile filters and manual system role creation work at 390px and 320px',async({page},testInfo)=>{
  const state=await advancedBackend(page)
  await page.setViewportSize({width:390,height:780})
  await login(page,'/users/advanced')
  await page.getByLabel('角色分类').selectOption('NONE')
  await expect(page.locator('.staff-employee-card')).toContainText('无角色员工')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('advanced-mobile-390.png'),animations:'disabled'})
  await page.setViewportSize({width:320,height:680})
  await page.getByLabel('角色分类').selectOption('SYSTEM')
  await expect(page.locator('.staff-subheading')).toContainText('共 2 人')
  for(const name of ['角色分类','具体角色','部门筛选','状态筛选'])expect((await page.getByLabel(name).boundingBox()).width).toBeGreaterThan(120)
  await page.screenshot({path:testInfo.outputPath('advanced-mobile-320.png'),animations:'disabled'})
  await page.getByLabel('角色分类').selectOption('NONE')
  await expect(page.locator('.staff-employee-card')).toContainText('无角色员工')
  await page.getByRole('button',{name:'＋ 新增员工'}).click()
  const dialog=page.getByRole('dialog',{name:'新增员工'})
  await expect(dialog.getByLabel('已选角色')).toContainText('尚未分配角色')
  await expect(dialog.getByLabel('已选工序')).toContainText('尚未分配工序')
  await dialog.getByLabel('登录账号',{exact:true}).fill('advanced_fixture')
  await dialog.getByLabel('姓名',{exact:true}).fill('高级测试员工')
  await dialog.getByLabel('初始密码').fill('fixture-pass-20')
  await dialog.getByRole('button',{name:/系统及高级/}).click()
  await dialog.getByRole('checkbox',{name:'高级系统维护'}).check()
  await expect(dialog.getByLabel('已选角色')).toContainText('高级系统维护')
  await dialog.getByRole('button',{name:'编辑工序'}).click()
  await dialog.getByRole('checkbox',{name:'电镀后'}).check()
  await expect(dialog.getByLabel('已选工序')).toContainText('电镀后')
  await expect(dialog.getByRole('button',{name:'保存员工'})).toBeInViewport()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await dialog.getByRole('button',{name:'保存员工'}).click()
  await page.locator('.el-message-box').getByRole('button',{name:'确认保存'}).click()
  await expect(dialog).toBeHidden()
  expect(state.writes[0]).toMatchObject({method:'POST',body:{userName:'advanced_fixture',roleIds:[8],productionDeptIds:[9],postIds:[]}})
  await page.getByLabel('角色分类').selectOption('SYSTEM')
  await expect(page.locator('.staff-mobile-list')).toContainText('高级测试员工')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
})
