import { test, expect } from '@playwright/test'
import { backend, login } from './fixtures'
const menus=[{id:10,label:'电镀权限',children:[{id:11,label:'电镀外发'},{id:12,label:'电镀质检'}]},{id:20,label:'系统管理',children:[{id:21,label:'角色查询'}]}]
const permissionItems=[
  {id:11,label:'电镀外发',permission:'mes:plating:work',categoryCode:'PLATING',categoryName:'电镀生产'},
  {id:12,label:'电镀质检',permission:'mes:plating:manage',categoryCode:'PLATING',categoryName:'电镀生产'},
  {id:21,label:'角色查询',permission:'system:role:query',categoryCode:'SYSTEM',categoryName:'系统'},
  {id:99,label:'旧权限',permission:'',retired:true}
]
async function mock(page){
  await backend(page)
  await page.route('**/prod-api/getInfo',r=>r.fulfill({json:{code:200,user:{userId:1,userName:'admin',nickName:'模拟管理员'},roles:['admin'],permissions:['*:*:*']}}))
  const roles=[{id:2,key:'plating_manager',name:'电镀总管理员',status:'0',categoryCode:'PLATING',categoryName:'电镀生产',employeeCount:2,templateCount:1,editable:true}]
  const state={assigned:{2:[10,11,20,99]},writes:[],previews:[],blocked:false,conflict:false}
  await page.route('**/prod-api/mes/staff/roles**',async r=>{
    const req=r.request(),path=new URL(req.url()).pathname.replace('/prod-api/mes/staff/roles',''),method=req.method()
    const ok=data=>r.fulfill({json:{code:200,data}})
    if(!path&&method==='GET')return ok({roles,categories:[{code:'PLATING',name:'电镀生产',count:1}]})
    if(path==='/new-context')return ok({role:{roleId:null,roleName:'',roleKey:'',roleSort:1,status:'0',menuCheckStrictly:true},version:null,menus,checkedKeys:[],permissionItems:permissionItems.filter(i=>i.id!==99),editable:true})
    if(path.endsWith('/preview')){
      const body=req.postDataJSON();state.previews.push(body)
      return ok({impactVersion:'impact-v1',blocked:state.blocked,blocking:state.blocked?['岗位模板会失效，请调整']:[],added:[],removed:[],employees:[{userId:55,nickName:'示例工',changed:true}],templates:[{id:5,name:'电镀主管'}]})
    }
    if(!path&&method==='POST'){
      const body=req.postDataJSON();state.writes.push(body);roles.push({...roles[0],id:3,key:body.roleKey,name:body.roleName});state.assigned[3]=body.menuIds;return ok({roleId:3})
    }
    const id=Number(path.slice(1)),role=roles.find(r=>r.id===id)
    if(method==='PUT'){
      const body=req.postDataJSON();state.writes.push(body)
      if(state.conflict)return r.fulfill({json:{code:409,msg:'角色影响范围已变化，请重新预览'}})
      state.assigned[id]=body.menuIds;return ok({roleId:id})
    }
    return ok({role:{roleId:id,roleName:role.name,roleKey:role.key,roleSort:100,status:'0',menuCheckStrictly:true},version:'role-v1',menus,checkedKeys:state.assigned[id],permissionItems,employeeCount:2,templateCount:1,protectedKey:true,editable:true})
  })
  return state
}
test('admin preserves raw grants despite filter and shares menu edits across views',async({page})=>{
  const state=await mock(page);await login(page,'/roles')
  await expect(page.locator('.role-editor h2')).toContainText('电镀总管理员')
  await page.getByRole('button',{name:'角色资料'}).click()
  await expect(page.getByRole('textbox',{name:'角色标识'})).toBeDisabled()
  await page.getByRole('dialog').getByRole('button',{name:'取消',exact:true}).click()
  await page.getByRole('button',{name:'全部权限',exact:true}).click()
  await page.getByRole('textbox',{name:'搜索权限名称'}).fill('电镀质检')
  await page.getByRole('textbox',{name:'搜索权限名称'}).press('Enter')
  await expect(page.getByRole('checkbox',{name:'电镀质检',exact:true})).toBeVisible()
  await page.getByRole('button',{name:'预览并保存'}).click()
  await expect(page.getByRole('dialog')).toContainText('确认权限变更')
  await page.getByRole('button',{name:'确认保存'}).click()
  await expect.poll(()=>state.writes.length).toBe(1)
  expect(state.writes[0].menuIds).toEqual([10,11,20,99])
  expect(state.writes[0].impactVersion).toBe('impact-v1')
  await expect(page.getByText('角色权限已保存')).toBeVisible()
  await page.getByRole('button',{name:'业务权限',exact:true}).click()
  await page.locator('.role-business-item').filter({hasText:'电镀质检与异常管理'}).locator('input').check()
  await page.getByRole('button',{name:'全部权限',exact:true}).click()
  await page.getByRole('button',{name:'展开全部'}).click()
  await expect(page.getByRole('checkbox',{name:'电镀质检',exact:true})).toBeChecked()
  await page.getByLabel('只看已授权').check()
  await expect(page.getByRole('checkbox',{name:'角色查询',exact:true})).toHaveCount(0)
  await page.getByRole('button',{name:'预览并保存'}).click()
  await expect(page.getByRole('dialog')).toContainText('示例工')
  await page.getByRole('button',{name:'确认保存'}).click()
  await expect.poll(()=>state.writes.length).toBe(2)
  expect(state.writes[1].menuIds).toEqual([10,11,12,20,99])
})
test('role filters keep text inside the control and center both arrows across layouts',async({page})=>{
  await page.setViewportSize({width:320,height:700})
  await mock(page);await login(page,'/roles')
  for(const width of [320,635,1024,1440]){
    await page.setViewportSize({width,height:781})
    await expect(page.getByLabel('角色分类')).toBeVisible()
    await expect(page.getByLabel('角色状态筛选')).toBeVisible()
    const measurements=await page.locator('.role-filter-select').evaluateAll(controls=>controls.map(control=>{
      const select=control.querySelector('select'),arrow=control.querySelector('svg')
      const field=select.getBoundingClientRect(),icon=arrow.getBoundingClientRect(),style=getComputedStyle(select)
      const measure=document.createElement('canvas').getContext('2d')
      measure.font=`${style.fontWeight} ${style.fontSize} ${style.fontFamily}`
      return {
        height:field.height,
        textHeight:field.height-parseFloat(style.paddingTop)-parseFloat(style.paddingBottom)-parseFloat(style.borderTopWidth)-parseFloat(style.borderBottomWidth),
        lineHeight:parseFloat(style.lineHeight),
        textWidth:measure.measureText(select.selectedOptions[0].text).width,
        availableWidth:field.width-parseFloat(style.paddingLeft)-parseFloat(style.paddingRight)-parseFloat(style.borderLeftWidth)-parseFloat(style.borderRightWidth),
        arrowOffset:Math.abs((icon.top+icon.bottom-field.top-field.bottom)/2),
        arrowInset:field.right-icon.right
      }
    }))
    expect(measurements).toHaveLength(2)
    for(const field of measurements){
      expect(field.height).toBeGreaterThanOrEqual(width<=900?44:40)
      expect(field.textHeight).toBeGreaterThanOrEqual(field.lineHeight)
      expect(field.availableWidth).toBeGreaterThanOrEqual(field.textWidth)
      expect(field.arrowOffset).toBeLessThanOrEqual(1)
      expect(field.arrowInset).toBeGreaterThanOrEqual(6)
    }
  }
  await page.getByLabel('角色分类').selectOption('PLATING')
  await page.getByLabel('角色状态筛选').selectOption('0')
  await expect(page.locator('.role-list-item')).toContainText('电镀总管理员')
})
test('mobile impact block and conflict preserve actual permissions',async({page})=>{
  await page.setViewportSize({width:320,height:700})
  const state=await mock(page);await login(page,'/roles')
  await page.locator('.role-list-item').getByText('电镀总管理员').click()
  await expect(page.locator('.role-editor h2')).toContainText('电镀总管理员')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  await expect(page.getByRole('button',{name:'预览并保存'})).toBeInViewport()
  state.blocked=true
  await page.locator('.role-business-item').filter({hasText:'电镀质检与异常管理'}).locator('input').check()
  await page.getByRole('button',{name:'预览并保存'}).click()
  await expect(page.getByRole('dialog')).toContainText('岗位模板会失效')
  await expect(page.getByRole('button',{name:'确认保存'})).toBeDisabled()
  expect(state.writes).toHaveLength(0)
  await page.getByRole('button',{name:'返回核对'}).click()
  await expect(page.getByRole('dialog')).toHaveCount(0)
  state.blocked=false;state.conflict=true
  await page.getByRole('button',{name:'预览并保存'}).click()
  await page.getByRole('button',{name:'确认保存'}).click()
  await expect(page.getByRole('dialog')).toContainText('角色影响范围已变化')
  expect(state.assigned[2]).toEqual([10,11,20,99])
})
test('new role and copy use visible role data and explicit new key',async({page})=>{
  const state=await mock(page);await login(page,'/roles')
  await page.getByRole('button',{name:'新增角色'}).click()
  await expect(page.getByRole('dialog')).toBeVisible()
  await page.getByRole('textbox',{name:'角色名称'}).fill('新电镀角色')
  await page.getByRole('textbox',{name:'角色标识'}).fill('plating_custom')
  await page.getByRole('button',{name:'应用资料'}).click()
  await page.getByRole('button',{name:'展开全部'}).click()
  await page.getByRole('checkbox',{name:'电镀质检',exact:true}).check()
  await page.getByRole('button',{name:'预览并保存'}).click()
  await page.getByRole('button',{name:'确认保存'}).click()
  await expect.poll(()=>state.writes.length).toBe(1)
  expect(state.writes[0].menuIds).toEqual([10,12])
  await expect(page.locator('.role-editor h2')).toContainText('新电镀角色')
  await page.getByRole('button',{name:'复制角色'}).click()
  await expect(page.getByRole('textbox',{name:'角色名称'})).toHaveValue('新电镀角色副本')
  await expect(page.getByRole('textbox',{name:'角色标识'})).toHaveValue('')
})
