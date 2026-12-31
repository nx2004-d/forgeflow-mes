package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import java.security.MessageDigest;
import org.springframework.security.crypto.codec.Hex;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/mes/operations")
@PreAuthorize("isAuthenticated()")
public class OperationsController {
    private final JdbcTemplate db;
    private final OperationsCapacity capacity;
    private final OperationsCost costs;
    private final OrderAccess access;
    private final OperationsInsightService insights;
    private static final String NOW=WorkshopTime.NOW;
    private static final String TODAY=WorkshopTime.TODAY;
    static final List<String> SPECIALISTS=Collections.unmodifiableList(Arrays.asList("stamping_operator","stamping_alloy_operator",
        "stamping_other_operator","packaging_qc_operator","shipping_operator","coloring_operator","printing_operator",
        "plating_operator","plating_manager","mould_intake"));

    public OperationsController(JdbcTemplate db,OrderAccess access,OperationsInsightService insights) {
        this.db=db;this.access=access;this.insights=insights;this.capacity=new OperationsCapacity(db);
        this.costs=new OperationsCost(db);
    }

    static boolean manager() {
        com.forgeflow.common.core.domain.model.LoginUser user=SecurityUtils.getLoginUser();
        if(SecurityUtils.isAdmin(user.getUserId()))return true;
        if(user.getPermissions()==null || !user.getPermissions().contains("mes:route:manage")
                || user.getUser()==null || user.getUser().getRoles()==null)return false;
        return !user.getUser().getRoles().isEmpty() &&
            user.getUser().getRoles().stream().noneMatch(r->SPECIALISTS.contains(r.getRoleKey()));
    }

    private long planner(long id) {
        if(!manager())throw new ServiceException("请由有本单权限的生产主管确认",403);
        if(!SecurityUtils.isAdmin(SecurityUtils.getUserId()))access.read(id);
        if(com.forgeflow.mes.order.routing.PartialRework.child(db,id))throw conflict("请通过原订单办理生产统筹");
        return SecurityUtils.getUserId();
    }

    @GetMapping("/orders/{id}/planning")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AjaxResult planning(@PathVariable long id) {
        planner(id);
        return AjaxResult.success(insights.planning(id));
    }

    @GetMapping("/orders/{id}/availability")
    @Transactional(readOnly=true)
    public AjaxResult availability(@PathVariable long id,@RequestParam String day) {
        planner(id);
        List<Map<String,Object>> rows=capacity.available(date(day).toString());
        rows.forEach(r->{r.remove("owner");r.remove("calendarVersion");});
        return AjaxResult.success(Collections.singletonMap("resources",rows));
    }

    private static long admin() {
        Long actor=SecurityUtils.getUserId();
        if(!SecurityUtils.isAdmin(actor))throw new ServiceException("仅管理员可操作生产统筹",403);
        return actor;
    }

