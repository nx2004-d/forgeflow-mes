import { describe, it, expect, vi } from 'vitest'
import { arrivalDestination, groupProductionArrivals, pendingArrivalKey, visibleArrival, visibleLotArrival } from '../../src/production-arrivals'
import { inspectionSelection, loadInspectionOrders, visibleInspection } from '../../src/inspection-arrivals'
import { canPollArrivals, installRoutes, loginDestination, navigation, productionRouteAccess } from '../../src/router'

const session = (roles, permissions, userId = 7) => ({
  user:{userId}, roles, permissions, can:(...required) => permissions.includes('*:*:*') || required.some(p => permissions.includes(p))
})
const receive = 'badge:flow:receive'
const inspector = 'mes:route:inspect'
const workbench = { hasRoute:name => name === 'production-routes' }
const arrival = (id, stageCode = 'FORGEFLOW-N025') => ({
  workorderId:String(id),serialNo:String(430000+id),kind:'HANDOFF',stageCode,
  stageId:String(id+30),stageName:'品检',attemptNo:2
})
const order = (id, code = 'FORGEFLOW-N025') => ({
  workorderId:id,serialNo:430000+id,flowStatus:'ACTIVE',state:'WAIT_RECEIVE',routed:true,
  currentStageId:id+30,attemptNo:2,code,canWork:true
})
const query = items => arrivalDestination(workbench,items).query

describe('到站提醒只确认已定位的单',()=>{
  const router={hasRoute:()=>true}
  it.each([100,101,267])('%i 条分组逐页确认，导航或查询失败时不消耗未读',count=>{
    let pending=Array.from({length:count},(_,i)=>arrival(i+1,'FORGEFLOW-N002'))
    let viewed=0
    while(pending.length){
      const target=arrivalDestination(router,pending)
      expect(target.query.serial).toBe(pending[0].serialNo)
      expect(pending.filter(item=>visibleArrival(item,target.query,[]))).toEqual([])
      expect(pending.filter(item=>visibleArrival(item,{...target.query,arrivals:''},pending))).toEqual([])
      expect(pending.filter(item=>visibleArrival(item,target.query,[pending[0]]))).toEqual([pending[0]])
      const opened=pending.filter(item=>visibleArrival(item,target.query,pending))
      expect(opened).toEqual(pending.slice(0,100))
      viewed+=opened.length
      pending=pending.filter(row=>!opened.includes(row))
    }
    expect(viewed).toBe(count)
  })
  it.each(['FORGEFLOW-N002','FORGEFLOW-N008','FORGEFLOW-N009','FORGEFLOW-N011','FORGEFLOW-N015','FORGEFLOW-N020'])('%s 仅已展示的本轮记录可读',stage=>{
    const first=arrival(11,stage), second=arrival(12,stage)
    const {query}=arrivalDestination(router,[first,second])
    const record={serialNo:first.serialNo,workorderId:Number(first.workorderId)}
    expect(visibleArrival(first,query,[record])).toBe(true)
    expect(visibleArrival(second,query,[record])).toBe(false)
    for(const patch of [{workorderId:78},{serialNo:'98'},{stageId:11},{attemptNo:3},{stageCode:'OTHER'},{canRead:false}]) {
      expect(visibleArrival(first,query,[{...record,...patch}])).toBe(false)
    }
    expect(visibleArrival({...first,attemptNo:3},query,[record])).toBe(false)
    expect(visibleArrival(first,{...query,arrivalKind:'OTHER'},[record])).toBe(false)
  })
  it('同单多批次和新轮次各自保留，重复轮询不新增，角标仍以单为单位',()=>{
    const first={...arrival(8,'FORGEFLOW-N020'),kind:'LOT_RECEIVE',lotId:'128'}
    const second={...first,lotId:'129'},next={...first,attemptNo:3}
    const pending=new Map([first,second,next,first,second].map(item=>[pendingArrivalKey(item),item]))
    expect(pending.size).toBe(3)
    expect(groupProductionArrivals([...pending.values()],router)[0].items).toHaveLength(1)
    const order={workorderId:8,lots:[{lotId:129,stageId:38,attemptNo:2,actions:['RECEIVE']}]}
    expect([...pending.values()].filter(item=>visibleLotArrival(item,order))).toEqual([second])
  })
  it('实物到站进入订单核对，轮次、权限、批次及接收动作一致后才能确认',()=>{
    const item={...arrival(8,'FORGEFLOW-N020'),kind:'LOT_RECEIVE',lotId:'128'}
    const target=arrivalDestination(router,[item])
    expect(target).toEqual({name:'lots',query:{id:'8',arrivalStage:'38',arrivalAttempt:'2',arrivalLot:'128'}})
    expect(visibleArrival(item,target.query,[item])).toBe(false)
    const lot={stageId:38,attemptNo:2,lotId:128,actions:['RECEIVE']}
    const visible=patch=>visibleLotArrival(item,{workorderId:8,lots:[{...lot,...patch}]})
    expect(visible({})).toBe(true)
    for(const patch of [{lotId:129},{stageId:37},{attemptNo:3},{canRead:false},{actions:['CHECK']}]){
      expect(visible(patch)).toBe(false)
    }
  })
})

