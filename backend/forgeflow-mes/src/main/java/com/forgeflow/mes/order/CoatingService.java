package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

@Service
public class CoatingService {
    private static final String APPROVE = "mes:coating:reconcile";
    static final String SHIPMENT_REPLACES_CHECK = " NOT EXISTS(SELECT 1 FROM mes_plating_handoff h2 "
            +"JOIN mes_coat_route c2 ON c2.target_stage_id=h2.next_stage_id AND c2.arrival_only=1 AND c2.check_mode='REQUIRED'"
            +" WHERE h2.handoff_id=x.handoff_id)";
    private final JdbcTemplate jdbc;
    @Autowired(required=false)
    private StageExceptionService stageExceptions;
    @Autowired
    private StagePhotoService stagePhotos;
    public CoatingService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public static class Input {
        public String operationId, actualAt, basis, checkResult, checkMode, decision, location;
        public String packageCode, holdPackageCode, evidenceType, evidenceRef, evidenceSource;
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using=WholeNumber.class)
        public Long quantity, passQuantity, exceptionQuantity, receiptId, targetStageId, actualProcessedQuantity, handoffLineId;
        public Boolean alreadyProcessed, allowSplit, arrivalOnly;
    }

    public static class WholeNumber extends com.fasterxml.jackson.databind.JsonDeserializer<Long> {
        @Override
        public Long deserialize(com.fasterxml.jackson.core.JsonParser parser,com.fasterxml.jackson.databind.DeserializationContext context) throws java.io.IOException {
            if(!parser.hasToken(com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_INT)) {
                throw com.fasterxml.jackson.databind.JsonMappingException.from(parser,"件数和记录编号必须为整数");
            }
            return parser.getLongValue();
        }
    }

    private static final String FROM = " FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
            + " JOIN pro_workorder w ON w.workorder_id=l.workorder_id JOIN mes_coat_route c ON c.source_stage_id=l.stage_id"
            + " JOIN badge_order_stage s ON s.stage_id=c.source_stage_id AND s.attempt_no=l.stage_attempt_no"
            + " JOIN badge_order_stage t ON t.stage_id=c.target_stage_id AND t.flow_id=s.flow_id"
            + " JOIN mes_plating_route_confirmation rc ON rc.stage_id=s.stage_id AND rc.next_stage_id=t.stage_id";
    private static final String FIELDS = "r.return_line_id AS returnLineId,r.return_id AS returnId,r.quantity,l.dispatch_id AS dispatchId,"
            + "l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,t.stage_id AS targetStageId,"
            + "s.workshop_code_snapshot AS sourceWorkshopCode,s.workshop_id AS sourceWorkshop,t.workshop_id AS targetWorkshop,"
            + "l.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS workorderCode,w.design_no AS designNo,l.source_batch AS sourceBatch,"
            + "COALESCE(NULLIF(l.plating_color,''),w.plating_requirements,'') AS platingColor,t.workshop_name_snapshot AS targetName,"
            + "s.workshop_name_snapshot AS sourceName,c.arrival_only AS arrivalOnly,c.check_mode AS checkMode,c.allow_split AS allowSplit";
    private static final String HANDOFF_FROM = " FROM mes_plating_handoff_line hl JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id"
            + " LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id";
    private static final String HANDS = HANDOFF_FROM
            + " WHERE COALESCE(hl.coat_return_line_id,i.return_line_id)=? AND h.next_stage_id=?";
    private static final String ALLOC = "COALESCE((SELECT SUM(a.quantity) FROM mes_coat_allocation a WHERE a.receipt_id=q.receipt_id),0)";
    private static final String APPROVAL_SCOPE = " EXISTS(SELECT 1 FROM md_workshop ws "
            + "WHERE ws.enable_flag='Y' AND ws.workshop_id=s.workshop_id AND (? OR EXISTS("
            + "SELECT 1 FROM badge_user_department u WHERE u.workshop_id=ws.workshop_id AND u.user_id=?)))";
    private static final String APPROVAL_PENDING = "q.actor_id<>? AND q.quantity>"+ALLOC
            + " AND EXISTS(SELECT 1 FROM badge_order_flow f WHERE f.flow_id=s.flow_id AND f.flow_status='ACTIVE'"
            + " AND f.current_stage_id IN (s.stage_id,t.stage_id))";
    private static final String RECEIPTS = "SELECT q.receipt_id AS receiptId,q.quantity,q.check_result AS checkResult,q.pass_quantity AS passQuantity,"
            + "q.exception_quantity AS exceptionQuantity,q.package_code AS packageCode,q.hold_package_code AS holdPackageCode,"
            + "q.already_processed AS alreadyProcessed,q.status,q.location,q.basis,q.actual_at AS actualAt,q.entered_at AS enteredAt,"
            + "q.actor_id AS actorId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actorName," + ALLOC + " AS linkedQuantity,"
            + "COALESCE((SELECT SUM(e.quantity) FROM mes_coat_event e WHERE e.receipt_id=q.receipt_id AND e.event_type='START'),0) AS startedQuantity,"
            + "COALESCE((SELECT SUM(e.quantity) FROM mes_coat_event e WHERE e.receipt_id=q.receipt_id AND e.event_type='FORWARD'),0) AS forwardedQuantity"
            + " FROM mes_coat_receipt q LEFT JOIN sys_user u ON u.user_id=q.actor_id WHERE q.return_line_id=? ORDER BY q.receipt_id";

    public Map<String,Object> workbench(String search,int page,int size,boolean pendingMakeup,boolean arrivalOnly) {
        return workbench(search,page,size,pendingMakeup,arrivalOnly,false);
    }
    public Map<String,Object> workbench(String search,int page,int size,boolean pendingMakeup,boolean arrivalOnly,boolean pendingProof) {
        if(pendingMakeup && arrivalOnly) requireApprovalPermission();
        return find(search,false,page,size,pendingMakeup,arrivalOnly,pendingProof);
    }
    public Map<String,Object> reminders() {
        requireApprovalPermission();
        long count=sum("SELECT COUNT(q.receipt_id)"+FROM+" JOIN mes_coat_receipt q ON q.return_line_id=r.return_line_id"
                +" WHERE c.arrival_only=1 AND "+APPROVAL_SCOPE+" AND "+APPROVAL_PENDING,SecurityUtils.isAdmin(actor()),actor(),actor());
        return map("pendingApprovalCount",count);
    }
    public Map<String,Object> lookup(String code,boolean arrivalOnly) {
        String key = required(code,128,"扫码内容");
        Map<String,Object> found = find(key,true,1,50,false,arrivalOnly,false);
        List<?> rows = (List<?>)found.get("rows");
        boolean certain = false;
        if (rows.size()==1) {
            Map<?,?> r = (Map<?,?>)rows.get(0);
            boolean order = key.equalsIgnoreCase(String.valueOf(r.get("workorderCode"))) || key.equalsIgnoreCase(String.valueOf(r.get("serialNo"))) || key.equalsIgnoreCase(String.valueOf(r.get("designNo")));
            certain = !order && (key.equalsIgnoreCase("R-"+r.get("returnLineId")) || key.equalsIgnoreCase(String.valueOf(r.get("sourceBatch")))
                    || key.matches("(?i)H-[0-9]+"));
        }
        found.put("status",rows.isEmpty()?"MISSING":certain?"MATCH":"REVIEW");
        return found;
    }
    private Map<String,Object> find(String search,boolean exact,int page,int size,boolean pendingMakeup,boolean arrivalOnly,boolean pendingProof) {
        List<Object> args = new ArrayList<>();
        String where = " WHERE 1=1";
        if (arrivalOnly) where += " AND c.arrival_only=1";
        if (pendingProof) where += " AND c.check_mode='REQUIRED' AND r.quantity>0"
                + " AND NOT EXISTS(SELECT 1 FROM mes_coat_event e WHERE e.return_line_id=r.return_line_id AND e.event_type='COAT_PROOF' AND e.quantity>0)"
                + " AND NOT EXISTS(SELECT 1 FROM mes_coat_receipt q WHERE q.return_line_id=r.return_line_id)";
        if (pendingMakeup && arrivalOnly) {
            where += " AND "+APPROVAL_SCOPE+" AND (EXISTS(SELECT 1 FROM mes_coat_receipt q WHERE q.return_line_id=r.return_line_id AND "+APPROVAL_PENDING+")"
                    + " OR EXISTS(SELECT 1" + HANDOFF_FROM
                    + " WHERE COALESCE(hl.coat_return_line_id,i.return_line_id)=r.return_line_id AND h.next_stage_id=t.stage_id"
                    + " AND hl.received_at IS NOT NULL AND hl.quantity>hl.received_quantity))";
            args.add(SecurityUtils.isAdmin(actor())); args.add(actor()); args.add(actor());
        } else if (pendingMakeup) {
            where += " AND EXISTS(SELECT 1 FROM mes_coat_receipt q WHERE q.return_line_id=r.return_line_id AND q.pass_quantity>" + ALLOC + ")"
                    + " AND (SELECT SUM(q.quantity) FROM mes_coat_receipt q WHERE q.return_line_id=r.return_line_id)"
                    + " > (SELECT COALESCE(SUM(hl.quantity),0)" + HANDOFF_FROM
                    + " WHERE COALESCE(hl.coat_return_line_id,i.return_line_id)=r.return_line_id AND h.next_stage_id=t.stage_id)";
        }
        if (!manage() && !quality()) {
            where += " AND ((c.arrival_only=0 AND "+ (has("mes:plating:work")?"1":"0") +"=1 AND EXISTS(SELECT 1 FROM "+PlatingService.ACTIVE_MEMBERS+" u WHERE u.user_id=? AND u.workshop_id=s.workshop_id))"
                    + " OR ("+(has("badge:flow:receive")?"1":"0")+"=1 AND EXISTS(SELECT 1 FROM "+PlatingService.ACTIVE_MEMBERS+" u WHERE u.user_id=? AND u.workshop_id=t.workshop_id))"
                    + " OR (c.arrival_only=1 AND "+(has(APPROVE)?"1":"0")+"=1 AND "+APPROVAL_SCOPE+"))";
            args.add(actor()); args.add(actor()); args.add(false); args.add(actor());
        }
        if (search!=null && !search.trim().isEmpty()) {
            String key=required(search,128,"搜索内容");
            String op=exact?"=?":" LIKE ? ESCAPE '!'";
            String value=exact?key:"%"+key.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            where+=" AND (CAST(w.serial_no AS CHAR)"+op+" OR w.design_no"+op+" OR w.workorder_code"+op+" OR l.source_batch"+op+" OR CONCAT('R-',r.return_line_id)"+op
                    +" OR EXISTS(SELECT 1 FROM mes_plating_handoff_line x LEFT JOIN mes_plating_inspection xi ON xi.inspection_id=x.inspection_id"
                    +" WHERE COALESCE(x.coat_return_line_id,xi.return_line_id)=r.return_line_id AND CONCAT('H-',x.handoff_line_id)=?))";
            for(int i=0;i<5;i++) args.add(value);
            args.add(key);
        }
        long total=number(jdbc.queryForObject("SELECT COUNT(*)"+FROM+where,Long.class,args.toArray()));
        int limit=Math.max(1,Math.min(size,50));
        args.add(limit); args.add((Math.max(1,page)-1L)*limit);
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT "+FIELDS+FROM+where+" ORDER BY r.return_line_id DESC LIMIT ? OFFSET ?",args.toArray());
        for(Map<String,Object> r:rows) enrich(r,false);
        return map("rows",rows,"total",total);
    }
    public Map<String,Object> lot(long id) {
        Map<String,Object> r=load(id,false); enrich(r,true); return r;
    }
    public Map<String,Object> arrivalLot(long id) {
        Map<String,Object> r=load(id,false);
        requireArrivalPilot(r);
        enrich(r,true);
        return r;
    }
    private Map<String,Object> load(long id,boolean lock) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT "+FIELDS+FROM+" WHERE r.return_line_id=?"+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty()) throw fail("该批次未配置已确认的上色试点路线，请主管核对",404);
        Map<String,Object> r=rows.get(0);
        boolean receive=has("badge:flow:receive") && assigned(r.get("targetWorkshop"));
        boolean upstream=manage() || (flag(r.get("arrivalOnly")) ? canApprove(r) : has("mes:plating:work") && assigned(r.get("sourceWorkshop")));
        if(!receive && !upstream && !quality()) throw fail("未分配到该批次的工序",403);
        return r;
    }
    private void enrich(Map<String,Object> r,boolean details) {
        long id=num(r,"returnLineId");
        boolean receive=has("badge:flow:receive") && assigned(r.get("targetWorkshop"));
        boolean arrivalOnly=flag(r.get("arrivalOnly"));
        boolean makeup=arrivalOnly?canApprove(r):manage() || has("mes:plating:work") && assigned(r.get("sourceWorkshop"));
        r.put("canReceive",receive); r.put("canReport",receive); r.put("canMakeup",makeup);
        r.put("arrivalOnly",arrivalOnly);
        r.put("canReview",manage() || quality()); r.put("canQualityReview",quality()); r.put("allowSplit",flag(r.get("allowSplit")));
        List<Map<String,Object>> list=jdbc.queryForList(RECEIPTS,id);
        long physical=0,eligible=0,started=0,forwarded=0,qualified=0,linked=0;
        for(Map<String,Object> item:list) {
            long valid=released(item);
            item.put("eligibleQuantity",valid); item.put("reportedQuantity",item.get("startedQuantity"));
            item.put("canReconcile",makeup && num(item,"actorId")!=actor());
            item.put("alreadyProcessed",flag(item.get("alreadyProcessed")));
            physical+=num(item,"quantity"); linked+=num(item,"linkedQuantity"); qualified+=num(item,"passQuantity"); eligible+=valid;
            started+=num(item,"startedQuantity"); forwarded+=num(item,"forwardedQuantity");
        }
        long handed=sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,r.get("targetStageId"));
        long cap=shipCapacity(id,num(r,"quantity"));
        r.put("physicalQuantity",physical); r.put("sentQuantity",handed); r.put("handedQuantity",linked); r.put("eligibleQuantity",eligible);
        r.put("checkedPassQuantity",qualified); r.put("startedQuantity",started); r.put("reportedQuantity",started);
        r.put("pendingMakeupQuantity",arrivalOnly?Math.max(0,physical-linked):Math.max(0,Math.min(qualified-eligible,physical-handed)));
        r.put("forwardedQuantity",forwarded); r.put("pendingQuantity",physical-eligible);
        r.put("proofQuantity",proofQuantity(id));
        long unmatched=Math.max(0,Math.min(physical,handed)-linked);
        r.put("unmatchedShipmentQuantity",unmatched);
        r.put("needsPackageReview",unmatched>0);
        if(unmatched>0) r.put("reviewReason","已有交出和实收，但包件对应关系不清，请主管凭原交接编号和包件标签现场核对");
        r.put("makeupQuantity",Math.max(0,cap-handed));
        if(arrivalOnly) {
            long difference=sum("SELECT COALESCE(SUM(hl.quantity-hl.received_quantity),0)"+HANDS+" AND hl.received_at IS NOT NULL",id,r.get("targetStageId"));
            r.put("differenceQuantity",difference);
            r.put("hasOpenReview",difference>0 || physical>linked);
            r.put("releaseBlockReason",physical>qualified?"缺已有镀层放行记录，请联系电镀班组长或质检人员":"");
        }
        if(details) {
            boolean ownOnly=arrivalOnly && receive && !makeup && !manage() && !quality();
            if(ownOnly) list.removeIf(item->num(item,"actorId")!=actor());
            if(receive) {
                long remaining=num(r,"quantity")-physical;
                r.put("receivableQuantity",Math.max(0,remaining-reservedQuantity(id,r.get("targetStageId"),actor())));
            }
            r.put("receipts",list);
            r.put("normalHandoffs",jdbc.queryForList("SELECT hl.handoff_line_id AS handoffLineId,hl.quantity,hl.received_quantity AS receivedQuantity,"
                    + "hl.received_at AS receivedAt,h.handoff_at AS handoffAt"+HANDS
                    +(ownOnly?" AND (h.next_receiver_id IS NULL OR h.next_receiver_id=?)":""),
                    ownOnly?new Object[]{id,r.get("targetStageId"),actor()}:new Object[]{id,r.get("targetStageId")}));
            String ownEvents=" AND receipt_id IN (SELECT receipt_id FROM mes_coat_receipt WHERE return_line_id=? AND actor_id=?)";
            r.put("events",jdbc.queryForList("SELECT event_id AS eventId,event_type AS eventType,quantity,receipt_id AS receiptId,"
                    +"actual_at AS actualAt,entered_at AS enteredAt,actor_name AS actorName,actor_id AS actorId,basis,location,"
                    +"evidence_type AS evidenceType,evidence_ref AS evidenceRef FROM mes_coat_event WHERE return_line_id=?"
                    +(ownOnly?ownEvents:"")+" ORDER BY event_id",ownOnly?new Object[]{id,id,actor()}:new Object[]{id}));
            if (manage() || quality()) r.put("proofPhotos", stagePhotos.coatingProofPhotos(id));
        }
    }
    long uninspectedShipment(long lot) {
        return sum("SELECT COALESCE(SUM(quantity),0) FROM mes_plating_handoff_line x "
                +"WHERE coat_return_line_id=? AND inspection_id IS NULL AND "+SHIPMENT_REPLACES_CHECK,lot);
    }
    private void requireActive(Map<String,Object> r) {
        if(jdbc.queryForList("SELECT f.flow_id FROM badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id"
                +" WHERE s.stage_id=? AND f.flow_status='ACTIVE' AND f.current_stage_id IN (?,?) FOR UPDATE",
                Long.class,r.get("stageId"),r.get("stageId"),r.get("targetStageId")).isEmpty())
            throw fail("此工单已离开试点工序，不可新增此操作",409);
    }
    private long shipCapacity(long id,long quantity) {
        return quantity-sum("SELECT COALESCE(SUM(defect_quantity+replate_quantity),0) FROM mes_plating_inspection WHERE return_line_id=?",id);
    }
    private boolean quality() {
        return has("mes:coating:review") || (manage() && sum("SELECT COUNT(*) FROM badge_user_department u JOIN md_workshop w"
                +" ON w.workshop_id=u.workshop_id WHERE u.user_id=? AND w.enable_flag='Y' AND w.workshop_code IN ('FORGEFLOW-N019','FORGEFLOW-D004')",actor())>0);
    }
    private boolean assigned(Object workshop) {
        if(SecurityUtils.isAdmin(actor()))
            return sum("SELECT COUNT(*) FROM md_workshop WHERE enable_flag='Y' AND workshop_id=?",workshop)>0;
        return sum("SELECT COUNT(*) FROM "+PlatingService.ACTIVE_MEMBERS+" u WHERE u.user_id=? AND u.workshop_id=?",actor(),workshop)>0;
    }
    private boolean canApprove(Map<String,Object> row) {
        return has(APPROVE) && assigned(row.get("sourceWorkshop"));
    }
    private static void requireApprovalPermission() {
        if(!has(APPROVE)) throw fail("需要补报审批权限",403);
    }
    private static boolean has(String permission) {
        LoginUser u=SecurityUtils.getLoginUser();
        return u!=null && u.getUser()!=null && (u.getUser().isAdmin() || u.getPermissions()!=null
                && (u.getPermissions().contains("*:*:*") || u.getPermissions().contains(permission)));
    }
    private static boolean manage() {return has("mes:plating:manage");}
    private static long actor() {return SecurityUtils.getUserId();}
    private static long released(Map<String,Object> q) {
        long linked=num(q,"linkedQuantity"),pass=num(q,"passQuantity"),qty=num(q,"quantity");
        // For a mixed package we cannot assume a partial shipment contains the passed units.
        return linked==qty?pass:pass==qty?linked:0;
    }
    private long sum(String sql,Object... args) {return number(jdbc.queryForObject(sql,Long.class,args));}
    private static long number(Object x) {return x==null?0:((Number)x).longValue();}
    private static long num(Map<String,Object> r,String k) {return number(r.get(k));}
    private static boolean flag(Object x) {return Boolean.TRUE.equals(x) || x instanceof Number && ((Number)x).intValue()!=0;}
    private static Map<String,Object> map(Object... args) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(int i=0;i<args.length;i+=2) result.put((String)args[i],args[i+1]);
        return result;
    }
    private static ServiceException fail(String message,int code) {return new ServiceException(message,code);}
    private static String trim(String s,int max) {
        String out=s==null?"":s.trim();
        if(out.length()>max) throw fail("记录内容过长",400);
        return out;
    }
    private static String required(String s,int max,String title) {
        String out=trim(s,max); if(out.isEmpty()) throw fail("请填写"+title,400); return out;
    }
    private static long positive(Long n) {if(n==null || n<1) throw fail("件数必须为正整数",400); return n;}
    private static Timestamp time(String s) {
        try {
            LocalDateTime t=LocalDateTime.parse(required(s,40,"实际时间").replace(' ','T'));
            if(t.isAfter(LocalDateTime.now().plusSeconds(2))) throw fail("实际时间不能在未来",400);
            return Timestamp.valueOf(t);
        } catch(DateTimeParseException ex) {throw fail("实际时间格式无效",400);}
    }
    public void authorize(long id,String action) {
        Map<String,Object> row=load(id,false);
        if ("reconcile".equals(action)) {
            if(!canApprove(row)) throw fail("仅获授权的上一道工序人员可审批补报",403);
        } else if ("makeup".equals(action)) {
            if (!manage() && !(has("mes:plating:work") && assigned(row.get("sourceWorkshop")))) throw fail("只有上一站或主管可以补记交出",403);
        } else if ("review".equals(action) || "proof".equals(action)) {
            if (!manage() && !quality()) throw fail("需要工序主管或质检复核权限",403);
        } else if (!has("badge:flow:receive") || !assigned(row.get("targetWorkshop"))) {
            throw fail("只能由该上色工序的领料人员操作",403);
        }
    }
    @Transactional
    public Map<String,Object> route(long source,Input in) {
        if(!manage()) throw fail("只有主管可以设置试点路线",403);
        if(in.targetStageId==null || !Arrays.asList("OPTIONAL","REQUIRED").contains(in.checkMode)) throw fail("请选择已确认的目标和检查规则",400);
        String basis=required(in.basis,500,"路线依据");
        List<Long> matches=jdbc.queryForList("SELECT s.stage_id FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                +" JOIN mes_plating_route_confirmation c ON c.stage_id=s.stage_id JOIN badge_order_stage t ON t.stage_id=c.next_stage_id"
                +" AND t.flow_id=s.flow_id AND t.seq_no>s.seq_no JOIN md_workshop w ON w.workshop_id=t.workshop_id AND w.enable_flag='Y'"
                +" WHERE s.stage_id=? AND t.stage_id=? AND t.workshop_code_snapshot='FORGEFLOW-N011'"
                +" AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009') AND f.current_stage_id=s.stage_id AND f.flow_status='ACTIVE'"
                +" AND t.stage_status='BLOCKED' AND NOT EXISTS(SELECT 1 FROM badge_order_stage m WHERE m.flow_id=s.flow_id"
                +" AND m.seq_no>s.seq_no AND m.seq_no<t.seq_no AND m.stage_status<>'SKIPPED') FOR UPDATE",Long.class,source,in.targetStageId);
        if(matches.isEmpty()) throw fail("请主管先确认本单电镀交给上色的路线",409);
        if(sum("SELECT COUNT(*) FROM mes_plating_dispatch_line l JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id"
                +" LEFT JOIN mes_coat_receipt q ON q.return_line_id=r.return_line_id LEFT JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
                +" LEFT JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id OR hl.coat_return_line_id=r.return_line_id"
                +" WHERE l.stage_id=? AND (q.receipt_id IS NOT NULL OR hl.handoff_line_id IS NOT NULL)",source)>0)
            throw fail("已有实收或交接，请保留原路线和规则",409);
        jdbc.update("INSERT INTO mes_coat_route(source_stage_id,target_stage_id,check_mode,allow_split,actor_id,basis,arrival_only) VALUES(?,?,?,?,?,?,?)"
                +" ON DUPLICATE KEY UPDATE check_mode=VALUES(check_mode),allow_split=VALUES(allow_split),actor_id=VALUES(actor_id),basis=VALUES(basis),arrival_only=VALUES(arrival_only)",
                source,in.targetStageId,in.checkMode,Boolean.TRUE.equals(in.allowSplit),actor(),basis,Boolean.TRUE.equals(in.arrivalOnly));
        return map("stageId",source,"targetStageId",in.targetStageId,"checkMode",in.checkMode,"allowSplit",Boolean.TRUE.equals(in.allowSplit));
    }
    private void event(long id,Long receipt,String kind,long qty,Timestamp at,String basis,String evidence,String location,String operation) {
        jdbc.update("INSERT INTO mes_coat_event(return_line_id,receipt_id,event_type,quantity,actual_at,actor_id,actor_name,basis,evidence_type,location,operation_id)"
                +" VALUES(?,?,?,?,?,?,?,?,?,?,?)",id,receipt,kind,qty,at,actor(),SecurityUtils.getUsername(),basis,evidence,location,operation);
    }
    private long lastId() {return sum("SELECT LAST_INSERT_ID()");}
    private static void packages(boolean split,String released,String held) {
        if(!split || released.isEmpty() || held.isEmpty() || released.equalsIgnoreCase(held))
            throw fail("须按已批准的分包规则标出两个可区分的实际包件，否则整批待核",409);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> receive(long id,Input in) {
        return receive(id,in,false);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> exceptionReceive(long id,Input in) {
        return receive(id,in,true);
    }
    private Map<String,Object> receive(long id,Input in,boolean arrival) {
        lockDispatch(id);
        Map<String,Object> row=load(id,true); authorize(id,"receive");
        if (arrival) {
            requireArrivalPilot(row);
            in.checkResult="OPTIONAL".equals(row.get("checkMode"))?"SKIP":"PENDING";
            in.alreadyProcessed=false;
            in.location=required(in.location,160,"实际所在工位");
            in.basis="记录下一站实物到达";
            in.holdPackageCode=null;
        } else if (flag(row.get("arrivalOnly"))) {
            throw fail("请从异常收货或原交接入口登记实物",409);
        }
        long qty=positive(in.quantity);
        String basis=trim(in.basis,500), result=required(in.checkResult,16,"镀层确认结果"),location=trim(in.location,160);
        boolean processed=Boolean.TRUE.equals(in.alreadyProcessed);
        Timestamp actual=time(in.actualAt);
        if(!processed) requireActive(row);
        long total=num(row,"quantity");
        long prior=sum("SELECT COALESCE(SUM(quantity),0) FROM mes_coat_receipt WHERE return_line_id=?",id);
        boolean awaitingApproval=arrival && sum("SELECT COUNT(*) FROM mes_coat_receipt q WHERE q.return_line_id=? AND q.quantity>"+ALLOC,id)>0;
        if(awaitingApproval && in.handoffLineId!=null)
            throw fail("该批已有异常收货回执，请由高级职工关联原交接并审批",409);
        if(qty>total-prior) throw fail("实收超过本批剩余可收件数，请核对原记录",409);
        Map<String,Object> hand=null;
        if(in.handoffLineId!=null) {
            hand=handoffLine(id,row,in.handoffLineId);
            if(hand.get("assigned")!=null && num(hand,"assigned")!=actor()) throw fail("此派单只能由指定人员本人签收",403);
            if(qty>num(hand,"quantity")) throw fail("实收大于该交接明细，请分别核对批次",409);
        }
        if(qty>total-prior-reservedQuantity(id,row.get("targetStageId"),actor()))
            throw fail("本批包含已派给其他人员的交接，请由指定人员本人签收",403);
        String pkg=trim(in.packageCode,120),hold=trim(in.holdPackageCode,120);
        if(!arrival && !processed && !Arrays.asList("FAIL","PENDING").contains(result) && qty<total && (!flag(row.get("allowSplit")) || pkg.isEmpty())) throw fail("部分收货须有批准的分包规则和实际包件编号",409);
        if(!pkg.isEmpty() && sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=? AND (package_code=? OR hold_package_code=?)",id,pkg,pkg)>0)
            throw fail("该包件已有实收记录",409);
        long pass,ex=0; String status;
        switch(result) {
            case "PASS": pass=qty; status="READY"; break;
            case "SKIP":
                if(!"OPTIONAL".equals(row.get("checkMode"))) throw fail("本路线必须进行镀层确认",409);
                pass=qty; status="READY"; break;
            case "FAIL":
                pass=0; ex=in.exceptionQuantity==null?qty:positive(in.exceptionQuantity);
                if(ex>qty) throw fail("涉及件数超过实收",400);
                status="EXCEPTION"; break;
            case "PENDING": pass=0; status="PENDING_CHECK"; break;
            case "SPLIT":
                packages(flag(row.get("allowSplit")),pkg,hold);
                pass=positive(in.passQuantity);
                if(pass>=qty) throw fail("请核对分包件数",400);
                ex=qty-pass;
                if(in.exceptionQuantity!=null && in.exceptionQuantity!=ex) throw fail("异常件数与分包数不符",400);
                status="SPLIT"; break;
            default: throw fail("未知的镀层确认结果",400);
        }
        if(!hold.isEmpty() && sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=? AND (package_code=? OR hold_package_code=?)",id,hold,hold)>0)
            throw fail("隔离包件已有实收记录",409);
        long handed=sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,row.get("targetStageId"));
        if(ex>0 || processed) basis=required(basis,500,"异常原因或实际加工情况");
        if(processed) {pass=0; status="QA_HOLD";}
        String evidence="";
        if(!processed && "PENDING".equals(result) && proofQuantity(id)==total && (qty==total || flag(row.get("allowSplit")) && !pkg.isEmpty())) {
            pass=qty; status="READY"; evidence="EXISTING_PROOF";
        }
        if(!processed && ("PASS".equals(result) || "SPLIT".equals(result))) {
            evidence="INSPECT_NOW";
        }
        if(handed<prior+qty || pass<qty || processed) location=required(location,160,"实际所在工位");
        jdbc.update("INSERT INTO mes_coat_receipt(return_line_id,quantity,check_result,pass_quantity,exception_quantity,package_code,hold_package_code,"
                +"already_processed,status,location,basis,actual_at,actor_id,operation_id) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id,qty,result,pass,ex,pkg,hold,processed,status,location,basis,actual,actor(),in.operationId);
        long rid=lastId();
        event(id,rid,arrival?"ARRIVAL":"RECEIVE",qty,actual,basis,"",location,in.operationId);
        if(!evidence.isEmpty()) event(id,rid,"EXISTING_PROOF".equals(evidence)?"PROOF_LINKED":"CHECK",pass,now(),basis,evidence,location,in.operationId);
        if(processed) {
            long done=in.actualProcessedQuantity==null?qty:positive(in.actualProcessedQuantity);
            if(done>qty) throw fail("已加工件数超过实收",400);
            event(id,rid,"PROCESSED_FACT",done,actual,basis,"",location,in.operationId);
        }
        if(arrival && hand!=null) {
            linkArrival(row,receipt(id,rid),hand);
        } else if(!awaitingApproval) reconcile(id,row);
        PlatingService.refreshDispatchStatus(jdbc,num(row,"dispatchId"));
        advance(row);
        return lot(id);
    }
    private void requireArrivalPilot(Map<String,Object> row) {
        if(!flag(row.get("arrivalOnly"))) throw fail("此工单未启用异常收货试点",409);
    }
    private void lockDispatch(long lot) {
        List<Long> ids=jdbc.queryForList("SELECT l.dispatch_id FROM mes_plating_dispatch_line l "
                +"JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id WHERE r.return_line_id=?",Long.class,lot);
        if(ids.isEmpty()) throw fail("回厂批次不存在",404);
        jdbc.queryForObject("SELECT dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE",Long.class,ids.get(0));
    }
    // 先按人抵扣尚未关联的实收，剩余待签量才占用本批未实收余量。不同人的回执不能互抵。
    private long reservedQuantity(long id,Object target,Long excludeReceiver) {
        return sum("SELECT COALESCE(SUM(GREATEST(p.pending-COALESCE(held.unlinked,0),0)),0)"
                +" FROM (SELECT h.next_receiver_id AS receiver,SUM(hl.quantity-hl.received_quantity) AS pending"+HANDS
                +" AND hl.received_at IS NULL AND h.next_receiver_id IS NOT NULL GROUP BY h.next_receiver_id) p"
                +" LEFT JOIN (SELECT q.actor_id AS receiver,SUM(q.quantity-"+ALLOC+") AS unlinked"
                +" FROM mes_coat_receipt q WHERE q.return_line_id=? GROUP BY q.actor_id) held ON held.receiver=p.receiver"
                +" WHERE (? IS NULL OR p.receiver<>?)",id,target,id,excludeReceiver,excludeReceiver);
    }
    private void verifyReservations(Map<String,Object> row) {
        long id=num(row,"returnLineId");
        long physical=sum("SELECT COALESCE(SUM(quantity),0) FROM mes_coat_receipt WHERE return_line_id=?",id);
        if(reservedQuantity(id,row.get("targetStageId"),null)>num(row,"quantity")-physical)
            throw fail("所选人员与原实收回执不符，请按实收人和剩余数量分别交接",409);
    }
    private Map<String,Object> handoffLine(long id,Map<String,Object> row,long line) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT hl.handoff_line_id AS lid,h.handoff_id AS hid,"
                +"hl.quantity,hl.received_quantity AS linked,hl.received_at AS receivedAt,h.created_by AS sender,h.next_receiver_id AS assigned"
                +HANDS+" AND hl.handoff_line_id=? FOR UPDATE",id,row.get("targetStageId"),line);
        if(rows.isEmpty()) throw fail("交接明细与原实收批次不符",409);
        return rows.get(0);
    }
    private void linkArrival(Map<String,Object> row,Map<String,Object> receipt,Map<String,Object> hand) {
        // 补报由上一道独立审批，实收人始终取原始收货回执。
        if(hand.get("assigned")!=null && num(hand,"assigned")!=num(receipt,"actorId"))
            throw fail("原回执收货人与交接指定人员不一致，请主管核对",403);
        if(hand.get("receivedAt")!=null || num(hand,"linked")!=0)
            throw fail("该交接已有实收或差额，请从原记录核对",409);
        long open=num(receipt,"quantity")-num(receipt,"linkedQuantity");
        long linked=Math.min(open,num(hand,"quantity"));
        if(linked<=0) throw fail("该实收已完成核对",409);
        if(num(receipt,"actorId")==num(hand,"sender")) throw fail("交出人与实收人须分别核实",403);
        jdbc.update("INSERT INTO mes_coat_allocation(receipt_id,handoff_line_id,quantity) VALUES(?,?,?)",
                receipt.get("receiptId"),hand.get("lid"),linked);
        jdbc.update("UPDATE mes_plating_handoff_line SET received_quantity=?,received_by=?,received_at=?,receiver_remark=? WHERE handoff_line_id=?",
                linked,receipt.get("actorId"),receipt.get("actualAt"),linked<num(hand,"quantity")?"异常收货少收，差额待核对":"关联原实收回执",hand.get("lid"));
        verifyReservations(row);
        recordStageReceipt(row,num(hand,"lid"),linked,num(receipt,"actorId"));
        jdbc.update("UPDATE mes_plating_handoff h SET status=IF(EXISTS(SELECT 1 FROM mes_plating_handoff_line x "
                +"WHERE x.handoff_id=h.handoff_id AND x.received_at IS NULL),'PARTIAL_CONFIRM','CONFIRMED'),"
                +"confirmed_at=IF(status='CONFIRMED',NOW(),NULL) WHERE handoff_id=?",hand.get("hid"));
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> reconcileArrival(long id,Input in) {
        lockDispatch(id);
        Map<String,Object> row=load(id,true); authorize(id,"reconcile"); requireArrivalPilot(row); requireActive(row);
        assertReleaseAllowed(row,"stageId");
        Map<String,Object> original=receipt(id,in.receiptId);
        if(num(original,"actorId")==actor()) throw fail("实收人员不能替上一道确认补报",403);
        if(num(original,"linkedQuantity")>=num(original,"quantity")) throw fail("该实收已完成核对",409);
        long qty=positive(in.quantity);
        String ref=required(in.evidenceRef,120,"交接单或包件凭证编号");
        String basis=required(in.basis,350,"核对依据")+" · 凭证 "+ref;
        Timestamp at=time(in.actualAt);
        Map<String,Object> hand;
        if (ref.matches("(?i)H-[0-9]{1,18}")) {
            long reference=Long.parseLong(ref.substring(2));
            if(in.handoffLineId!=null && in.handoffLineId!=reference)
                throw fail("交接编号和选中的明细不一致",409);
            in.handoffLineId=reference;
        }
        if(in.handoffLineId!=null) {
            hand=handoffLine(id,row,in.handoffLineId);
            if(qty!=num(hand,"quantity")) throw fail("填写数量与原交接明细不一致",409);
        } else {
            long sent=sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,row.get("targetStageId"));
            if(qty>shipCapacity(id,num(row,"quantity"))-sent) throw fail("已有交接记录或已超出批次余量，请选择原交接单核对",409);
            if(sum("SELECT COUNT(*) FROM mes_coat_event WHERE return_line_id=? AND event_type='ARRIVAL_MATCH' AND evidence_ref=?",id,ref)>0)
                throw fail("该批次已使用此交接凭证",409);
            jdbc.update("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,status,created_by,operation_id,created_at)"
                    +" VALUES(?,?,?,?,?,'PENDING_CONFIRM',?,?,NOW())",row.get("dispatchId"),row.get("returnId"),at,row.get("targetStageId"),row.get("targetName"),actor(),in.operationId);
            long header=lastId();
            jdbc.update("INSERT INTO mes_plating_handoff_line(handoff_id,coat_return_line_id,quantity,received_quantity) VALUES(?,?,?,0)",header,id,qty);
            hand=handoffLine(id,row,lastId());
        }
        linkArrival(row,original,hand);
        event(id,in.receiptId,"ARRIVAL_MATCH",qty,at,basis+" · H-"+hand.get("lid"),
                "HANDOFF",String.valueOf(original.get("location")),in.operationId);
        jdbc.update("UPDATE mes_coat_event SET evidence_ref=? WHERE return_line_id=? AND operation_id=? AND event_type='ARRIVAL_MATCH'",ref,id,in.operationId);
        PlatingService.refreshDispatchStatus(jdbc,num(row,"dispatchId"));
        advance(row);
        return lot(id);
    }
    private Timestamp now() {return jdbc.queryForObject("SELECT NOW()",Timestamp.class);}
    @Transactional
    public Map<String,Object> makeup(long id,Input in) {
        Map<String,Object> row=load(id,true); authorize(id,"makeup"); requireActive(row);
        assertReleaseAllowed(row,"stageId");
        if(flag(row.get("arrivalOnly"))) throw fail("请从原实收回执进入补报核对",409);
        long qty=positive(in.quantity);
        String basis=required(in.basis,500,"核实交出的依据"),location=trim(in.location,160);
        Timestamp at=time(in.actualAt);
        long sent=sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,row.get("targetStageId"));
        if(qty>shipCapacity(id,num(row,"quantity"))-sent) throw fail("交出数量超过该回厂批次剩余数量",409);
        if(in.receiptId!=null) {
            Map<String,Object> q=receipt(id,in.receiptId);
            if(qty>num(q,"quantity")-num(q,"linkedQuantity")) throw fail("补报超过原实收记录待关联数",409);
            if(num(q,"actorId")==actor()) throw fail("交出人员不能代替接收方签收",403);
        }
        if(sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=? AND actor_id=?",id,actor())>0)
            throw fail("该批实收人员不能替上一站登记交出",403);
        jdbc.update("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,status,created_by,operation_id,created_at)"
                +" VALUES(?,?,?,?,?,'PENDING_CONFIRM',?,?,NOW())",row.get("dispatchId"),row.get("returnId"),at,row.get("targetStageId"),row.get("targetName"),actor(),in.operationId);
        long handoff=lastId();
        long left=qty;
        for(Map<String,Object> i:jdbc.queryForList("SELECT i.inspection_id AS iid,i.qualified_quantity-COALESCE("
                +"(SELECT SUM(h.quantity) FROM mes_plating_handoff_line h WHERE h.inspection_id=i.inspection_id),0) AS available"
                +" FROM mes_plating_inspection i WHERE i.return_line_id=? ORDER BY i.inspection_id FOR UPDATE",id)) {
            long take=Math.min(left,num(i,"available")); if(take<=0) continue;
            jdbc.update("INSERT INTO mes_plating_handoff_line(handoff_id,inspection_id,coat_return_line_id,quantity) VALUES(?,?,?,?)",
                    handoff,i.get("iid"),id,take); left-=take;
        }
        if(left>0) jdbc.update("INSERT INTO mes_plating_handoff_line(handoff_id,coat_return_line_id,quantity) VALUES(?,?,?)",handoff,id,left);
        boolean late=sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=?",id)>0;
        event(id,in.receiptId,late?"MAKEUP":"SEND",qty,at,basis,"HANDOFF",location,in.operationId);
        reconcile(id,row,in.receiptId);
        PlatingService.refreshDispatchStatus(jdbc,num(row,"dispatchId")); advance(row);
        return lot(id);
    }
    private Map<String,Object> receipt(long lot,Long rid) {
        if(rid==null) throw fail("请确认实收记录",400);
        for(Map<String,Object> r:jdbc.queryForList(RECEIPTS,lot)) if(num(r,"receiptId")==rid) return r;
        throw fail("该实收记录不属于此批次",409);
    }
    private long proofQuantity(long lot) {
        return sum("SELECT COALESCE(MAX(quantity),0) FROM mes_coat_event WHERE return_line_id=? AND event_type='COAT_PROOF'",lot);
    }
    @Transactional
    public Map<String,Object> proof(long id,Input in,List<StagePhotoService.PreparedPhoto> photos) {
        Map<String,Object> row=load(id,true); authorize(id,"proof"); requireActive(row);
        if (photos.isEmpty()) throw fail("请先拍照或上传本批镀层凭证照片",400);
        if (!"FORGEFLOW-N008".equals(row.get("sourceWorkshopCode")) && !"FORGEFLOW-N009".equals(row.get("sourceWorkshopCode")))
            throw fail("本批次未绑定有效的电镀工序或返工轮次",409);
        long qty=positive(in.quantity);
        if(qty!=num(row,"quantity") || !"REQUIRED".equals(row.get("checkMode")))
            throw fail("此处仅能登记本条必检路线整个实物批次的有效镀层凭证",409);
        if(proofQuantity(id)>0 || sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=?",id)>0)
            throw fail("该批已有凭证或实收记录，请按原记录复核",409);
        String evidence=required(in.evidenceType,24,"确认依据类型");
        String basis=required(in.basis,500,"核实依据");
        Timestamp at;
        if("ORIGINAL".equals(evidence)) {
            basis=required(required(in.evidenceSource,120,"原始凭证来源")+" / "+required(in.evidenceRef,120,"原始凭证编号")+" · "+basis,500,"凭证及依据");
            at=time(in.actualAt);
        } else if("INSPECT_NOW".equals(evidence)) at=now();
        else throw fail("只能依据原始凭证或当前实物检查登记",400);
        event(id,null,"COAT_PROOF",qty,at,basis,evidence,trim(in.location,160),in.operationId);
        long eventId=lastId();
        for (int i=0;i<photos.size();i++) {
            String operation=UUID.nameUUIDFromBytes(("coating-proof:"+id+":"+in.operationId+":"+i).getBytes(StandardCharsets.UTF_8)).toString();
            stagePhotos.saveCoatingProofPhoto(eventId,id,num(row,"workorderId"),num(row,"stageId"),(int)num(row,"attemptNo"),operation,photos.get(i));
        }
        return lot(id);
    }

    public Map<String,Object> proofPhoto(long id,long photoId) {
        authorize(id,"proof");
        return stagePhotos.coatingProofPhotoContent(id,photoId);
    }
    @Transactional
    public Map<String,Object> review(long id,Input in) {
        Map<String,Object> row=load(id,true); authorize(id,"review");
        Map<String,Object> q=receipt(id,in.receiptId);
        if("QA_HOLD".equals(q.get("status")) && !quality()) throw fail("实际已加工的货须由质检人员决定复核",403);
        if("READY".equals(q.get("status"))) throw fail("该记录已确认，请保留原凭证",409);
        String basis=required(in.basis,500,"复核依据");
        String kind=required(in.decision,20,"复核结论");
        long qty=num(q,"quantity"),pass;
        String state="",pkg=trim(in.packageCode,120),hold=trim(in.holdPackageCode,120);
        String evidence=trim(in.evidenceType,24);
        Timestamp at;
        if("RELEASE".equals(kind)) {
            if("ORIGINAL".equals(evidence)) {
                String ref=required(in.evidenceRef,120,"原始凭证编号"),source=required(in.evidenceSource,120,"原始凭证来源");
                basis=required(source+" / "+ref+" · "+basis,500,"凭证及依据");
                at=time(in.actualAt);
            } else if("INSPECT_NOW".equals(evidence)) at=now();
            else throw fail("请选择原始凭证核实或现在实物检查",400);
            pass=in.passQuantity==null?qty:positive(in.passQuantity);
            if(pass>qty || pass<num(q,"passQuantity")) throw fail("复核可放行件数无效",409);
            if(qty<num(row,"quantity") && (!flag(row.get("allowSplit")) || (pkg.isEmpty() && String.valueOf(q.get("packageCode")).isEmpty())))
                throw fail("部分实收需要已批准的分包规则和可识别的实际包件",409);
            if(pass<qty) {packages(flag(row.get("allowSplit")),pkg,hold); state="SPLIT";}
            else state="READY";
        } else if("HOLD".equals(kind)) {
            at=now(); pass=num(q,"startedQuantity");
            if(pass>0) throw fail("该实收已有开工记录，请隔离并交质检核对",409);
            state="QA_HOLD".equals(q.get("status"))?"QA_HOLD":"EXCEPTION";
        } else throw fail("复核结论无效",400);
        jdbc.update("UPDATE mes_coat_receipt SET pass_quantity=?,status=?,package_code=IF(?='',package_code,?),"
                +"hold_package_code=IF(?='',hold_package_code,?) WHERE receipt_id=?",pass,state,pkg,pkg,hold,hold,in.receiptId);
        event(id,in.receiptId,"REVIEW_"+kind,pass,at,basis,evidence,String.valueOf(q.get("location")),in.operationId);
        advance(row);
        return lot(id);
    }
    @Transactional
    public Map<String,Object> movement(long id,Input in,boolean forward) {
        Map<String,Object> row=load(id,true); authorize(id,"receive");
        if(flag(row.get("arrivalOnly"))) throw fail("上色报工请使用该岗位的原流程",409);
        if(sum("SELECT COUNT(*) FROM mes_coat_receipt q JOIN mes_plating_return_line r ON r.return_line_id=q.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND q.status='QA_HOLD'",row.get("workorderId"))>0)
            throw fail("已加工异常正待质检复核，暂停该单后续流转",409);
        if(sum("SELECT COUNT(*) FROM badge_order_flow f JOIN badge_order_stage t ON t.flow_id=f.flow_id"
                +" WHERE t.stage_id=? AND f.flow_status='ACTIVE' AND t.stage_status IN ('BLOCKED','WAIT_RECEIVE','IN_PROGRESS')",
                row.get("targetStageId"))==0) throw fail("上色工序当前状态不能登记加工或交接",409);
        Map<String,Object> q=receipt(id,in.receiptId);
        long qty=positive(in.quantity);
        if(forward) assertReleaseAllowed(row,"targetStageId");
        long available=forward?num(q,"startedQuantity")-num(q,"forwardedQuantity"):
                released(q)-num(q,"startedQuantity");
        if(qty>available) throw fail("本包件可操作数量不足，请先核对交接及镀层确认",409);
        event(id,in.receiptId,forward?"FORWARD":"START",qty,time(in.actualAt),trim(in.basis,500),"",String.valueOf(q.get("location")),in.operationId);
        return lot(id);
    }
    void reconcile(long id,Map<String,Object> r) {reconcile(id,r,null);}
    private void reconcile(long id,Map<String,Object> r,Long preferredReceipt) {
        List<Map<String,Object>> hands=jdbc.queryForList("SELECT hl.handoff_line_id AS lid,hl.handoff_id AS hid,h.created_by AS sender,"
                +"hl.quantity,hl.received_quantity AS linked,h.operation_id AS outgoingOperation,h.next_receiver_id AS assigned,"
                +"(SELECT COALESCE(SUM(sibling.quantity),0) FROM mes_plating_handoff_line sibling LEFT JOIN mes_plating_inspection si"
                +" ON si.inspection_id=sibling.inspection_id WHERE sibling.handoff_id=h.handoff_id AND COALESCE(sibling.coat_return_line_id,si.return_line_id)=?) AS headerLotQuantity,"
                +"(SELECT e.receipt_id FROM mes_coat_event e WHERE e.return_line_id=? AND e.operation_id=h.operation_id AND e.event_type IN ('SEND','MAKEUP') LIMIT 1) AS namedReceipt"+HANDS+" AND hl.received_at IS NULL ORDER BY hl.handoff_line_id FOR UPDATE",id,id,id,r.get("targetStageId"));
        List<Map<String,Object>> receipts=jdbc.queryForList(RECEIPTS,id);
        if(preferredReceipt!=null) receipts.sort(Comparator.comparingInt(q->num(q,"receiptId")==preferredReceipt?0:1));
        for(Map<String,Object> h:hands) {
            long remaining=num(h,"quantity")-num(h,"linked");
            for(Map<String,Object> q:receipts) {
                // 旧试点允许先实收后交出。只按已留痕的实收人关联，不能用交出人的身份签收。
                if(h.get("assigned")!=null && num(h,"assigned")!=num(q,"actorId")) continue;
                long open=num(q,"quantity")-num(q,"linkedQuantity");
                if(open<=0 || remaining<=0) continue;
                if(h.get("namedReceipt")!=null && num(h,"namedReceipt")!=num(q,"receiptId")) continue;
                boolean verified=h.get("namedReceipt")!=null || num(h,"headerLotQuantity")==num(r,"quantity") || num(q,"quantity")==num(r,"quantity");
                if(flag(r.get("arrivalOnly"))) verified=num(h,"headerLotQuantity")==num(r,"quantity")
                        && num(q,"quantity")==num(r,"quantity");
                if(!verified) continue;
                if(num(q,"actorId")==num(h,"sender")) throw fail("交出人与实收人须分别核实",403);
                long take=Math.min(open,remaining);
                jdbc.update("INSERT INTO mes_coat_allocation(receipt_id,handoff_line_id,quantity) VALUES(?,?,?)"
                        +" ON DUPLICATE KEY UPDATE quantity=quantity+VALUES(quantity)",q.get("receiptId"),h.get("lid"),take);
                remaining-=take;
                jdbc.update("UPDATE mes_plating_handoff_line SET received_quantity=received_quantity+?,received_by=?,"
                        +"received_at=IF(?=0,?,NULL) WHERE handoff_line_id=?",take,q.get("actorId"),remaining,q.get("actualAt"),h.get("lid"));
                q.put("linkedQuantity",num(q,"linkedQuantity")+take);
                if (remaining==0) recordStageReceipt(r,num(h,"lid"),num(h,"quantity"),num(q,"actorId"));
            }
            if(remaining==0) {
                jdbc.update("UPDATE mes_plating_handoff h SET status=IF(EXISTS(SELECT 1 FROM mes_plating_handoff_line x"
                        +" WHERE x.handoff_id=h.handoff_id AND x.received_at IS NULL),'PARTIAL_CONFIRM','CONFIRMED'),"
                        +"confirmed_at=IF(status='CONFIRMED',NOW(),NULL) WHERE handoff_id=?",h.get("hid"));
            }
        }
        if(!hands.isEmpty()) verifyReservations(r);
    }
    public void assertWholeStageMayProceed(long workorderId,long stageId) {
        List<Map<String,Object>> routes=jdbc.queryForList("SELECT source_stage_id AS stageId,target_stage_id AS targetStageId,c.arrival_only AS arrivalOnly"
                +" FROM mes_coat_route c JOIN badge_order_stage s ON s.stage_id=c.source_stage_id"
                +" WHERE s.workorder_id=? AND (c.source_stage_id=? OR c.target_stage_id=?) FOR UPDATE",workorderId,stageId,stageId);
        if(routes.isEmpty()) return;
        Map<String,Object> route=routes.get(0);
        if(!allReleased(route)) throw fail("仍有实收、镀层确认或交接未核对，只能按已放行的包件办理",409);
    }
    private boolean allReleased(Map<String,Object> route) {
        long source=num(route,"stageId"),target=num(route,"targetStageId");
        List<Map<String,Object>> lots=jdbc.queryForList("SELECT r.return_line_id AS lot,r.quantity"+FROM+" WHERE l.stage_id=?",source);
        if(lots.isEmpty()) return false;
        long ordered=sum("SELECT CAST(w.quantity AS SIGNED) FROM pro_workorder w JOIN badge_order_stage s ON s.workorder_id=w.workorder_id WHERE s.stage_id=?",source);
        long sent=sum("SELECT COALESCE(SUM(sent_quantity),0) FROM mes_plating_dispatch_line WHERE stage_id=? AND is_remake=0",source);
        if(sent<ordered) return false;
        long net=0,closed=sum("SELECT COALESCE(SUM(x.settled_quantity),0) FROM mes_plating_shortage_resolution x"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=x.dispatch_line_id WHERE l.stage_id=? AND x.resolution_type='CLOSE_SHORT'",source);
        for(Map<String,Object> lot:lots) {
            long id=num(lot,"lot"),qty=num(lot,"quantity"),capacity=shipCapacity(id,qty);
            if(sum("SELECT COALESCE(SUM(defect_quantity),0) FROM mes_plating_inspection WHERE return_line_id=?",id)>0) return false;
            if(flag(route.get("arrivalOnly")) && sum("SELECT COUNT(*)"+HANDS+" AND hl.received_at IS NOT NULL AND hl.received_quantity<hl.quantity",id,target)>0)
                return false;
            long eligible=jdbc.queryForList(RECEIPTS,id).stream().mapToLong(CoatingService::released).sum();
            if(eligible!=capacity || sum("SELECT COUNT(*) FROM mes_coat_receipt WHERE return_line_id=? AND status='QA_HOLD'",id)>0) return false;
            net+=eligible;
        }
        return net>0 && net+closed==sent;
    }
    private void advance(Map<String,Object> row) {
        if(!allReleased(row)) return;
        long source=num(row,"stageId"),target=num(row,"targetStageId");
        List<Map<String,Object>> flows=jdbc.queryForList("SELECT f.flow_id AS fid,s.seq_no AS sourceSeq,t.seq_no AS targetSeq,s.attempt_no AS sourceAttempt,"
                +"t.attempt_no AS targetAttempt,f.current_stage_id AS currentStageId FROM badge_order_stage s"
                +" JOIN badge_order_flow f ON f.flow_id=s.flow_id JOIN badge_order_stage t ON t.flow_id=f.flow_id"
                +" WHERE s.stage_id=? AND t.stage_id=? AND f.flow_status='ACTIVE' AND s.stage_status='IN_PROGRESS'"
                +" AND ((f.current_stage_id=s.stage_id AND t.stage_status='BLOCKED')"
                +" OR (f.current_stage_id=t.stage_id AND t.stage_status='IN_PROGRESS')) FOR UPDATE",source,target);
        if(flows.isEmpty()) return;
        Map<String,Object> f=flows.get(0);
        boolean late=num(f,"currentStageId")==target;
        if (late && (stageExceptions==null || !stageExceptions.pendingDownstreamReceipt(
                num(row,"workorderId"),source,(int)num(f,"sourceAttempt")))) return;
        assertReleaseAllowed(row,"stageId");
        if(sum("SELECT COUNT(*) FROM badge_order_stage WHERE flow_id=? AND seq_no>? AND seq_no<? AND stage_status<>'SKIPPED'",
                f.get("fid"),f.get("sourceSeq"),f.get("targetSeq"))>0) throw fail("中间存在未处理的工序，请主管核对已确认的路线",409);
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_by=?,completed_at=NOW(),updated_at=NOW() WHERE stage_id=?",actor(),source);
        flowEvent(source,"STAGE_COMPLETED","IN_PROGRESS","DONE",actor(),"电镀上色试点上游整批已交接");
        if (late) {
            jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=? AND current_stage_id=?",f.get("fid"),target);
            return;
        }
        Map<String,Object> receipt=jdbc.queryForMap("SELECT q.actual_at AS actual,q.actor_id AS receiver FROM mes_coat_receipt q"
                +" JOIN mes_plating_return_line r ON r.return_line_id=q.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" WHERE l.stage_id=? ORDER BY q.receipt_id DESC LIMIT 1",source);
        boolean waiting=flag(row.get("arrivalOnly"));
        jdbc.update("UPDATE badge_order_stage SET stage_status=?,handed_off_at=NOW(),received_at=?,received_by=?,updated_at=NOW() WHERE stage_id=?",
                waiting?"WAIT_RECEIVE":"IN_PROGRESS",waiting?null:receipt.get("actual"),waiting?null:receipt.get("receiver"),target);
        flowEvent(target,"HANDOFF_READY","BLOCKED","WAIT_RECEIVE",actor(),"电镀交接完成");
        if(!waiting) flowEvent(target,"RECEIVED_STARTED","WAIT_RECEIVE","IN_PROGRESS",num(receipt,"receiver"),"上色入站镀层及实收已核实");
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+?,updated_at=NOW() WHERE flow_id=? AND current_stage_id=?",target,waiting?1:2,f.get("fid"),source);
    }
    private void assertReleaseAllowed(Map<String,Object> row,String stageField) {
        if (stageExceptions==null) return;
        long order=num(row,"workorderId"),stage=num(row,stageField);
        jdbc.queryForObject("SELECT flow_id FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",Long.class,order);
        Integer attempt=jdbc.queryForObject("SELECT attempt_no FROM badge_order_stage WHERE stage_id=? AND workorder_id=?",
                Integer.class,stage,order);
        stageExceptions.assertSpecializedReleaseAllowed(order,stage,attempt);
    }
    private void recordStageReceipt(Map<String,Object> row,long line,long quantity,long receiver) {
        if (stageExceptions!=null) stageExceptions.recordSpecializedReceipt(num(row,"workorderId"),num(row,"stageId"),
                num(row,"targetStageId"),quantity,"H-"+line,"PLATING_HANDOFF_LINE",line,receiver);
    }
    private void flowEvent(long stage,String type,String from,String to,long who,String note) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,"
                +"remark,operation_id,source,created_at) SELECT flow_id,workorder_id,stage_id,?,attempt_no,?,?,?,?,?,?,'AUTHENTICATED_API',NOW()"
                +" FROM badge_order_stage WHERE stage_id=?",type,from,to,who,workshop(stage),note,UUID.randomUUID().toString(),stage);
    }
    private long workshop(long stage) {return sum("SELECT workshop_id FROM badge_order_stage WHERE stage_id=?",stage);}

    boolean enrolledSource(long stage) {
        return sum("SELECT COUNT(*) FROM mes_coat_route WHERE source_stage_id=?",stage)>0;
    }
    boolean enrolledHandoff(long handoff) {
        return sum("SELECT COUNT(*) FROM mes_plating_handoff h JOIN mes_coat_route c ON c.target_stage_id=h.next_stage_id WHERE h.handoff_id=?",handoff)>0;
    }
    boolean arrivalHandoff(long handoff) {
        return sum("SELECT COUNT(*) FROM mes_plating_handoff h JOIN mes_coat_route c ON c.target_stage_id=h.next_stage_id "
                +"WHERE h.handoff_id=? AND c.arrival_only=1",handoff)>0;
    }

    void receiveNormalHandoff(long handoff,long line,long quantity,String operation) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT "+FIELDS+FROM
                +" JOIN mes_plating_handoff_line hl ON hl.coat_return_line_id=r.return_line_id OR hl.inspection_id IN "
                +" (SELECT i.inspection_id FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id)"
                +" WHERE hl.handoff_id=? AND hl.handoff_line_id=?",handoff,line);
        if(rows.size()!=1) throw fail("请核实交接批次",409);
        if(quantity<=0) throw fail("请通过补报核对记录交接差额",409);
        Map<String,Object> row=rows.get(0);
        Input in=new Input();
        in.operationId=UUID.nameUUIDFromBytes((operation+":"+line).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        in.quantity=quantity;
        in.location=String.valueOf(row.get("targetName"));
        in.actualAt=now().toLocalDateTime().toString();
        in.handoffLineId=line;
        exceptionReceive(num(row,"returnLineId"),in);
    }
    void requireSameTarget(long source,long target) {
        if(sum("SELECT COUNT(*) FROM mes_coat_route WHERE source_stage_id=? AND target_stage_id<>?",source,target)>0)
            throw fail("本单已配置上色试点，请先由主管核对既有规则",409);
    }
    void validateLegacySend(long inspection,long qty) {
        List<Map<String,Object>> lots=jdbc.queryForList("SELECT "+FIELDS+FROM+" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
                +" WHERE i.inspection_id=? FOR UPDATE",inspection);
        if(lots.isEmpty()) return;
        Map<String,Object> row=lots.get(0); long id=num(row,"returnLineId");
        long sent=sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,row.get("targetStageId"));
        if(qty>shipCapacity(id,num(row,"quantity"))-sent) throw fail("该批次已有交出记录，请核实交接编号",409);
    }
    void acceptLegacyHandoff(long handoff) {
        if(!enrolledHandoff(handoff)) return;
        List<Map<String,Object>> lots=jdbc.queryForList("SELECT DISTINCT "+FIELDS+FROM+" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id"
                +" JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id WHERE hl.handoff_id=?",handoff);
        for(Map<String,Object> row:lots) {
            long id=num(row,"returnLineId");
            if(sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,row.get("targetStageId"))>shipCapacity(id,num(row,"quantity")))
                throw fail("该批次交接总数超过可交件数",409);
            // The ordinary handoff is evidence for a late report. An approver links it to the original arrival.
            if(flag(row.get("arrivalOnly"))) verifyReservations(row);
            else {
                reconcile(id,row);
                advance(row);
            }
        }
    }
    void validateCorrection(long dispatch) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT "+FIELDS+FROM+" WHERE l.dispatch_id=? FOR UPDATE",dispatch);
        for(Map<String,Object> r:rows) {
            long id=num(r,"returnLineId");
            if(shipCapacity(id,num(r,"quantity"))<sum("SELECT COALESCE(SUM(hl.quantity),0)"+HANDS,id,r.get("targetStageId"))
                    || num(r,"quantity")<sum("SELECT COALESCE(SUM(quantity),0) FROM mes_coat_receipt WHERE return_line_id=?",id)
                    || sum("SELECT COUNT(*)"+HANDS+" AND (hl.received_quantity<>(SELECT COALESCE(SUM(a.quantity),0) FROM mes_coat_allocation a"
                    +" WHERE a.handoff_line_id=hl.handoff_line_id) OR hl.received_quantity>hl.quantity)",id,r.get("targetStageId"))>0)
                throw fail("更正与上色实收或已关联交接数量不符，请核实原批次",409);
        }
    }
}