    private static final String KIT=" LEFT JOIN (SELECT workorder_id,COUNT(*) AS items,"
        +"SUM(confirmed_qty<required_qty) AS shortages,SUM(confirmed_qty IS NULL) AS unknowns,"
        +"SUM(substitution_status='PENDING') AS pending,IF(COUNT(actual_cost)=COUNT(*),SUM(actual_cost),NULL) AS materialCost,"
        +"SUM(actual_cost) AS knownMaterial FROM mes_order_kitting GROUP BY workorder_id) k ON k.workorder_id=w.workorder_id";
    private static final String FROM=" FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
        +" LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.workorder_id=w.workorder_id"+KIT;
    private static final String ACTIVE="w.status NOT IN ('CANCELED','HISTORICAL_UNACTIVATED','FINISHED')"
        +" AND f.flow_status NOT IN ('CLOSED','CANCELED')";
    private static final String CUSTOMER_ORDER="NOT EXISTS(SELECT 1 FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id AND b.parent_order_id IS NOT NULL)";
    private static final String FIELDS="SELECT w.workorder_id AS id,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo,"
        +"w.product_name AS productName,w.status,IF(w.quantity_specified=1,w.quantity,NULL) AS quantity,"
        +"DATE_FORMAT(w.request_date,'%Y-%m-%d') AS dueDate,DATEDIFF(w.request_date,"+TODAY+") AS daysLeft,"
        +"f.flow_status AS flowStatus,s.workshop_name_snapshot AS currentStage,"
        +"k.items,k.shortages,k.unknowns,k.pending,CAST(k.materialCost AS CHAR) AS materialCost,CAST(k.knownMaterial AS CHAR) AS knownMaterial,"
        +"(SELECT COUNT(*) FROM pro_workorder_bom bom WHERE bom.workorder_id=w.workorder_id AND NOT EXISTS"
        +" (SELECT 1 FROM mes_order_kitting mat WHERE mat.workorder_id=w.workorder_id AND mat.bom_line_id=bom.line_id)) AS missingBom,"
        +"(SELECT COUNT(*) FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id AND x.status='PENDING') AS issues,"
        +"(SELECT MAX(b.work_day) FROM mes_ops_booking b WHERE b.workorder_id=w.workorder_id AND b.void_at IS NULL) AS lastPlan,"
        +"(SELECT CAST(SUM(ROUND(c.units*c.unit_price,2)) AS CHAR) FROM mes_ops_cost c WHERE c.workorder_id=w.workorder_id AND c.void_at IS NULL) AS extraCost";

