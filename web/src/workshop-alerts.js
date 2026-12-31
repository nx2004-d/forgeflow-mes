// The server measures production, paused and waiting time independently.
export const alertEndpoint='/mes/workshop/alerts'
export const alertKinds={
  RECEIVE:'待接收',PRODUCE:'待生产',WORKING:'生产中',INSPECT:'待质检',HANDOVER:'待交接',OUTSIDE:'在外加工',
  CONFIRM:'等待确认',DIFFERENCE:'收货差异',PROVISIONAL:'待补报',DEFECT:'质量问题',REWORK:'返工',
  APPROVAL:'待审批',SHORTAGE:'短缺',PAUSE:'暂停',CHANGE:'变更',AFTER_SALES:'售后',POLICY:'工序时限',DEADLINE:'预计完成时间'
}
export const alertStates={WAITING:'待处理',PROCESSING:'处理中',RESOLVED:'已解决'}
export const alertLevels={OPERATOR:'操作员',DEPARTMENT:'部门主管',CHIEF:'生产总主管'}
export const alertRisks={TODAY:'今日交付',OVERDUE:'交期已逾期'}
export const alertActions={policy:'设置工序时限',deadline:'调整预计完成',pause:'整单暂停',resume:'整单恢复'}

export function formatSeconds(seconds){
  if(!Number.isSafeInteger(seconds) || seconds<0)return '—'
  const h=Math.floor(seconds/3600),m=Math.floor(seconds%3600/60),s=seconds%60
  return (h?h+'小时':'')+(m?m+'分':'')+(s||!seconds?s+'秒':'')
}
function minutes(value){
  if(!/^[1-9]\d*$/.test(String(value)) || Number(value)>2147483647)throw new Error('请填写 1 到 2147483647 之间的整分钟数。')
  return Number(value)
}
export function alertQuery(filters){
  const query={scope:filters.scope==='HISTORY'?'HISTORY':'OPEN',page:filters.page||1}
  if(filters.notice)query.notice=true
  for(const key of ['search','code','kind','owner','risk']){
    const text=String(filters[key]??'').trim()
    if(text)query[key]=text
  }
  if(query.search && !/^\d{1,18}$/.test(query.search))throw new Error('请填写完整生产流水号，最多 18 位数字。')
  if(String(filters.minMinutes??'').trim())query.minMinutes=String(filters.minMinutes)==='0'?0:minutes(filters.minMinutes)
  return query
}
const validId=value=>Number.isSafeInteger(value) && value>0
export function alertLink(row,hasRoute){
  if(!validId(row.workorderId))return null
  if(row.source==='LOT' && hasRoute('lots'))return {name:'lots',query:{id:row.workorderId}}
  if(row.source==='ORDER' && row.code==='FORGEFLOW-N021' && row.kind==='HANDOVER' && hasRoute('shipping') && /^\d{1,18}$/.test(row.serialNo))
    return {name:'shipping',query:{search:row.serialNo}}
  if(row.source==='ORDER' && hasRoute('order'))return {name:'order',params:{id:row.workorderId}}
  const name=row.source==='SAMPLE'?'samples':row.source==='CUSTOMER'?'shipping-customers':''
  return name && hasRoute(name) && /^\d{1,18}$/.test(row.serialNo)?{name,query:{search:row.serialNo}}:null
}
function deadline(value){
  const text=String(value||'').replace(' ','T')
  const date=new Date(text+'Z')
  if(!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(text) || Number.isNaN(date.getTime()) || date.toISOString().slice(0,16)!==text)
    throw new Error('请填写有效的北京时间，或选择恢复默认时限。')
  return text.replace('T',' ')
}
export function alertRequest(action,target,draft){
  if(!Number.isSafeInteger(target?.version) || target.version<0)throw new Error('请刷新获取最新版本。')
  const fields={expectedVersion:target.version,reason:String(draft.reason||'').trim()}
  let url=alertEndpoint+'/policy'
  if(action==='policy'){
    fields.code=target.code
    fields.operatorMinutes=minutes(draft.operatorMinutes)
    fields.departmentMinutes=minutes(draft.departmentMinutes)
    fields.chiefMinutes=minutes(draft.chiefMinutes)
    if(fields.departmentMinutes<=fields.operatorMinutes || fields.chiefMinutes<=fields.departmentMinutes)
      throw new Error('操作员、部门主管、总主管的累计分钟数需依次增加。')
  }else{
    const permission={deadline:'canAdjust',pause:'canPause',resume:'canResume'}[action]
    if(target[permission]!==true || !validId(target.workorderId))throw new Error('此事项已不能办理，请刷新。')
    url=alertEndpoint+'/orders/'+target.workorderId+'/'+action
    if(action==='deadline'){
      if(!validId(target.stageId) || !validId(target.attemptNo))throw new Error('工序或轮次缺失，请刷新。')
      fields.stageId=target.stageId
      fields.attemptNo=target.attemptNo
      fields.dueAt=draft.reset?null:deadline(draft.dueAt)
    }
  }
  if(!fields.reason || fields.reason.length>300)throw new Error('请填写原因，最多 300 字。')
  return {url,fields}
}
