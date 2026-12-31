import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'

for(const [permission,source,kind,label,url] of [
  ['mes:sales:work','CUSTOMER','CONFIRM','查看售后','/shipping/customers?search=001245'],
  ['mes:pro:workorder:add','SAMPLE','CONFIRM','查看样品','/samples?search=001245'],
  ['mes:service:judge','CUSTOMER','AFTER_SALES','查看售后','/shipping/customers?search=001245'],
  ['mes:shipping:work','ORDER','HANDOVER','核对出货','/shipping?search=001245'],
  ['mes:order:approve','ORDER','CHANGE',null,null]
]){
  test('T18 本人站内提醒仅只读回原入口 '+permission,async({page})=>{
    const shipping=permission==='mes:shipping:work'
    await page.setViewportSize({width:320,height:640})
    await backend(page,{permissions:[permission],roles:[shipping?'shipping_operator':'fixture']})
    const queries=[],posts=[]
    await page.route('**/prod-api/mes/workshop/alerts**',async r=>{
      if(r.request().method()!=='GET'){
        posts.push(r.request().url())
        return r.fulfill({json:{code:403}})
      }
      const query=Object.fromEntries(new URL(r.request().url()).searchParams)
      queries.push(query)
      const row={key:'case-45',workorderId:45,serialNo:'001245',name:'本人事项',status:'WAITING',source,kind,
        code:shipping?'FORGEFLOW-N021':'FORGEFLOW-N011',reason:query.scope==='OPEN'?'当前个人提醒':'个人历史记录',
        level:'OPERATOR',waitSeconds:62,canAdjust:true,canPause:true}
      return r.fulfill({json:{code:200,data:{rows:[row],total:1,pageSize:30,global:false,policies:[],canManage:false,
        inboxOnly:true,serverTime:'2026-12-23 17:30:00'}}})
    })
    await login(page,'/workshop/alerts?notice=0')
    const region=page.getByRole('region',{name:'生产预警'})
    await expect(region).toContainText('当前个人提醒')
    expect(queries).toEqual([{notice:'true',page:'1',scope:'OPEN'}])
    await expect(region.getByRole('button',{name:/我的提醒|调整预计完成|设置工序时限|整单暂停|整单恢复/})).toHaveCount(0)
    await expect(region.getByRole('link',{name:'核对批次'})).toHaveCount(0)
    if(label)await expect(region.getByRole('link',{name:label})).toHaveAttribute('href',url)
    else await expect(region.getByRole('link',{name:'查看原单'})).toHaveCount(0)
    await region.getByRole('button',{name:'历史记录'}).click()
    await expect(region).toContainText('个人历史记录')
    expect(queries.at(-1)).toEqual({notice:'true',page:'1',scope:'HISTORY'})
    expect(posts).toEqual([])
  })
}