describe('生产路线与车间任务按岗位授权', () => {
  it('有看板权限的管理岗位仅保留统一导航，旧路线深链和角色权限仍然有效', () => {
    const board=session([],['badge:progress:board'])
    const manager=session([],['badge:progress:board','mes:route:manage'])
    const reviewer=session([],['badge:flow:rework:approve'])
    const receipt=session(['printing_operator'],['mes:printing:work',receive,'badge:progress:board'])
    const names=s=>navigation(s).map(r=>r.name)
    const installed=s=>{const result=[];installRoutes({hasRoute:()=>false,addRoute:(_,r)=>result.push(r.name)},s);return result}
    expect(names(board)).not.toContain('production-routes')
    expect(installed(board)).toContain('production-routes')
    expect(installed(board)).not.toContain('route-templates')
    expect(names(manager)).toContain('route-templates')
    expect(names(manager)).not.toContain('production-routes')
    expect(names(reviewer)).toContain('production-routes')
    expect(installed(reviewer)).not.toContain('route-templates')
    expect(names(receipt)).toContain('production-routes')
    expect(names(receipt)).not.toContain('route-templates')
  })
  it('受专岗白名单限制的员工不开放督办，普通督办人员和系统管理员保留入口', () => {
    function hasCoordination(s) {
      const names = []
      installRoutes({hasRoute:()=>false,addRoute:(_,r)=>names.push(r.name)},s)
      return names.includes('coordination')
    }
    for (const role of ['shipping_operator','packaging_qc_operator','stamping_operator','stamping_alloy_operator',
      'stamping_other_operator','coloring_operator','printing_operator','mould_intake','plating_operator','plating_manager']) {
      const s = session([role],['*:*:*'])
      expect(hasCoordination(s)).toBe(false)
      expect(loginDestination(s,'/coordination?id=42')).not.toBe('/coordination?id=42')
    }
    expect(hasCoordination(session(['shipping_operator'],['*:*:*'],1))).toBe(true)
    expect(hasCoordination(session(['coordination_member'],[]))).toBe(true)
    expect(loginDestination(session(['coordination_member'],[]),'/coordination?id=42')).toBe('/coordination?id=42')
  })
  it('业务、判责与本单图稿读取权限组合直达客户待办，图稿权限本身不授予该入口', () => {
    for (const work of ['mes:sales:work','mes:service:judge']) {
      expect(loginDestination(session([],[work,'mes:order:artwork:read']),'/')).toBe('/shipping/customers')
    }
    expect(loginDestination(session([],['mes:order:artwork:read']),'/')).not.toBe('/shipping/customers')
  })
  it('出货专岗不轮询无权读取的到站接口，兼任品检及管理员保留原有提醒',()=>{
    expect(canPollArrivals(session(['shipping_operator'],['mes:shipping:work']))).toBe(false)
    expect(canPollArrivals(session(['shipping_operator','packaging_qc_operator'],['mes:packaging-qc:work']))).toBe(true)
    expect(canPollArrivals(session(['shipping_operator'],['*:*:*'],1))).toBe(true)
    expect(canPollArrivals(session(['route_inspector'],[inspector]))).toBe(true)
  })
  it.each(['plating_operator','plating_manager','mould_intake','coloring_operator','stamping_operator',
    'stamping_alloy_operator','stamping_other_operator','shipping_operator'])('%s 有签收权限也不能越过专岗限制', role => {
    const s = session([role],[receive,inspector,'mes:plating:work','mes:mould:intake','mes:coloring:work','mes:stamping:work','mes:shipping:work'])
    const installed = new Map()
    installRoutes({hasRoute:()=>false,addRoute:(_,r)=>installed.set(r.name,r)},s)
    expect(installed.has('production-routes')).toBe(false)
    expect(installed.has('quality')).toBe(true)
    expect(installed.has('workshop')).toBe(true)
    expect(navigation(s).some(r=>r.name==='production-routes')).toBe(false)
    expect(loginDestination(s,'/workshop?scope=mine')).toBe('/workshop?scope=mine')
    expect(loginDestination(s,'/production-routes?id=7')).not.toBe('/production-routes?id=7')
  })
  it.each(['printing_operator','packaging_qc_operator'])('%s 有签收权限才可只读路线并本人签收', role => {
    const work = role === 'printing_operator' ? 'mes:printing:work' : 'mes:packaging-qc:work'
    expect(productionRouteAccess(session([role],[work]))).toBe('')
    const s = session([role],[work,receive])
    expect(productionRouteAccess(s)).toBe('receipts')
    expect(loginDestination(s,'/production-routes?id=7')).toBe('/production-routes?id=7')
  })
  it('遵循后台多岗位优先级和系统管理员例外，保留品检默认入口', () => {
    expect(productionRouteAccess(session(['printing_operator','coloring_operator'],[receive]))).toBe('')
    expect(productionRouteAccess(session(['printing_operator','coloring_operator','shipping_operator'],[receive]))).toBe('receipts')
    expect(productionRouteAccess(session(['plating_manager','printing_operator'],[receive]))).toBe('receipts')
    expect(productionRouteAccess(session(['plating_manager'],['*:*:*'],1))).toBe('work')
    expect(productionRouteAccess(session(['plating_manager'],['*:*:*'],7))).toBe('')
    expect(productionRouteAccess(session(['route_inspector'],[inspector,receive]))).toBe('work')
    expect(loginDestination(session(['route_inspector'],[inspector,receive]),'/')).toBe('/production-routes')
    expect(loginDestination(session(['plating_manager'],['mes:plating:manage']),'/')).toBe('/plating')
    expect(loginDestination(session(['printing_operator'],['mes:printing:work']),'/')).toBe('/printing')
  })
  it('通用员工按授权显示车间任务，开单权限不单独授权', () => {
    for (const permission of [inspector,receive,'mes:pro:workorder:list','badge:progress:board','mes:route:manage',
      'badge:flow:rework:approve','badge:progress:report:any']) {
      expect(navigation(session([],[permission])).find(r=>r.name==='workshop')?.meta.title).toBe('车间任务')
    }
    expect(navigation(session([],['mes:pro:workorder:add'])).some(r=>r.name==='workshop')).toBe(false)
  })
  it('专岗的主管深链回到个人任务，通用生产主管和系统管理员保留筛选',()=>{
    const target='/workshop?view=manage&lane=ISSUE'
    expect(loginDestination(session(['plating_manager'],['mes:route:manage']),target)).toBe('/workshop')
    expect(loginDestination(session(['printing_operator'],[receive]),target)).toBe('/workshop')
    expect(loginDestination(session([],[inspector]),target)).toBe('/workshop')
    expect(loginDestination(session(['route_supervisor'],['mes:route:manage']),target)).toBe(target)
    expect(loginDestination(session(['plating_manager'],['*:*:*'],1),target)).toBe(target)
  })
})

