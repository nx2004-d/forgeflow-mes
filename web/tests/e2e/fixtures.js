export const makeOrder=()=>({
  workorderId:100,orderNo:'WO-FIXTURE-100',flowId:10,flowStatus:'ACTIVE',version:0,currentStageId:1,
  qrPayload:'https://mes.example.test/scan/upload?orderNo=WO-FIXTURE-100',progressPercent:0,quantitySpecified:false,
  createdAt:'2026-10-24 09:00:00',updatedAt:'2026-10-24 09:00:00',
  stages:[1,2,3,4].map((id,i)=>({stageId:id,seqNo:id,workshopId:210+id,workshopNameSnapshot:['制模','胚件','上色','包装'][i],stageStatus:i?'BLOCKED':'WAIT_RECEIVE',attemptNo:1,receivedAt:null,completedAt:null}))
})
export async function backend(page,options={}){
  const state={order:makeOrder(),events:[{eventId:1,eventType:'ORDER_CREATED',toStatus:'CONFIRMED',actorUserId:1,source:'SYSTEM',createdAt:'2026-10-24 09:00:00'}],requests:[],createBodies:[],actionBodies:[],created:0,conflict:!!options.conflict,loss:!!options.loss,roleBody:null,userBody:null,departmentBody:null,printingMovementRequired:false,sampleReportRequired:false}
  const update=()=>{state.order.currentStage=state.order.stages.find(s=>s.stageId===state.order.currentStageId)||null;state.order.progressPercent=state.order.stages.filter(s=>s.stageStatus==='DONE').length*25}
  update()
  const perms=options.permissions||['*:*:*']
  const management=()=>({workorderId:100,serialNo:'100001',orderNo:state.order.orderNo,qrPayload:state.order.qrPayload,dataVersion:state.dataVersion||0,legacy:false,productionSheetVersion:'A4-P-v1',productionSheet:state.sheet||{designNo:'FIXTURE-DRAWING',productName:'测试产品',platingRequirements:'镍'},orderInfo:state.info||{purchaseOrderNo:'PO-TEST',remark:'内部备注'},permissions:perms.includes('*:*:*')?['mes:pro:workorder:edit','mes:order:edit:production','mes:order:print','mes:order:artwork:read','mes:order:artwork:upload','mes:order:artwork:download','mes:order:artwork:remove','mes:order:finance:read','mes:order:finance:edit']:perms,artworks:[],flowStatus:state.order.flowStatus})
  const allowed=()=>options.readonly?[]:state.order.flowStatus==='WAIT_CLOSE'?['CLOSE']:state.order.flowStatus==='ON_HOLD'?['RESOLVE_REWORK','CANCEL']:state.order.flowStatus!=='ACTIVE'?[]:state.order.currentStage.stageStatus==='WAIT_RECEIVE'?['RECEIVE_START','CANCEL']:['COMPLETE','REQUEST_REWORK','CANCEL']
  await page.route('**/prod-api/**',async route=>{
    const req=route.request(),url=new URL(req.url()),path=url.pathname.replace('/prod-api',''),method=req.method(),body=req.postDataJSON()
    state.requests.push({path,method,body,authorization:req.headers().authorization})
    const reply=(data)=>route.fulfill({json:data})
    const success=(data)=>reply({code:200,data})
    if(path==='/captchaImage')return reply({code:200,captchaEnabled:false})
    if(path==='/login')return reply({code:200,token:'fixture-token'})
    if(path==='/getInfo')return reply({code:200,user:{userId:7,userName:'fixture',nickName:options.nickname || '测试管理员'},roles:options.roles || ['fixture'],permissions:perms})
    if(path==='/getRouters')return success([{path:'/unknown-legacy-tool',component:'tool/gen/index'}])
    if(path==='/logout')return success(null)
    if(method==='GET' && /^\/mes\/stage-handoffs\/orders\/\d+$/.test(path))return success({orderId:Number(path.split('/').at(-1)),enabled:false,stages:[]})
    if(path==='/mes/orders/execution/options')return success({sales:[{userId:12,name:'测试业务员'}],mould:[{userId:23,name:'测试刻模员'}]})
    if(path==='/mes/orders/execution/preview')return success({phase:body.execution.sample?'SAMPLE':'BULK',
      issues:['请核对工序并补充黑白稿'],route:[{code:'FORGEFLOW-N001',name:'黑白稿核对'},{code:'FORGEFLOW-N021',name:'出货'}]})
    if(path==='/mes/orders'&&method==='POST'){
      state.createBodies.push(body);if(!state.created)state.created++
      state.sheet=body.productionSheet;state.info=body.orderInfo
      if(state.loss){state.loss=false;return route.abort('connectionreset')}
      return success(management())
    }
    if(path==='/mes/orders')return success({rows:[{...management().productionSheet,...management().orderInfo,workorderId:100,serialNo:'100001',orderNo:state.order.orderNo,flowStatus:state.order.flowStatus}],total:1})
    if(path==='/mes/orders/100'&&method==='PATCH'){state.dataVersion=(state.dataVersion||0)+1;state.sheet={...management().productionSheet,...body.productionSheet};state.info={...management().orderInfo,...body.orderInfo};return success({workorderId:100,dataVersion:state.dataVersion})}
    if(path==='/mes/orders/100'||path==='/mes/orders/100/production-sheet'||path==='/mes/orders/resolve')return success(management())
    if(path==='/mes/orders/100/finance')return success({financeVersion:0})
    if(path==='/badge/flow/orders'&&method==='POST'){
      state.createBodies.push(body)
      if(!state.created)state.created++
      if(state.loss){state.loss=false;return route.abort('connectionreset')}
      return success(state.order)
    }
    if(['/badge/flow/orders','/badge/flow/board','/badge/flow/my/queue'].includes(path))return success({rows:[state.order],total:1})
    if(path==='/badge/flow/resolve')return success({order:state.order,allowedActions:allowed(),expectedVersion:state.order.version,printingMovementRequired:state.printingMovementRequired===true,sampleReportRequired:state.sampleReportRequired===true})
    if(path==='/badge/flow/orders/999/allowed-actions')return reply({code:404,msg:'旧订单'})
    if(path==='/badge/flow/orders/100/allowed-actions')return success({order:state.order,allowedActions:allowed(),qualityConfirmation:state.qualityConfirmation===true,expectedVersion:state.order.version,printingMovementRequired:state.printingMovementRequired===true,sampleReportRequired:state.sampleReportRequired===true})
    if(path.endsWith('/timeline'))return success(state.events)
    if(path.startsWith('/badge/flow/')&&method==='POST'){
      state.actionBodies.push({path,body})
      if(state.conflict){state.conflict=false;state.order.version++;return reply({code:409,msg:'版本冲突'})}
      const action=path.split('/').at(-1)
      if(body.expectedVersion!==state.order.version)return reply({code:409,msg:'版本冲突'})
      const stage=state.order.currentStage,previousStageStatus=stage?.stageStatus,previousFlowStatus=state.order.flowStatus
      if(action==='receive-start'){stage.stageStatus='IN_PROGRESS';stage.receivedAt='2026-10-24 10:00:00'}
      if(action==='complete'){
        stage.stageStatus='DONE';stage.completedAt='2026-10-24 10:00:00'
        const next=state.order.stages.find(s=>s.seqNo===stage.seqNo+1)
        if(next){next.stageStatus='WAIT_RECEIVE';state.order.currentStageId=next.stageId}else{state.order.flowStatus='WAIT_CLOSE';state.order.currentStageId=null}
      }
      if(action==='request-rework'){stage.stageStatus='REWORK_HOLD';state.order.flowStatus='ON_HOLD'}
      if(action==='resolve-rework'){
        state.order.flowStatus='ACTIVE';state.order.currentStageId=body.targetStageId
        for(const s of state.order.stages)if(s.stageId>=body.targetStageId){s.stageStatus=s.stageId===body.targetStageId?'WAIT_RECEIVE':'BLOCKED';s.attemptNo++}
      }
      if(action==='close')state.order.flowStatus='CLOSED'
      if(action==='cancel'){state.order.flowStatus='CANCELED';state.order.currentStageId=null;for(const s of state.order.stages)if(s.stageStatus!=='DONE')s.stageStatus='CANCELED'}
      state.order.version++;state.order.updatedAt='2026-10-24 10:00:00';update()
      const eventTypes={'receive-start':'RECEIVED_STARTED',complete:'STAGE_COMPLETED','request-rework':'REWORK_REQUESTED','resolve-rework':'REWORK_APPROVED',close:'ORDER_CLOSED',cancel:'ORDER_CANCELED'}
      const stageEvent=['receive-start','complete','request-rework'].includes(action)
      state.events.push({eventId:state.events.length+1,eventType:eventTypes[action],stageId:stageEvent?stage.stageId:null,attemptNo:stageEvent?stage.attemptNo:null,fromStatus:stageEvent?previousStageStatus:previousFlowStatus,toStatus:stageEvent?stage.stageStatus:state.order.flowStatus,remark:body.remark,actorUserId:7,source:'AUTHENTICATED_API',createdAt:'2026-10-24 10:00:00'})
      return success({workorderId:100,version:state.order.version,operationId:body.operationId,flowStatus:state.order.flowStatus,currentStageId:state.order.currentStageId})
    }
    if(path==='/mes/pro/workorder/list')return reply({code:200,rows:[{workorderId:999,workorderCode:'OLD-999',workorderName:'旧订单',status:'FINISHED'}],total:1})
    if(path==='/mes/pro/workorder/999')return success({workorderId:999,workorderCode:'OLD-999',workorderName:'旧订单',quantity:12,status:'FINISHED'})
    if(path==='/mes/md/workshop/list')return reply({code:200,rows:[{workshopId:211,workshopCode:'MOLD',workshopName:'制模',attr3:10,enableFlag:'Y'}],total:1})
    if(path==='/mes/md/workshop/listAll')return success([{workshopId:211,workshopName:'制模'},{workshopId:212,workshopName:'胚件'}])
    if(path==='/mes/md/workshop/211')return success({workshopId:211,workshopCode:'MOLD',workshopName:'制模',attr3:10,enableFlag:'Y',remark:'keep'})
    if(path==='/mes/md/workshop'&&method==='PUT'){state.departmentBody=body;return success(1)}
    if(path==='/system/user/list')return reply({code:200,rows:[{userId:8,userName:'worker',nickName:'员工',productionDeptIds:[211],status:'0'}],total:1})
    if(path==='/system/user/8')return reply({code:200,data:{userId:8,userName:'worker',nickName:'员工',productionDeptIds:[211],deptId:103,status:'0',email:'fixture@example.test'},roleIds:[2],postIds:[9],roles:[{roleId:2,roleName:'生产员工',status:'0'}]})
    if(path==='/system/user'&&method==='PUT'){state.userBody=body;return success(1)}
    if(path==='/system/role/list')return reply({code:200,rows:[{roleId:2,roleName:'生产员工',roleKey:'production',status:'0'}],total:1})
    if(path==='/system/role/2')return success({roleId:2,roleName:'生产员工',roleKey:'production',roleSort:1,status:'0',menuCheckStrictly:true,dataScope:'2',deptIds:[103]})
    if(path==='/system/menu/roleMenuTreeselect/2')return reply({code:200,checkedKeys:[11,99],menus:[{id:10,label:'工单',children:[{id:11,label:'流转接单'},{id:12,label:'确认关单'}]},{id:99,label:'保留的旧模块权限'}]})
    if(path==='/system/role'&&method==='PUT'){state.roleBody=body;return success(1)}
    if(path==='/mes/order-dict/options')return success({"version": "fixture-1", "categories": [{"code": "order_type", "name": "类型", "targetField": "businessOrderType", "fieldLabel": "类型", "sortOrder": 20, "items": [{"id": 101, "zh": "新订", "en": "new order", "aliases": ["New"], "groupName": "", "sortOrder": 10, "enabled": true}]}, {"code": "usage", "name": "用途", "targetField": "productName", "fieldLabel": "产品", "sortOrder": 30, "items": [{"id": 102, "zh": "徽章", "en": "badge", "aliases": ["金属徽章"], "groupName": "", "sortOrder": 10, "enabled": true}]}, {"code": "process", "name": "工艺", "targetField": "processRequirements", "fieldLabel": "工艺", "sortOrder": 40, "items": [{"id": 103, "zh": "烤漆", "en": "soft enamel", "aliases": [], "groupName": "基础工艺", "sortOrder": 10, "enabled": true}, {"id": 104, "zh": "仿珐琅", "en": "hard enamel", "aliases": [], "groupName": "基础工艺", "sortOrder": 20, "enabled": true}, {"id": 105, "zh": "加印刷", "en": "printing", "aliases": ["印刷", "丝印", "移印"], "groupName": "表面处理", "sortOrder": 30, "enabled": true}, {"id": 106, "zh": "加波丽", "en": "epoxy", "aliases": ["波丽"], "groupName": "表面处理", "sortOrder": 40, "enabled": true}]}, {"code": "packaging", "name": "包装", "targetField": "packagingRequirements", "fieldLabel": "包装", "sortOrder": 60, "items": [{"id": 107, "zh": "标准袋", "en": "standard bag", "aliases": ["小塑料袋"], "groupName": "袋类", "sortOrder": 10, "enabled": true}]}, {"code": "customer", "name": "客户", "targetField": "clientCode", "fieldLabel": "客户", "sortOrder": 70, "items": [{"id": 108, "zh": "测试客户", "customerNumber": "508", "en": "", "aliases": [], "groupName": "", "sortOrder": 10, "enabled": true}, {"id": 109, "zh": "870042", "customerNumber": "870042", "en": "", "aliases": [], "groupName": "", "sortOrder": 20, "enabled": true}, {"id": 130, "zh": "无编号客户", "en": "", "aliases": [], "groupName": "", "sortOrder": 30, "enabled": true}]}, {"code": "size", "name": "尺寸", "targetField": "sizeDescription", "fieldLabel": "尺寸", "sortOrder": 100, "items": [{"id": 110, "zh": "圆", "en": "round", "aliases": ["圆形"], "groupName": "", "sortOrder": 10, "enabled": true}, {"id": 111, "zh": "上下", "en": "top and bottom", "aliases": [], "groupName": "", "sortOrder": 20, "enabled": true}]}, {"code": "material", "name": "材料", "targetField": "materialDescription", "fieldLabel": "材料", "sortOrder": 110, "items": [{"id": 112, "zh": "铁", "en": "iron", "aliases": ["不锈铁"], "groupName": "", "sortOrder": 10, "enabled": true}, {"id": 113, "zh": "铜", "en": "copper", "aliases": ["红铜", "黄铜"], "groupName": "铜类", "sortOrder": 20, "enabled": true}, {"id": 114, "zh": "铝", "en": "aluminum", "aliases": ["铝合金"], "groupName": "", "sortOrder": 30, "enabled": true}, {"id": 115, "zh": "锌合金", "en": "zinc alloy", "aliases": [], "groupName": "", "sortOrder": 40, "enabled": true}, {"id": 116, "zh": "压合金", "en": "alloy", "aliases": [], "groupName": "", "sortOrder": 50, "enabled": true}]}, {"code": "thickness", "name": "厚度", "targetField": "thicknessDescription", "fieldLabel": "厚度", "sortOrder": 120, "items": [{"id": 117, "zh": "2", "en": "", "aliases": [], "groupName": "常用", "sortOrder": 10, "enabled": true}, {"id": 118, "zh": "1.2", "en": "", "aliases": [], "groupName": "常用", "sortOrder": 20, "enabled": true}]}, {"code": "back", "name": "背模", "targetField": "backRequirements", "fieldLabel": "背面", "sortOrder": 130, "items": [{"id": 119, "zh": "整版背字", "en": "full backstamp", "aliases": ["背字"], "groupName": "文字图案", "sortOrder": 10, "enabled": true}]}, {"code": "accessory", "name": "配件", "targetField": "accessoryRequirements", "fieldLabel": "配件", "sortOrder": 140, "items": [{"id": 120, "zh": "8mm针", "en": "8mm nail", "aliases": ["刺马针"], "groupName": "针类", "sortOrder": 10, "enabled": true}, {"id": 121, "zh": "蝴蝶扣", "en": "butterfly clutch", "aliases": ["蝴蝶帽"], "groupName": "帽/扣类", "sortOrder": 20, "enabled": true}]}, {"code": "polishing", "name": "抛光", "targetField": "polishingRequirements", "fieldLabel": "抛光", "sortOrder": 170, "items": [{"id": 122, "zh": "全面", "en": "all sides", "aliases": [], "groupName": "", "sortOrder": 10, "enabled": true}]}, {"code": "plating", "name": "电镀", "targetField": "platingRequirements", "fieldLabel": "电镀", "sortOrder": 180, "items": [{"id": 123, "zh": "金", "en": "gold", "aliases": ["镀金"], "groupName": "电镀", "sortOrder": 10, "enabled": true}, {"id": 124, "zh": "镍", "en": "nickel", "aliases": ["镀镍"], "groupName": "电镀", "sortOrder": 20, "enabled": true}, {"id": 125, "zh": "雾金", "en": "matte gold", "aliases": [], "groupName": "电镀", "sortOrder": 30, "enabled": true}]}, {"code": "packaging_accessory", "name": "包装配件", "targetField": "accessoryRequirements", "fieldLabel": "配件", "sortOrder": 210, "items": [{"id": 126, "zh": "黑帽", "en": "black rubber clutch", "aliases": ["橡胶帽"], "groupName": "帽/扣类", "sortOrder": 10, "enabled": true}, {"id": 127, "zh": "黄帽", "en": "yellow rubber clutch", "aliases": ["橡胶帽"], "groupName": "帽/扣类", "sortOrder": 20, "enabled": true}]}, {"code": "instructions", "name": "说明", "targetField": "productionInstructions", "fieldLabel": "说明", "sortOrder": 220, "items": [{"id": 128, "zh": "刻编号和网址", "en": "Numbering and URL", "aliases": [], "groupName": "刻字", "sortOrder": 10, "enabled": true}, {"id": 129, "zh": "出UPS", "en": "ship by UPS", "aliases": [], "groupName": "物流规格", "sortOrder": 20, "enabled": true}]}]})
    return reply({code:404,msg:'Unmocked '+method+' '+path})
  })
  return state
}
export async function fillIdentity(page,serial='100001'){
  await page.getByLabel('生产流水号',{exact:true}).fill(serial)
  await page.getByLabel('业务员',{exact:true}).selectOption('12')
}
export async function login(page,path='/'){
  await page.goto('/login?redirect='+encodeURIComponent(path))
  await page.getByRole('textbox',{name:'账号',exact:true}).fill('fixture')
  await page.getByLabel('密码',{exact:true}).fill('fixture-password')
  await page.getByRole('button',{name:'登录',exact:true}).click()
  await page.waitForURL(url=>url.pathname!=='/login')
}
