import {describe,it,expect} from 'vitest'
import {navigation,alertInboxOnly} from '../../src/router'
import {alertQuery,alertRequest,alertLink,formatSeconds} from '../../src/workshop-alerts'

const policy={code:'FORGEFLOW-N009',version:0,name:'电镀品检'}
const row={workorderId:45,serialNo:'001245',stageId:90,attemptNo:2,version:11,source:'LOT',
  canAdjust:true,canPause:true,canResume:false}
describe('T18 T41 生产计时和站内提醒',()=>{
  it('仅业务收件人可见本人提醒，不增加通用预警、批次和管理权限',()=>{
    const session=(...permissions)=>({permissions,user:{userId:381},roles:[],can:(...keys)=>keys.some(key=>permissions.includes(key))})
    const names=actor=>navigation(actor).map(r=>r.name)
    for(const key of ['mes:sales:work','mes:pro:workorder:add','mes:service:judge','mes:shipping:work','mes:order:approve']){
      const actor=session(key)
      expect(names(actor)).toContain('workshop-alerts')
      expect(alertInboxOnly(actor)).toBe(true)
      expect(names(actor)).not.toContain('lots')
      expect(alertInboxOnly(session(key,'mes:route:inspect'))).toBe(false)
    }
    expect(names(session('mes:pro:workorder:list'))).not.toContain('workshop-alerts')
    expect(names(session('mes:printing:work'))).not.toContain('workshop-alerts')
  })
  it('有效工时、异常等待、暂停时长按服务端秒数独立表示，空值不当零',()=>{
    expect(formatSeconds(90061)).toBe('25小时1分1秒')
    expect(formatSeconds(1800)).toBe('30分')
    expect(formatSeconds(0)).toBe('0秒')
    expect(formatSeconds(null)).toBe('—')
    expect(formatSeconds(-1)).toBe('—')
  })
  it('筛选保留精确流水号，不把输入变成可猜测的部分匹配',()=>{
    expect(alertQuery({scope:'HISTORY',page:2,search:' 001245 ',owner:' 甲 ',risk:'TODAY',code:'FORGEFLOW-N009',
      kind:'DIFFERENCE',minMinutes:'60',notice:true})).toEqual({scope:'HISTORY',page:2,search:'001245',owner:'甲',
      risk:'TODAY',code:'FORGEFLOW-N009',kind:'DIFFERENCE',minMinutes:60,notice:true})
    expect(alertQuery({})).toEqual({scope:'OPEN',page:1})
    expect(alertQuery({minMinutes:'0'}).minMinutes).toBe(0)
    for(const search of ['WO-34','1.5','0123456789012345678'])expect(()=>alertQuery({search})).toThrow('流水号')
    for(const minMinutes of ['-1','0.25','2e5'])expect(()=>alertQuery({minMinutes})).toThrow('分钟')
  })
  it('首次配置以版本 0 提交，三个级别累计时间必须严格增加',()=>{
    const form={operatorMinutes:'10',departmentMinutes:'30',chiefMinutes:'60',reason:' 试运行 '}
    expect(alertRequest('policy',policy,form)).toEqual({url:'/mes/workshop/alerts/policy',fields:{code:policy.code,
      expectedVersion:0,operatorMinutes:10,departmentMinutes:30,chiefMinutes:60,reason:'试运行'}})
    for(const change of [{operatorMinutes:''},{operatorMinutes:'0'},{operatorMinutes:'0.5'},{departmentMinutes:'10'},
      {chiefMinutes:'29'},{chiefMinutes:'2147483648'},{reason:'  '},{reason:'甲'.repeat(301)}])
      expect(()=>alertRequest('policy',policy,{...form,...change})).toThrow()
  })
  it('工单调时用当前工序、轮次和北京时间，空白不能代替明确恢复默认',()=>{
    const draft={dueAt:'2027-01-01T08:20',reason:'设备维护顺延'}
    const action=alertRequest('deadline',row,draft)
    expect(action).toEqual({url:'/mes/workshop/alerts/orders/45/deadline',fields:{expectedVersion:11,
      stageId:90,attemptNo:2,dueAt:'2027-01-01 08:20',reason:draft.reason}})
    expect(alertRequest('deadline',row,{reason:'恢复规则',reset:true}).fields.dueAt).toBeNull()
    for(const dueAt of ['','2026-02-30T12:00','2027-01-01T24:01','2027-01-01T08:20Z'])
      expect(()=>alertRequest('deadline',row,{...draft,dueAt})).toThrow()
  })
  it('整单暂停和恢复不可混用，拒绝改路径或额外上传其他字段',()=>{
    const draft={reason:'暂缓生产',lotId:98,workorderId:10}
    expect(alertRequest('pause',row,draft)).toEqual({url:'/mes/workshop/alerts/orders/45/pause',
      fields:{expectedVersion:11,reason:'暂缓生产'}})
    expect(()=>alertRequest('resume',row,draft)).toThrow()
    expect(()=>alertRequest('pause',{...row,workorderId:'../3'},draft)).toThrow()
    expect(()=>alertRequest('pause',{...row,canPause:false},draft)).toThrow()
    expect(alertRequest('resume',{...row,canResume:true},draft).url).toBe('/mes/workshop/alerts/orders/45/resume')
  })
  it('授权来源按现有页面回查，缺权限、无工单和设置记录不产生跳转',()=>{
    const yes=()=>true
    expect(alertLink(row,yes)).toEqual({name:'lots',query:{id:45}})
    expect(alertLink({...row,source:'ORDER'},yes)).toEqual({name:'order',params:{id:45}})
    const shipping={...row,source:'ORDER',code:'FORGEFLOW-N021',kind:'HANDOVER'}
    expect(alertLink(shipping,yes)).toEqual({name:'shipping',query:{search:'001245'}})
    expect(alertLink(shipping,()=>false)).toBeNull()
    expect(alertLink({...row,source:'SAMPLE'},yes)).toEqual({name:'samples',query:{search:'001245'}})
    expect(alertLink({...row,source:'CUSTOMER'},yes)).toEqual({name:'shipping-customers',query:{search:'001245'}})
    expect(alertLink(row,()=>false)).toBeNull()
    expect(alertLink({...row,source:'SETTINGS'},yes)).toBeNull()
    expect(alertLink({...row,workorderId:null},yes)).toBeNull()
  })
})