describe('到站提醒仅确认本次品检的匹配工单', () => {
  it.each([['FORGEFLOW-N025','alloy'],['FORGEFLOW-N026','sample']])('%s 单张精确打开详情', async (code,scope) => {
    const item = arrival(2,code), row = order(2,code)
    const selection = inspectionSelection(query([item]))
    expect(selection.scope).toBe(scope)
    const api = vi.fn(async () => ({data:row}))
    const result = await loadInspectionOrders(api,selection)
    expect(api).toHaveBeenCalledOnce()
    expect(api.mock.calls[0][0]).toBe('/mes/routes/orders/2')
    expect(result.current).toBe(row)
    expect(visibleInspection(item,code,result.rows)).toBe(true)
    expect(visibleInspection({...item,attemptNo:3},code,result.rows)).toBe(false)
  })
  it('两岗分组，未授权的按钮说明原因，不误跳首页', () => {
    const router = {hasRoute:name=>name==='home'}
    const groups = groupProductionArrivals([arrival(2),arrival(3),arrival(2,'FORGEFLOW-N026')],router)
    expect(groups.map(g=>g.items.length)).toEqual([2,1])
    expect(groups[0].reason).toContain('权限')
    expect(arrivalDestination(router,groups[0].items)).toBeNull()
    expect(arrivalDestination({hasRoute:()=>true},[arrival(4,'FORGEFLOW-N008')]).name).toBe('plating')
  })
  it('多张按流水号、订单和轮次取交集，漏项保留反馈', async () => {
    const selection = inspectionSelection(query([arrival(2),arrival(3),arrival(4)]))
    const result = await loadInspectionOrders(async () => ({data:[order(5),order(3),order(2),{...order(4),attemptNo:3}]}),selection)
    expect(result.rows.map(r=>r.workorderId)).toEqual([2,3])
    expect(result.current).toBeNull()
    expect(result.missing).toEqual(['430004'])
  })
  it('车间任务只提供流水号时先精确查出订单，再打开对应详情', async () => {
    const api = vi.fn(async path => ({data:path.endsWith('orders') ? [order(22),order(2)] : order(2)}))
    const result = await loadInspectionOrders(api,inspectionSelection({scope:'alloy',arrivals:'430002'}))
    expect(api.mock.calls[0][1].query).toEqual({scope:'alloy',search:'430002'})
    expect(result.current.workorderId).toBe(2)
  })
  it('列表达上限时按流水号回查，不漏较早到站的工单', async () => {
    const api = vi.fn(async (_,options) => ({data:options.query.search ? [order(3)] : Array.from({length:100},(_,i) => order(i+10))}))
    const {rows} = await loadInspectionOrders(api,inspectionSelection(query([arrival(10),arrival(3)])))
    expect(rows.map(row=>row.workorderId)).toEqual([10,3])
    expect(api).toHaveBeenCalledTimes(2)
  })
  it.each([{state:'DONE'},{flowStatus:'CLOSED'},{attemptNo:3},{code:'FORGEFLOW-N026'},{serialNo:430022},{workorderId:4}])('已处理、换岗或不匹配不会打开错误工单 %o',async changed => {
    const result = await loadInspectionOrders(async () => ({data:{...order(2),...changed}}),inspectionSelection(query([arrival(2)])))
    expect(result.current).toBeFalsy()
    expect(result.missing).toEqual(['430002'])
  })
  it.each([{id:'3'},{scope:'sample'},{arrivals:['430002']},{arrivalWorkorders:'2,3'},{arrivalSteps:'0.1'},{id:'../2'}])('拒绝不完整或有歧义的定位参数 %o', changed => {
    expect(()=>inspectionSelection({...query([arrival(2)]),...changed})).toThrow('定位信息')
  })
})