    @GetMapping("/orders")
    public AjaxResult orders(@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="1") int page,
                             @RequestParam(required=false) String dateFrom,@RequestParam(required=false) String dateTo) {
        admin();
        String q=search.trim();
        if(q.length()>80||page<1||page>100000)throw bad("请核对查询条件");
        String where=" WHERE "+CUSTOMER_ORDER+" AND "+(q.isEmpty()?ACTIVE:
            "(LOCATE(?,w.workorder_code)>0 OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 OR LOCATE(?,w.product_name)>0)");
        List<Object> binds=new ArrayList<>();
        if(!q.isEmpty())Collections.addAll(binds,q,q,q);
        where+=BusinessDateRange.parse(dateFrom,dateTo).dates("w.order_date",binds);
        Object[] params=binds.toArray();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("total",db.queryForObject("SELECT COUNT(*)"+FROM+where,Long.class,params));
        result.put("rows",db.queryForList(FIELDS+FROM+where+" ORDER BY w.request_date IS NULL,w.request_date,"
            +"CASE WHEN k.shortages>0 THEN 0 WHEN k.items IS NULL OR k.unknowns>0 OR k.pending>0 THEN 1 ELSE 2 END,"
            +"w.workorder_id DESC LIMIT 25 OFFSET "+((page-1)*25),params));
        result.put("summary",db.queryForMap("SELECT COUNT(*) AS active,COUNT(CASE WHEN w.request_date<"+TODAY+" THEN 1 END) AS late,"
            +"COUNT(CASE WHEN w.request_date IS NULL THEN 1 END) AS undated,COUNT(CASE WHEN k.shortages>0 THEN 1 END) AS shortOrders,"
            +"COUNT(CASE WHEN k.items IS NULL OR k.unknowns>0 OR k.pending>0 OR EXISTS (SELECT 1 FROM pro_workorder_bom bom"
            +" WHERE bom.workorder_id=w.workorder_id AND NOT EXISTS(SELECT 1 FROM mes_order_kitting mat WHERE mat.workorder_id=w.workorder_id"
            +" AND mat.bom_line_id=bom.line_id)) THEN 1 END) AS unchecked"+FROM+" WHERE "+CUSTOMER_ORDER+" AND "+ACTIVE));
        return AjaxResult.success(result);
    }

    private static final String FILES="SELECT 'ART' AS kind,a.artwork_id AS fileId,a.sha256,a.original_name AS name,"
        +"a.created_at AS uploaded FROM pro_workorder_artwork a WHERE a.workorder_id=? AND a.status='READY'"
        +" AND COALESCE(a.caption,'')<>'进度识别照片' UNION ALL SELECT 'MOULD',p.photo_id,p.sha256,p.original_name,p.created_at"
        +" FROM badge_order_stage_photo p JOIN badge_order_stage s ON p.stage_id=s.stage_id AND p.workorder_id=s.workorder_id"
        +" WHERE p.workorder_id=? AND s.workshop_code_snapshot='FORGEFLOW-N002' AND s.seq_no>0 AND p.attempt_no=s.attempt_no"
        +StagePhotoService.VISIBLE_STAGE_PHOTO;
    private static final String BOOKING="SELECT b.id,b.resource_id AS resourceId,r.code,r.name,b.minutes_used AS minutes,"
        +"DATE_FORMAT(b.work_day,'%Y-%m-%d') AS workDay,b.workorder_id AS orderId,w.serial_no AS serialNo,"
        +"s.workshop_name_snapshot AS stageName,b.quantity,b.attempt_no AS attempt,b.note,b.void_at AS voidAt,b.void_reason AS voidReason,"
        +"b.created_at AS createdAt,b.created_by AS actor FROM mes_ops_booking b JOIN mes_ops_resource r ON b.resource_id=r.id"
        +" LEFT JOIN pro_workorder w ON w.workorder_id=b.workorder_id LEFT JOIN badge_order_stage s ON s.stage_id=b.stage_id";
    @GetMapping("/orders/{id}")
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public AjaxResult detail(@PathVariable long id) {
        admin();
        List<Map<String,Object>> orders=db.queryForList(FIELDS+FROM+" WHERE w.workorder_id=? AND "+CUSTOMER_ORDER,id);
        if(orders.isEmpty())throw new ServiceException("未找到工单",404);
        Map<String,Object> row=orders.get(0);
        row.put("stages",db.queryForList("SELECT s.stage_id AS id,s.workshop_name_snapshot AS name,s.stage_status AS status,"
            +"s.attempt_no AS attempt,COALESCE((SELECT SUM(b.quantity) FROM mes_ops_booking b WHERE b.stage_id=s.stage_id"
            +" AND b.attempt_no=s.attempt_no AND b.void_at IS NULL),0) AS planned FROM badge_order_stage s"
            +" WHERE s.workorder_id=? AND s.seq_no>0 ORDER BY s.seq_no",id));
        row.put("plans",db.queryForList(BOOKING+" WHERE b.workorder_id=? ORDER BY b.work_day DESC,b.id DESC",id));
        costs.attach(id,row);
        row.put("files",db.queryForList(FILES,id,id));
        row.put("versions",db.queryForList("SELECT id,kind,file_id AS fileId,sha256,batch_scope AS batchScope,note,created_by AS actor,"
            +"created_at AS createdAt FROM mes_ops_version WHERE workorder_id=? ORDER BY id DESC",id));
        row.put("packs",db.queryForList("SELECT batch_no AS batch,actual_quantity AS quantity,photo_pass AND quantity_pass AS passed FROM mes_packaging_qc_batch"
            +" WHERE workorder_id=? AND source_batch_id IS NULL ORDER BY batch_id",id));
        return AjaxResult.success(row);
    }

    @GetMapping("/calendar")
    @Transactional(readOnly=true)
    public AjaxResult calendar(@RequestParam String day) {
        admin();
        String date=date(day).toString();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("resources",capacity.available(date));
        result.put("bookings",db.queryForList(BOOKING+" WHERE b.work_day=? ORDER BY r.code,b.id",date));
        result.put("legacy",db.queryForList("SELECT machinery_code AS code,machinery_name AS name,status FROM dv_machinery ORDER BY machinery_code"));
        return AjaxResult.success(result);
    }

    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    public AjaxResult duplicate() { return AjaxResult.error(409,"编号已登记，请刷新核对原记录"); }

    private static ServiceException bad(String message){return new ServiceException(message,400);}
    private static ServiceException conflict(String message){return new ServiceException(message,409);}
    private static String text(Map<String,Object> p,String key,int limit) {
        Object raw=p.get(key);
        String value=raw==null?"":raw.toString().trim();
        if(!(raw instanceof String || raw instanceof Number)||value.isEmpty()||value.length()>limit||value.matches(".*[\\p{Cntrl}].*"))
            throw bad("请填写有效的必填项，长度不超过 "+limit+" 字");
        return value;
    }
    private static long number(Map<String,Object> p,String key,long max) {
        String value=text(p,key,18);
        if(!value.matches("[1-9][0-9]*")||Long.parseLong(value)>max)throw bad("请核对正整数及上限 "+max);
        return Long.parseLong(value);
    }
    private static LocalDate date(String raw) {
        try { LocalDate d=LocalDate.parse(raw); if(d.getYear()>=2000&&d.getYear()<2100)return d; }
        catch(java.time.format.DateTimeParseException ignored) { }
        throw bad("请核对排产日期");
    }
    private static String hash(Map<String,Object> p) {
        try {
            byte[] payload=new ObjectMapper().writeValueAsBytes(new TreeMap<>(p));
            return new String(Hex.encode(MessageDigest.getInstance("SHA-256").digest(payload)));
        } catch(Exception e) { throw bad("请核对提交内容"); }
    }
    private boolean replay(String table,String op,String digest) {
        List<String> found=db.queryForList("SELECT request_hash FROM "+table+" WHERE operation_id=? FOR UPDATE",String.class,op);
        if(found.isEmpty())return false;
        if(!digest.equals(found.get(0)))throw conflict("同一提交编号对应的内容已改变，请刷新核对");
        return true;
    }

    private AjaxResult batch(Map<String,Object> p,long order,Map<String,Object> wo,long actor,String op,String digest,String note) {
        long sourceId=number(p,"sourceId",Long.MAX_VALUE),attempt=number(p,"attempt",Integer.MAX_VALUE);
        String source=text(p,"source",12),now=insights.now();
        Map<String,Object> row=insights.batches(order,now).stream().filter(b->source.equals(b.get("source")) &&
            OperationsOutsourcing.n(b,"sourceId")==sourceId && OperationsOutsourcing.n(b,"attempt")==attempt)
            .findFirst().orElseThrow(()->conflict("未找到本单的外发批次，请刷新核对"));
        long previous=OrderFields.version(p.get("previousId"));
        if("returnPlan".equals(p.get("action"))) {
            if(previous!=OperationsOutsourcing.n(row,"etaId") || OperationsOutsourcing.n(row,"pending")<=0 ||
                    !Objects.equals(row.get("phase"),wo.get("phase")) ||
                    OperationsOutsourcing.n(row,"revision")!=OperationsOutsourcing.n(wo,"revision") ||
                    OperationsOutsourcing.n(row,"sampleRound")!=OperationsOutsourcing.n(wo,"sampleRound") ||
                    db.queryForObject("SELECT COUNT(*) FROM badge_order_stage WHERE stage_id=? AND workorder_id=? "+
                        "AND attempt_no=? AND seq_no>0 AND stage_status NOT IN ('CANCELED','SKIPPED','DONE')",Integer.class,
                        row.get("stageId"),order,attempt)!=1)
                throw conflict("回厂计划、批次或工序已变化，请刷新并核对本轮在外数量");
            String raw=text(p,"expectedAt",16);
            LocalDateTime eta;
            try {eta=LocalDateTime.parse(raw);}
            catch(java.time.format.DateTimeParseException e) {throw bad("请填写北京时间的预计回厂日期与时分");}
            String at=raw.replace('T',' ')+":00";
            if(eta.getYear()>=2100 || at.compareTo(now)<=0 ||
                    row.get("sentAt")!=null && at.compareTo(row.get("sentAt").toString())<0)
                throw bad("预计回厂时间须在当前及外发时间之后");
            db.update("INSERT INTO mes_ops_return_plan(workorder_id,origin,source_id,attempt_no,expected_at,note,created_by,created_at,operation_id,request_hash) "+
                "VALUES(?,?,?,?,?,?,?,"+NOW+",?,?)",order,source,sourceId,attempt,at,note,actor,op,digest);
        } else {
            long base=number(p,"reviewBase",Long.MAX_VALUE),supplier=OrderFields.version(p.get("supplierQty")),
                transport=OrderFields.version(p.get("transportQty")),internal=OrderFields.version(p.get("internalQty"));
            String basis=(String)row.get("reviewBasis");
            if(previous!=OperationsOutsourcing.n(row,"reviewId") || base!=OperationsOutsourcing.n(row,"reviewBase") ||
                    basis==null || !basis.equals(p.get("reviewBasis")))
                throw conflict("不良或短缺的来源、数量或判责已变化，请刷新后按原始记录核对");
            if(supplier>base || transport>base-supplier || internal>base-supplier-transport)
                throw bad("各方责任件数合计超过未判责数量，请核实差额");
            db.update("INSERT INTO mes_ops_batch_review(workorder_id,origin,source_id,attempt_no,supplier_qty,transport_qty,internal_qty,"+
                "unresolved_qty,basis_hash,note,created_by,created_at,operation_id,request_hash) VALUES(?,?,?,?,?,?,?,?,?,?,?,"+NOW+",?,?)",
                order,source,sourceId,attempt,supplier,transport,internal,base,basis,note,actor,op,digest);
        }
        return AjaxResult.success();
    }

    @PostMapping("/record")
    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public AjaxResult record(@RequestBody Map<String,Object> p) {
        String action=text(p,"action",24);
        boolean orderAction=Arrays.asList("plan","returnPlan","reviewBatch").contains(action) ||
            ("voidPlan".equals(action) && p.get("orderId")!=null);
        long actor=orderAction?planner(number(p,"orderId",Long.MAX_VALUE)):admin();
        String op=text(p,"operationId",36);
        if(!op.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"))throw bad("缺少有效的提交编号");
        String digest=orderAction?OrderFields.hash(Arrays.asList(actor,new TreeMap<>(p))):hash(p);
        if((orderAction || "calendar".equals(action)) && !Boolean.TRUE.equals(p.get("confirmed")))
            throw bad("请主管核对影响后明确确认本次调整");
        if("resource".equals(action)) {
            String code=text(p,"code",48);
            if(!replay("mes_ops_resource",op,digest)){
                if(db.queryForObject("SELECT COUNT(*) FROM mes_ops_resource WHERE code=?",Integer.class,code)>0)throw conflict("设备编号已登记");
                Long person=p.get("userId")==null?null:number(p,"userId",Long.MAX_VALUE);
                String name,owner;
                if(person!=null) {
                    List<String> names=db.queryForList("SELECT COALESCE(NULLIF(nick_name,''),user_name) FROM sys_user "+
                        "WHERE user_id=? AND status='0' AND del_flag='0' FOR UPDATE",String.class,person);
                    if(names.isEmpty())throw conflict("请核实在岗员工编号");
                    name=owner=names.get(0);
                } else {name=text(p,"name",100);owner=text(p,"owner",60);}
                db.update("INSERT INTO mes_ops_resource(code,name,owner_name,minutes_per_day,created_by,created_at,operation_id,request_hash)"
                    +" VALUES(?,?,?,?,?,"+NOW+",?,?)",code,name,owner,number(p,"capacity",1440),actor,op,digest);
                if(person!=null)db.update("INSERT INTO mes_ops_person(resource_id,user_id) VALUES(LAST_INSERT_ID(),?)",person);
            }
            return AjaxResult.success();
        }
        String note=text(p,"note",255);
        if("calendar".equals(action)) {
            if(replay("mes_ops_calendar",op,digest))return AjaxResult.success();
            LocalDate start=date(text(p,"day",10)),end=date(text(p,"lastDay",10));
            if(start.isBefore(LocalDate.now(ZoneId.of("Asia/Shanghai"))) || end.isBefore(start) || end.isAfter(start.plusDays(365)))
                throw bad("请选择今天起、按先后排列且不超过 366 天的日历区间");
            long minutes=OrderFields.version(p.get("minutes"));
            capacity.change(number(p,"resourceId",Long.MAX_VALUE),OrderFields.version(p.get("previousId")),start,end,
                minutes,note,actor,op,digest);
            return AjaxResult.success();
        }
        boolean service="maintenance".equals(action)||("voidPlan".equals(action)&&p.get("orderId")==null);
        long order=service?0:number(p,"orderId",Long.MAX_VALUE);
        Map<String,Object> wo=null,flow=null;
        if(!service) {
            List<Map<String,Object>> flows=db.queryForList("SELECT flow_status flowStatus,version FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",order);
            if(!flows.isEmpty())flow=flows.get(0);
            if(com.forgeflow.mes.order.routing.PartialRework.child(db,order))throw conflict("内部批次请通过原订单办理生产统筹");
            if(flow!=null && "CANCELED".equals(flow.get("flowStatus")))throw conflict("工单流程已取消，仅供查看");
            List<Map<String,Object>> rows=db.queryForList("SELECT w.status,IF(e.phase='SAMPLE',e.sample_quantity,IF(w.quantity_specified=1,w.quantity,NULL)) qty,"+
                OperationsCost.SCOPE_FIELDS+",e.state FROM pro_workorder w LEFT JOIN mes_order_execution e "+
                "ON e.workorder_id=w.workorder_id WHERE w.workorder_id=? FOR UPDATE",order);
            if(rows.isEmpty())throw new ServiceException("工单不存在",404);
            wo=rows.get(0);
            if(Arrays.asList("HISTORICAL_UNACTIVATED","CANCELED").contains(wo.get("status")))throw conflict("历史未启用或取消工单仅供查看");
            if(orderAction) {
                String table="returnPlan".equals(action)?"mes_ops_return_plan":"reviewBatch".equals(action)?"mes_ops_batch_review":"mes_ops_booking";
                if(!"voidPlan".equals(action) && replay(table,op,digest))return AjaxResult.success();
                if("voidPlan".equals(action) && db.queryForObject("SELECT COUNT(*) FROM mes_ops_booking WHERE id=? AND workorder_id=? "+
                        "AND void_operation=? AND void_by=? AND BINARY void_reason=?",Integer.class,number(p,"id",Long.MAX_VALUE),order,op,actor,note)>0)
                    return AjaxResult.success();
                if(flow==null || OrderFields.version(p.get("expectedVersion"))!=OperationsOutsourcing.n(flow,"version") ||
                        OrderFields.version(p.get("revision"))!=OperationsOutsourcing.n(wo,"revision"))
                    throw conflict("工单版本已变化，请刷新并核对生效工序");
                if(!Arrays.asList("voidPlan","reviewBatch").contains(action) &&
                        (!"ACTIVE".equals(flow.get("flowStatus")) || wo.get("state")!=null && !"ACTIVE".equals(wo.get("state"))))
                    throw conflict("流程暂停、变更待审批或已结束，请主管先核对");
                if("returnPlan".equals(action) || "reviewBatch".equals(action))
                    return batch(p,order,wo,actor,op,digest,note);
            }
        }
        if(Arrays.asList("costBudget","cost","voidCost").contains(action)) {
            costs.record(p,wo,order,actor,op,note,digest);
            return AjaxResult.success();
        }
        if("voidPlan".equals(action)) {
            long id=number(p,"id",Long.MAX_VALUE);
            if(db.update("UPDATE mes_ops_booking SET void_at="+NOW+",void_reason=?,void_by=?,void_operation=? WHERE id=? AND workorder_id <=> ? AND void_at IS NULL",note,actor,op,id,service?null:order)==0
                && db.queryForObject("SELECT COUNT(*) FROM mes_ops_booking WHERE id=? AND workorder_id <=> ? AND void_operation=? AND BINARY void_reason=? AND void_by=?",Integer.class,id,service?null:order,op,note,actor)!=1)
                throw conflict("记录已变更，请刷新后核对");
            return AjaxResult.success();
        }
        switch(action) {
            case "version":
                if(replay("mes_ops_version",op,digest))break;
                String type=text(p,"kind",12),scope=text(p,"batchScope",100);
                long file=number(p,"fileId",Long.MAX_VALUE);
                List<String> matches=db.queryForList("SELECT sha256 FROM ("+FILES+") v WHERE kind=? AND fileId=?",String.class,order,order,type,file);
                if(!Arrays.asList("MOULD","ART").contains(type)||matches.size()!=1||matches.get(0)==null)throw conflict("图稿或模具版本已失效，请刷新后确认");
                Long latest=db.queryForObject("SELECT COALESCE(MAX(id),0) FROM mes_ops_version WHERE workorder_id=? AND kind=? AND batch_scope=?",Long.class,order,type,scope);
                if(!String.valueOf(latest).equals(text(p,"previousId",18)))throw conflict("已有新版本，请刷新后核对");
                db.update("INSERT INTO mes_ops_version(workorder_id,kind,file_id,sha256,batch_scope,note,created_by,created_at,operation_id,request_hash)"
                    +" VALUES(?,?,?,?,?,?,?,"+NOW+",?,?)",order,type,file,matches.get(0),scope,note,actor,op,digest);
                break;
            case "maintenance":
            case "plan":
                long resource=number(p,"resourceId",Long.MAX_VALUE);
                if(replay("mes_ops_booking",op,digest))break;
                LocalDate day=date(text(p,"day",10));
                if(day.isBefore(LocalDate.now(ZoneId.of("Asia/Shanghai"))))throw bad("不能向过去排产");
                long minutes=number(p,"minutes",1440);
                Long person=!service && p.get("personId")!=null?number(p,"personId",Long.MAX_VALUE):null;
                capacity.check(resource,person,day,minutes);
                Long stage=null,attempt=null,quantity=null;
                if(!service) {
                    stage=number(p,"stageId",Long.MAX_VALUE);
                    attempt=number(p,"attempt",Integer.MAX_VALUE);
                    quantity=number(p,"quantity",Integer.MAX_VALUE);
                    if("FINISHED".equals(wo.get("status"))||wo.get("qty")==null)throw conflict("已完工或数量待核对，不能排产");
                    if(db.queryForList("SELECT s.stage_id FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                        +" WHERE s.workorder_id=? AND s.stage_id=? AND s.attempt_no=? AND s.seq_no>0 AND s.stage_status IN ('BLOCKED','WAIT_RECEIVE','IN_PROGRESS')"
                        +" AND f.flow_status='ACTIVE' FOR UPDATE",Long.class,order,stage,attempt).isEmpty())throw conflict("工序已完成、轮次变化或流程未启用");
                    insights.checkRemaining(order,stage,quantity,OperationsOutsourcing.n(wo,"qty"));
                }
                db.update("INSERT INTO mes_ops_booking(resource_id,work_day,minutes_used,workorder_id,stage_id,attempt_no,quantity,note,created_by,created_at,operation_id,request_hash)"
                    +" VALUES(?,?,?,?,?,?,?,?,?,"+NOW+",?,?)",resource,day.toString(),minutes,service?null:order,stage,attempt,quantity,note,actor,op,digest);
                if(!service)db.update("INSERT INTO mes_ops_booking_scope(booking_id,person_resource_id,revision,phase,sample_round,flow_version) "+
                    "VALUES(LAST_INSERT_ID(),?,?,?,?,?)",person,wo.get("revision"),wo.get("phase"),wo.get("sampleRound"),flow.get("version"));
                break;
            default: throw bad("不支持的操作");
        }
        return AjaxResult.success();
    }
}
