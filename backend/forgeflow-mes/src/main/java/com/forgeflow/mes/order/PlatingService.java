package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;

/** Audited, batch-based ledger for external plating. It deliberately keeps returned, replate and handed-off quantities separate. */
@Service
public class PlatingService {
    private boolean mobileEnabled;

    // Bind all write guards to the same conditional bean that serves the mobile UI.
    @Autowired(required=false)
    void enableMobile(PlatingMobileService mobile) {
        mobileEnabled=true;
    }

    static final String FIRST_PENDING="l.sent_quantity-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=0),0)"
            +"-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line child ON child.dispatch_line_id=r.dispatch_line_id WHERE child.remake_parent_line_id=l.dispatch_line_id AND r.is_replate=0),0)"
            +"-COALESCE((SELECT SUM(s.settled_quantity) FROM mes_plating_shortage_resolution s WHERE s.dispatch_line_id=l.dispatch_line_id AND s.resolution_type='CLOSE_SHORT'),0)";
    // Persisted outbound batch sequence; legacy rows fall back to per-order+stage dispatch order; remake rows have no normal batch number.
    static final String OUTBOUND_BATCH_NO_SQL = "(CASE WHEN l.is_remake=1 THEN NULL ELSE COALESCE(l.outbound_seq,"
            + "(SELECT COUNT(DISTINCT xb.dispatch_id) FROM mes_plating_dispatch_line xb"
            + " WHERE xb.workorder_id=l.workorder_id AND xb.stage_id=l.stage_id AND xb.is_remake=0 AND xb.dispatch_id<=l.dispatch_id)) END)";
    static final String REPLATE_PENDING="p.quantity-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.replate_dispatch_id=p.replate_dispatch_id),0)";
    static final String REPLATE_TO_DISPATCH = "COALESCE((SELECT SUM(i.replate_quantity)"
            + " FROM mes_plating_inspection i WHERE i.return_line_id=rl.return_line_id),0)"
            + "-COALESCE((SELECT SUM(p.quantity) FROM mes_plating_replate_dispatch p WHERE p.source_return_line_id=rl.return_line_id),0)"
            + "-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.source_return_line_id=rl.return_line_id"
            + " AND r.is_replate=1 AND r.replate_dispatch_id IS NULL),0)";
    static final String INSPECTION_PENDING = "rl.quantity-COALESCE((SELECT SUM(i.quantity)"
            + " FROM mes_plating_inspection i WHERE i.return_line_id=rl.return_line_id),0)"
            + "-COALESCE((SELECT SUM(x.quantity) FROM mes_plating_handoff_line x WHERE x.coat_return_line_id=rl.return_line_id"
            + " AND x.inspection_id IS NULL AND "+CoatingService.SHIPMENT_REPLACES_CHECK+"),0)";
    static final String HANDOFF_PENDING = "i.qualified_quantity-COALESCE((SELECT SUM(hl.quantity)"
            + " FROM mes_plating_handoff_line hl WHERE hl.inspection_id=i.inspection_id),0)";
    private static final String COLOR_SQL="COALESCE(NULLIF(l.plating_color,''),TRIM(w.plating_requirements))";
    private static final Map<String,String> STAGE_CODES;
    static { Map<String,String> stages=new LinkedHashMap<>();stages.put("BEFORE","FORGEFLOW-N008");stages.put("AFTER","FORGEFLOW-N009");STAGE_CODES=Collections.unmodifiableMap(stages); }
    private static final String FROM_ORDER_STAGES = " FROM pro_workorder w"
        + " JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
        + " JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id";
    private static final String RELEASED_STAMPING_BATCHES = " FROM mes_stamping_batch b"
        + " JOIN badge_order_stage p ON p.stage_id=b.stage_id AND p.attempt_no=b.attempt_no"
        + " WHERE b.workorder_id=s.workorder_id AND b.next_stage_id=s.stage_id"
        + " AND b.photo_pass=1 AND b.quantity_pass=1"
        + " AND p.flow_id=s.flow_id AND p.seq_no=s.seq_no-1 AND p.workshop_code_snapshot='FORGEFLOW-N005'";
    static final String PLATING_STAGE_AVAILABLE = ExecutionGuard.LEGACY_FLOW+" AND (s.stage_id=f.current_stage_id OR"
        + " (s.workshop_code_snapshot='FORGEFLOW-N008' AND EXISTS (SELECT 1" + RELEASED_STAMPING_BATCHES
        + " AND p.stage_id=f.current_stage_id AND p.stage_status='IN_PROGRESS')))";
    private static final String STAMPING_CAPACITY = "LEAST(w.quantity,COALESCE((SELECT SUM(b.actual_quantity)"
        + RELEASED_STAMPING_BATCHES + "),0))";
    private static final String EXCEPTION_RECEIPTS = " FROM mes_stage_exception_case x WHERE x.workorder_id=s.workorder_id"
        + " AND x.target_stage_id=s.stage_id AND x.target_attempt_no=s.attempt_no AND x.kind='EXCEPTION'";
    private static final String EXCEPTION_CAPACITY = "COALESCE((SELECT SUM(x.quantity)" + EXCEPTION_RECEIPTS
        + " AND x.status IN ('PENDING','APPROVED')),0)";
    private static final String HAS_EXCEPTION_RECEIPT = "EXISTS(SELECT 1" + EXCEPTION_RECEIPTS + ")";
    private static final String LATE_NATIVE_HANDOFF = "EXISTS(SELECT 1 FROM mes_stage_exception_case x"
        + " WHERE x.workorder_id=p.workorder_id AND x.kind='EXCEPTION' AND x.status='PENDING'"
        + " AND x.source_stage_id=p.stage_id AND x.source_attempt_no=p.attempt_no"
        + " AND x.target_stage_id=n.stage_id AND x.target_attempt_no=n.attempt_no"
        + " AND f.current_stage_id=n.stage_id AND n.stage_status='IN_PROGRESS')";
    static final String STAMPING_CONTROLS_CAPACITY = "s.workshop_code_snapshot='FORGEFLOW-N008'"
        + " AND EXISTS (SELECT 1 FROM mes_stamping_order i WHERE i.workorder_id=s.workorder_id)"
        + " AND (COALESCE(f.template_version,'')<>'multi-v1' OR EXISTS (SELECT 1 FROM badge_order_stage p"
        + " WHERE p.flow_id=s.flow_id AND p.seq_no=s.seq_no-1 AND p.workshop_code_snapshot='FORGEFLOW-N005'))";
    // 非直连电镀须整单交接。仿珐琅以上色报工合格件数为上限，不能用开单数补齐损耗。
    private static final String INDIRECT_CAPACITY = "LEAST(w.quantity,COALESCE((SELECT SUM(b.actual_quantity)"
        + " FROM mes_stamping_batch b JOIN badge_order_stage p ON p.stage_id=b.stage_id AND p.attempt_no=b.attempt_no"
        + " WHERE p.flow_id=s.flow_id AND p.seq_no>0 AND p.seq_no<s.seq_no AND p.stage_status='DONE'"
        + " AND b.photo_pass=1 AND b.quantity_pass=1 AND b.next_stage_id IS NOT NULL),"
        + " (SELECT m.passed FROM mes_route_receipt m JOIN badge_order_stage p ON p.stage_id=m.stage_id AND p.attempt_no=m.attempt_no"
        + " WHERE p.flow_id=s.flow_id AND p.seq_no>0 AND p.seq_no<s.seq_no AND p.stage_status='DONE'"
        + " AND p.workshop_code_snapshot='FORGEFLOW-N025' AND m.status='PASS' AND m.sent=m.got AND m.got=m.passed AND m.passed=w.quantity),0),"
        + " COALESCE((SELECT COALESCE(r.quantity,0) FROM badge_order_stage a LEFT JOIN mes_coloring_job j"
        + " ON j.stage_id=a.stage_id AND j.status='DONE' LEFT JOIN mes_coloring_report r ON r.job_id=j.job_id AND r.flow_advanced=1"
        + " WHERE a.flow_id=s.flow_id AND a.seq_no>0 AND a.seq_no<s.seq_no AND a.workshop_code_snapshot='FORGEFLOW-N011'"
        + " ORDER BY r.report_id DESC LIMIT 1),w.quantity))";
    static final String STAGE_CAPACITY_SQL="(CASE WHEN " + STAMPING_CONTROLS_CAPACITY
        + " THEN LEAST(w.quantity,GREATEST(" + STAMPING_CAPACITY + "," + EXCEPTION_CAPACITY + "))"
        + " WHEN " + HAS_EXCEPTION_RECEIPT + " THEN LEAST(w.quantity," + EXCEPTION_CAPACITY + ")"
        + " WHEN f.template_version='multi-v1' AND s.workshop_code_snapshot='FORGEFLOW-N008' THEN "+INDIRECT_CAPACITY
        + " WHEN s.workshop_code_snapshot='FORGEFLOW-N009' AND EXISTS (SELECT 1 FROM badge_order_stage p JOIN mes_plating_dispatch_line pd ON pd.stage_id=p.stage_id WHERE p.workorder_id=w.workorder_id AND p.seq_no=s.seq_no-1 AND p.workshop_code_snapshot='FORGEFLOW-N008') THEN COALESCE((SELECT SUM(hl.received_quantity) FROM badge_order_stage p JOIN mes_plating_dispatch_line pd ON pd.stage_id=p.stage_id JOIN mes_plating_dispatch d ON d.dispatch_id=pd.dispatch_id AND d.stage_key='BEFORE' JOIN mes_plating_return_line rl ON rl.dispatch_line_id=pd.dispatch_line_id JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id AND h.status='CONFIRMED' WHERE p.workorder_id=w.workorder_id AND p.seq_no=s.seq_no-1 AND p.workshop_code_snapshot='FORGEFLOW-N008'),0) ELSE CAST(w.quantity AS DECIMAL(18,3)) END)";
    private final CoatingService coating;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;
    private final OrderArtworkService artwork;
    private final BatchEvidenceStore files;
    private final ObjectMapper mapper;
    @Autowired(required = false)
    private StageExceptionService stageExceptions;
    @Autowired
    private StagePhotoService stagePhotos;

    public PlatingService(JdbcTemplate jdbc, PlatformTransactionManager manager, OrderArtworkService artwork,
                          BatchEvidenceStore files, ObjectMapper mapper, CoatingService coating) {
        this.coating=coating;
        this.jdbc=jdbc; this.tx=new TransactionTemplate(manager); this.artwork=artwork; this.files=files; this.mapper=mapper;
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.readTx=new TransactionTemplate(manager);
        this.readTx.setReadOnly(true);
    }

    // A disabled workshop keeps its memberships for history, but they cannot authorize new work or receipt replays.
    static final String ACTIVE_MEMBERS = "(SELECT m.user_id,m.workshop_id FROM badge_user_department m"
            + " JOIN md_workshop ws ON ws.workshop_id=m.workshop_id WHERE ws.enable_flag='Y')";
    static final String DISPATCH_DEPARTMENT_SCOPE = "(EXISTS (SELECT 1 FROM mes_plating_dispatch_line dl WHERE dl.dispatch_id=d.dispatch_id)"
            + " AND NOT EXISTS (SELECT 1 FROM mes_plating_dispatch_line dl WHERE dl.dispatch_id=d.dispatch_id"
            + " AND NOT EXISTS (SELECT 1 FROM badge_order_stage ds JOIN "+ACTIVE_MEMBERS+" ud ON ud.workshop_id=ds.workshop_id"
            + " WHERE ds.stage_id=dl.stage_id AND ds.workorder_id=dl.workorder_id AND ud.user_id=?)))";
    static final String HANDOFF_RECEIVER_SCOPE = "(h.created_by<>? AND (h.next_receiver_id IS NULL OR h.next_receiver_id=?)"
            + " AND EXISTS (SELECT 1 FROM badge_order_stage ns JOIN "+ACTIVE_MEMBERS+" ud ON ud.workshop_id=ns.workshop_id"
            + " WHERE ns.stage_id=h.next_stage_id AND ud.user_id=?))";
    // Coating pilots have their own two-party receipt and approval rules.
    private static final String ACTIVE_TARGET = " FROM badge_order_stage dest JOIN md_workshop ws"
            + " ON ws.workshop_id=dest.workshop_id AND ws.enable_flag='Y'";
    private static final String COLORING_OVERRIDE_SCOPE = "EXISTS(SELECT 1"+ACTIVE_TARGET
            + " WHERE dest.stage_id=h.next_stage_id AND dest.workshop_code_snapshot='FORGEFLOW-N011'"
            + " AND NOT EXISTS (SELECT 1 FROM mes_coat_route c WHERE c.target_stage_id=dest.stage_id))";

    String receiptOverrideSql(Long actor) {
        return mobileEnabled && SecurityUtils.isAdmin(actor) ? "(h.next_receiver_id IS NULL AND "+COLORING_OVERRIDE_SCOPE+")" : "0";
    }

    String receiptScope(Long actor, List<Object> args) {
        if (SecurityUtils.isAdmin(actor)) {
            args.add(actor);
            Collections.addAll(args,actor,actor,actor);
            return "((h.next_receiver_id IS NULL AND EXISTS(SELECT 1"+ACTIVE_TARGET+" WHERE dest.stage_id=h.next_stage_id)"
                    +" AND (h.created_by<>? OR " + receiptOverrideSql(actor) + "))"
                    +" OR "+HANDOFF_RECEIVER_SCOPE+")";
        }
        Collections.addAll(args,actor,actor,actor);
        return HANDOFF_RECEIVER_SCOPE;
    }

    static void requireWorkbenchAccess(String lane) {
        boolean manage = has("mes:plating:manage");
        boolean work = manage || has("mes:plating:work");
        boolean receive = has("badge:flow:receive");
        boolean allowed;
        switch (lane) {
            case "SEND": case "RETURN": case "ALL": allowed = work; break;
            case "HANDOFF": allowed = work || receive; break;
            case "CORRECTION": allowed = manage || receive; break;
            default: allowed = manage;
        }
        if (!allowed) throw bad("当前角色无权查看此电镀待办",403);
    }

    public Map<String,Object> scope() {
        if (has("mes:plating:manage") || has("badge:flow:receive")) {
            return map("stageKeys",STAGE_CODES.keySet());
        }
        requireWorkbenchAccess("RETURN");
        return map("stageKeys",assignedPlatingStages());
    }

    private List<String> assignedPlatingStages() {
        List<String> codes=jdbc.queryForList("SELECT w.workshop_code FROM badge_user_department u"
                +" JOIN md_workshop w ON w.workshop_id=u.workshop_id WHERE u.user_id=? AND w.enable_flag='Y'"
                +" UNION SELECT s.workshop_code_snapshot FROM "+ACTIVE_MEMBERS+" u JOIN badge_order_stage s"
                +" ON s.workshop_id=u.workshop_id WHERE u.user_id=? AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')",
                String.class,SecurityUtils.getUserId(),SecurityUtils.getUserId());
        List<String> allowed=new ArrayList<>();
        for(String phase:STAGE_CODES.keySet()) if(codes.contains(STAGE_CODES.get(phase))) allowed.add(phase);
        return allowed;
    }

    public Map<String,Object> tasks(String stageKey, String search, int pageNum, int pageSize) {
        return tasks(stageKey,search,pageNum,pageSize,BusinessDateRange.UNFILTERED);
    }

    public Map<String,Object> tasks(String stageKey,String search,int pageNum,int pageSize,BusinessDateRange range) {
        requireWorkbenchAccess("HANDOFF");
        Collection<String> stages = stageKey == null || "ALL".equalsIgnoreCase(stageKey.trim())
                ? STAGE_CODES.keySet() : Collections.singletonList(stage(stageKey.trim()));
        String term = search == null ? "" : search.trim();
        if (term.length() > 128) throw bad("搜索内容过长",400);
        int page = Math.max(1, Math.min(pageNum,100000));
        int size = Math.max(1, Math.min(pageSize,50));
        return readTx.execute(status -> taskSections(stages,term,page,size,range));
    }

    private Map<String,Object> taskSections(Collection<String> stages,String term,int page,int size,BusinessDateRange range) {
        boolean manage = has("mes:plating:manage");
        boolean work = has("mes:plating:work");
        boolean receive = has("badge:flow:receive");
        Collection<String> workStages = manage ? STAGE_CODES.keySet()
                : work ? assignedPlatingStages() : Collections.emptyList();
        List<Map<String,Object>> sections = new ArrayList<>();
        for (String phase : stages) {
            boolean canWork = workStages.contains(phase);
            if (canWork) {
                sections.add(taskSection(phase,"SEND",term,page,size,range));
                sections.add(taskSection(phase,"RETURN",term,page,size,range));
            }
            if (manage) {
                sections.add(taskSection(phase,"INSPECTION",term,page,size,range));
                sections.add(taskSection(phase,"REPLATE",term,page,size,range));
            }
            if (canWork || receive) sections.add(taskSection(phase,"HANDOFF",term,page,size,range));
        }
        return map("sections",sections,"pageNum",page,"pageSize",size);
    }

    private Map<String,Object> taskSection(String phase,String lane,String search,int page,int size,BusinessDateRange range) {
        Map<String,Object> result = workbench(phase,lane,search,page,size,true,range);
        return map("stageKey",phase,"lane",lane,"total",result.get("total"),"rows",result.get("rows"));
    }

    public Map<String,Object> workbench(String stageKey,String lane,String search,int pageNum,int pageSize) {
        return workbench(stageKey,lane,search,pageNum,pageSize,BusinessDateRange.UNFILTERED);
    }

    public Map<String,Object> workbench(String stageKey,String lane,String search,int pageNum,int pageSize,
                                        BusinessDateRange range) {
        return workbench(stageKey,lane,search,pageNum,pageSize,false,range);
    }

    private Map<String,Object> workbench(String stageKey,String lane,String search,int pageNum,int pageSize,
                                         boolean tasksOnly,BusinessDateRange range) {
        stageKey=stage(stageKey); lane=lane==null?"ALL":lane.toUpperCase(Locale.ROOT);
        boolean replateTask=tasksOnly&&"REPLATE".equals(lane);
        if(!replateTask&&!Arrays.asList("SEND","RETURN","INSPECTION","EXCEPTION","HANDOFF","HANDOFF_REVIEW","SHORTAGE","CORRECTION","ALL").contains(lane)) throw bad("工序列表无效",400);
        requireWorkbenchAccess(lane);
        if(range.active() && !tasksOnly && !"SEND".equals(lane) && !"INSPECTION".equals(lane)) throw bad("此列表不适用到岗日期",400);
        boolean manage=has("mes:plating:manage"), workScoped=has("mes:plating:work")&&!manage;
        boolean receive=has("badge:flow:receive");
        long actor=SecurityUtils.getUserId();
        int page=Math.max(1,Math.min(pageNum,100000)), size=Math.max(1,Math.min(pageSize,50));
        String term=search==null?"":search.trim(); if(term.length()>128)throw bad("搜索内容过长",400);
        String taskTerm=tasksOnly ? term : null;
        List<Map<String,Object>> rows=new ArrayList<>(); long total=0;
        List<Map<String,Object>> supplierBalances=null;
        if("SEND".equals(lane)) {
            return eligible(stageKey,term,page,size,tasksOnly,range);
        }
        if("ALL".equals(lane)||"RETURN".equals(lane)) {
            List<Object> args=new ArrayList<>(); args.add(stageKey); String where=" WHERE d.stage_key=?";
            if(workScoped){where+=" AND "+DISPATCH_DEPARTMENT_SCOPE;args.add(actor);}
            if("RETURN".equals(lane)&&!tasksOnly)supplierBalances=supplierBalances(where,args,term);
            boolean lineMatched=tasksOnly&&(!term.isEmpty()||range.active());
            if(lineMatched){
                where+=" AND "+pendingReturnTaskMatch(term,args,range);
            } else if(!term.isEmpty()){
                where+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR EXISTS(SELECT 1 FROM mes_plating_dispatch_line x JOIN pro_workorder w ON w.workorder_id=x.workorder_id WHERE x.dispatch_id=d.dispatch_id AND (w.design_no LIKE ? ESCAPE '!' OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR x.source_batch LIKE ? ESCAPE '!')) OR EXISTS(SELECT 1 FROM mes_plating_replate_dispatch rp JOIN mes_plating_return_line rr ON rr.return_line_id=rp.source_return_line_id JOIN mes_plating_dispatch_line dx ON dx.dispatch_line_id=rr.dispatch_line_id WHERE dx.dispatch_id=d.dispatch_id AND COALESCE(rp.supplier_name,'厂内返镀') LIKE ? ESCAPE '!'))";
                String like="%"+escapeLike(term)+"%";
                for(int i=0;i<6;i++)args.add(like);
            }
            if("RETURN".equals(lane)&&!lineMatched){
                where+=" AND (EXISTS(SELECT 1 FROM mes_plating_dispatch_line l WHERE l.dispatch_id=d.dispatch_id AND "+FIRST_PENDING+">0) OR EXISTS(SELECT 1 FROM mes_plating_replate_dispatch p JOIN mes_plating_return_line source ON source.return_line_id=p.source_return_line_id JOIN mes_plating_dispatch_line pl ON pl.dispatch_line_id=source.dispatch_line_id WHERE pl.dispatch_id=d.dispatch_id AND "+REPLATE_PENDING+">0))";
            }
            total=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch d"+where,Long.class,args.toArray());
            args.add(size); args.add((page-1)*size);
            List<Map<String,Object>> headers=jdbc.queryForList("SELECT d.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,d.stage_key AS stageKey,d.supplier_name AS supplierName,d.sent_at AS sentAt,d.expected_return_at AS expectedReturnAt,d.status, d.created_at AS createdAt FROM mes_plating_dispatch d"+where+" ORDER BY d.dispatch_id DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> h:headers){enrichDispatch(h,taskTerm,range);rows.add(h);}
        } else if("INSPECTION".equals(lane)||replateTask) {
            String pending=replateTask ? REPLATE_TO_DISPATCH : INSPECTION_PENDING;
            String where=" WHERE d.stage_key=?";
            List<Object> args=new ArrayList<>();args.add(stageKey);
            if(!tasksOnly||term.isEmpty()) {
                where+=" AND EXISTS (SELECT 1 FROM mes_plating_return_line rl"
                        +" WHERE rl.return_id=r.return_id AND "+pending+">0)";
            }
            if(tasksOnly&&!term.isEmpty()){
                where+=" AND "+returnHeaderTaskMatch(term,args,pending,false);
            } else if(!term.isEmpty()){where+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR EXISTS(SELECT 1 FROM mes_plating_return_line l JOIN mes_plating_dispatch_line x ON x.dispatch_line_id=l.dispatch_line_id JOIN pro_workorder w ON w.workorder_id=x.workorder_id WHERE l.return_id=r.return_id AND (w.design_no LIKE ? ESCAPE '!' OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR x.source_batch LIKE ? ESCAPE '!' OR CONCAT('R-',l.return_line_id) LIKE ? ESCAPE '!')))";String like="%"+escapeLike(term)+"%";Collections.addAll(args,like,like,like,like,like,like);}
            where+=range.beijingTimes("r.received_at",args);
            total=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_return r JOIN mes_plating_dispatch d ON d.dispatch_id=r.dispatch_id"+where,Long.class,args.toArray());
            args.add(size);args.add((page-1)*size);
            List<Map<String,Object>> headers=jdbc.queryForList("SELECT r.return_id AS returnId,r.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,d.stage_key AS stageKey,d.supplier_name AS supplierName,r.received_at AS receivedAt,r.created_at AS createdAt,r.created_by AS createdBy,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS receiverName FROM mes_plating_return r JOIN mes_plating_dispatch d ON d.dispatch_id=r.dispatch_id LEFT JOIN sys_user u ON u.user_id=r.created_by"+where+" ORDER BY r.return_id DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> h:headers){attachReturnLines(h,taskTerm,pending);rows.add(h);}
        } else if("HANDOFF".equals(lane)) {
            String where=" WHERE d.stage_key=?";
            if(tasksOnly) {
                where+=" AND h.status IN ('PENDING_CONFIRM','PARTIAL_CONFIRM')";
                if(term.isEmpty()) {
                    where+=" AND EXISTS (SELECT 1 FROM mes_plating_handoff_line hl"
                            +" WHERE hl.handoff_id=h.handoff_id AND hl.received_at IS NULL)";
                }
            } else {
                where+=" AND h.status<>'CONFIRMED'";
            }
            List<Object> args=new ArrayList<>();args.add(stageKey);
            if(!manage){
                List<String> scopes=new ArrayList<>();
                if(workScoped){scopes.add(DISPATCH_DEPARTMENT_SCOPE);args.add(actor);}
                if(receive){scopes.add(HANDOFF_RECEIVER_SCOPE);Collections.addAll(args,actor,actor,actor);}
                where+=" AND ("+String.join(" OR ",scopes)+")";
            }
            if(tasksOnly&&!term.isEmpty()){
                where+=" AND "+waitingHandoffTaskMatch(term,args);
            } else if(!term.isEmpty()){
                where+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR h.next_stage_name LIKE ? ESCAPE '!'"
                        +" OR EXISTS (SELECT 1 FROM mes_plating_handoff_line hl LEFT JOIN mes_plating_inspection hi ON hi.inspection_id=hl.inspection_id"
                        +" JOIN mes_plating_return_line hr ON hr.return_line_id=COALESCE(hl.coat_return_line_id,hi.return_line_id)"
                        +" JOIN mes_plating_dispatch_line hd ON hd.dispatch_line_id=hr.dispatch_line_id"
                        +" JOIN pro_workorder hw ON hw.workorder_id=hd.workorder_id WHERE hl.handoff_id=h.handoff_id AND"
                        +" (CAST(hw.serial_no AS CHAR) LIKE ? ESCAPE '!' OR hw.design_no LIKE ? ESCAPE '!' OR hd.source_batch LIKE ? ESCAPE '!'"
                        +" OR CONCAT('R-',hr.return_line_id) LIKE ? ESCAPE '!' OR CONCAT('H-',hl.handoff_line_id) LIKE ? ESCAPE '!')))";
                String like="%"+escapeLike(term)+"%";
                Collections.addAll(args,like,like,like,like,like,like,like,like);
            }
            where+=range.beijingTimes("h.handoff_at",args);
            long waitingTotal=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_handoff h JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id"+where,Long.class,args.toArray());
            total=waitingTotal;
            long offset=(page-1L)*size;
            args.add(size);args.add(offset);
            List<Map<String,Object>> headers=jdbc.queryForList("SELECT h.handoff_id AS handoffId,h.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,d.stage_key AS stageKey,h.handoff_at AS handoffAt,h.next_stage_id AS nextStageId,h.next_stage_name AS nextStageName,h.next_receiver_id AS nextReceiverId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nextReceiverName,h.status,h.created_by AS createdBy,"+receiptOverrideSql(actor)+" AS adminOverride,'WAITING_CONFIRM' AS rowType FROM mes_plating_handoff h JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id LEFT JOIN sys_user u ON u.user_id=h.next_receiver_id"+where+" ORDER BY h.handoff_id DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> h:headers){
                h.put("lines",handoffLines(n(h.get("handoffId")),taskTerm));
                boolean override=isSet(h.get("adminOverride"));
                h.put("adminOverride",override);
                h.put("canReceive",override || receiverCanRead(h));
                h.put("canViewDispatch",dispatchCanRead(n(h.get("dispatchId"))));
                rows.add(h);
            }
            if(manage||workScoped){
                String readyWhere=" WHERE d.stage_key=?";
                if(!tasksOnly||term.isEmpty()) {
                    readyWhere+=" AND EXISTS (SELECT 1 FROM mes_plating_return_line rl"
                            +" JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id WHERE rl.return_id=r.return_id"
                            +" AND "+HANDOFF_PENDING+">0)";
                }
                List<Object> readyArgs=new ArrayList<>();readyArgs.add(stageKey);
                if(workScoped){readyWhere+=" AND "+DISPATCH_DEPARTMENT_SCOPE;readyArgs.add(actor);}
                if(tasksOnly&&!term.isEmpty()){
                    readyWhere+=" AND "+returnHeaderTaskMatch(term,readyArgs,HANDOFF_PENDING,true);
                } else if(!term.isEmpty()){
                    readyWhere+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!'"
                            +" OR EXISTS (SELECT 1 FROM mes_plating_return_line q JOIN mes_plating_dispatch_line ql ON ql.dispatch_line_id=q.dispatch_line_id"
                            +" JOIN pro_workorder qw ON qw.workorder_id=ql.workorder_id WHERE q.return_id=r.return_id AND"
                            +" (qw.design_no LIKE ? ESCAPE '!' OR CAST(qw.serial_no AS CHAR) LIKE ? ESCAPE '!' OR ql.source_batch LIKE ? ESCAPE '!'"
                            +" OR CONCAT('R-',q.return_line_id) LIKE ? ESCAPE '!')))";
                    String like="%"+escapeLike(term)+"%";
                    Collections.addAll(readyArgs,like,like,like,like,like,like);
                }
                readyWhere+=range.beijingTimes("r.received_at",readyArgs);
                total+=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_return r JOIN mes_plating_dispatch d ON d.dispatch_id=r.dispatch_id"+readyWhere,Long.class,readyArgs.toArray());
                long readyOffset=Math.max(0,offset-waitingTotal);
                if(rows.size()<size && offset<total) {
                    Collections.addAll(readyArgs,size-rows.size(),readyOffset);
                    List<Map<String,Object>> ready=jdbc.queryForList("SELECT r.return_id AS returnId,r.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,d.stage_key AS stageKey,d.supplier_name AS supplierName,r.received_at AS receivedAt,'READY' AS rowType FROM mes_plating_return r JOIN mes_plating_dispatch d ON d.dispatch_id=r.dispatch_id"+readyWhere+" ORDER BY r.return_id DESC LIMIT ? OFFSET ?",readyArgs.toArray());
                    for(Map<String,Object> h:ready){
                        List<Map<String,Object>> readyLines=readyHandoffLines(n(h.get("returnId")),taskTerm);
                        h.put("nextStageName",readyLines.isEmpty()?null:readyLines.get(0).get("nextStageName"));
                        h.put("lines",readyLines);
                        h.put("canViewDispatch",true);
                        rows.add(h);
                    }
                }
            }
        } else if("HANDOFF_REVIEW".equals(lane)) {
            return handoffReviews(stageKey,term,page,size);
        } else if("EXCEPTION".equals(lane)) {
            List<Object> args=new ArrayList<>();args.add(stageKey);String where=" WHERE d.stage_key=? AND i.defect_quantity>0";
            if(!term.isEmpty()){where+=" AND (d.dispatch_no LIKE ? OR d.supplier_name LIKE ? OR w.design_no LIKE ? OR CAST(w.serial_no AS CHAR) LIKE ?)";String like="%"+escapeLike(term)+"%";args.add(like);args.add(like);args.add(like);args.add(like);}
            total=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_return b ON b.return_id=r.return_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id JOIN pro_workorder w ON w.workorder_id=l.workorder_id"+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);
            rows=jdbc.queryForList("SELECT i.inspection_id AS inspectionId,r.return_id AS returnId,b.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,d.stage_key AS stageKey,d.supplier_name AS supplierName,b.received_at AS receivedAt,l.dispatch_line_id AS dispatchLineId,w.workorder_id AS workorderId,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.product_name AS productName,i.quantity,i.qualified_quantity AS qualifiedQuantity,i.replate_quantity AS replateQuantity,i.defect_quantity AS defectQuantity,i.remark,i.inspected_at AS inspectedAt,'PENDING_DECISION' AS status FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_return b ON b.return_id=r.return_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id JOIN pro_workorder w ON w.workorder_id=l.workorder_id"+where+" ORDER BY i.inspection_id DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> row:rows)row.put("decisionNotes",jdbc.queryForList("SELECT decision_id AS decisionId,note,created_by AS createdBy,created_at AS createdAt FROM mes_plating_exception_decision WHERE inspection_id=? ORDER BY decision_id",row.get("inspectionId")));
        } else if("SHORTAGE".equals(lane)) {
            String source=" FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
                    +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id WHERE d.stage_key=? AND "+FIRST_PENDING+">0";
            List<Object> args=new ArrayList<>();args.add(stageKey);
            if(!term.isEmpty()){
                source+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!'"
                        +" OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR l.source_batch LIKE ? ESCAPE '!')";
                String like="%"+escapeLike(term)+"%";
                Collections.addAll(args,like,like,like,like,like);
            }
            total=jdbc.queryForObject("SELECT COUNT(*)"+source,Long.class,args.toArray());
            Collections.addAll(args,size,(page-1L)*size);
            rows=jdbc.queryForList("SELECT l.dispatch_line_id AS dispatchLineId,d.dispatch_id AS dispatchId,d.dispatch_no AS dispatchNo,"
                    +"d.supplier_name AS supplierName,w.workorder_id AS workorderId,w.design_no AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,"
                    +"l.sent_quantity AS sentQuantity,COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=0),0) AS returnedQuantity,"
                    +FIRST_PENDING+" AS pendingReturnQuantity"+source+" ORDER BY l.dispatch_line_id LIMIT ? OFFSET ?",args.toArray());
        } else if("CORRECTION".equals(lane)) {
            String where=" WHERE c.status='PENDING_RECEIVER' AND d.stage_key=?";List<Object> args=new ArrayList<>();args.add(stageKey);
            if(!manage){where+=" AND c.created_by<>? AND "+HANDOFF_RECEIVER_SCOPE;Collections.addAll(args,actor,actor,actor,actor);}
            if(!term.isEmpty()){
                where+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR c.reason LIKE ? ESCAPE '!'"
                        +" OR EXISTS (SELECT 1 FROM mes_plating_handoff_line hl JOIN mes_plating_inspection hi ON hi.inspection_id=hl.inspection_id"
                        +" JOIN mes_plating_return_line hr ON hr.return_line_id=hi.return_line_id JOIN mes_plating_dispatch_line hd ON hd.dispatch_line_id=hr.dispatch_line_id"
                        +" JOIN pro_workorder hw ON hw.workorder_id=hd.workorder_id WHERE hl.handoff_id=h.handoff_id AND"
                        +" (CAST(hw.serial_no AS CHAR) LIKE ? ESCAPE '!' OR hw.design_no LIKE ? ESCAPE '!' OR hd.source_batch LIKE ? ESCAPE '!')))";
                String like="%"+escapeLike(term)+"%";
                Collections.addAll(args,like,like,like,like,like,like);
            }
            total=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_correction c JOIN mes_plating_handoff h ON h.handoff_id=c.handoff_id JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id"+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);
            rows=jdbc.queryForList("SELECT c.correction_id AS correctionId,c.record_type AS recordType,c.record_id AS recordId,c.field_name AS field,c.old_value AS oldValue,c.new_value AS newValue,c.reason,c.created_by AS requestedBy,c.created_at AS createdAt,c.status,c.handoff_id AS handoffId,h.created_by AS createdBy,h.next_stage_id AS nextStageId,h.next_receiver_id AS nextReceiverId,d.dispatch_no AS dispatchNo,h.next_stage_name AS nextStageName FROM mes_plating_correction c JOIN mes_plating_handoff h ON h.handoff_id=c.handoff_id JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id"+where+" ORDER BY c.correction_id DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> row:rows) row.put("canConfirm",n(row.get("requestedBy"))!=actor&&receiverCanRead(row));
        }
        Map<String,Object> result=map("rows",rows,"total",total,"pageNum",page,"pageSize",size);
        if(supplierBalances!=null)result.put("supplierBalances",supplierBalances);
        return result;
    }

    private static String pendingReturnTaskMatch(String term,List<Object> args,BusinessDateRange range) {
        String first = firstReturnTaskLineFilter(term,args,range);
        String replate = replateTaskLineFilter(term,args,range);
        return "(EXISTS (SELECT 1 FROM mes_plating_dispatch_line l"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" WHERE l.dispatch_id=d.dispatch_id"+first+")"
                +" OR EXISTS (SELECT 1 FROM mes_plating_replate_dispatch p"
                +" JOIN mes_plating_return_line source ON source.return_line_id=p.source_return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=source.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" WHERE l.dispatch_id=d.dispatch_id"+replate+"))";
    }

    private static String firstReturnTaskLineFilter(String term,List<Object> args,BusinessDateRange range) {
        String pending = " AND "+FIRST_PENDING+">0"+range.beijingTimes("d.sent_at",args);
        if(term.isEmpty()) return pending;
        String match = taskMatch(term,args,"d.dispatch_no","d.supplier_name","w.design_no","w.workorder_code",
                "CAST(w.serial_no AS CHAR)","l.source_batch");
        String receipt = taskMatch(term,args,"CONCAT('R-',rl.return_line_id)");
        return pending+" AND ("+match+" OR EXISTS (SELECT 1 FROM mes_plating_return_line rl"
                +" WHERE rl.dispatch_line_id=l.dispatch_line_id AND rl.is_replate=0 AND "+receipt+"))";
    }

    private static String replateTaskLineFilter(String term,List<Object> args,BusinessDateRange range) {
        String pending = " AND "+REPLATE_PENDING+">0"+range.beijingTimes("p.sent_at",args);
        if(term.isEmpty()) return pending;
        String match = taskMatch(term,args,"d.dispatch_no","d.supplier_name","w.design_no","w.workorder_code",
                "CAST(w.serial_no AS CHAR)","l.source_batch","COALESCE(p.supplier_name,'厂内返镀')",
                "CONCAT('RPD-',p.replate_dispatch_id)","CONCAT('R-',source.return_line_id)");
        String receipt = taskMatch(term,args,"CONCAT('R-',rl.return_line_id)");
        return pending+" AND ("+match+" OR EXISTS (SELECT 1 FROM mes_plating_return_line rl"
                +" WHERE rl.replate_dispatch_id=p.replate_dispatch_id AND "+receipt+"))";
    }

    private static String returnHeaderTaskMatch(String term,List<Object> args,String pending,boolean readyHandoff) {
        return "EXISTS (SELECT 1 FROM mes_plating_return_line rl"
                +(readyHandoff ? " JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id" : "")
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id WHERE rl.return_id=r.return_id"
                +" AND "+pending+">0"
                +returnTaskLineMatch(term,args)+")";
    }

    private static String returnTaskLineMatch(String term,List<Object> args) {
        return term.isEmpty() ? "" : " AND "+taskMatch(term,args,"d.dispatch_no","d.supplier_name",
                "w.design_no","w.workorder_code","CAST(w.serial_no AS CHAR)","l.source_batch",
                "CONCAT('R-',rl.return_line_id)");
    }

    private static String waitingHandoffTaskMatch(String term,List<Object> args) {
        return "EXISTS (SELECT 1 FROM mes_plating_handoff_line hl"
                +" LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line rl ON rl.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id)"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" WHERE hl.handoff_id=h.handoff_id"+waitingHandoffTaskLineFilter(term,args)+")";
    }

    private static String waitingHandoffTaskLineFilter(String term,List<Object> args) {
        String pending = " AND hl.received_at IS NULL";
        if(term.isEmpty()) return pending;
        return pending+" AND "+taskMatch(term,args,"d.dispatch_no","d.supplier_name","h.next_stage_name",
                "CAST(w.serial_no AS CHAR)","w.design_no","w.workorder_code","l.source_batch",
                "CONCAT('R-',rl.return_line_id)","CONCAT('H-',hl.handoff_line_id)");
    }

    private List<Map<String,Object>> readyHandoffLines(long returnId,String taskTerm) {
        List<Object> args = new ArrayList<>();
        args.add(returnId);
        String filter = taskTerm == null ? "" : returnTaskLineMatch(taskTerm,args);
        List<Map<String,Object>> lines=jdbc.queryForList("SELECT i.inspection_id AS inspectionId,"
                +" rl.return_line_id AS returnLineId,l.dispatch_line_id AS dispatchLineId,i.qualified_quantity AS qualifiedQuantity,"
                +HANDOFF_PENDING+" AS qualifiedUnhandedQuantity,l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,"
                +" l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"+COLOR_SQL+" AS platingColor,"
                +" l.outbound_seq AS outboundSeq,l.is_remake AS isRemake,"+OUTBOUND_BATCH_NO_SQL+" AS outboundBatchNo,"
                +" COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,"
                +" w.design_no AS designNo,w.product_name AS productName FROM mes_plating_return_line rl"
                +" JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +(filter.isEmpty() ? "" : " JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id")
                +" WHERE rl.return_id=? AND "+HANDOFF_PENDING+">0"+filter
                +" ORDER BY rl.return_line_id,i.inspection_id",args.toArray());
        for(Map<String,Object> line:lines) addRoutePreview(line);
        return lines;
    }

    private static String taskMatch(String term,List<Object> args,String... fields) {
        String pattern=escapeLike(term.toLowerCase(Locale.ROOT));
        if(!term.matches("(?i)(?:R|H|RPD)-[0-9]+")) pattern="%"+pattern+"%";
        StringJoiner alternatives=new StringJoiner(" OR ","(",")");
        for(String field:fields) {
            alternatives.add("LOWER("+field+") LIKE ? ESCAPE '!'");
            args.add(pattern);
        }
        return alternatives.toString();
    }

    public Map<String,Object> eligible(String stageKey,String search,int pageNum,int pageSize) {
        return eligible(stageKey,search,pageNum,pageSize,false,BusinessDateRange.UNFILTERED);
    }

    private Map<String,Object> eligible(String stageKey,String search,int pageNum,int pageSize,
                                       boolean tasksOnly,BusinessDateRange range) {
        stageKey=stage(stageKey);String code=STAGE_CODES.get(stageKey),term=search==null?"":search.trim();boolean workScoped=has("mes:plating:work")&&!has("mes:plating:manage");if(term.length()>128)throw bad("搜索内容过长",400);
        int page=Math.max(1,Math.min(pageNum,100000)),size=Math.max(1,Math.min(pageSize,50));String where=" WHERE COALESCE(w.parent_id,0)=0 AND w.status<>'CANCELED' AND w.serial_no IS NOT NULL AND s.workshop_code_snapshot=? AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND f.flow_status='ACTIVE' AND "+PLATING_STAGE_AVAILABLE+" AND (w.plating_requirements IS NOT NULL AND TRIM(w.plating_requirements)<>'')";
        List<Object> args=new ArrayList<>();args.add(code);if(workScoped){where+=" AND EXISTS(SELECT 1 FROM "+ACTIVE_MEMBERS+" au WHERE au.workshop_id=s.workshop_id AND au.user_id=?)";args.add(SecurityUtils.getUserId());}
        if(tasksOnly&&!term.isEmpty()){
            String order=taskMatch(term,args,"w.design_no","w.workorder_code","CAST(w.serial_no AS CHAR)");
            String releasedBatch=taskMatch(term,args,"b.batch_no");
            String receivedBatch=taskMatch(term,args,"l.source_batch","CONCAT('R-',rl.return_line_id)",
                    "CONCAT('H-',hl.handoff_line_id)");
            where+=" AND ("+order+" OR EXISTS (SELECT 1"+RELEASED_STAMPING_BATCHES+" AND "+releasedBatch+")"
                    +" OR EXISTS (SELECT 1 FROM mes_plating_handoff h"
                    +" JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id"
                    +" LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                    +" JOIN mes_plating_return_line rl ON rl.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id)"
                    +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                    +" WHERE h.next_stage_id=s.stage_id AND l.workorder_id=w.workorder_id"
                    +" AND hl.received_at IS NOT NULL AND hl.received_quantity>0 AND "+receivedBatch+"))";
        } else if(!term.isEmpty()){where+=" AND (w.design_no LIKE ? OR w.workorder_code LIKE ? OR CAST(w.serial_no AS CHAR) LIKE ?)";String like="%"+escapeLike(term)+"%";args.add(like);args.add(like);args.add(like);}
         String sentStageKey="CASE WHEN s.workshop_code_snapshot='FORGEFLOW-N009' THEN 'AFTER' ELSE 'BEFORE' END";
         String sent="COALESCE((SELECT SUM(x.sent_quantity) FROM mes_plating_dispatch_line x"
                 +" JOIN mes_plating_dispatch d ON d.dispatch_id=x.dispatch_id WHERE x.workorder_id=w.workorder_id"
                 +" AND d.stage_key="+sentStageKey+" AND x.is_remake=0 AND (COALESCE(f.template_version,'')<>'multi-v1'"
                 +" OR (x.stage_id=s.stage_id AND x.stage_attempt_no=s.attempt_no))),0)";
         where+=" AND "+STAGE_CAPACITY_SQL+">"+sent+range.stageArrivals("s",args);
        long total=jdbc.queryForObject("SELECT COUNT(*)"+FROM_ORDER_STAGES+where,Long.class,args.toArray());
        args.add(size);args.add((page-1)*size);
         List<Map<String,Object>> rows=jdbc.queryForList("SELECT w.workorder_id AS workorderId,s.stage_id AS stageId,f.version AS stageVersion,s.attempt_no AS attemptNo,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.product_name AS productName,"+STAGE_CAPACITY_SQL+" AS stageCapacityQuantity," + sent + " AS sentQuantity,w.plating_requirements AS platingRequirements,(SELECT ns.workshop_name_snapshot FROM mes_plating_route_confirmation rc JOIN badge_order_stage ns ON ns.stage_id=rc.next_stage_id JOIN md_workshop nw ON nw.workshop_id=ns.workshop_id AND nw.enable_flag='Y' WHERE rc.stage_id=s.stage_id AND ns.flow_id=s.flow_id AND ns.stage_status='BLOCKED') AS nextStageName,"
                + "(SELECT GREATEST(COALESCE(MAX(x.outbound_seq),0),COUNT(DISTINCT x.dispatch_id))+1"
                + " FROM mes_plating_dispatch_line x WHERE x.workorder_id=w.workorder_id AND x.stage_id=s.stage_id AND x.is_remake=0) AS outboundBatchNo"
                + FROM_ORDER_STAGES+where+" ORDER BY w.serial_no DESC LIMIT ? OFFSET ?",args.toArray());
         for(Map<String,Object> row:rows){long remaining=n(row.get("stageCapacityQuantity"))-n(row.get("sentQuantity"));row.put("remainingQuantity",Math.max(0,remaining));row.put("quantity",Math.max(0,remaining));}
        Map<String,Object> result=new LinkedHashMap<>();result.put("rows",rows);result.put("total",total);result.put("pageNum",page);result.put("pageSize",size);return result;
    }

    /**
     * Lists the system-managed dispatch sources for up to 50 work orders on one plating phase.
     * Ineligible orders stay in the response with {@code eligible=false} and a reason so the UI can
     * disable only that line without hiding the other selected orders.
     */
    public List<Map<String,Object>> dispatchSources(String stageKey,String workorderIds) {
        requireWorkbenchAccess("SEND");
        String phase=stage(stageKey==null||stageKey.trim().isEmpty()?"BEFORE":stageKey.trim());
        List<Long> ids=parseWorkorderIds(workorderIds);
        boolean workScoped=has("mes:plating:work")&&!has("mes:plating:manage");
        long actor=SecurityUtils.getUserId();
        StringBuilder placeholders=new StringBuilder();
        for(int i=0;i<ids.size();i++){if(i>0)placeholders.append(',');placeholders.append('?');}
        List<Object> args=new ArrayList<>();
        args.add(phase);
        args.add(STAGE_CODES.get(phase));
        args.addAll(ids);
        List<Map<String,Object>> metadataRows=jdbc.queryForList("SELECT w.workorder_id AS workorderId,w.status AS orderStatus,"
                +" COALESCE(w.parent_id,0) AS parentId,CAST(w.serial_no AS CHAR) AS serialNo,"
                +" TRIM(COALESCE(w.plating_requirements,'')) AS platingRequirements,f.flow_status AS flowStatus,"
                +" f.version AS stageVersion,s.stage_id AS stageId,s.attempt_no AS attemptNo,s.stage_status AS stageStatus,"
                +" s.workshop_id AS workshopId,CASE WHEN "+PLATING_STAGE_AVAILABLE+" THEN 1 ELSE 0 END AS stageAvailable,"
                +" "+STAGE_CAPACITY_SQL+" AS stageCapacityQuantity,"
                +" COALESCE((SELECT SUM(x.sent_quantity) FROM mes_plating_dispatch_line x"
                +" JOIN mes_plating_dispatch dx ON dx.dispatch_id=x.dispatch_id WHERE x.workorder_id=w.workorder_id"
                +" AND dx.stage_key=? AND x.is_remake=0 AND (COALESCE(f.template_version,'')<>'multi-v1'"
                +" OR (x.stage_id=s.stage_id AND x.stage_attempt_no=s.attempt_no))),0) AS sentQuantity,"
                +" (SELECT GREATEST(COALESCE(MAX(x.outbound_seq),0),COUNT(DISTINCT x.dispatch_id))+1"
                +" FROM mes_plating_dispatch_line x WHERE x.workorder_id=w.workorder_id AND x.stage_id=s.stage_id AND x.is_remake=0) AS nextOutboundSeq"
                +" FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id"
                +" LEFT JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id"
                +" AND s.workshop_code_snapshot=? WHERE "+ExecutionGuard.LEGACY_FLOW
                +" AND w.workorder_id IN ("+placeholders+")",args.toArray());
        Map<Long,Map<String,Object>> metadata=new LinkedHashMap<>();
        for(Map<String,Object> row:metadataRows) {
            long id=n(row.get("workorderId"));
            Map<String,Object> previous=metadata.get(id);
            if(previous==null || !dispatchSourceStageUsable(previous) && dispatchSourceStageUsable(row)) metadata.put(id,row);
        }
        Map<Long,List<Map<String,Object>>> groupedSources=new HashMap<>();
        for(Map<String,Object> row:PlatingSourceCatalog.rowsForOrders(jdbc,ids))
            groupedSources.computeIfAbsent(n(row.get("workorderId")),key->new ArrayList<>()).add(row);
        List<Map<String,Object>> result=new ArrayList<>();
        for(long orderId:ids) result.add(dispatchSourceItem(orderId,metadata.get(orderId),
                groupedSources.get(orderId),phase,workScoped,actor));
        return result;
    }

    private static boolean dispatchSourceStageUsable(Map<String,Object> row) {
        return row!=null && row.get("stageId")!=null && "ACTIVE".equals(row.get("flowStatus"))
                && ("WAIT_RECEIVE".equals(row.get("stageStatus"))||"IN_PROGRESS".equals(row.get("stageStatus")))
                && isSet(row.get("stageAvailable"));
    }

    private Map<String,Object> dispatchSourceItem(long orderId,Map<String,Object> meta,
            List<Map<String,Object>> rawSources,String phase,boolean workScoped,long actor) {
        if(meta==null || meta.get("stageId")==null || meta.get("workshopId")==null
                || workScoped && jdbc.queryForObject("SELECT COUNT(*) FROM "+ACTIVE_MEMBERS+" u WHERE u.user_id=? AND u.workshop_id=?",
                        Integer.class,actor,meta.get("workshopId"))==0) {
            return map("workorderId",orderId,"eligible",false,"reason","订单不在当前可查看的电镀工序","sources",Collections.emptyList());
        }
        Map<String,Object> item=new LinkedHashMap<>();
        item.put("workorderId",orderId);
        Object stageId=meta.get("stageId");
        Object attemptNo=meta.get("attemptNo");
        item.put("stageId",stageId);
        item.put("attemptNo",attemptNo);
        item.put("stageKey",phase);
        item.put("platingRequirements",meta.get("platingRequirements")==null?"":String.valueOf(meta.get("platingRequirements")).trim());
        String reason=null;
        if (n(meta.get("parentId"))!=0) reason="订单不在当前电镀工序";
        else if ("CANCELED".equals(meta.get("orderStatus"))||"FINISHED".equals(meta.get("orderStatus"))) reason="订单已取消或完工";
        else if (meta.get("serialNo")==null) reason="订单尚未分配流水号";
        else if (String.valueOf(meta.get("platingRequirements")==null?"":meta.get("platingRequirements")).isEmpty()) reason="订单未填写电镀要求";
        else if (!"ACTIVE".equals(meta.get("flowStatus"))) reason="订单流程不在执行中";
        else if (!("WAIT_RECEIVE".equals(meta.get("stageStatus"))||"IN_PROGRESS".equals(meta.get("stageStatus")))) reason="电镀工序当前状态不可外发";
        else if (!isSet(meta.get("stageAvailable"))) reason="订单不在当前电镀工序";
        long capacity=n(meta.get("stageCapacityQuantity"));
        long sent=n(meta.get("sentQuantity"));
        item.put("stageCapacityQuantity",capacity);
        item.put("sentQuantity",sent);
        item.put("remainingQuantity",Math.max(0,capacity-sent));
        item.put("outboundBatchNo",meta.get("nextOutboundSeq")==null?1:n(meta.get("nextOutboundSeq")));
        List<Map<String,Object>> sources=new ArrayList<>();
        if (reason==null) {
            if (rawSources!=null) for(Map<String,Object> row:rawSources) {
                if (n(row.get("stageId"))!=n(stageId) || n(row.get("attemptNo"))!=n(attemptNo)) continue;
                if (!phase.equals(String.valueOf(row.get("stageKey")))) continue;
                sources.add(PlatingSourceCatalog.sourceView(row));
            }
            if (sources.isEmpty()) reason="当前没有可外发的来源批次（冲压未放行或已外发完）";
        }
        boolean eligible=reason==null;
        if (!eligible) sources=new ArrayList<>();
        item.put("eligible",eligible);
        item.put("reason",reason==null?"":reason);
        item.put("sources",sources);
        return item;
    }

    private static List<Long> parseWorkorderIds(String value) {
        if (value==null || value.trim().isEmpty()) throw bad("请提供1至50个订单编号",400);
        String[] parts=value.split(",",-1);
        if (parts.length<1 || parts.length>50) throw bad("请提供1至50个订单编号",400);
        Set<Long> ids=new LinkedHashSet<>();
        for(String part:parts) {
            String token=part.trim();
            if (!token.matches("[1-9][0-9]{0,18}")) throw bad("订单编号无效",400);
            ids.add(Long.parseLong(token));
        }
        if (ids.isEmpty()) throw bad("请提供1至50个订单编号",400);
        return new ArrayList<>(ids);
    }

    public Map<String,Object> detail(long dispatchId) {
        Map<String,Object> dispatch=one("SELECT dispatch_id AS dispatchId,dispatch_no AS dispatchNo,stage_key AS stageKey,supplier_name AS supplierName,sent_at AS sentAt,expected_return_at AS expectedReturnAt,status,created_by AS createdBy,created_at AS createdAt FROM mes_plating_dispatch WHERE dispatch_id=?",dispatchId,"外发单不存在");authorizeDispatch(dispatchId);
        List<Map<String,Object>> replates=enrichDispatch(dispatch);
        List<Map<String,Object>> returns=jdbc.queryForList("SELECT return_id AS returnId,received_at AS receivedAt,r.created_by AS createdBy,r.created_at AS createdAt,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS receiverName FROM mes_plating_return r LEFT JOIN sys_user u ON u.user_id=r.created_by WHERE r.dispatch_id=? ORDER BY r.return_id",dispatchId);
        for(Map<String,Object> r:returns)attachReturnLines(r);
        List<Map<String,Object>> handoffs=jdbc.queryForList("SELECT h.handoff_id AS handoffId,h.handoff_at AS handoffAt,h.next_stage_name AS nextStageName,h.status,h.confirmed_at AS confirmedAt,h.created_by AS createdBy,h.next_receiver_id AS nextReceiverId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nextReceiverName FROM mes_plating_handoff h LEFT JOIN sys_user u ON u.user_id=h.next_receiver_id WHERE h.dispatch_id=? ORDER BY h.handoff_id",dispatchId);
        for(Map<String,Object> h:handoffs)h.put("lines",handoffLines(n(h.get("handoffId"))));
        Map<String,Object> result=new LinkedHashMap<>();result.put("dispatch",dispatch);result.put("returns",returns);result.put("handoffs",handoffs);result.put("replateDispatches",replates);
        result.put("events",jdbc.queryForList("SELECT event_id AS eventId,entity_type AS entityType,entity_id AS entityId,event_type AS eventType,details_json AS details,actor_id AS actorId,actor_name AS actorName,created_at AS createdAt FROM mes_plating_event WHERE dispatch_id=? ORDER BY event_id",dispatchId));return result;
    }

    /** Next normal outbound batch number for one order and plating stage; remakes never consume a number. */
    private long nextOutboundSeq(long workorderId,long stageId) {
        Long next=jdbc.queryForObject("SELECT GREATEST(COALESCE(MAX(outbound_seq),0),COUNT(DISTINCT dispatch_id))+1"
                +" FROM mes_plating_dispatch_line WHERE workorder_id=? AND stage_id=? AND is_remake=0",Long.class,workorderId,stageId);
        return next==null?1:next;
    }

    public Map<String,Object> createDispatch(DispatchInput in) {
        validateOperation(in.operationId);String stage=stage(in.stageKey);String supplier=required(in.supplierName,"供应商",120);LocalDateTime sent=dateTime(in.sentAt,"外发时间");LocalDateTime expected=optionalDateTime(in.expectedReturnAt,"约定回厂时间");if(in.lines==null||in.lines.isEmpty()||in.lines.size()>100)throw bad("请添加1至100条外发明细",400);
        return tx.execute(status->{String op=in.operationId;Map<String,Object> replay=replay(op,in);if(replay!=null)return replay;
            TreeSet<Long> orders = new TreeSet<>();
            for (DispatchLineInput line : in.lines) if (line!=null && line.workorderId!=null) orders.add(line.workorderId);
            for (Long orderId : orders) lockSpecializedFlow(orderId);
            String dispatchNo="PL"+UUID.randomUUID().toString().replace("-","").substring(0,24);long id;
            jdbc.update("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,supplier_name,sent_at,expected_return_at,status,created_by,operation_id,created_at) VALUES (?,?,?,?,?,'SENT',?,?,NOW())",dispatchNo,stage,supplier,ts(sent),expected,SecurityUtils.getUserId(),op);id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            Set<Long> seen=new HashSet<>();for(DispatchLineInput line:in.lines){if(line==null||line.workorderId==null||!seen.add(line.workorderId)||line.stageId==null||line.stageVersion==null||line.attemptNo==null)throw bad("外发明细不能重复且必须包含工序版本",400);if(line.quantity==null||line.quantity<1)throw bad("送出数量必须为正整数",400);Map<String,Object> eligible=eligibleOrder(line.workorderId,stage);if(n(eligible.get("stageId"))!=line.stageId||n(eligible.get("stageVersion"))!=line.stageVersion||n(eligible.get("attemptNo"))!=line.attemptNo)throw bad("订单工序已变化，请刷新后重试",409);long orderQty=whole(eligible.get("stageCapacityQuantity"));long already=n(eligible.get("sentQuantity"));if(line.quantity>orderQty-already)throw bad("送出数量超过本工序可加工剩余数量",409);
                 String sourceBatch=optional(line.sourceBatch,120);
                 if(sourceBatch.isEmpty())throw bad("请选择来源批次",400);
                 String color=optional(line.platingColor,120);
                 if(color.isEmpty())color=String.valueOf(eligible.get("platingRequirements")).trim();
                 String batchKind=optional(line.batchKind,12).toUpperCase(Locale.ROOT);
                 if(!batchKind.isEmpty()&&!"SAMPLE".equals(batchKind)&&!"BULK".equals(batchKind))throw bad("请选择样品或大货",400);
                 authorizeStage(line.workorderId,line.stageId);
                 Map<String,Object> source = matchDispatchSource(line,sourceBatch);
                 if(mobileEnabled) PlatingMobileService.validateDispatch(jdbc,line,supplier,color,eligible);
                 startStage(line.workorderId,line.stageId,line.stageVersion,op);
                 Map<String,Object> specialized = checkSpecializedPlatingInput(line,source,sourceBatch);
                 if (!mobileEnabled && "BEFORE".equals(stage)) {
                     QualityGate.check(jdbc,line.stageId,"SEND-"+already,Math.toIntExact(line.quantity));
                 }
                 long outboundSeq=nextOutboundSeq(line.workorderId,line.stageId);
                 jdbc.update("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity,source_batch,source_batch_kind,source_batch_id,plating_color,batch_kind,outbound_seq,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,NOW())",
                         id,line.workorderId,line.stageId,line.attemptNo,line.stageVersion,line.quantity,sourceBatch,
                         source.get("sourceKind"),source.get("sourceId"),color.length()>120?null:color,batchKind.isEmpty()?null:batchKind,outboundSeq);
                 if(specialized!=null) {
                     long nativeId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                     stageExceptions.recordSpecializedReceipt(line.workorderId,n(specialized.get("stageId")),line.stageId,
                         line.quantity,sourceBatch,"PLATING_INPUT",nativeId,SecurityUtils.getUserId());
                 }
                 event(id,"DISPATCH_LINE",line.workorderId,"SENT",json(map("quantity",line.quantity,"sourceBatch",sourceBatch,"sourceKind",source.get("sourceKind"),"platingColor",color,"batchKind",batchKind,"outboundSeq",outboundSeq)));}
            event(id,"DISPATCH",id,"DISPATCH_CREATED",json(map("supplierName",supplier,"stageKey",stage,"lines",in.lines.size())));Map<String,Object> result=detail(id);saveOperation(op,in,result);return result;
        });
    }

    public Map<String,Object> addReturns(long dispatchId,ReturnInput in) {
        validateOperation(in.operationId);LocalDateTime received=dateTime(in.receivedAt,"回厂时间");if(in.lines==null||in.lines.isEmpty()||in.lines.size()>100)throw bad("请添加回厂明细",400);
        return tx.execute(status->{lockDispatch(dispatchId);if(replay(in.operationId,in)!=null)return replay(in.operationId,in);Set<Long> seen=new HashSet<>();
            jdbc.update("INSERT INTO mes_plating_return(dispatch_id,received_at,created_by,operation_id,created_at) VALUES (?,?,?,?,NOW())",dispatchId,ts(received),SecurityUtils.getUserId(),in.operationId);long returnId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            Set<Long> replateSeen=new HashSet<>();
            Set<String> origins=new HashSet<>();
            for(ReturnLineInput line:in.lines){
                if(line==null||line.dispatchLineId==null||line.quantity==null||line.quantity<1)throw bad("回厂明细无效",400);
                Map<String,Object> dline=dispatchLine(line.dispatchLineId,dispatchId);
                boolean replate=line.replateDispatchId!=null;
                String supplier=String.valueOf(dline.get("supplierName"));
                String origin="SUPPLIER";
                Long sourceReturnLineId=null;
                long available;
                if(replate){
                    if(!replateSeen.add(line.replateDispatchId))throw bad("返镀批次重复",400);
                    Map<String,Object> shipment=one("SELECT p.source_return_line_id AS sourceReturnLineId,p.target_type AS targetType,p.supplier_name AS supplierName,p.quantity-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.replate_dispatch_id=p.replate_dispatch_id),0) AS pendingQuantity FROM mes_plating_replate_dispatch p JOIN mes_plating_return_line source ON source.return_line_id=p.source_return_line_id WHERE p.replate_dispatch_id=? AND source.dispatch_line_id=? FOR UPDATE",
                            line.replateDispatchId,"返镀送出批次不存在或不属于该明细",line.dispatchLineId);
                    sourceReturnLineId=n(shipment.get("sourceReturnLineId"));
                    if(line.sourceReturnLineId!=null&&!line.sourceReturnLineId.equals(sourceReturnLineId))throw bad("原回货批次与返镀批次不符",409);
                    boolean internal="INTERNAL".equals(shipment.get("targetType"));
                    origin=internal?"INTERNAL":"SUPPLIER";
                    supplier=internal?"厂内返镀":String.valueOf(shipment.get("supplierName"));
                    available=n(shipment.get("pendingQuantity"));
                } else {
                    if(!seen.add(line.dispatchLineId))throw bad("首次回厂明细重复",400);
                    if(line.sourceReturnLineId!=null)throw bad("请先登记返镀送出地点，再按返镀批次收回",409);
                    available=n(dline.get("sentQuantity"))-n(dline.get("returnedQuantity"))-n(dline.get("remadeReturnedQuantity"))-n(dline.get("settledQuantity"));
                }
                PlatingReview.require(jdbc,line.reviewVersion,line.dispatchLineId,available,
                        replate?"replateDispatchId":"dispatchLineId",replate?line.replateDispatchId:line.dispatchLineId,
                        sourceReturnLineId,supplier);
                checkMatch(line.sourceBatch,dline.get("sourceBatch"),"来源批次");
                checkMatch(line.platingColor,dline.get("platingColor"),"电镀颜色");
                checkMatch(line.supplierName,supplier,"供应商");
                origins.add(origin+":"+supplier.toLowerCase(Locale.ROOT));
                if(origins.size()>1)throw bad("不同地点的回货请分批登记",409);
                if(line.quantity>available)throw bad(replate?"回货数量超过返镀待回数量":"本次数量超过首次待回数量",409);
                jdbc.update("INSERT INTO mes_plating_return_line(return_id,dispatch_line_id,source_return_line_id,replate_dispatch_id,is_replate,quantity,created_at) VALUES (?,?,?,?,?,?,NOW())",
                        returnId,line.dispatchLineId,sourceReturnLineId,line.replateDispatchId,replate?1:0,line.quantity);
                event(dispatchId,"RETURN",returnId,replate?"REPLATE_RETURNED":"RETURNED",json(map("dispatchLineId",line.dispatchLineId,"quantity",line.quantity,"sourceReturnLineId",sourceReturnLineId,"replateDispatchId",line.replateDispatchId,"supplierName",supplier)));
            }updateDispatchAndParentStatus(dispatchId);Map<String,Object> result=returnDetail(returnId);saveOperation(in.operationId,in,result);return result;
        });
    }

    public Map<String,Object> createReplateDispatch(long returnId,ReplateDispatchInput in) {
        validateOperation(in.operationId);
        if(in.returnLineId==null||in.quantity==null||in.quantity<1)throw bad("请选择原回货批次并填写返镀数量",400);
        if(!Arrays.asList("INTERNAL","ORIGINAL_SUPPLIER","OTHER_SUPPLIER").contains(in.targetType))throw bad("请选择已确认的返镀地点",400);
        if(mobileEnabled && !"ORIGINAL_SUPPLIER".equals(in.targetType))throw bad("返镀请送回原电镀厂",400);
        LocalDateTime sent=dateTime(in.sentAt,"返镀送出时间");
        LocalDateTime expected=optionalDateTime(in.expectedReturnAt,"约定回厂时间");
        return tx.execute(status->{
            Map<String,Object> ret=lockReturn(returnId);
            Map<String,Object> prior=replay(in.operationId,in);
            if(prior!=null)return prior;
            Map<String,Object> source=one("SELECT d.dispatch_line_id AS dispatchLineId,h.supplier_name AS originalSupplierName FROM mes_plating_return_line r JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id JOIN mes_plating_dispatch h ON h.dispatch_id=d.dispatch_id WHERE r.return_line_id=? AND r.return_id=? FOR UPDATE",
                    in.returnLineId,"返镀来源批次不存在",returnId);
            if(in.quantity>replateToDispatch(in.returnLineId))throw bad("发送数量超过待送返镀数量",409);
            String original=String.valueOf(source.get("originalSupplierName"));
            String supplier=null;
            if("ORIGINAL_SUPPLIER".equals(in.targetType))supplier=original;
            if("OTHER_SUPPLIER".equals(in.targetType)){
                supplier=required(in.supplierName,"其他供应商",120);
                if(supplier.equalsIgnoreCase(original))throw bad("此供应商是原供应商，请选择发回原供应商",409);
            }
            jdbc.update("INSERT INTO mes_plating_replate_dispatch(source_return_line_id,target_type,supplier_name,quantity,sent_at,expected_return_at,actor_id,operation_id) VALUES (?,?,?,?,?,?,?,?)",
                    in.returnLineId,in.targetType,supplier,in.quantity,ts(sent),expected==null?null:ts(expected),SecurityUtils.getUserId(),in.operationId);
            long id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            long dispatchId=n(ret.get("dispatchId"));
            Map<String,Object> result=map("replateDispatchId",id,"dispatchId",dispatchId,"dispatchLineId",source.get("dispatchLineId"),
                    "sourceReturnLineId",in.returnLineId,"quantity",in.quantity,"pendingQuantity",in.quantity,"targetType",in.targetType,
                    "supplierName",supplier==null?"厂内返镀":supplier);
            event(dispatchId,"REPLATE",id,"REPLATE_SENT",json(result));
            updateDispatchAndParentStatus(dispatchId);
            saveOperation(in.operationId,in,result);
            return result;
        });
    }

    public Map<String,Object> inspect(long returnId,InspectionInput in) {
        validateOperation(in.operationId);LocalDateTime inspected=dateTime(in.inspectedAt,"检验时间");if(in.lines==null||in.lines.isEmpty()||in.lines.size()>100)throw bad("请添加检验明细",400);
        return tx.execute(status->{Map<String,Object> ret=lockReturn(returnId);if(replay(in.operationId,in)!=null)return replay(in.operationId,in);Set<Long> seen=new HashSet<>();
            for(InspectionLineInput line:in.lines){if(line==null||line.returnLineId==null||!seen.add(line.returnLineId)||line.quantity==null||line.quantity<1||line.qualifiedQuantity==null||line.replateQuantity==null||line.defectQuantity==null||line.qualifiedQuantity<0||line.replateQuantity<0||line.defectQuantity<0||line.qualifiedQuantity>line.quantity||line.replateQuantity>line.quantity-line.qualifiedQuantity||line.defectQuantity!=line.quantity-line.qualifiedQuantity-line.replateQuantity)throw bad("检验数量须为正数，且合格、返镀、其他异常合计等于检验数",400);
                Map<String,Object> rline=one("SELECT l.return_line_id AS returnLineId,l.quantity,l.dispatch_line_id AS dispatchLineId,l.is_replate FROM mes_plating_return_line l WHERE l.return_line_id=? AND l.return_id=? FOR UPDATE",line.returnLineId,"回厂明细不存在",returnId);long already=jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_plating_inspection WHERE return_line_id=?",Long.class,line.returnLineId);
                long available=n(rline.get("quantity"))-already-coating.uninspectedShipment(line.returnLineId);
                PlatingReview.require(jdbc,line.reviewVersion,n(rline.get("dispatchLineId")),available,
                        "returnLineId",line.returnLineId,null,null);
                if(line.resumeCheckId==null && (line.replateQuantity>0 || line.defectQuantity>0))
                    required(line.remark,"不合格原因",500);
                if(line.quantity>available)throw bad("检验数量超过待检实回数量",409);
                if(mobileEnabled){
                    if(line.defectQuantity!=0)throw bad("不合格件请登记为返镀",400);
                    stagePhotos.requirePlatingInspectionPhoto(line.returnLineId);
                }
                checkReturnQuality(n(rline.get("dispatchLineId")), line, already);
                long iid; jdbc.update("INSERT INTO mes_plating_inspection(return_line_id,quantity,qualified_quantity,replate_quantity,defect_quantity,remark,inspected_at,created_by,operation_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",line.returnLineId,line.quantity,line.qualifiedQuantity,line.replateQuantity,line.defectQuantity,optional(line.remark,500),ts(inspected),SecurityUtils.getUserId(),in.operationId);iid=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);event(n(ret.get("dispatchId")),"INSPECTION",iid,"INSPECTED",json(map("returnLineId",line.returnLineId,"quantity",line.quantity,"qualified",line.qualifiedQuantity,"replate",line.replateQuantity,"defect",line.defectQuantity)));
            }
            updateDispatchAndParentStatus(n(ret.get("dispatchId")));Map<String,Object> result=returnDetail(returnId);
            saveOperation(in.operationId,in,result);
            return result;
        });
    }

    private void checkReturnQuality(long dispatchLineId, InspectionLineInput line, long inspected) {
        Map<String,Object> source=one("SELECT l.stage_id AS stageId,f.template_version AS routeVersion,"
                +" proof.stage_id AS proofId FROM mes_plating_dispatch_line l"
                +" JOIN badge_order_flow f ON f.workorder_id=l.workorder_id"
                +" LEFT JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.stage_id=l.stage_id"
                +" AND s.attempt_no=l.stage_attempt_no AND s.workshop_code_snapshot='FORGEFLOW-N008'"
                +" AND s.stage_status='IN_PROGRESS' AND f.flow_status='ACTIVE'"
                +" LEFT JOIN badge_order_stage proof ON proof.flow_id=s.flow_id AND proof.seq_no=s.seq_no+1"
                +" AND proof.workshop_code_snapshot='FORGEFLOW-N009' AND proof.stage_status='BLOCKED'"
                +" WHERE l.dispatch_line_id=? FOR UPDATE",dispatchLineId,"回厂批次工序不存在");
        boolean multi="multi-v1".equals(source.get("routeVersion"));
        if(multi && source.get("proofId")==null) throw bad("本轮电镀工序已变化或暂停，请核对回厂批次",409);
        String batch="RETURN-"+line.returnLineId+"-"+inspected;
        if(line.resumeCheckId!=null && !multi)throw bad("工单路线已变化，请在质量中心刷新批次",409);
        if(line.qualifiedQuantity>0 && (mobileEnabled || multi)) ensurePlatingRoute(n(source.get("stageId")));
        if(multi) {
            // The same returned lot can be inspected in successive portions. A retry retains its offset.
            QualityGate.requirePending(jdbc,n(source.get("proofId")),batch,line.resumeCheckId);
            QualityGate.checkExisting(jdbc,n(source.get("proofId")),batch,
                    Math.toIntExact(line.qualifiedQuantity),Math.toIntExact(line.quantity-line.qualifiedQuantity),mobileEnabled,
                    map("replateQuantity",line.replateQuantity,"defectQuantity",line.defectQuantity,"remark",optional(line.remark,500)));
        }
    }

    /** Use the workbench's own balances for every generation of the selected return lots. */
    public static List<Map<String,Object>> qualityReturnProgress(JdbcTemplate db, Collection<Long> orders) {
        if(orders.isEmpty())return Collections.emptyList();
        return db.queryForList("SELECT rl.return_line_id AS lineId,l.workorder_id AS orderId,l.dispatch_line_id AS dispatchLineId,"
                +" COALESCE(rl.source_return_line_id,parent.source_return_line_id) AS parentId,rl.is_replate AS isReplate,"
                +REPLATE_TO_DISPATCH+" AS pendingSend,"
                +" COALESCE((SELECT SUM("+REPLATE_PENDING+") FROM mes_plating_replate_dispatch p"
                +" WHERE p.source_return_line_id=rl.return_line_id),0) AS pendingReturn,"
                +" IF(rl.is_replate=1,"+INSPECTION_PENDING+",0) AS pendingRecheck,"
                +" COALESCE((SELECT SUM(i.defect_quantity) FROM mes_plating_inspection i"
                +" WHERE i.return_line_id=rl.return_line_id),0) AS pendingDecision"
                +" FROM mes_plating_dispatch_line l JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id"
                +" LEFT JOIN mes_plating_replate_dispatch parent ON parent.replate_dispatch_id=rl.replate_dispatch_id"
                +" WHERE l.workorder_id IN ("+String.join(",",Collections.nCopies(orders.size(),"?"))+")"
                +" ORDER BY rl.return_line_id", orders.toArray());
    }

    public Map<String,Object> createHandoff(long returnId,HandoffInput in) {
        validateOperation(in.operationId);LocalDateTime at=dateTime(in.handoffAt,"交接时间");if(in.lines==null||in.lines.isEmpty()||in.lines.size()>100)throw bad("请添加交接明细",400);
        return tx.execute(status->{Map<String,Object> ret=lockReturn(returnId);if(replay(in.operationId,in)!=null)return replay(in.operationId,in);Set<Long> seen=new HashSet<>();long dispatchId=n(ret.get("dispatchId"));Long nextId=null,nextReceiverId=null;String nextName=null;List<Map<String,Object>> selected=new ArrayList<>();
            for(HandoffLineInput line:in.lines){
                if(line==null||line.inspectionId==null||!seen.add(line.inspectionId)||line.quantity==null||line.quantity<1)throw bad("交接明细无效或重复",400);
                Map<String,Object> insp=one("SELECT i.qualified_quantity AS qualifiedQuantity,d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,d.workorder_id AS workorderId FROM mes_plating_inspection i JOIN mes_plating_return_line l ON l.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=l.dispatch_line_id WHERE i.inspection_id=? AND l.return_id=? FOR UPDATE",line.inspectionId,"检验记录不存在",returnId);
                if(mobileEnabled)ensurePlatingRoute(n(insp.get("stageId")));
                coating.validateLegacySend(line.inspectionId,line.quantity);
                Map<String,Object> next=confirmedNextStage(n(insp.get("stageId")),n(insp.get("attemptNo")));
                // 旧标准页可能不传签收人，只能沿用已唯一确定的印刷派工。
                Long receiver=in.nextReceiverId;
                if(receiver==null && !mobileEnabled && next.get("nextReceiverId")!=null)
                    receiver=n(next.get("nextReceiverId"));
                if(receiver==null) throw bad("请选择下一工序的签收人，如无选人栏请刷新页面后重试",400);
                long chosen=receiver;
                if(receivers(jdbc,next).stream().noneMatch(person -> chosen==n(person.get("userId"))))
                    throw bad("签收人不在当前下一工序的可选人员中，请刷新后重新选择",409);
                assertSpecializedRelease(n(insp.get("workorderId")),n(insp.get("stageId")),(int)n(insp.get("attemptNo")));
                if(nextId==null){
                    nextId=n(next.get("nextStageId"));
                    nextName=String.valueOf(next.get("nextStageName"));
                    nextReceiverId=receiver;
                }else if(nextId.longValue()!=n(next.get("nextStageId")) || !nextReceiverId.equals(receiver))
                    throw bad("下一工序或签收人不同，请分开交接",409);
                long used=jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_plating_handoff_line WHERE inspection_id=?",Long.class,line.inspectionId);
                if(line.quantity>n(insp.get("qualifiedQuantity"))-used)throw bad("交接数量超过未交接合格数，已交接待核对的数量仍占用原批",409);
                selected.add(map("inspectionId",line.inspectionId,"quantity",line.quantity));
            }
            jdbc.update("INSERT INTO mes_plating_handoff(dispatch_id,return_id,handoff_at,next_stage_id,next_stage_name,next_receiver_id,status,created_by,operation_id,created_at) VALUES (?,?,?,?,?,?,'PENDING_CONFIRM',?,?,NOW())",dispatchId,returnId,ts(at),nextId,nextName,nextReceiverId,SecurityUtils.getUserId(),in.operationId);long handoffId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            for(Map<String,Object> item:selected)jdbc.update("INSERT INTO mes_plating_handoff_line(handoff_id,inspection_id,quantity,received_quantity) VALUES (?,?,?,0)",handoffId,item.get("inspectionId"),item.get("quantity"));
            coating.acceptLegacyHandoff(handoffId);
            event(dispatchId,"HANDOFF",handoffId,"HANDOFF_CREATED",json(map("nextStageName",nextName,"nextReceiverId",nextReceiverId,"lineCount",in.lines.size())));updateDispatchAndParentStatus(dispatchId);Map<String,Object> result=handoffDetail(handoffId);saveOperation(in.operationId,in,result);return result;
        });
    }

    /** Called only from authorized coloring detail. Aggregate each step before joining any later one. */
    public static List<Map<String,Object>> coloringBlockers(JdbcTemplate jdbc,long jobId) {
        return jdbc.queryForList("WITH lots AS (SELECT l.dispatch_line_id,l.sent_quantity,l.is_remake,t.stage_id AS target_id,"
                // N009 may depend on an upstream plating receipt from a different attempt.
                +" CASE WHEN s.workshop_code_snapshot='FORGEFLOW-N008' THEN "+STAGE_CAPACITY_SQL+" END AS capacity"
                +" FROM mes_coloring_job j JOIN badge_order_stage t ON t.stage_id=j.stage_id AND t.workorder_id=j.workorder_id"
                +" JOIN badge_order_flow f ON f.flow_id=t.flow_id AND f.workorder_id=t.workorder_id"
                +" JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
                +" JOIN mes_plating_route_confirmation c ON c.next_stage_id=t.stage_id"
                +" JOIN badge_order_stage s ON s.stage_id=c.stage_id AND s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id"
                +" JOIN mes_plating_dispatch_line l ON l.stage_id=s.stage_id AND l.workorder_id=s.workorder_id"
                +" AND l.stage_attempt_no=s.attempt_no"
                +" WHERE j.job_id=? AND j.source_type='STAGE_HANDOFF' AND j.source_record_id=CONCAT(t.stage_id,':',t.attempt_no)"
                +" AND j.status<>'DONE' AND t.workshop_code_snapshot='FORGEFLOW-N011' AND t.stage_status='BLOCKED'"
                +" AND f.flow_status='ACTIVE' AND w.status NOT IN ('CANCELED','FINISHED')"
                +" AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009') AND s.stage_status='IN_PROGRESS'"
                +" AND s.seq_no<t.seq_no AND "+PLATING_STAGE_AVAILABLE
                +" AND NOT EXISTS(SELECT 1 FROM mes_coat_route cr WHERE cr.target_stage_id=t.stage_id OR cr.source_stage_id=s.stage_id)),"
                +" arrivals AS (SELECT r.return_line_id,r.is_replate,r.quantity,l.target_id FROM lots l"
                +" JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id),"
                +" inspected AS (SELECT i.inspection_id,i.qualified_quantity,i.defect_quantity,r.target_id FROM arrivals r"
                +" JOIN mes_plating_inspection i ON i.return_line_id=r.return_line_id),"
                +" transfers AS (SELECT hl.quantity,hl.received_quantity,hl.received_at,hl.received_by FROM inspected i"
                +" JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
                +" JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id AND h.next_stage_id=i.target_id)"
                +" SELECT kind,CAST(SUM(qty) AS SIGNED) AS quantity FROM ("
                +" SELECT IF(rl.is_replate=1,'REINSPECTION','INSPECTION') AS kind,"+INSPECTION_PENDING+" AS qty FROM arrivals rl"
                +" UNION ALL SELECT 'REPLATE',"+REPLATE_TO_DISPATCH+" FROM arrivals rl"
                +" UNION ALL SELECT 'REPLATE_RETURN',"+REPLATE_PENDING+" FROM arrivals rl"
                +" JOIN mes_plating_replate_dispatch p ON p.source_return_line_id=rl.return_line_id"
                // FIRST_PENDING on an original lot already deducts returns from its replacement lots.
                +" UNION ALL SELECT 'RETURN',"+FIRST_PENDING+" FROM lots l WHERE l.is_remake=0"
                +" UNION ALL SELECT 'DISPATCH',MAX(capacity)-SUM(sent_quantity) FROM lots WHERE is_remake=0"
                +" UNION ALL SELECT 'HANDOFF',"+HANDOFF_PENDING+" FROM inspected i"
                +" UNION ALL SELECT 'DEFECT',defect_quantity FROM inspected"
                +" UNION ALL SELECT 'CONFIRM',quantity FROM transfers WHERE received_at IS NULL"
                +" UNION ALL SELECT 'HANDOFF_REVIEW',quantity-received_quantity FROM transfers"
                +" WHERE received_at IS NOT NULL AND received_by IS NOT NULL) pending"
                +" WHERE qty>0 AND qty=FLOOR(qty) AND EXISTS(SELECT 1 FROM transfers"
                +" WHERE received_at IS NOT NULL AND received_by IS NOT NULL AND received_quantity>0)"
                +" GROUP BY kind ORDER BY kind", jobId);
    }

    public Map<String,Object> coloringReceipts() {
        return pendingReceipts(false,BusinessDateRange.UNFILTERED);
    }

    public Map<String,Object> assignedReceipts() {
        return assignedReceipts(BusinessDateRange.UNFILTERED);
    }

    Map<String,Object> assignedReceipts(BusinessDateRange dates) {
        return pendingReceipts(true,dates);
    }

    private Map<String,Object> pendingReceipts(boolean assigned,BusinessDateRange dates) {
        if(!has("badge:flow:receive"))throw bad("需要接收工序的报工权限",403);
        Long actor=SecurityUtils.getUserId();
        List<Object> args=new ArrayList<>();
        args.add(actor);
        String override=receiptOverrideSql(actor);
        String scope=assigned ? "" : "t.workshop_code_snapshot='FORGEFLOW-N011' AND ";
        if(assigned || !mobileEnabled) {
            scope+=HANDOFF_RECEIVER_SCOPE+" AND h.next_receiver_id IS NOT NULL";
            Collections.addAll(args,actor,actor,actor);
        } else scope+=receiptScope(actor,args);
        List<Map<String,Object>> rows=jdbc.queryForList(
                "SELECT h.handoff_id AS handoffId,hl.handoff_line_id AS handoffLineId,h.handoff_at AS handoffAt,"
                +" t.workshop_name_snapshot AS nextStageName,t.workshop_code_snapshot AS nextStageCode,"
                +" COALESCE(NULLIF(sender.nick_name,''),sender.user_name) AS senderName,"
                +" h.next_receiver_id AS nextReceiverId,COALESCE(NULLIF(receiver.nick_name,''),receiver.user_name) AS nextReceiverName,"
                +" (h.created_by=?) AS ownHandoff,"+override+" AS adminOverride,"
                +" l.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo,"
                +" hl.quantity,"+COLOR_SQL+" AS platingColor,l.source_batch AS sourceBatch,d.supplier_name AS supplierName,"
                +" rl.return_line_id AS returnLineId,rl.is_replate AS isReplate"
                +" FROM mes_plating_handoff h JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id"
                +" LEFT JOIN sys_user sender ON sender.user_id=h.created_by"
                +" LEFT JOIN sys_user receiver ON receiver.user_id=h.next_receiver_id"
                +" JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id"
                +" JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line rl ON rl.return_line_id=i.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" JOIN badge_order_stage t ON t.stage_id=h.next_stage_id AND t.workorder_id=l.workorder_id"
                +" JOIN badge_order_flow f ON f.flow_id=t.flow_id"
                +" JOIN badge_order_stage src ON src.stage_id=l.stage_id AND src.attempt_no=l.stage_attempt_no"
                +" WHERE f.flow_status='ACTIVE' AND src.stage_status='IN_PROGRESS' AND t.stage_status<>'ROUTE_HOLD' AND hl.received_at IS NULL"
                +" AND NOT EXISTS (SELECT 1 FROM mes_coat_route c WHERE c.source_stage_id=l.stage_id AND c.arrival_only=0)"
                +" AND "+scope+dates.beijingTimes("h.handoff_at",args)
                +" ORDER BY h.handoff_id DESC,hl.handoff_line_id",args.toArray());
        for(Map<String,Object> row:rows){
            row.put("ownHandoff",isSet(row.get("ownHandoff")));
            row.put("adminOverride",isSet(row.get("adminOverride")));
        }
        return map("rows",rows);
    }

    public Map<String,Object> confirmHandoff(long handoffId,ConfirmHandoffInput in) {
        validateOperation(in.operationId);if(in.lines==null||in.lines.isEmpty())throw bad("请填写接收数量",400);
        return tx.execute(status->{
            long dispatchId=n(one("SELECT dispatch_id AS dispatchId FROM mes_plating_handoff WHERE handoff_id=?",handoffId,"交接单不存在").get("dispatchId"));
            lockSpecializedDispatchFlows(dispatchId);
            one("SELECT dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE",dispatchId,"外发单不存在");
            Map<String,Object> handoff=authorizeHandoffReceipt(handoffId,in.adminOverride);
            if(replay(in.operationId,in)!=null)return replay(in.operationId,in);
            if(coating.arrivalHandoff(handoffId)) {
                Set<Long> lines=new HashSet<>();
                for(ConfirmHandoffLineInput line:in.lines) {
                    if(line==null||line.handoffLineId==null||line.receivedQuantity==null||!lines.add(line.handoffLineId))
                        throw bad("实收明细无效",400);
                    coating.receiveNormalHandoff(handoffId,line.handoffLineId,line.receivedQuantity,in.operationId);
                }
                Map<String,Object> result=handoffDetail(handoffId);
                saveOperation(in.operationId,in,result);
                return result;
            }
            if(coating.enrolledHandoff(handoffId)) throw bad("请从原试点入口核实此批实收及镀层确认",409);
            Set<Long> seen=new HashSet<>();
            for(ConfirmHandoffLineInput line:in.lines){
                if(line==null||line.handoffLineId==null||!seen.add(line.handoffLineId)||line.receivedQuantity==null||line.receivedQuantity<0)throw bad("实收数量无效",400);
                Map<String,Object> prior=one("SELECT hl.quantity,hl.received_quantity AS receivedQuantity,hl.received_at AS receivedAt,"
                        +"d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,d.workorder_id AS workorderId,d.source_batch AS sourceBatch"
                        +" FROM mes_plating_handoff_line hl JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                        +" JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id"
                        +" WHERE hl.handoff_line_id=? AND hl.handoff_id=? FOR UPDATE",line.handoffLineId,"交接明细不存在",handoffId);
                if(prior.get("receivedAt")!=null)throw bad("该交接行已确认，需走更正流程",409);
                Map<String,Object> next=resolveHandoffStage(jdbc,n(prior.get("stageId")),n(prior.get("attemptNo")),
                        mobileEnabled,handoff.get("nextReceiverId")!=null);
                if(n(next.get("nextStageId"))!=n(handoff.get("nextStageId")))throw bad("工单下一工序已变更，请主管核对交接",409);
                if(!SecurityUtils.isAdmin(SecurityUtils.getUserId())&&next.get("nextReceiverId")!=null&&n(next.get("nextReceiverId"))!=SecurityUtils.getUserId())throw bad("只能由工单指定的印刷人员签收",403);
                long sent=n(prior.get("quantity"));
                if(line.receivedQuantity>sent)throw bad("实收数量不能超过交接数量",409);
                if(stageExceptions!=null)stageExceptions.assertFirstReceiptAllowed(n(prior.get("workorderId")),n(handoff.get("nextStageId")));
                jdbc.update("UPDATE mes_plating_handoff_line SET received_quantity=?,receiver_remark=?,received_by=?,received_at=NOW() WHERE handoff_line_id=?",line.receivedQuantity,optional(line.remark,500),SecurityUtils.getUserId(),line.handoffLineId);
                if(stageExceptions!=null) {
                    String reference=optional((String)prior.get("sourceBatch"),120);
                    stageExceptions.recordSpecializedReceipt(n(prior.get("workorderId")),n(prior.get("stageId")),n(handoff.get("nextStageId")),
                        line.receivedQuantity,reference.isEmpty()?"H-"+line.handoffLineId:reference,
                        "PLATING_HANDOFF_LINE",line.handoffLineId,SecurityUtils.getUserId());
                }
                event(dispatchId,"HANDOFF_LINE",line.handoffLineId,line.receivedQuantity<sent?"HANDOFF_REVIEW_REQUIRED":"HANDOFF_LINE_RECEIVED",
                        json(map("handoffId",handoffId,"quantity",sent,"receivedQuantity",line.receivedQuantity,"handoffReviewQuantity",sent-line.receivedQuantity,
                                "adminOverride",in.adminOverride,"senderId",handoff.get("createdBy"),"receiverId",SecurityUtils.getUserId(),"remark",optional(line.remark,500))));
            }
            int pending=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_handoff_line WHERE handoff_id=? AND received_at IS NULL",Integer.class,handoffId);String state=pending==0?"CONFIRMED":"PARTIAL_CONFIRM";jdbc.update("UPDATE mes_plating_handoff SET status=?,confirmed_at=IF(?='CONFIRMED',NOW(),confirmed_at) WHERE handoff_id=?",state,state,handoffId);event(n(handoff.get("dispatchId")),"HANDOFF",handoffId,"HANDOFF_CONFIRMED",json(map("status",state)));updateDispatchAndParentStatus(n(handoff.get("dispatchId")));advanceResolvedOrders(n(handoff.get("dispatchId")),in.operationId);Map<String,Object> result=handoffDetail(handoffId);saveOperation(in.operationId,in,result);return result;
        });
    }

    public Map<String,Object> recordHandoffReview(long handoffLineId,HandoffReviewInput in) {
        validateOperation(in.operationId);
        if(!has("mes:plating:manage"))throw bad("只有电镀主管可记录交接核对",403);
        String note=required(in.note,"核对备注",500);
        return tx.execute(status->{
            Map<String,Object> line=one("SELECT h.dispatch_id AS dispatchId,l.handoff_id AS handoffId,l.quantity,l.received_quantity AS receivedQuantity,l.received_at AS receivedAt FROM mes_plating_handoff_line l JOIN mes_plating_handoff h ON h.handoff_id=l.handoff_id WHERE l.handoff_line_id=? FOR UPDATE",
                    handoffLineId,"交接明细不存在");
            Map<String,Object> prior=replay(in.operationId,in);
            if(prior!=null)return prior;
            long difference=n(line.get("quantity"))-n(line.get("receivedQuantity"));
            if(line.get("receivedAt")==null||difference<=0)throw bad("该记录没有已签收的交接差额",409);
            jdbc.update("INSERT INTO mes_plating_handoff_review(handoff_line_id,discrepancy_quantity,note,actor_id,operation_id) VALUES (?,?,?,?,?)",
                    handoffLineId,difference,note,SecurityUtils.getUserId(),in.operationId);
            long reviewId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            event(n(line.get("dispatchId")),"HANDOFF_LINE",handoffLineId,"HANDOFF_REVIEW_NOTED",json(map("reviewId",reviewId,"quantity",difference,"note",note)));
            Map<String,Object> result=map("reviewId",reviewId,"handoffId",line.get("handoffId"),"handoffLineId",handoffLineId,"status","REVIEW_NOTED","handoffReviewQuantity",difference,"reviewNotes",reviewNotes(handoffLineId));
            saveOperation(in.operationId,in,result);
            return result;
        });
    }

    // A confirmed route belongs to the order. Only collapse the adjacent plating pair
    // when deriving a new route, never infer a destination from other orders.
    private void ensurePlatingRoute(long stageId) {
        one("SELECT stage_id FROM badge_order_stage WHERE stage_id=? FOR UPDATE",stageId,"电镀工序不存在");
        List<String> confirmed=jdbc.queryForList("SELECT n.workshop_code_snapshot FROM mes_plating_route_confirmation c"
                +" JOIN badge_order_stage n ON n.stage_id=c.next_stage_id WHERE c.stage_id=?",String.class,stageId);
        if(!confirmed.isEmpty()){
            if(STAGE_CODES.containsValue(confirmed.get(0)))throw bad("已确认的下一道仍为电镀，请主管核对路线，避免重复外发",409);
            return;
        }
        List<Long> targets=jdbc.queryForList("SELECT n.stage_id FROM badge_order_stage p"
                +" JOIN badge_order_stage n ON n.flow_id=p.flow_id AND n.seq_no>p.seq_no"
                +" WHERE p.stage_id=? AND n.stage_status<>'SKIPPED'"
                +" AND NOT(p.workshop_code_snapshot='FORGEFLOW-N008' AND n.workshop_code_snapshot='FORGEFLOW-N009' AND n.seq_no=p.seq_no+1)"
                +" ORDER BY n.seq_no LIMIT 1",Long.class,stageId);
        if(targets.isEmpty())throw bad("工单没有电镀后续工序，请主管核对路线",409);
        RouteConfirmationInput route=new RouteConfirmationInput();
        route.nextStageId=targets.get(0);
        route.operationId=UUID.randomUUID().toString();
        route.note="电镀质检按本单工序顺序核对派单去向";
        confirmRoute(stageId,route);
    }

    // A stamped batch may enter plating before the final stamping batch is approved.
    private static String availableForHandoff(boolean mobileEnabled) {
        String released="EXISTS (SELECT 1 FROM badge_order_stage s WHERE s.stage_id=p.stage_id AND "+PLATING_STAGE_AVAILABLE+")";
        return mobileEnabled ? released : "(f.current_stage_id=p.stage_id OR (f.template_version='multi-v1' AND "+released+"))";
    }

    public Map<String,Object> confirmRoute(long stageId,RouteConfirmationInput in) {
        validateOperation(in.operationId);
        if(!has("mes:plating:manage"))throw bad("只有电镀主管可确认下一工序路线",403);
        if(in.nextStageId==null||in.nextStageId<=0)throw bad("请选择工单中已有的下一工序",400);
        String note=required(in.note,"路线确认说明",500);
        return tx.execute(status->{
            Map<String,Object> prior=replay(in.operationId,in);
            if(prior!=null)return prior;
            Map<String,Object> stage=one("SELECT f.flow_id AS flowId,p.workorder_id AS workorderId,p.workshop_code_snapshot AS stageCode,"
                    +" p.stage_status AS stageStatus,CASE WHEN "+availableForHandoff(mobileEnabled)+" THEN 1 ELSE 0 END AS available,f.flow_status AS flowStatus"
                    +" FROM badge_order_stage p JOIN badge_order_flow f ON f.flow_id=p.flow_id WHERE p.stage_id=? FOR UPDATE",
                    stageId,"电镀工序不存在");
            if(!"ACTIVE".equals(stage.get("flowStatus"))||!STAGE_CODES.containsValue(stage.get("stageCode"))
                    ||n(stage.get("available"))!=1
                    ||!Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(stage.get("stageStatus")))throw bad("仅可确认当前电镀工序的路线",409);
            coating.requireSameTarget(stageId,in.nextStageId);
            Map<String,Object> next=routeCandidates(stageId).stream().filter(row->n(row.get("stageId"))==in.nextStageId)
                    .findFirst().orElseThrow(()->bad("只能选择工单中已启用、尚未开始的下一工序",409));
            int otherHandoff=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_handoff h"
                    +" JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                    +" JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                    +" JOIN badge_order_stage s ON s.stage_id=l.stage_id JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                    +" WHERE l.stage_id=? AND h.next_stage_id<>?"
                    +" AND (COALESCE(f.template_version,'')<>'multi-v1' OR l.stage_attempt_no=s.attempt_no)",Integer.class,stageId,in.nextStageId);
            if(otherHandoff>0)throw bad("该阶段已有交接，变更接收工序须先人工核对交接记录",409);
            jdbc.update("INSERT INTO mes_plating_route_confirmation(stage_id,next_stage_id,actor_id,note) VALUES (?,?,?,?)"
                    +" ON DUPLICATE KEY UPDATE next_stage_id=VALUES(next_stage_id),actor_id=VALUES(actor_id),note=VALUES(note),confirmed_at=NOW()",
                    stageId,in.nextStageId,SecurityUtils.getUserId(),note);
            jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
                    +" SELECT ?,?,stage_id,'PLATING_ROUTE_CONFIRMED',attempt_no,?,workshop_id,?,?,'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE stage_id=?",
                    stage.get("flowId"),stage.get("workorderId"),SecurityUtils.getUserId(),note,in.operationId,in.nextStageId);
            jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?",stage.get("flowId"));
            Map<String,Object> result=map("stageId",stageId,"nextStageId",in.nextStageId,"nextStageName",next.get("stageName"),"note",note,"confirmedBy",SecurityUtils.getUserId());
            saveOperation(in.operationId,in,result);
            return result;
        });
    }

    // 电镀前、后共用一次外发。只有紧邻的电镀后可在同一份回厂凭据上完成。
    private static final String DIRECT_HANDOFF = " AND "+ExecutionGuard.LEGACY_FLOW+" AND (COALESCE(f.template_version,'')<>'multi-v1' OR ("
            +" p.workshop_code_snapshot='FORGEFLOW-N008' AND n.seq_no=p.seq_no+2"
            +" AND EXISTS(SELECT 1 FROM badge_order_stage proof WHERE proof.flow_id=p.flow_id"
            +" AND proof.seq_no=p.seq_no+1 AND proof.workshop_code_snapshot='FORGEFLOW-N009' AND proof.stage_status='BLOCKED')))";

    private List<Map<String,Object>> routeCandidates(long stageId) {
        return jdbc.queryForList("SELECT n.stage_id AS stageId,n.workshop_name_snapshot AS stageName,n.workshop_code_snapshot AS stageCode"
                +" FROM badge_order_stage p JOIN badge_order_stage n ON n.flow_id=p.flow_id AND n.seq_no>p.seq_no"
                +" JOIN badge_order_flow f ON f.flow_id=p.flow_id"
                +" JOIN md_workshop w ON w.workshop_id=n.workshop_id AND w.enable_flag='Y'"
                +" WHERE p.stage_id=? AND n.stage_status='BLOCKED'"+DIRECT_HANDOFF
                +" AND NOT EXISTS(SELECT 1 FROM badge_order_stage b WHERE b.flow_id=p.flow_id"
                +" AND b.seq_no>p.seq_no AND b.seq_no<n.seq_no AND b.stage_status NOT IN ('BLOCKED','SKIPPED')) ORDER BY n.seq_no",stageId);
    }

    private Map<String,Object> handoffReviews(String stageKey,String term,int page,int size) {
        String from=" FROM mes_plating_handoff_line l JOIN mes_plating_handoff h ON h.handoff_id=l.handoff_id JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id"
                +" LEFT JOIN mes_plating_inspection i ON i.inspection_id=l.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=COALESCE(l.coat_return_line_id,i.return_line_id)"
                +" JOIN mes_plating_dispatch_line dl ON dl.dispatch_line_id=r.dispatch_line_id JOIN pro_workorder w ON w.workorder_id=dl.workorder_id"
                +" LEFT JOIN sys_user u ON u.user_id=l.received_by LEFT JOIN mes_plating_replate_dispatch p ON p.replate_dispatch_id=r.replate_dispatch_id"
                +" WHERE d.stage_key=? AND l.received_at IS NOT NULL AND l.received_quantity<l.quantity";
        List<Object> args=new ArrayList<>();
        args.add(stageKey);
        if(!term.isEmpty()){
            from+=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR d.supplier_name LIKE ? ESCAPE '!' OR p.supplier_name LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!' OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR dl.source_batch LIKE ? ESCAPE '!')";
            String like="%"+escapeLike(term)+"%";
            for(int i=0;i<6;i++)args.add(like);
        }
        long total=jdbc.queryForObject("SELECT COUNT(*)"+from,Long.class,args.toArray());
        args.add(size);
        args.add((page-1)*size);
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT h.handoff_id AS handoffId,l.handoff_line_id AS handoffLineId,h.dispatch_id AS dispatchId,"
                +" d.dispatch_no AS dispatchNo,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,dl.source_batch AS sourceBatch,"
                +" COALESCE(NULLIF(dl.plating_color,''),TRIM(w.plating_requirements)) AS platingColor,dl.batch_kind AS batchKind,"
                +" CASE WHEN p.target_type='INTERNAL' THEN '厂内返镀' ELSE COALESCE(p.supplier_name,d.supplier_name) END AS supplierName,"
                +" l.quantity,l.received_quantity AS receivedQuantity,l.quantity-l.received_quantity AS handoffReviewQuantity,l.received_by AS receivedBy,"
                +" COALESCE(NULLIF(u.nick_name,''),u.user_name) AS receiverName,l.received_at AS receivedAt,h.next_stage_name AS nextStageName, l.receiver_remark AS remark"
                +from+" ORDER BY l.received_at DESC,l.handoff_line_id DESC LIMIT ? OFFSET ?",args.toArray());
        for(Map<String,Object> row:rows){
            List<Map<String,Object>> notes=reviewNotes(n(row.get("handoffLineId")));
            row.put("reviewNotes",notes);
            row.put("status",notes.isEmpty()?"PENDING_REVIEW":"REVIEW_NOTED");
        }
        return map("rows",rows,"total",total,"pageNum",page,"pageSize",size);
    }

    private List<Map<String,Object>> reviewNotes(long handoffLineId) {
        return jdbc.queryForList("SELECT x.review_id AS reviewId,x.discrepancy_quantity AS discrepancyQuantity,x.note,x.actor_id AS actorId,"
                +" COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actorName,x.created_at AS createdAt FROM mes_plating_handoff_review x"
                +" LEFT JOIN sys_user u ON u.user_id=x.actor_id WHERE x.handoff_line_id=? ORDER BY x.review_id",handoffLineId);
    }

    public Map<String,Object> resolveShortage(long dispatchId,ShortageInput in) {
        validateOperation(in.operationId);if(!has("mes:plating:manage"))throw bad("只有电镀管理人员可处理少货",403);if(in.dispatchLineId==null||in.confirmedNoMoreSupply!=Boolean.TRUE||!Arrays.asList("REMAKE","CLOSE_SHORT").contains(in.resolutionType))throw bad("请确认供应商无法补回并选择处理方式",400);String reason=required(in.reason,"处理原因",500);
        return tx.execute(status->{lockDispatch(dispatchId);if(replay(in.operationId,in)!=null)return replay(in.operationId,in);Map<String,Object> line=dispatchLine(in.dispatchLineId,dispatchId);if(isSet(line.get("isRemake")))throw bad("补做批次的未回数量需由主管重新核对，不能递归自动补做",409);long outstanding=n(line.get("sentQuantity"))-n(line.get("returnedQuantity"))-n(line.get("remadeReturnedQuantity"))-n(line.get("settledQuantity"));if(outstanding<1)throw bad("该明细没有尚未回厂的数量",409);long id;jdbc.update("INSERT INTO mes_plating_shortage_resolution(dispatch_line_id,resolution_type,settled_quantity,confirmed_no_more_supply,reason,created_by,operation_id,status,created_at) VALUES (?,?,?,1,?,?,?,'RECORDED',NOW())",in.dispatchLineId,in.resolutionType,"CLOSE_SHORT".equals(in.resolutionType)?outstanding:0,reason,SecurityUtils.getUserId(),in.operationId);id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            Long childDispatch=null;String childNo=null;if("REMAKE".equals(in.resolutionType)){String childOp=UUID.nameUUIDFromBytes((in.operationId+":remake").getBytes(StandardCharsets.UTF_8)).toString();childNo="PL"+UUID.randomUUID().toString().replace("-","").substring(0,24);jdbc.update("INSERT INTO mes_plating_dispatch(dispatch_no,stage_key,parent_dispatch_id,source_resolution_id,supplier_name,sent_at,expected_return_at,status,created_by,operation_id,created_at) VALUES (?,?,?,?,?,NOW(),?,'SENT',?,?,NOW())",childNo,line.get("stageKey"),dispatchId,id,line.get("supplierName"),line.get("expectedReturnAt"),SecurityUtils.getUserId(),childOp);childDispatch=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                // Remake lines never consume a normal outbound batch sequence; outbound_seq stays NULL.
                jdbc.update("INSERT INTO mes_plating_dispatch_line(dispatch_id,workorder_id,stage_id,stage_attempt_no,stage_version,sent_quantity,source_batch,is_remake,remake_parent_line_id,remake_resolution_id,created_at) SELECT ?,workorder_id,stage_id,stage_attempt_no,stage_version,?,CONCAT('补做关联外发明细 ',?),1,?, ?,NOW() FROM mes_plating_dispatch_line WHERE dispatch_line_id=?",childDispatch,outstanding,in.dispatchLineId,in.dispatchLineId,id,in.dispatchLineId);event(childDispatch,"DISPATCH",childDispatch,"REMAKE_DISPATCH_CREATED",json(map("parentDispatchId",dispatchId,"parentLineId",in.dispatchLineId,"quantity",outstanding,"resolutionId",id)));}
            event(dispatchId,"SHORTAGE",id,"SHORTAGE_RESOLVED",json(map("resolutionType",in.resolutionType,"quantity",outstanding,"reason",reason)));updateDispatchAndParentStatus(dispatchId);if("CLOSE_SHORT".equals(in.resolutionType))advanceResolvedOrders(dispatchId,in.operationId);Map<String,Object> result=new LinkedHashMap<>();result.put("resolutionId",id);result.put("dispatchId",dispatchId);result.put("dispatchLineId",in.dispatchLineId);result.put("resolutionType",in.resolutionType);result.put("status","RECORDED");result.put("settledQuantity","CLOSE_SHORT".equals(in.resolutionType)?outstanding:0);result.put("pendingReturnQuantity",Math.max(0,outstanding-("CLOSE_SHORT".equals(in.resolutionType)?outstanding:0)));if(childDispatch!=null){result.put("childDispatchId",childDispatch);result.put("childDispatchNo",childNo);}saveOperation(in.operationId,in,result);return result;});
    }

    public Map<String,Object> recordExceptionDecision(long inspectionId,ExceptionDecisionInput in) {
        validateOperation(in.operationId);if(!has("mes:plating:manage"))throw bad("只有电镀管理人员可记录主管决定",403);String note=required(in.note,"主管决定/备注",500);
        return tx.execute(status->{if(replay(in.operationId,in)!=null)return replay(in.operationId,in);Map<String,Object> target=one("SELECT i.inspection_id AS inspectionId,d.dispatch_id AS dispatchId,i.defect_quantity AS defectQuantity FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id WHERE i.inspection_id=? FOR UPDATE",inspectionId,"异常检验记录不存在");if(n(target.get("defectQuantity"))<1)throw bad("该检验记录没有异常数量",409);jdbc.update("INSERT INTO mes_plating_exception_decision(inspection_id,note,created_by,operation_id,created_at) VALUES (?,?,?,?,NOW())",inspectionId,note,SecurityUtils.getUserId(),in.operationId);long id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);event(n(target.get("dispatchId")),"EXCEPTION",inspectionId,"SUPERVISOR_DECISION_RECORDED",json(map("decisionId",id,"note",note)));Map<String,Object> out=new LinkedHashMap<>();out.put("decisionId",id);out.put("inspectionId",inspectionId);out.put("status","PENDING_DECISION");out.put("note",note);saveOperation(in.operationId,in,out);return out;});
    }

    public Map<String,Object> requestCorrection(CorrectionInput in) {
        validateOperation(in.operationId);String type=required(in.recordType,"记录类型",24).toUpperCase(Locale.ROOT),field=required(in.field,"更正字段",64),reason=required(in.reason,"更正原因",500);if(!has("mes:plating:manage"))throw bad("只有电镀管理人员可提交更正",403);
        return tx.execute(status->{if(replay(in.operationId,in)!=null)return replay(in.operationId,in);RecordValue value=recordValue(type,in.recordId,field);assertNativeCorrectionEntry(type,in.recordId,field);String newValue=required(in.newValue,"新值",1000);long id;jdbc.update("INSERT INTO mes_plating_correction(record_type,record_id,field_name,old_value,new_value,reason,status,created_by,operation_id,handoff_id,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,NOW())",type,in.recordId,field,value.value,newValue,reason,value.handoffId==null?"APPLIED":"PENDING_RECEIVER",SecurityUtils.getUserId(),in.operationId,value.handoffId);id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);if(value.handoffId==null){applyCorrection(type,in.recordId,field,newValue);validateCorrectionInvariants(value.dispatchId);updateDispatchAndParentStatus(value.dispatchId);advanceResolvedOrders(value.dispatchId,in.operationId);}event(value.dispatchId,"CORRECTION",id,value.handoffId==null?"CORRECTION_APPLIED":"CORRECTION_PENDING",json(map("recordType",type,"recordId",in.recordId,"field",field,"oldValue",value.value,"newValue",newValue,"reason",reason)));Map<String,Object> out=new LinkedHashMap<>();out.put("correctionId",id);out.put("status",value.handoffId==null?"APPLIED":"PENDING_RECEIVER");out.put("oldValue",value.value);out.put("newValue",newValue);saveOperation(in.operationId,in,out);return out;});
    }
    public Map<String,Object> confirmCorrection(long correctionId,CorrectionConfirmation in) {
        validateOperation(in.operationId);if(in.accepted==null)throw bad("请确认是否接受更正",400);
        return tx.execute(status->{
            Map<String,Object> c=one("SELECT c.record_type AS recordType,c.record_id AS recordId,c.field_name AS field,c.old_value AS oldValue,"
                    +" c.new_value AS newValue,c.status,c.created_by AS requestedBy,h.handoff_id AS handoffId,h.created_by AS createdBy,"
                    +" h.next_stage_id AS nextStageId,h.next_receiver_id AS nextReceiverId"
                    +" FROM mes_plating_correction c LEFT JOIN mes_plating_handoff h ON h.handoff_id=c.handoff_id WHERE c.correction_id=? FOR UPDATE",correctionId,"更正记录不存在");
            Map<String,Object> prior=replay(in.operationId,in);
            if(prior!=null)return prior;
            if(!"PENDING_RECEIVER".equals(c.get("status")))throw bad("该更正已处理",409);
            if(n(c.get("requestedBy"))==SecurityUtils.getUserId())throw bad("更正提交人不能代替接收方确认",403);
            authorizeReceiver(c);
            String type=(String)c.get("recordType"),field=(String)c.get("field");
            long recordId=n(c.get("recordId"));
            RecordValue current=recordValue(type,recordId,field);
            assertNativeCorrectionEntry(type,recordId,field);
            if(!String.valueOf(c.get("oldValue")).equals(current.value)
                    ||!Objects.equals(c.get("handoffId")==null?null:n(c.get("handoffId")),current.handoffId))
                throw bad("更正依据已变化，请重新提交并核对",409);
            String state=in.accepted?"APPLIED":"REJECTED";
            if(in.accepted){
                applyCorrection(type,recordId,field,(String)c.get("newValue"));
                validateCorrectionInvariants(current.dispatchId);
                updateDispatchAndParentStatus(current.dispatchId);
                advanceResolvedOrders(current.dispatchId,in.operationId);
            }
            String reason=optional(in.reason,500);
            jdbc.update("UPDATE mes_plating_correction SET status=?,confirmed_by=?,confirmed_at=NOW(),confirmation_reason=? WHERE correction_id=?",state,SecurityUtils.getUserId(),reason,correctionId);
            event(current.dispatchId,"CORRECTION",correctionId,in.accepted?"CORRECTION_APPLIED":"CORRECTION_REJECTED",
                    json(map("recordType",type,"recordId",recordId,"field",field,"oldValue",c.get("oldValue"),"newValue",c.get("newValue"),"reason",reason)));
            Map<String,Object> result=map("correctionId",correctionId,"status",state);
            saveOperation(in.operationId,in,result);
            return result;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void correctSpecializedHandoffReceipt(long nativeId,long expectedQuantity,long quantity) {
        if (quantity<1) throw bad("实收更正数量必须为正整数",400);
        Map<String,Object> nativeHandoff=one("SELECT h.dispatch_id AS dispatchId FROM mes_plating_handoff_line hl"
                +" JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id WHERE hl.handoff_line_id=?",
                nativeId,"原电镀交接签收记录不存在");
        long dispatchId=n(nativeHandoff.get("dispatchId"));
        lockSpecializedDispatchFlows(dispatchId);
        one("SELECT dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE",dispatchId,"外发单不存在");
        Map<String,Object> row=one("SELECT hl.quantity,hl.received_quantity AS receivedQuantity,hl.received_at AS receivedAt,"
                +"hl.coat_return_line_id AS coatingReturn,d.stage_id AS stageId,d.stage_attempt_no AS attemptNo,"
                +"s.attempt_no AS currentAttempt,s.stage_status AS stageStatus,f.current_stage_id AS currentStageId,"
                +"f.flow_status AS flowStatus,hl.handoff_id AS handoffId"
                +" FROM mes_plating_handoff_line hl LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line r ON r.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id)"
                +" JOIN mes_plating_dispatch_line d ON d.dispatch_line_id=r.dispatch_line_id"
                +" JOIN badge_order_stage s ON s.stage_id=d.stage_id JOIN badge_order_flow f ON f.workorder_id=d.workorder_id"
                +" WHERE hl.handoff_line_id=? FOR UPDATE",nativeId,"原电镀签收未关联可核对批次");
        if (row.get("coatingReturn")!=null || coating.enrolledHandoff(n(row.get("handoffId")))) {
            throw bad("此签收同时关联涂层实收与分配台账，请从原涂层工作台核对差额",409);
        }
        if (row.get("receivedAt")==null || expectedQuantity!=n(row.get("receivedQuantity")) || quantity>n(row.get("quantity"))
                || !"ACTIVE".equals(row.get("flowStatus")) || !"IN_PROGRESS".equals(row.get("stageStatus"))
                || n(row.get("attemptNo"))!=n(row.get("currentAttempt")) || row.get("currentStageId")==null
                || n(row.get("currentStageId"))!=n(row.get("stageId"))) {
            throw bad("电镀原签收已变化、超过交出数或已移交下游，不能更改原实收数量",409);
        }
        jdbc.update("UPDATE mes_plating_handoff_line SET received_quantity=? WHERE handoff_line_id=?",quantity,nativeId);
        validateCorrectionInvariants(dispatchId);
        updateDispatchAndParentStatus(dispatchId);
        String operation=UUID.randomUUID().toString();
        event(dispatchId,"HANDOFF_LINE",nativeId,"SPECIALIZED_RECEIPT_CORRECTED",
                json(map("oldReceivedQuantity",expectedQuantity,"receivedQuantity",quantity,"operationId",operation)));
        advanceResolvedOrders(dispatchId,operation);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void correctSpecializedInputReference(long nativeId,String expectedReference,String reference) {
        String newReference=required(reference,"更正批次号",120);
        Map<String,Object> header=one("SELECT dispatch_id AS dispatchId FROM mes_plating_dispatch_line WHERE dispatch_line_id=?",
                nativeId,"原电镀领用记录不存在");
        long dispatchId=n(header.get("dispatchId"));
        lockSpecializedDispatchFlows(dispatchId);
        one("SELECT dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE",dispatchId,"外发单不存在");
        Map<String,Object> prior=one("SELECT l.source_batch AS sourceBatch,l.workorder_id AS workorderId,l.stage_id AS stageId,"
                +"l.stage_attempt_no AS attemptNo,l.sent_quantity AS quantity,l.is_remake AS remake,"
                +"f.flow_status AS flowStatus,f.current_stage_id AS currentStageId,s.attempt_no AS currentAttempt"
                +" FROM mes_plating_dispatch_line l JOIN badge_order_flow f ON f.workorder_id=l.workorder_id"
                +" JOIN badge_order_stage s ON s.stage_id=l.stage_id WHERE l.dispatch_line_id=? FOR UPDATE",nativeId,"原电镀领用记录不存在");
        long stageId=n(prior.get("stageId"));
        if (!Objects.equals(prior.get("sourceBatch"),expectedReference) || !"ACTIVE".equals(prior.get("flowStatus"))
                || prior.get("currentStageId")==null || n(prior.get("currentStageId"))!=stageId
                || n(prior.get("currentAttempt"))!=n(prior.get("attemptNo")) || isSet(prior.get("remake"))
                || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_plating_return_line WHERE dispatch_line_id=?)"
                        +" OR EXISTS(SELECT 1 FROM mes_plating_dispatch_line WHERE remake_parent_line_id=?)",
                        Boolean.class,nativeId,nativeId))) {
            throw bad("原领用批次已变化，或下游已登记回厂或补做，不能更改原批次",409);
        }
        List<Map<String,Object>> approved=stampingRelease(n(prior.get("workorderId")),stageId,newReference);
        if(approved.size()!=1) throw bad("更正后的批次号须对应实际已放行的冲压批次",409);
        checkReleasedInput(approved.get(0),stageId,(int)n(prior.get("attemptNo")),newReference,n(prior.get("quantity")));
        jdbc.update("UPDATE mes_plating_dispatch_line SET source_batch=? WHERE dispatch_line_id=?",newReference,nativeId);
        event(dispatchId,"DISPATCH_LINE",nativeId,"SPECIALIZED_SOURCE_BATCH_CORRECTED",
                json(map("oldSourceBatch",expectedReference,"sourceBatch",newReference)));
    }

    private void assertNativeCorrectionEntry(String type,long recordId,String field) {
        if(stageExceptions==null) return;
        String nativeType;
        if("HANDOFF".equals(type) && "receivedQuantity".equals(field)) nativeType="PLATING_HANDOFF_LINE";
        else if("DISPATCH".equals(type) && "sentQuantity".equals(field)) nativeType="PLATING_INPUT";
        else return;
        List<Long> receipts=jdbc.queryForList("SELECT native_id FROM mes_stage_exception_native_receipt"
                +" WHERE native_type=? AND native_id=? FOR UPDATE",Long.class,nativeType,recordId);
        if(!receipts.isEmpty()) {
            throw bad("此记录关联工序签收，请通过双方确认的签收更正核对",409);
        }
    }

    public Map<String,Object> uploadPhoto(long returnId,String operationId,MultipartFile file) {
        return uploadPhoto(returnId,operationId,file,null);
    }

    private Map<String,Object> inspectionLot(long returnId,Long returnLineId) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT r.return_line_id AS lotId,l.workorder_id AS workorderId,"
                +" l.stage_id AS stageId,l.stage_attempt_no AS attemptNo"
                +" FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id AND s.attempt_no=l.stage_attempt_no"
                +" WHERE r.return_id=? AND (? IS NULL OR r.return_line_id=?) FOR UPDATE",returnId,returnLineId,returnLineId);
        if(rows.size()!=1)throw bad("请选择当前回货单中有效的质检批次",409);
        return rows.get(0);
    }

    private Map<String,Object> uploadPhoto(long returnId,String operationId,MultipartFile file,Long returnLineId) {
        validateOperation(operationId);
        if(file==null||file.isEmpty()||file.getSize()>10L*1024*1024)throw bad("请选择10MB以内的PNG/JPEG图片",400);
        StagePhotoService.PreparedPhoto p=StagePhotoService.prepare(file);
        return tx.execute(status->{
            Map<String,Object> ret=lockReturn(returnId);
            Map<String,Object> lot=mobileEnabled?inspectionLot(returnId,returnLineId):null;
            String hash=lot==null?p.sha:OrderFields.hash(Arrays.asList(returnId,lot.get("lotId"),p.sha));
            List<Map<String,Object>> old=jdbc.queryForList("SELECT photo_id AS photoId,return_id AS returnId,request_hash AS requestHash,"
                    +" created_by AS createdBy,original_name AS originalName,mime_type AS mimeType,size_bytes AS size"
                    +" FROM mes_plating_return_photo WHERE operation_id=?",operationId);
            if(!old.isEmpty()){
                Map<String,Object> r=old.get(0);
                if(n(r.get("createdBy"))!=SecurityUtils.getUserId())throw bad("照片请求不属于当前账号",403);
                if(n(r.get("returnId"))!=returnId||!hash.equals(r.get("requestHash")))throw bad("照片请求编号已用于其他批次或内容",409);
                r.put("contentUrl","/mes/plating/returns/"+returnId+"/photos/"+r.get("photoId")+"/content");
                r.put("replayed",true);
                return r;
            }
            if(jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_return_photo WHERE return_id=?",Integer.class,returnId)>=10)
                throw bad("每个回厂批次最多上传10张照片",409);
            String key=UUID.nameUUIDFromBytes((SecurityUtils.getUserId()+":"+operationId+":"+hash).getBytes(StandardCharsets.UTF_8)).toString();
            String storage;
            if(lot!=null){
                long lotId=n(lot.get("lotId"));
                jdbc.update("INSERT INTO mes_coat_event(return_line_id,event_type,quantity,actual_at,actor_id,actor_name,basis,evidence_type,operation_id)"
                        +" VALUES (?,'PLATING_PHOTO',0,NOW(),?,?,'电镀质检照片','INSPECT_NOW',?)",
                        lotId,SecurityUtils.getUserId(),SecurityUtils.getUsername(),operationId);
                long eventId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                storage=stagePhotos.savePlatingInspectionPhoto(eventId,lotId,n(lot.get("workorderId")),n(lot.get("stageId")),
                        (int)n(lot.get("attemptNo")),key,p);
            }else storage=files.save(key,p.bytes,p.mime);
            jdbc.update("INSERT INTO mes_plating_return_photo(return_id,operation_id,request_hash,original_name,storage_key,mime_type,size_bytes,created_by,created_at)"
                    +" VALUES (?,?,?,?,?,?,?,?,NOW())",returnId,operationId,hash,p.name,storage,p.mime,p.bytes.length,SecurityUtils.getUserId());
            long photoId=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            event(n(ret.get("dispatchId")),"PHOTO",photoId,"RETURN_PHOTO_UPLOADED",json(map("returnId",returnId,"originalName",p.name,"sha256",p.sha)));
            return photo(photoId,returnId);
        });
    }

    public List<Map<String,Object>> uploadPhotos(long returnId,String operationId,List<MultipartFile> uploads) {
        return uploadPhotos(returnId,operationId,uploads,null);
    }

    public List<Map<String,Object>> uploadPhotos(long returnId,String operationId,List<MultipartFile> uploads,Long returnLineId) {
        validateOperation(operationId);
        if(uploads==null||uploads.isEmpty()||uploads.size()>10)throw bad("每次请选择1至10张凭证照片",400);
        List<Map<String,Object>> result=new ArrayList<>();
        int index=0;
        for(MultipartFile file:uploads){
            byte[] bytes;
            try{bytes=file.getBytes();}catch(IOException ex){throw bad("照片读取失败，请保留原操作编号重试",400);}
            String child=UUID.nameUUIDFromBytes((operationId+":"+(index++)+":"+sha(bytes)).getBytes(StandardCharsets.UTF_8)).toString();
            result.add(uploadPhoto(returnId,child,file,returnLineId));
        }
        return result;
    }

    public Map<String,Object> photoContent(long returnId,long photoId) {Map<String,Object> r=one("SELECT p.storage_key AS storageKey,p.mime_type AS mimeType,b.dispatch_id AS dispatchId FROM mes_plating_return_photo p JOIN mes_plating_return b ON b.return_id=p.return_id WHERE p.photo_id=? AND p.return_id=?",photoId,"照片不存在",returnId);authorizeDispatch(n(r.get("dispatchId")));byte[] bytes=files.read((String)r.get("storageKey"));Map<String,Object> out=new HashMap<>();out.put("bytes",bytes);out.put("mimeType",r.get("mimeType"));return out;}

    public List<Map<String,Object>> eligibleArtworkList(String serialNo) {
        return PlatingReview.artworkList(jdbc,artwork,eligibleArtworkOrder(serialNo));
    }

    public OrderArtworkService.Content eligibleArtwork(String serialNo,boolean full) {
        return PlatingReview.artwork(jdbc,artwork,eligibleArtworkOrder(serialNo),null,full);
    }

    public OrderArtworkService.Content eligibleArtwork(String serialNo,long artworkId,boolean full) {
        return PlatingReview.artwork(jdbc,artwork,eligibleArtworkOrder(serialNo),artworkId,full);
    }

    private long eligibleArtworkOrder(String serialNo) {
        long serial;
        try { serial=Long.parseLong(serialNo); }
        catch(NumberFormatException invalid) { throw bad("流水号无效",400); }
        Map<String,Object> order=one("SELECT w.workorder_id AS workorderId,s.stage_id AS stageId"+FROM_ORDER_STAGES
                +" WHERE w.serial_no=? AND COALESCE(w.parent_id,0)=0 AND w.status<>'CANCELED'"
                +" AND TRIM(COALESCE(w.plating_requirements,''))<>'' AND s.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')"
                +" AND f.flow_status='ACTIVE' AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS')"
                +" AND "+PLATING_STAGE_AVAILABLE,serial,"该订单不在可查看的电镀列表中");
        long workorderId=n(order.get("workorderId"));
        authorizeStage(workorderId,n(order.get("stageId")));
        return workorderId;
    }

    private void startStage(long orderId,long stageId,long expectedVersion,String operation) {
        Map<String,Object> r=one("SELECT f.flow_id AS flowId,f.flow_status AS flowStatus,f.current_stage_id AS currentStageId,f.version AS version,s.stage_status AS stageStatus,s.workshop_id AS workshopId,s.workshop_code_snapshot AS stageCode,s.attempt_no AS attemptNo,"
                +" CASE WHEN "+PLATING_STAGE_AVAILABLE+" THEN 1 ELSE 0 END AS stageAvailable"
                +" FROM badge_order_flow f JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=f.workorder_id"
                +" WHERE f.workorder_id=? AND s.stage_id=? FOR UPDATE",orderId,"电镀工序不存在",stageId);
        if(!STAGE_CODES.containsValue(r.get("stageCode"))||n(r.get("stageAvailable"))!=1||!"ACTIVE".equals(r.get("flowStatus")))throw bad("只能处理当前电镀工序，订单流转状态已变化",409);
        if(n(r.get("version"))!=expectedVersion)throw bad("订单进度版本已变化，请刷新后重新确认外发送出",409);
        if("IN_PROGRESS".equals(r.get("stageStatus")))return;
        if(!"WAIT_RECEIVE".equals(r.get("stageStatus")))throw bad("电镀工序当前状态不允许外发送出",409);
        if(stageExceptions!=null)stageExceptions.assertFirstReceiptAllowed(orderId,stageId);
        if(jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=? AND stage_status='WAIT_RECEIVE'",SecurityUtils.getUserId(),stageId)!=1)throw bad("工序已被其他人接收，请刷新后核对",409);
        if(jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=? AND version=?",r.get("flowId"),expectedVersion)!=1)throw bad("订单进度版本已变化，请刷新后重试",409);
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) VALUES (?,?,?,'RECEIVED_STARTED',?,'WAIT_RECEIVE','IN_PROGRESS',?,?,?,?,'AUTHENTICATED_API',NOW())",r.get("flowId"),orderId,stageId,r.get("attemptNo"),SecurityUtils.getUserId(),r.get("workshopId"),"电镀外发，开始处理",operation+":start:"+orderId);
    }

    /** The catalog decides whether a source is selectable; exception receipts only add their native receipt row. */
    private Map<String,Object> checkSpecializedPlatingInput(DispatchLineInput line,Map<String,Object> source,String reference) {
        if (source==null || !PlatingSourceCatalog.EXCEPTION.equals(source.get("sourceKind")) || stageExceptions==null) return null;
        List<Map<String,Object>> receipts=jdbc.queryForList("SELECT source_stage_id AS stageId,case_id AS caseId FROM mes_stage_exception_case"
                +" WHERE workorder_id=? AND target_stage_id=? AND target_attempt_no=? AND kind='EXCEPTION'"
                +" AND reference=? AND status IN ('PENDING','APPROVED')",
                line.workorderId,line.stageId,line.attemptNo,reference);
        if (receipts.size()!=1 || n(receipts.get(0).get("caseId"))!=n(source.get("sourceId"))
                || stageExceptions.provisionalQuantity(line.workorderId,line.stageId,line.attemptNo,reference)!=line.quantity)
            throw bad("异常实收需按原凭证和实收件数登记一次外发",409);
        return receipts.get(0);
    }

    /** Unified source validation used whether or not the mobile workbench is enabled. */
    private Map<String,Object> matchDispatchSource(DispatchLineInput line,String sourceBatch) {
        List<Map<String,Object>> matches=PlatingSourceCatalog.matches(jdbc,line.workorderId,line.stageId,line.attemptNo,sourceBatch);
        if (matches.isEmpty()) throw bad("来源批次不在本订单当前可用批次内，请刷新重选",409);
        if (matches.size()>1) {
            for (Map<String,Object> match : matches)
                if (PlatingSourceCatalog.EXCEPTION.equals(match.get("sourceKind")))
                    throw bad("异常实收需按原凭证和实收件数登记一次外发",409);
            throw bad("来源批次在本订单存在多条可用记录，请刷新重选",409);
        }
        Map<String,Object> source=matches.get(0);
        if (PlatingSourceCatalog.EXCEPTION.equals(source.get("sourceKind")) && line.quantity!=n(source.get("batchQuantity")))
            throw bad("异常实收需按原凭证和实收件数登记一次外发",409);
        if (line.quantity>n(source.get("remainingQuantity")))
            throw bad("外发数量超过该来源批次剩余可外发数量",409);
        return source;
    }

    private List<Map<String,Object>> stampingRelease(long orderId,long stageId,String reference) {
        return jdbc.queryForList("SELECT p.stage_id AS stageId,b.actual_quantity AS quantity FROM mes_stamping_batch b"
                +" JOIN badge_order_stage p ON p.stage_id=b.stage_id AND p.attempt_no=b.attempt_no"
                +" WHERE b.workorder_id=? AND b.next_stage_id=? AND b.batch_no=? AND b.photo_pass=1 AND b.quantity_pass=1",
                orderId,stageId,reference);
    }

    private void checkReleasedInput(Map<String,Object> batch,long stageId,int attempt,String reference,long quantity) {
        long sent=jdbc.queryForObject("SELECT COALESCE(SUM(sent_quantity),0) FROM mes_plating_dispatch_line"
                +" WHERE stage_id=? AND stage_attempt_no=? AND BINARY source_batch=BINARY ? AND is_remake=0",
                Long.class,stageId,attempt,reference);
        if (quantity>n(batch.get("quantity"))-sent) throw bad("外发数量超过该冲压批次的已放行余量",409);
    }

    private void lockSpecializedFlow(long orderId) {
        if(stageExceptions==null) return;
        jdbc.queryForList("SELECT f.workorder_id FROM badge_order_flow f"
                +" JOIN mes_stage_exception_trial e ON e.workorder_id=f.workorder_id"
                +" WHERE f.workorder_id=? FOR UPDATE",Long.class,orderId);
    }

    private void lockSpecializedDispatchFlows(long dispatchId) {
        if(stageExceptions==null && !mobileEnabled) return;
        jdbc.queryForList("SELECT f.workorder_id FROM badge_order_flow f"
                +(mobileEnabled?"":" JOIN mes_stage_exception_trial e ON e.workorder_id=f.workorder_id")
                +" WHERE EXISTS(SELECT 1 FROM mes_plating_dispatch_line d WHERE d.dispatch_id=? AND d.workorder_id=f.workorder_id)"
                +" ORDER BY f.workorder_id FOR UPDATE",Long.class,dispatchId);
    }

    private void assertSpecializedRelease(long orderId,long stageId,int attempt) {
        if(stageExceptions!=null) stageExceptions.assertSpecializedReleaseAllowed(orderId,stageId,attempt);
    }

    private void advanceResolvedOrders(long dispatchId,String operation) {
        for(Long orderId:jdbc.queryForList("SELECT DISTINCT l.workorder_id FROM mes_plating_dispatch_line l WHERE l.dispatch_id=?",Long.class,dispatchId))advanceResolvedOrder(orderId,operation);
    }

    private Map<String,Object> confirmedNextStage(long stageId,long attemptNo) {
        return confirmedNextStage(jdbc,stageId,attemptNo,mobileEnabled);
    }

    static Map<String,Object> confirmedNextStage(JdbcTemplate jdbc,long stageId,long attemptNo,boolean mobileEnabled) {
        return resolveHandoffStage(jdbc,stageId,attemptNo,mobileEnabled,false);
    }

    private static Map<String,Object> resolveHandoffStage(JdbcTemplate jdbc,long stageId,long attemptNo,
                                                         boolean mobileEnabled,boolean receiverChosen) {
        List<Map<String,Object>> stages=jdbc.queryForList("SELECT n.stage_id AS nextStageId,n.workshop_name_snapshot AS nextStageName,"
                +" n.workshop_code_snapshot AS nextStageCode,n.workshop_id AS workshopId,n.stage_status AS nextStageStatus,n.workorder_id AS workorderId,w.enable_flag AS enabled,n.seq_no AS seqNo,"
                +" f.template_version AS templateVersion,"+ LATE_NATIVE_HANDOFF + " AS lateNativeHandoff,"
                +" EXISTS(SELECT 1 FROM mes_coat_route co WHERE co.source_stage_id=p.stage_id AND co.arrival_only=0) AS coatingPilot"
                +" FROM badge_order_stage p JOIN badge_order_flow f ON f.flow_id=p.flow_id"
                +" LEFT JOIN mes_plating_route_confirmation c ON c.stage_id=p.stage_id"
                +" JOIN badge_order_stage n ON n.flow_id=p.flow_id AND n.seq_no>p.seq_no"
                +" AND (n.stage_id=c.next_stage_id OR (c.stage_id IS NULL AND f.template_version='multi-v1'))"
                +" LEFT JOIN md_workshop w ON w.workshop_id=n.workshop_id"
                +" WHERE p.stage_id=? AND p.attempt_no=? AND ("+availableForHandoff(mobileEnabled)+" OR "+LATE_NATIVE_HANDOFF+")"
                +" AND f.flow_status='ACTIVE' AND p.stage_status='IN_PROGRESS'"+DIRECT_HANDOFF
                +" AND NOT EXISTS(SELECT 1 FROM badge_order_stage b WHERE b.flow_id=p.flow_id AND b.seq_no>p.seq_no AND b.seq_no<n.seq_no"
                +" AND b.stage_status NOT IN ('BLOCKED','SKIPPED'))",stageId,attemptNo);
        if(stages.isEmpty()||!"Y".equals(stages.get(0).get("enabled"))||!("BLOCKED".equals(stages.get(0).get("nextStageStatus"))
                || isSet(stages.get(0).get("lateNativeHandoff"))))
            throw bad("下一道工序未确认或不可用，请主管核对工单路线",409);
        Map<String,Object> next=stages.get(0);
        if(Arrays.asList("FORGEFLOW-N015","FORGEFLOW-N016").contains(next.get("nextStageCode"))){
            boolean sampleArrival="multi-v1".equals(next.get("templateVersion"))
                    && "FORGEFLOW-N015".equals(next.get("nextStageCode"));
            // 已派实物按交接单上的签收人核验，后补的印刷生产任务不能替换此人。
            if (sampleArrival && receiverChosen) return next;
            restrictPrintReceiver(jdbc,next,sampleArrival);
        }
        return next;
    }

    private static void restrictPrintReceiver(JdbcTemplate jdbc,Map<String,Object> next,boolean sampleArrival) {
        List<String> people=jdbc.queryForList("SELECT DISTINCT p.person_name FROM mes_print_assignment a JOIN mes_print_person p ON p.person_id=a.person_id"
                +" WHERE a.workorder_id=? AND p.active=1",String.class,next.get("workorderId"));
        // 新路线的印刷样品到站后才派送生产任务。无历史指派时，先由下一工序的指定人员签收实物。
        if(sampleArrival && people.isEmpty() && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT NOT EXISTS(SELECT 1 FROM mes_print_assignment WHERE workorder_id=?)",
                Boolean.class,next.get("workorderId")))) return;
        if(people.size()!=1)throw bad("印刷人员未确认或有多位，请主管核对已指定的印刷人员",409);
        List<Map<String,Object>> receivers=jdbc.queryForList("SELECT u.user_id AS nextReceiverId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nextReceiverName"
                +" FROM sys_user u JOIN "+ACTIVE_MEMBERS+" ud ON ud.user_id=u.user_id AND ud.workshop_id=?"
                +" WHERE u.status='0' AND u.del_flag='0' AND (BINARY u.nick_name=BINARY ? OR BINARY u.user_name=BINARY ?)",
                next.get("workshopId"),people.get(0),people.get(0));
        if(receivers.size()!=1)throw bad("已指定的印刷人员没有唯一可用的工序账号，请主管核对",409);
        next.putAll(receivers.get(0));
    }

    static List<Map<String,Object>> shiftReceivers(JdbcTemplate jdbc,Map<String,Object> task) {
        if("FORGEFLOW-N016".equals(task.get("code")) ||
                "FORGEFLOW-N015".equals(task.get("code")) && !"multi-v1".equals(task.get("templateVersion"))) {
            Map<String,Object> next=new HashMap<>(task);
            next.put("workorderId",task.get("orderId"));
            restrictPrintReceiver(jdbc,next,false);
            return receivers(jdbc,next);
        }
        return receivers(jdbc,task);
    }

    static List<Map<String,Object>> receivers(JdbcTemplate jdbc,Map<String,Object> next) {
        List<Object> args=new ArrayList<>();
        Collections.addAll(args,next.get("workshopId"),SecurityUtils.getUserId());
        String assigned="";
        if(next.get("nextReceiverId")!=null) {
            assigned=" AND u.user_id=?";
            args.add(next.get("nextReceiverId"));
        }
        // Match the actual receipt entry points in the workbench filter and productionRouteAccess.
        // Legacy coating pilots require their original coating API, not the normal receipt endpoint.
        String entry;
        if(isSet(next.get("coatingPilot"))) {
            entry="MAX(r.role_key IN ('stamping_operator','stamping_alloy_operator','stamping_other_operator',"
                    +"'packaging_qc_operator','shipping_operator','coloring_operator'))=0";
        } else {
            boolean coloring="FORGEFLOW-N011".equals(next.getOrDefault("nextStageCode",next.get("code")));
            args.add(coloring);
            entry="CASE WHEN MAX(r.role_key IN ('stamping_operator','stamping_alloy_operator','stamping_other_operator',"
                    +"'packaging_qc_operator','shipping_operator'))=1"
                    +" THEN MAX(r.role_key IN ('packaging_qc_operator','printing_operator'))=1 AND MAX(menu.perms='badge:flow:receive')=1"
                    +" WHEN MAX(r.role_key='coloring_operator')=1 THEN ? AND LOWER(u.user_name)<>'admin' AND MAX(menu.perms='mes:coloring:work')=1"
                    +" WHEN MAX(r.role_key='printing_operator')=1 THEN MAX(menu.perms='badge:flow:receive')=1"
                    +" ELSE MAX(r.role_key IN ('mould_intake','plating_operator','plating_manager'))=0 END";
        }
        return jdbc.queryForList("SELECT u.user_id AS userId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nickName"
                +" FROM "+ACTIVE_MEMBERS+" ud JOIN sys_user u ON u.user_id=ud.user_id"
                +" LEFT JOIN sys_user_role ur ON ur.user_id=u.user_id"
                +" LEFT JOIN sys_role r ON r.role_id=ur.role_id AND r.status='0' AND r.del_flag='0'"
                +" LEFT JOIN sys_role_menu rm ON rm.role_id=r.role_id"
                +" LEFT JOIN sys_menu menu ON menu.menu_id=rm.menu_id AND menu.status='0'"
                +" WHERE ud.workshop_id=? AND u.user_id<>? AND u.status='0' AND u.del_flag='0'"+assigned
                +" GROUP BY u.user_id,u.user_name,u.nick_name"
                +" HAVING u.user_id=1 OR (MAX(menu.perms IN ('badge:flow:receive','*:*:*'))=1 AND ("+entry+"))"
                +" ORDER BY nickName,userId",args.toArray());
    }

    void addRoutePreview(Map<String,Object> line) {
        try{
            Map<String,Object> next=confirmedNextStage(n(line.get("stageId")),n(line.get("attemptNo")));
            line.put("nextStageId",next.get("nextStageId"));
            line.put("nextStageCode",next.get("nextStageCode"));
            line.put("nextStageName",next.get("nextStageName"));
            line.put("nextReceiverId",next.get("nextReceiverId"));
            line.put("nextReceiverName",next.get("nextReceiverName"));
            if(has("mes:plating:work") || has("mes:plating:manage")) {
                List<Map<String,Object>> candidates=receivers(jdbc,next);
                line.put("receivers",candidates);
                if(candidates.isEmpty()) line.put("routeIssue","请主管为下一工序分配有签收权限的其他在岗人员");
            }
        }catch(ServiceException ex){
            line.put("routeIssue",ex.getMessage());
            line.put("nextStageName",null);
            if(has("mes:plating:manage"))line.put("routeCandidates",routeCandidates(n(line.get("stageId"))));
        }
    }

    private void advanceResolvedOrder(long orderId,String operation) {
        Map<String,Object> flow=one("SELECT flow_id AS flowId,flow_status AS flowStatus,current_stage_id AS currentStageId,version,template_version AS templateVersion FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",orderId,"订单流程不存在");
        if(flow.get("currentStageId")==null||!"ACTIVE".equals(flow.get("flowStatus")))return;
        if(mobileEnabled)syncColoringReceipts(orderId);
        long activeStage=n(flow.get("currentStageId"));
        List<Long> lateSources=jdbc.queryForList("SELECT DISTINCT p.stage_id FROM mes_stage_exception_case x"
                +" JOIN badge_order_stage p ON p.stage_id=x.source_stage_id AND p.attempt_no=x.source_attempt_no"
                +" JOIN badge_order_stage t ON t.stage_id=x.target_stage_id AND t.attempt_no=x.target_attempt_no"
                +" WHERE x.workorder_id=? AND x.target_stage_id=? AND x.kind='EXCEPTION' AND x.status='PENDING'"
                +" AND p.stage_status='IN_PROGRESS' AND t.stage_status='IN_PROGRESS'"
                +" AND p.workshop_code_snapshot IN ('FORGEFLOW-N008','FORGEFLOW-N009')",Long.class,orderId,activeStage);
        long current=lateSources.isEmpty()?activeStage:lateSources.get(0);
        boolean late=current!=activeStage;
        Map<String,Object> stage=one("SELECT seq_no AS seqNo,stage_status AS stageStatus,workshop_id AS workshopId,workshop_code_snapshot AS stageCode,attempt_no AS attemptNo FROM badge_order_stage WHERE stage_id=? AND workorder_id=? FOR UPDATE",current,"当前工序不存在",orderId);
        if(!STAGE_CODES.containsValue(stage.get("stageCode"))||!"IN_PROGRESS".equals(stage.get("stageStatus")))return;
        if(coating.enrolledSource(current))return;
        boolean multi = "multi-v1".equals(flow.get("templateVersion"));
        boolean pilot=multi || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_stamping_order WHERE workorder_id=?)",Boolean.class,orderId));
        String attemptScope=pilot?" AND l.stage_attempt_no="+n(stage.get("attemptNo")):"";
        long originalSent=jdbc.queryForObject("SELECT COALESCE(SUM(l.sent_quantity),0) FROM mes_plating_dispatch_line l WHERE l.workorder_id=? AND l.stage_id=? AND l.is_remake=0"+attemptScope,Long.class,orderId,current);long required=stageCapacity(orderId,current);if(originalSent==0||originalSent!=required)return;
        long originalReturned=jdbc.queryForObject("SELECT COALESCE(SUM(r.quantity),0) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=? AND l.is_remake=0 AND r.is_replate=0"+attemptScope,Long.class,orderId,current);
        long remakeReturned=jdbc.queryForObject("SELECT COALESCE(SUM(r.quantity),0) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=? AND l.is_remake=1 AND r.is_replate=0"+attemptScope,Long.class,orderId,current);
        long shortClosed=jdbc.queryForObject("SELECT COALESCE(SUM(s.settled_quantity),0) FROM mes_plating_shortage_resolution s JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=s.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=? AND l.is_remake=0 AND s.resolution_type='CLOSE_SHORT'"+attemptScope,Long.class,orderId,current);
        long inspectedPending=jdbc.queryForObject(
            "SELECT COUNT(*) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                + " WHERE l.workorder_id=? AND l.stage_id=? AND r.quantity>COALESCE("
                + "(SELECT SUM(i.quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id),0)"+attemptScope,
            Long.class,orderId,current);
        long replatePending=jdbc.queryForObject("SELECT COALESCE(SUM(i.replate_quantity),0)-COALESCE((SELECT SUM(r2.quantity) FROM mes_plating_return_line r2 JOIN mes_plating_dispatch_line dl2 ON dl2.dispatch_line_id=r2.dispatch_line_id WHERE dl2.workorder_id=? AND dl2.stage_id=? AND r2.is_replate=1"+(pilot?" AND dl2.stage_attempt_no="+n(stage.get("attemptNo")):"")+"),0) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=?"+attemptScope,Long.class,orderId,current,orderId,current);
        long defects=jdbc.queryForObject("SELECT COALESCE(SUM(i.defect_quantity),0) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=?"+attemptScope,Long.class,orderId,current);
        long qualified=jdbc.queryForObject("SELECT COALESCE(SUM(i.qualified_quantity),0) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.workorder_id=? AND l.stage_id=?"+attemptScope,Long.class,orderId,current);
        String stageKey="FORGEFLOW-N008".equals(stage.get("stageCode"))?"BEFORE":"AFTER";
        long received=jdbc.queryForObject("SELECT COALESCE(SUM(hl.received_quantity),0) FROM mes_plating_handoff_line hl JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id WHERE d.stage_key=? AND EXISTS(SELECT 1 FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE i.inspection_id=hl.inspection_id AND l.workorder_id=? AND l.stage_id=?"+attemptScope+")",Long.class,stageKey,orderId,current);
        if(originalReturned+remakeReturned+shortClosed<originalSent||inspectedPending>0||replatePending>0||defects>0||qualified!=received||qualified<=0)return;
        Map<String,Object> next;
        try{next=resolveHandoffStage(jdbc,current,n(stage.get("attemptNo")),mobileEnabled,true);}catch(ServiceException ex){return;}
        long nextId=n(next.get("nextStageId"));
        if (pilot) {
            long receivedByTarget=jdbc.queryForObject("SELECT COALESCE(SUM(hl.received_quantity),0)"
                +" FROM mes_plating_handoff_line hl JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id"
                +" JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" WHERE l.workorder_id=? AND l.stage_id=? AND h.next_stage_id=?"
                +" AND hl.received_at IS NOT NULL AND hl.received_by IS NOT NULL"+attemptScope,Long.class,orderId,current,nextId);
            if(receivedByTarget!=qualified)return;
        }
        List<Map<String,Object>> receipts=jdbc.queryForList("SELECT hl.received_by AS receiverId,hl.received_at AS receivedAt"
                +" FROM mes_plating_handoff_line hl JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id"
                +" JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" WHERE l.workorder_id=? AND l.stage_id=? AND h.next_stage_id=? AND hl.received_quantity>0 AND hl.received_by IS NOT NULL"+attemptScope
                +" ORDER BY hl.received_at DESC,hl.handoff_line_id DESC LIMIT 1",orderId,current,nextId);
        if(receipts.isEmpty())return;
        Map<String,Object> receipt=receipts.get(0);
        assertSpecializedRelease(orderId,current,(int)n(stage.get("attemptNo")));
        if (!late && pilot && "FORGEFLOW-N011".equals(next.get("nextStageCode"))) {
            createPilotColoringJob(orderId,nextId,qualified,n(receipt.get("receiverId")));
        }
        String op=UUID.nameUUIDFromBytes((operation+":stage-done:"+orderId).getBytes(StandardCharsets.UTF_8)).toString();
        List<Long> bypassed=jdbc.queryForList("SELECT stage_id FROM badge_order_stage WHERE flow_id=? AND seq_no>? AND seq_no<? AND stage_status='BLOCKED' ORDER BY seq_no FOR UPDATE",
                Long.class,flow.get("flowId"),stage.get("seqNo"),next.get("seqNo"));
        for(Long stageId:bypassed){
            if (multi) {
                if (jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW()"
                        +" WHERE stage_id=? AND stage_status='BLOCKED' AND workshop_code_snapshot='FORGEFLOW-N009'",
                        SecurityUtils.getUserId(),stageId)!=1) throw bad("电镀后凭证工序已变化，请重新核对",409);
                jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
                        +"actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
                        +" SELECT flow_id,workorder_id,stage_id,'STAGE_COMPLETED',attempt_no,'BLOCKED','DONE',?,workshop_id,?,?,"
                        +"'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE stage_id=?", SecurityUtils.getUserId(),
                        "同批电镀回厂品检合格并签收 "+qualified+" 件", op+":proof",stageId);
                continue;
            }
            jdbc.update("UPDATE badge_order_stage SET stage_status='SKIPPED',updated_at=NOW() WHERE stage_id=?",stageId);
            jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at)"
                    +" SELECT ?,?,s.stage_id,'STAGE_SKIPPED',s.attempt_no,'BLOCKED','SKIPPED',c.actor_id,s.workshop_id,'按已确认的电镀后续工单路线跳过',?,'AUTHENTICATED_API',NOW()"
                    +" FROM badge_order_stage s JOIN mes_plating_route_confirmation c ON c.stage_id=? WHERE s.stage_id=?",
                    flow.get("flowId"),orderId,op+":skip-"+stageId,current,stageId);
        }
        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=? AND stage_status='IN_PROGRESS'",SecurityUtils.getUserId(),current);
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) VALUES (?,?,?,'STAGE_COMPLETED',?,'IN_PROGRESS','DONE',?,?,?,?,'AUTHENTICATED_API',NOW())",flow.get("flowId"),orderId,current,stage.get("attemptNo"),SecurityUtils.getUserId(),stage.get("workshopId"),"电镀数量已核对并交接",op);
        if (late) {
            jdbc.update("UPDATE badge_order_flow SET version=version+1,updated_at=NOW() WHERE flow_id=?",flow.get("flowId"));
            return;
        }
        jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',handed_off_at=NOW(),received_at=?,received_by=?,updated_at=NOW() WHERE stage_id=? AND stage_status='BLOCKED'",receipt.get("receivedAt"),receipt.get("receiverId"),nextId);
        String handedOffStatus=pilot?"IN_PROGRESS":"WAIT_RECEIVE";
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) SELECT ?,?,stage_id,'HANDOFF_READY',attempt_no,'BLOCKED',?,?,?,?,?,'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE stage_id=?",flow.get("flowId"),orderId,handedOffStatus,SecurityUtils.getUserId(),next.get("workshopId"),"电镀交接后进入下一工序",op+":next",nextId);
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,actor_user_id,actor_workshop_id,remark,operation_id,source,created_at) SELECT ?,?,stage_id,'RECEIVED_STARTED',attempt_no,?,'IN_PROGRESS',?,?,?,?,'AUTHENTICATED_API',NOW() FROM badge_order_stage WHERE stage_id=?",flow.get("flowId"),orderId,handedOffStatus,receipt.get("receiverId"),next.get("workshopId"),"接收工序已确认电镀交接实收",op+":receive",nextId);
        jdbc.update("UPDATE badge_order_flow SET current_stage_id=?,version=version+2,updated_at=NOW() WHERE flow_id=? AND current_stage_id=?",nextId,flow.get("flowId"),current);
    }

    // Called under the workorder flow lock, both for normal receipts and two-party
    // corrections. Recompute from signed lines so retries and edits cannot double-count.
    private void syncColoringReceipts(long orderId) {
        List<Map<String,Object>> totals=jdbc.queryForList("SELECT t.stage_id AS stageId,SUM(hl.received_quantity) AS received,"
                +" MIN(hl.received_by) AS receiverId"
                +" FROM mes_plating_handoff_line hl JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id"
                +" JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.stage_attempt_no AND s.workorder_id=l.workorder_id"
                +" JOIN badge_order_flow f ON f.flow_id=s.flow_id"
                +" JOIN mes_plating_route_confirmation c ON c.stage_id=s.stage_id AND c.next_stage_id=h.next_stage_id"
                +" JOIN badge_order_stage t ON t.stage_id=h.next_stage_id AND t.flow_id=f.flow_id"
                +" JOIN badge_order_stage a ON a.flow_id=f.flow_id AND a.seq_no=t.seq_no+1 AND a.workshop_code_snapshot='FORGEFLOW-N013'"
                +" JOIN badge_order_stage b ON b.flow_id=f.flow_id AND b.seq_no=t.seq_no+2 AND b.workshop_code_snapshot='FORGEFLOW-N014'"
                +" WHERE l.workorder_id=? AND hl.received_at IS NOT NULL AND hl.received_by IS NOT NULL"
                +" AND s.stage_status='IN_PROGRESS' AND "+PLATING_STAGE_AVAILABLE
                +" AND t.workshop_code_snapshot='FORGEFLOW-N011' AND t.stage_status='BLOCKED'"
                +" AND NOT EXISTS(SELECT 1 FROM mes_coat_route cr WHERE cr.target_stage_id=t.stage_id)"
                +" GROUP BY t.stage_id HAVING SUM(hl.received_quantity)>0",orderId);
        for(Map<String,Object> row:totals)
            createPilotColoringJob(orderId,n(row.get("stageId")),n(row.get("received")),n(row.get("receiverId")));
    }

    private void createPilotColoringJob(long orderId,long stageId,long quantity,long receiverId) {
        if(mobileEnabled){
            List<Map<String,Object>> jobs=jdbc.queryForList("SELECT j.job_id AS jobId,j.status,j.received_qty AS received,"
                    +" j.source_type AS sourceType,j.source_record_id AS sourceId,CONCAT(s.stage_id,':',s.attempt_no) AS expectedId"
                    +" FROM mes_coloring_job j JOIN badge_order_stage s ON s.stage_id=j.stage_id"
                    +" WHERE j.workorder_id=? AND j.stage_id=? AND j.status<>'DONE' FOR UPDATE",orderId,stageId);
            if(!jobs.isEmpty()){
                Map<String,Object> job=jobs.get(0);
                if(jobs.size()!=1 || !"STAGE_HANDOFF".equals(job.get("sourceType")) || !Objects.equals(job.get("sourceId"),job.get("expectedId"))
                        || !"WAIT_ASSIGN".equals(job.get("status")))throw bad("上色工单已变更，请核对本轮分工和实收记录",409);
                if(n(job.get("received"))==quantity)return;
                long assigned=jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_coloring_assignment WHERE job_id=? AND voided=0",
                        Long.class,job.get("jobId"));
                if(quantity<assigned)throw bad("更正后实收少于上色已派工数量，请先调整上色分工",409);
                jdbc.update("UPDATE mes_coloring_job SET quantity=?,received_qty=? WHERE job_id=?",quantity,quantity,job.get("jobId"));
                return;
            }
        }
        if (jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_coat_route WHERE target_stage_id=?)",Boolean.class,stageId))
            throw bad("此订单须通过已配置的电镀上色放行流程",409);
        int inserted=jdbc.update("INSERT INTO mes_coloring_job(workorder_id,stage_id,order_no,design_no,style_name,model,"
            +"batch_no,source_type,source_record_id,quantity,received_qty,remark,status,created_by)"
            +" SELECT w.workorder_id,s.stage_id,w.workorder_code,w.design_no,w.workorder_name,w.product_spc,"
            +" COALESCE(NULLIF(TRIM(w.batch_code),''),CAST(w.serial_no AS CHAR),w.workorder_code),"
            +" 'STAGE_HANDOFF',CONCAT(s.stage_id,':',s.attempt_no),?,?,LEFT(w.remark,1000),'WAIT_ASSIGN',?"
            +" FROM pro_workorder w JOIN badge_order_stage s ON s.workorder_id=w.workorder_id"
            +" JOIN badge_order_stage p ON p.flow_id=s.flow_id AND p.seq_no=s.seq_no+1"
            +" JOIN badge_order_stage q ON q.flow_id=s.flow_id AND q.seq_no=p.seq_no+1"
            +" WHERE w.workorder_id=? AND s.stage_id=? AND s.stage_status='BLOCKED'"
            +" AND p.workshop_code_snapshot='FORGEFLOW-N013' AND p.stage_status='BLOCKED'"
            +" AND q.workshop_code_snapshot='FORGEFLOW-N014' AND q.stage_status='BLOCKED'",
            quantity,quantity,receiverId,orderId,stageId);
        if(inserted!=1)throw bad("缺少相邻的上色打样工序，无法创建上色作业",409);
    }

    private Map<String,Object> eligibleOrder(long id,String stageKey) {
        Map<String,Object> row=one("SELECT w.workorder_id AS workorderId,s.stage_id AS stageId,f.version AS stageVersion,s.attempt_no AS attemptNo,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.product_name AS productName,w.plating_requirements AS platingRequirements,(SELECT ns.workshop_name_snapshot FROM mes_plating_route_confirmation rc JOIN badge_order_stage ns ON ns.stage_id=rc.next_stage_id JOIN md_workshop nw ON nw.workshop_id=ns.workshop_id AND nw.enable_flag='Y' WHERE rc.stage_id=s.stage_id AND ns.flow_id=s.flow_id AND ns.stage_status='BLOCKED') AS nextStageName"+FROM_ORDER_STAGES
            +" WHERE w.workorder_id=? AND f.flow_status='ACTIVE' AND s.workshop_code_snapshot=?"
            +" AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND "+PLATING_STAGE_AVAILABLE
            +" AND (w.plating_requirements IS NOT NULL AND TRIM(w.plating_requirements)<>'') FOR UPDATE",
            id,"订单不在当前电镀工序",STAGE_CODES.get(stageKey));
        long stageId=n(row.get("stageId"));
        authorizeStage(id,stageId);
        long capacity=stageCapacity(id,stageId);
        List<Long> sent=jdbc.queryForList("SELECT l.sent_quantity FROM mes_plating_dispatch_line l"
            +" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
            +" JOIN badge_order_flow f ON f.workorder_id=l.workorder_id"
            +" WHERE l.workorder_id=? AND d.stage_key=? AND l.is_remake=0"
            +" AND (COALESCE(f.template_version,'')<>'multi-v1' OR (l.stage_id=? AND l.stage_attempt_no=?)) FOR UPDATE",
            Long.class,id,stageKey,stageId,row.get("attemptNo"));
        long sentQuantity=sent.stream().mapToLong(Long::longValue).sum();
        row.put("stageCapacityQuantity",capacity);
        row.put("sentQuantity",sentQuantity);
        row.put("remainingQuantity",Math.max(0,capacity-sentQuantity));
        row.put("quantity",Math.max(0,capacity-sentQuantity));
        return row;
    }
    private long stageCapacity(long orderId,long stageId){Map<String,Object> r=one("SELECT w.quantity AS orderQuantity,s.workshop_code_snapshot AS stageCode,s.seq_no AS seqNo,"
            +" CASE WHEN "+STAMPING_CONTROLS_CAPACITY+" THEN LEAST(w.quantity,GREATEST("+STAMPING_CAPACITY+","+EXCEPTION_CAPACITY+"))"
            +" WHEN f.template_version='multi-v1' AND s.workshop_code_snapshot='FORGEFLOW-N008' AND NOT "+HAS_EXCEPTION_RECEIPT
            +" THEN "+INDIRECT_CAPACITY+" END AS stampingQuantity,"
            +" CASE WHEN "+HAS_EXCEPTION_RECEIPT+" THEN LEAST(w.quantity,"+EXCEPTION_CAPACITY+") ELSE NULL END AS exceptionQuantity"
            +" FROM pro_workorder w JOIN badge_order_stage s ON s.workorder_id=w.workorder_id"
            +" JOIN badge_order_flow f ON f.flow_id=s.flow_id"
            +" WHERE s.stage_id=? AND w.workorder_id=?",stageId,"电镀阶段不存在",orderId);
        if(r.get("stampingQuantity")!=null)return whole(r.get("stampingQuantity"));
        if(r.get("exceptionQuantity")!=null)return whole(r.get("exceptionQuantity"));
        if ("FORGEFLOW-N009".equals(r.get("stageCode")) && Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_stamping_order WHERE workorder_id=?)",Boolean.class,orderId))) {
            long accepted=jdbc.queryForObject("SELECT COALESCE(SUM(hl.received_quantity),0)"
                +" FROM badge_order_stage p JOIN mes_plating_dispatch_line l ON l.stage_id=p.stage_id"
                +" AND l.stage_attempt_no=p.attempt_no"
                +" JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id"
                +" JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id"
                +" JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
                +" JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id AND h.status='CONFIRMED'"
                +" WHERE p.workorder_id=? AND p.seq_no=? AND p.workshop_code_snapshot='FORGEFLOW-N008'"
                +" AND h.next_stage_id=? AND hl.received_by IS NOT NULL AND hl.received_at IS NOT NULL",
                Long.class,orderId,((Number)r.get("seqNo")).intValue()-1,stageId);
            return Math.min(whole(r.get("orderQuantity")),accepted);
        }
        if(!"FORGEFLOW-N009".equals(r.get("stageCode")))return whole(r.get("orderQuantity"));int seq=((Number)r.get("seqNo")).intValue();Integer upstream=jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage p JOIN mes_plating_dispatch_line dl ON dl.stage_id=p.stage_id WHERE p.workorder_id=? AND p.seq_no=? AND p.workshop_code_snapshot='FORGEFLOW-N008'",Integer.class,orderId,seq-1);if(upstream==null||upstream==0)return whole(r.get("orderQuantity"));Long received=jdbc.queryForObject("SELECT COALESCE(SUM(hl.received_quantity),0) FROM badge_order_stage p JOIN mes_plating_dispatch_line dl ON dl.stage_id=p.stage_id JOIN mes_plating_dispatch d ON d.dispatch_id=dl.dispatch_id AND d.stage_key='BEFORE' JOIN mes_plating_return_line rl ON rl.dispatch_line_id=dl.dispatch_line_id JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id AND h.status='CONFIRMED' WHERE p.workorder_id=? AND p.seq_no=? AND p.workshop_code_snapshot='FORGEFLOW-N008'",Long.class,orderId,seq-1);return Math.min(whole(r.get("orderQuantity")),received==null?0:received);}
    private void authorizeStage(long orderId,long stageId) {
        if(has("mes:plating:manage"))return;
        if(!has("mes:plating:work"))throw bad("缺少电镀报工权限",403);
        int count=jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_stage s JOIN "+ACTIVE_MEMBERS+" u ON u.workshop_id=s.workshop_id"
                +" WHERE s.stage_id=? AND s.workorder_id=? AND u.user_id=?",Integer.class,stageId,orderId,SecurityUtils.getUserId());
        if(count==0)throw bad("账号未分配到对应电镀工序",403);
    }
    private boolean dispatchCanRead(long dispatchId) {
        if(has("mes:plating:manage")) return true;
        if(!has("mes:plating:work")) return false;
        return jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch d WHERE d.dispatch_id=? AND "
                +DISPATCH_DEPARTMENT_SCOPE,Integer.class,dispatchId,SecurityUtils.getUserId())>0;
    }
    void authorizeDispatch(long dispatchId) {
        if(!dispatchCanRead(dispatchId)) throw bad("账号未分配到整张外发单的电镀工序",403);
    }

    void authorizeDispatchInput(DispatchInput input) {
        for (DispatchLineInput line:input.lines) authorizeStage(line.workorderId,line.stageId);
    }

    void authorizeReturn(long returnId) {
        authorizeDispatch(n(one("SELECT dispatch_id AS dispatchId FROM mes_plating_return WHERE return_id=?",returnId,"回厂批次不存在").get("dispatchId")));
    }

    Map<String,Object> authorizeHandoffReceipt(long handoffId,boolean adminOverride) {
        Map<String,Object> handoff=one("SELECT h.created_by AS createdBy,h.dispatch_id AS dispatchId,h.next_stage_id AS nextStageId,"
                +" h.next_receiver_id AS nextReceiverId,"+receiptOverrideSql(SecurityUtils.getUserId())+" AS coloringOverride"
                +" FROM mes_plating_handoff h"
                +" WHERE h.handoff_id=? FOR UPDATE",handoffId,"交接单不存在");
        if(handoff.get("nextReceiverId")!=null && (adminOverride || n(handoff.get("nextReceiverId"))!=SecurityUtils.getUserId()))
            throw bad("此派单只能由指定人员本人签收",403);
        if(!adminOverride){
            if(isSet(handoff.get("coloringOverride")))
                throw bad("请在上色待接收中确认管理员代签收",403);
            authorizeReceiver(handoff);
        }
        else if(!isSet(handoff.get("coloringOverride")))
            throw bad("无权代签此交接单，请由指定接收方签收",403);
        return handoff;
    }

    void authorizeCorrectionReceipt(long correctionId) {
        Map<String,Object> row=one("SELECT c.created_by AS requestedBy,h.created_by AS createdBy,h.next_stage_id AS nextStageId,"
                +"h.next_receiver_id AS nextReceiverId FROM mes_plating_correction c JOIN mes_plating_handoff h ON h.handoff_id=c.handoff_id"
                +" WHERE c.correction_id=?",correctionId,"更正记录不存在");
        if(n(row.get("requestedBy"))==SecurityUtils.getUserId()) throw bad("更正提交人不能代替接收方确认",403);
        authorizeReceiver(row);
    }
    private List<Map<String,Object>> enrichDispatch(Map<String,Object> dispatch) {
        return enrichDispatch(dispatch,null,BusinessDateRange.UNFILTERED);
    }

    private List<Map<String,Object>> enrichDispatch(Map<String,Object> dispatch,String taskTerm,BusinessDateRange range) {
        long id=n(dispatch.get("dispatchId"));
        List<Map<String,Object>> lines=dispatchLines(id,taskTerm,range);
        List<Map<String,Object>> replates=replateDispatches(id,taskTerm,range);
        for(Map<String,Object> line:lines) PlatingReview.attach(jdbc,line,"pendingReturnQuantity","dispatchLineId");
        for(Map<String,Object> line:replates) PlatingReview.attach(jdbc,line,"pendingQuantity","replateDispatchId");
        Map<String,Object> totals=new LinkedHashMap<>();
        for(String name:Arrays.asList("sentQuantity","returnedQuantity","settledShortQuantity","pendingInspectionQuantity",
                "qualifiedQuantity","qualifiedUnhandedQuantity","handedOffQuantity","handoffReviewQuantity","pendingReplateQuantity")){
            long count=lines.stream().mapToLong(line->n(line.get(name))).sum();
            totals.put(name,count);
        }
        totals.put("firstPendingQuantity",lines.stream().mapToLong(line->n(line.get("pendingReturnQuantity"))).sum());
        totals.put("replatePendingQuantity",replates.stream().mapToLong(line->n(line.get("pendingQuantity"))).sum());
        dispatch.put("lines",lines);
        dispatch.put("totals",totals);
        dispatch.put("replateDispatches",replates);
        return replates;
    }

    private List<Map<String,Object>> supplierBalances(String where,List<Object> args,String term) {
        String firstFilter=where;
        String replateFilter=where;
        String workorderMatch=" AND (d.dispatch_no LIKE ? ESCAPE '!' OR %s LIKE ? ESCAPE '!'"
                +" OR l.source_batch LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!' OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!')";
        List<Object> values=new ArrayList<>(args);
        if(!term.isEmpty()){
            firstFilter+=String.format(workorderMatch,"d.supplier_name");
            replateFilter+=String.format(workorderMatch,"COALESCE(p.supplier_name,'厂内返镀')");
            String like="%"+escapeLike(term)+"%";
            for(int i=0;i<5;i++)values.add(like);
        }
        List<Map<String,Object>> first=jdbc.queryForList("SELECT d.supplier_name AS supplierName,SUM(GREATEST(0,"+FIRST_PENDING+")) AS pendingQuantity"
                +" FROM mes_plating_dispatch d JOIN mes_plating_dispatch_line l ON l.dispatch_id=d.dispatch_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"+firstFilter+" GROUP BY d.supplier_name",values.toArray());
        List<Map<String,Object>> replate=jdbc.queryForList("SELECT COALESCE(p.supplier_name,'厂内返镀') AS supplierName,"
                +" p.target_type='INTERNAL' AS internal,SUM(GREATEST(0,"+REPLATE_PENDING+")) AS pendingQuantity"
                +" FROM mes_plating_dispatch d JOIN mes_plating_dispatch_line l ON l.dispatch_id=d.dispatch_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" JOIN mes_plating_return_line source ON source.dispatch_line_id=l.dispatch_line_id"
                +" JOIN mes_plating_replate_dispatch p ON p.source_return_line_id=source.return_line_id"+replateFilter
                +" GROUP BY COALESCE(p.supplier_name,'厂内返镀'),p.target_type='INTERNAL'",values.toArray());
        Map<String,Map<String,Object>> balances=new LinkedHashMap<>();
        for(Map<String,Object> row:first)addSupplierBalance(balances,row,false);
        for(Map<String,Object> row:replate)addSupplierBalance(balances,row,true);
        return new ArrayList<>(balances.values());
    }

    private void addSupplierBalance(Map<String,Map<String,Object>> balances,Map<String,Object> row,boolean replate) {
        long quantity=n(row.get("pendingQuantity"));
        if(quantity<=0)return;
        String name=String.valueOf(row.get("supplierName"));
        boolean internal=isSet(row.get("internal"));
        String key=(internal?"INTERNAL:":"SUPPLIER:")+name.toLowerCase(Locale.ROOT);
        Map<String,Object> existing=balances.computeIfAbsent(key,ignored->map("supplierName",name,"internal",internal,
                "firstPendingQuantity",0L,"replatePendingQuantity",0L,"totalPendingQuantity",0L));
        String field=replate?"replatePendingQuantity":"firstPendingQuantity";
        existing.put(field,n(existing.get(field))+quantity);
        existing.put("totalPendingQuantity",n(existing.get("totalPendingQuantity"))+quantity);
    }

    private List<Map<String,Object>> dispatchLines(long id,String taskTerm,BusinessDateRange range) {
        List<Object> args = new ArrayList<>();
        args.add(id);
        String filter = taskTerm == null ? "" : firstReturnTaskLineFilter(taskTerm,args,range);
        return jdbc.queryForList("SELECT "+PlatingReview.SOURCE+" l.dispatch_line_id AS dispatchLineId,l.workorder_id AS workorderId,l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,"
                +" l.stage_version AS stageVersion,l.sent_quantity AS sentQuantity,l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"+COLOR_SQL+" AS platingColor,"
                +" l.is_remake AS isRemake,l.remake_parent_line_id AS remakeParentLineId,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,"
                +" CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.product_name AS productName,"
                +" l.outbound_seq AS outboundSeq,"+OUTBOUND_BATCH_NO_SQL+" AS outboundBatchNo,"
                +" COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=0),0) AS returnedQuantity,"
                +" COALESCE((SELECT SUM(s.settled_quantity) FROM mes_plating_shortage_resolution s WHERE s.dispatch_line_id=l.dispatch_line_id AND s.resolution_type='CLOSE_SHORT'),0) AS settledShortQuantity,"
                +" COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line c ON c.dispatch_line_id=r.dispatch_line_id WHERE c.remake_parent_line_id=l.dispatch_line_id AND r.is_replate=0),0) AS remakeReturnedQuantity,"
                +" "+FIRST_PENDING+" AS pendingReturnQuantity,"
                +" COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id),0)"
                +"-COALESCE((SELECT SUM(i.quantity) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id),0)-COALESCE((SELECT SUM(x.quantity) FROM mes_plating_handoff_line x JOIN mes_plating_return_line y ON y.return_line_id=x.coat_return_line_id WHERE x.inspection_id IS NULL AND "+CoatingService.SHIPMENT_REPLACES_CHECK+" AND y.dispatch_line_id=l.dispatch_line_id),0) AS pendingInspectionQuantity,"
                +" COALESCE((SELECT SUM(i.qualified_quantity) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id),0) AS qualifiedQuantity,"
                +" COALESCE((SELECT SUM(i.qualified_quantity) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id),0)"
                +"-COALESCE((SELECT SUM(hl.quantity) FROM mes_plating_handoff_line hl JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id),0) AS qualifiedUnhandedQuantity,"
                +" COALESCE((SELECT SUM(hl.received_quantity) FROM mes_plating_handoff_line hl LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id) WHERE r.dispatch_line_id=l.dispatch_line_id),0) AS handedOffQuantity,"
                +" COALESCE((SELECT SUM(hl.quantity-hl.received_quantity) FROM mes_plating_handoff_line hl JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id AND hl.received_at IS NOT NULL),0) AS handoffReviewQuantity,"
                +" COALESCE((SELECT SUM(i.replate_quantity) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id WHERE r.dispatch_line_id=l.dispatch_line_id),0)"
                +"-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=1),0) AS pendingReplateQuantity"
                +" FROM mes_plating_dispatch_line l JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"+PlatingReview.FLOW
                +" WHERE l.dispatch_id=?"+filter+" ORDER BY l.dispatch_line_id",args.toArray());
    }

    private List<Map<String,Object>> replateDispatches(long dispatchId,String taskTerm,BusinessDateRange range) {
        List<Object> args = new ArrayList<>();
        args.add(dispatchId);
        String filter = taskTerm == null ? "" : replateTaskLineFilter(taskTerm,args,range);
        return jdbc.queryForList("SELECT "+PlatingReview.SOURCE+" l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,d.dispatch_no AS dispatchNo,p.replate_dispatch_id AS replateDispatchId,l.dispatch_id AS dispatchId,l.dispatch_line_id AS dispatchLineId,"
                +" p.source_return_line_id AS sourceReturnLineId,p.quantity,"+REPLATE_PENDING+" AS pendingQuantity,p.target_type AS targetType,"
                +" COALESCE(p.supplier_name,'厂内返镀') AS supplierName,p.sent_at AS sentAt,p.expected_return_at AS expectedReturnAt,"
                +" p.actor_id AS actorId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actorName,l.source_batch AS sourceBatch,"
                +" "+COLOR_SQL+" AS platingColor,l.batch_kind AS batchKind,w.workorder_id AS workorderId,CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,"
                +" l.outbound_seq AS outboundSeq,l.is_remake AS isRemake,"
                +" "+OUTBOUND_BATCH_NO_SQL+" AS outboundBatchNo"
                +" FROM mes_plating_replate_dispatch p JOIN mes_plating_return_line source ON source.return_line_id=p.source_return_line_id"
                +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=source.dispatch_line_id JOIN pro_workorder w ON w.workorder_id=l.workorder_id"
                +" LEFT JOIN sys_user u ON u.user_id=p.actor_id"
                +" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"+PlatingReview.FLOW
                +" WHERE l.dispatch_id=?"+filter+" ORDER BY p.replate_dispatch_id",args.toArray());
    }

    private List<Map<String,Object>> returnLines(long id,String taskTerm,String pending) {
        List<Object> args = new ArrayList<>();
        args.add(id);
        String filter = taskTerm == null ? "" : " AND "+pending+">0"+returnTaskLineMatch(taskTerm,args);
        List<Map<String,Object>> lines=jdbc.queryForList("SELECT "+PlatingReview.SOURCE+" l.workorder_id AS workorderId,l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,rl.return_line_id AS returnLineId,rl.dispatch_line_id AS dispatchLineId,rl.source_return_line_id AS sourceReturnLineId,"
                +" rl.replate_dispatch_id AS replateDispatchId,rl.is_replate AS isReplate,rl.quantity,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,"
                +" CAST(w.serial_no AS CHAR) AS serialNo,w.design_no AS designNo,w.product_name AS productName,l.source_batch AS sourceBatch,"
                +" l.batch_kind AS batchKind,"+COLOR_SQL+" AS platingColor,"+REPLATE_TO_DISPATCH+" AS replateToDispatchQuantity,"
                +" l.outbound_seq AS outboundSeq,l.is_remake AS isRemake,"
                +" "+OUTBOUND_BATCH_NO_SQL+" AS outboundBatchNo,"
                +" CASE WHEN p.target_type='INTERNAL' THEN '厂内返镀' ELSE COALESCE(p.supplier_name,d.supplier_name) END AS supplierName,p.target_type AS targetType"
                +" FROM mes_plating_return_line rl JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
                +" LEFT JOIN mes_plating_replate_dispatch p ON p.replate_dispatch_id=rl.replate_dispatch_id"
                +PlatingReview.FLOW+" WHERE rl.return_id=?"+filter+" ORDER BY rl.return_line_id",args.toArray());
        for(Map<String,Object> row:lines){
            long line=n(row.get("returnLineId"));
            List<Map<String,Object>> inspections=inspections(line);
            row.put("inspections",inspections);
            row.put("pendingInspectionQuantity",n(row.get("quantity"))-coating.uninspectedShipment(line)-inspections.stream().mapToLong(i->n(i.get("quantity"))).sum());
            PlatingReview.attach(jdbc,row,"pendingInspectionQuantity","returnLineId");
            row.put("qualifiedUnhandedQuantity",inspections.stream().mapToLong(i->n(i.get("qualifiedUnhandedQuantity"))).sum());
            row.put("pendingReplateQuantity",jdbc.queryForObject("SELECT COALESCE(SUM(replate_quantity),0)-COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.source_return_line_id=? AND r.is_replate=1),0) FROM mes_plating_inspection WHERE return_line_id=?",Long.class,line,line));
            row.put("replateToDispatchQuantity",n(row.get("replateToDispatchQuantity")));
        }
        return lines;
    }

    private long replateToDispatch(long returnLineId) {
        return jdbc.queryForObject("SELECT "+REPLATE_TO_DISPATCH
                +" FROM (SELECT ? AS return_line_id) rl",Long.class,returnLineId);
    }

    private List<Map<String,Object>> inspections(long id) {
        return jdbc.queryForList("SELECT i.inspection_id AS inspectionId,i.quantity,i.qualified_quantity AS qualifiedQuantity,"
                +" i.qualified_quantity-COALESCE((SELECT SUM(h.quantity) FROM mes_plating_handoff_line h WHERE h.inspection_id=i.inspection_id),0) AS qualifiedUnhandedQuantity,"
                +" i.replate_quantity AS replateQuantity,i.defect_quantity AS defectQuantity,i.remark,i.inspected_at AS inspectedAt,i.created_by AS createdBy,"
                +" COALESCE(NULLIF(u.nick_name,''),u.user_name) AS actorName FROM mes_plating_inspection i LEFT JOIN sys_user u ON u.user_id=i.created_by"
                +" WHERE i.return_line_id=? ORDER BY i.inspection_id",id);
    }

    private List<Map<String,Object>> handoffLines(long id) {
        return handoffLines(id,null);
    }

    private List<Map<String,Object>> handoffLines(long id,String taskTerm) {
        List<Object> args = new ArrayList<>();
        args.add(id);
        String filter = taskTerm == null ? "" : waitingHandoffTaskLineFilter(taskTerm,args);
        return jdbc.queryForList("SELECT hl.handoff_line_id AS handoffLineId,hl.inspection_id AS inspectionId,COALESCE(hl.coat_return_line_id,i.return_line_id) AS returnLineId,"
                +" hl.quantity,CASE WHEN hl.received_at IS NOT NULL THEN hl.received_quantity END AS receivedQuantity,hl.receiver_remark AS remark,hl.received_by AS receivedBy,"
                +" hl.received_at AS receivedAt,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS receiverName,"
                +" CASE WHEN hl.received_at IS NOT NULL THEN hl.quantity-hl.received_quantity ELSE 0 END AS handoffReviewQuantity,"
                +" w.design_no AS designNo,CAST(w.serial_no AS CHAR) AS serialNo,COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo,"
                +" l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"+COLOR_SQL+" AS platingColor,"
                +" l.outbound_seq AS outboundSeq,l.is_remake AS isRemake,"
                +" "+OUTBOUND_BATCH_NO_SQL+" AS outboundBatchNo,"
                +" CASE WHEN p.target_type='INTERNAL' THEN '厂内返镀' ELSE COALESCE(p.supplier_name,d.supplier_name) END AS supplierName"
                +" FROM mes_plating_handoff_line hl LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                +" JOIN mes_plating_return_line rl ON rl.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id) JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
                +" JOIN pro_workorder w ON w.workorder_id=l.workorder_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
                +" LEFT JOIN mes_plating_replate_dispatch p ON p.replate_dispatch_id=rl.replate_dispatch_id"
                +" LEFT JOIN sys_user u ON u.user_id=hl.received_by"
                +(taskTerm == null || taskTerm.isEmpty() ? "" : " JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id")
                +" WHERE hl.handoff_id=?"+filter+" ORDER BY hl.handoff_line_id",args.toArray());
    }

    private void attachReturnLines(Map<String,Object> header) {
        attachReturnLines(header,null,null);
    }

    private void attachReturnLines(Map<String,Object> header,String taskTerm,String pending) {
        long id=n(header.get("returnId"));
        List<Map<String,Object>> lines=returnLines(id,taskTerm,pending);
        header.put("lines",lines);
        header.put("photos",photos(id));
        if(!lines.isEmpty())header.put("supplierName",lines.get(0).get("supplierName"));
    }

    private Map<String,Object> returnDetail(long id){Map<String,Object> r=one("SELECT return_id AS returnId,dispatch_id AS dispatchId,received_at AS receivedAt,created_by AS createdBy,created_at AS createdAt FROM mes_plating_return WHERE return_id=?",id,"回厂单不存在");attachReturnLines(r);return r;}
    private Map<String,Object> handoffDetail(long id){Map<String,Object> h=one("SELECT h.handoff_id AS handoffId,h.dispatch_id AS dispatchId,h.return_id AS returnId,h.handoff_at AS handoffAt,h.next_stage_id AS nextStageId,h.next_stage_name AS nextStageName,h.next_receiver_id AS nextReceiverId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS nextReceiverName,h.status,h.confirmed_at AS confirmedAt FROM mes_plating_handoff h LEFT JOIN sys_user u ON u.user_id=h.next_receiver_id WHERE h.handoff_id=?",id,"交接单不存在");h.put("lines",handoffLines(id));return h;}

    private boolean receiverCanRead(Map<String,Object> handoff){
        if(!has("badge:flow:receive")||n(handoff.get("createdBy"))==SecurityUtils.getUserId())return false;
        if(handoff.get("nextReceiverId")!=null&&n(handoff.get("nextReceiverId"))!=SecurityUtils.getUserId())return false;
        boolean unassignedAdmin=handoff.get("nextReceiverId")==null && SecurityUtils.isAdmin(SecurityUtils.getUserId());
        return jdbc.queryForObject("SELECT COUNT(*)"+ACTIVE_TARGET+" WHERE dest.stage_id=? AND (? OR EXISTS"
                +"(SELECT 1 FROM badge_user_department u WHERE u.workshop_id=dest.workshop_id AND u.user_id=?))",
                Integer.class,handoff.get("nextStageId"),unassignedAdmin,SecurityUtils.getUserId())>0;
    }

    private void authorizeReceiver(Map<String,Object> handoff){
        if(n(handoff.get("createdBy"))==SecurityUtils.getUserId())throw bad("交出人员不能代替接收方签收",403);
        if(!has("badge:flow:receive"))throw bad("需要接收工序的报工权限",403);
        if(!receiverCanRead(handoff))throw bad("只能由已分配到下一工序的接收人员或指定印刷人员签收",403);
    }

    private void checkMatch(String supplied,Object expected,String label){
        if(supplied!=null&&!supplied.trim().equalsIgnoreCase(expected==null?"":String.valueOf(expected).trim()))throw bad(label+"与原批次不符，请核对",409);
    }

    private List<Map<String,Object>> photos(long id){List<Map<String,Object>> result=jdbc.queryForList("SELECT photo_id AS photoId,original_name AS originalName,mime_type AS mime,size_bytes AS size FROM mes_plating_return_photo WHERE return_id=? ORDER BY photo_id",id);for(Map<String,Object> p:result)p.put("contentUrl","/mes/plating/returns/"+id+"/photos/"+p.get("photoId")+"/content");return result;}
    private Map<String,Object> photo(long id,long ret){for(Map<String,Object> p:photos(ret))if(n(p.get("photoId"))==id)return p;throw bad("照片不存在",404);}
    private Map<String,Object> lockReturn(long id){
        if(stageExceptions!=null || mobileEnabled) {
            Map<String,Object> header=one("SELECT dispatch_id AS dispatchId FROM mes_plating_return WHERE return_id=?",id,"回厂批次不存在");
            lockSpecializedDispatchFlows(n(header.get("dispatchId")));
        }
        Map<String,Object> r=one("SELECT return_id AS returnId,dispatch_id AS dispatchId FROM mes_plating_return WHERE return_id=? FOR UPDATE",id,"回厂批次不存在");lockDispatch(n(r.get("dispatchId")));return r;
    }
    private void lockDispatch(long id){lockSpecializedDispatchFlows(id);if(jdbc.queryForList("SELECT dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE",Long.class,id).isEmpty())throw bad("外发单不存在",404);authorizeDispatch(id);}
    private Map<String,Object> dispatchLine(long line,long dispatch){return one("SELECT l.dispatch_line_id AS dispatchLineId,l.sent_quantity AS sentQuantity,l.workorder_id AS workorderId,l.stage_id AS stageId,l.stage_attempt_no AS attemptNo,l.is_remake AS isRemake,l.remake_parent_line_id AS remakeParentLineId,l.source_batch AS sourceBatch,l.batch_kind AS batchKind,"+COLOR_SQL+" AS platingColor,d.stage_key AS stageKey,d.supplier_name AS supplierName,d.expected_return_at AS expectedReturnAt,COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=0),0) AS returnedQuantity,COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line c ON c.dispatch_line_id=r.dispatch_line_id WHERE c.remake_parent_line_id=l.dispatch_line_id AND r.is_replate=0),0) AS remadeReturnedQuantity,COALESCE((SELECT SUM(s.settled_quantity) FROM mes_plating_shortage_resolution s WHERE s.dispatch_line_id=l.dispatch_line_id AND s.resolution_type='CLOSE_SHORT'),0) AS settledQuantity FROM mes_plating_dispatch_line l JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id JOIN pro_workorder w ON w.workorder_id=l.workorder_id WHERE l.dispatch_line_id=? AND l.dispatch_id=? FOR UPDATE",line,"外发明细不存在",dispatch);}
    private static void updateDispatchStatus(JdbcTemplate jdbc,long id) {
        String lineScope="(l.dispatch_id=? OR l.remake_parent_line_id IN (SELECT parent.dispatch_line_id FROM mes_plating_dispatch_line parent WHERE parent.dispatch_id=?))";
        String returned=" FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE "+lineScope;
        long pending=jdbc.queryForObject("SELECT COALESCE(SUM(GREATEST(0,"+FIRST_PENDING+")),0) FROM mes_plating_dispatch_line l WHERE l.dispatch_id=?",Long.class,id);
        long inspections=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND r.quantity>COALESCE((SELECT SUM(i.quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id),0)+COALESCE((SELECT SUM(x.quantity) FROM mes_plating_handoff_line x WHERE x.coat_return_line_id=r.return_line_id AND x.inspection_id IS NULL AND "+CoatingService.SHIPMENT_REPLACES_CHECK+"),0)",Long.class,id,id);
        long available=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND EXISTS(SELECT 1 FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id"
                +" AND i.qualified_quantity>COALESCE((SELECT SUM(hl.quantity) FROM mes_plating_handoff_line hl WHERE hl.inspection_id=i.inspection_id),0))",Long.class,id,id);
        long reviews=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND EXISTS(SELECT 1 FROM mes_plating_inspection i JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
                +" WHERE i.return_line_id=r.return_line_id AND hl.received_at IS NOT NULL AND hl.quantity>hl.received_quantity)",Long.class,id,id);
        long waiting=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND EXISTS(SELECT 1 FROM mes_plating_inspection i JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
                +" WHERE i.return_line_id=r.return_line_id AND hl.received_at IS NULL)",Long.class,id,id);
        long replate=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND COALESCE((SELECT SUM(i.replate_quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id),0)"
                +">COALESCE((SELECT SUM(child.quantity) FROM mes_plating_return_line child WHERE child.source_return_line_id=r.return_line_id AND child.is_replate=1),0)",Long.class,id,id);
        waiting+=jdbc.queryForObject("SELECT COUNT(*)"+returned+" AND EXISTS(SELECT 1 FROM mes_plating_handoff_line x WHERE x.coat_return_line_id=r.return_line_id AND x.inspection_id IS NULL AND x.received_at IS NULL)",Long.class,id,id);
        String state=inspections>0?"WAIT_INSPECTION":available>0?"WAIT_HANDOFF":reviews>0?"HANDOFF_REVIEW":
                waiting>0?"WAIT_CONFIRM":replate>0?"WAIT_REPLATE":pending>0?"PARTIAL_RETURN":"RETURNED";
        jdbc.update("UPDATE mes_plating_dispatch SET status=? WHERE dispatch_id=?",state,id);
    }
    private void updateDispatchAndParentStatus(long id){ refreshDispatchStatus(jdbc,id); }
    static void refreshDispatchStatus(JdbcTemplate jdbc,long id){updateDispatchStatus(jdbc,id);List<Long> parents=jdbc.queryForList("SELECT parent_dispatch_id FROM mes_plating_dispatch WHERE dispatch_id=? AND parent_dispatch_id IS NOT NULL",Long.class,id);if(!parents.isEmpty())updateDispatchStatus(jdbc,parents.get(0));}
    private void event(long dispatch,String entity,Object entityId,String type,String details){jdbc.update("INSERT INTO mes_plating_event(dispatch_id,entity_type,entity_id,event_type,details_json,actor_id,actor_name,created_at) VALUES (?,?,?,?,?,?,?,NOW())",dispatch,entity,String.valueOf(entityId),type,details,SecurityUtils.getUserId(),SecurityUtils.getUsername());}
    private Map<String,Object> replay(String op,Object input){List<Map<String,Object>> rows=jdbc.queryForList("SELECT payload_hash AS payloadHash,result_json AS resultJson,actor_id AS actorId FROM mes_plating_operation WHERE operation_id=?",op);if(rows.isEmpty())return null;Map<String,Object> r=rows.get(0);if(n(r.get("actorId"))!=SecurityUtils.getUserId())throw bad("该操作编号属于其他账号",403);if(!sha(json(input).getBytes(StandardCharsets.UTF_8)).equals(r.get("payloadHash")))throw bad("操作编号已绑定其他内容",409);try{return mapper.readValue(String.valueOf(r.get("resultJson")),new TypeReference<LinkedHashMap<String,Object>>(){});}catch(Exception e){throw bad("操作回执暂不可读，请使用原操作编号重试",503);}}
    private void saveOperation(String op,Object input,Map<String,Object> result){jdbc.update("INSERT INTO mes_plating_operation(operation_id,actor_id,payload_hash,result_json,created_at) VALUES (?,?,?,?,NOW())",op,SecurityUtils.getUserId(),sha(json(input).getBytes(StandardCharsets.UTF_8)),json(result));}
    private void validateOperation(String op){try{UUID.fromString(op);}catch(Exception e){throw bad("操作编号必须是 UUID",400);}}
    private Map<String,Object> one(String sql,Object value,String message,Object... args){List<Map<String,Object>> rows=jdbc.queryForList(sql,prepend(value,args));if(rows.isEmpty())throw bad(message,404);return rows.get(0);}
    private Object[] prepend(Object first,Object[] rest){Object[] all=new Object[rest.length+1];all[0]=first;System.arraycopy(rest,0,all,1,rest.length);return all;}
    private String stage(String value){String s=value==null?"":value.toUpperCase(Locale.ROOT);if(!STAGE_CODES.containsKey(s))throw bad("请选择电镀前或电镀后",400);return s;}
    private static String required(String v,String label,int max){String s=v==null?"":v.trim();if(s.isEmpty()||s.length()>max)throw bad(label+"不能为空且不能超过"+max+"字",400);return s;}
    private static String optional(String v,int max){String s=v==null?"":v.trim();if(s.length()>max)throw bad("文本过长",400);return s;}
    private static LocalDateTime dateTime(String v,String label){try{return LocalDateTime.parse(required(v,label,32));}catch(Exception e){throw bad(label+"格式须为 YYYY-MM-DDTHH:mm",400);}}
    private static LocalDateTime optionalDateTime(String v,String label){if(v==null||v.trim().isEmpty())return null;try{return LocalDateTime.parse(v.trim());}catch(Exception ignored){try{return java.time.LocalDate.parse(v.trim()).atStartOfDay();}catch(Exception e){throw bad(label+"日期格式无效",400);}}}
    private static java.sql.Timestamp ts(LocalDateTime v){return java.sql.Timestamp.valueOf(v);}
    private static String escapeLike(String s){return s.replace("!","!!").replace("%","!%").replace("_","!_");}
    static boolean isSet(Object value) {
        return Boolean.TRUE.equals(value) || value instanceof Number && ((Number) value).intValue() != 0;
    }
    private static long n(Object v){return v instanceof Number?((Number)v).longValue():Long.parseLong(String.valueOf(v));}
    private static long whole(Object v){try{java.math.BigDecimal x=new java.math.BigDecimal(String.valueOf(v));return x.longValueExact();}catch(Exception e){throw bad("电镀外发数量必须为整数件",409);}}
    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("Unable to serialize the plating operation", e);
        }
    }
    private static String sha(byte[] value){try{byte[] b=MessageDigest.getInstance("SHA-256").digest(value);StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format("%02x",x&255));return s.toString();}catch(Exception e){throw new IllegalStateException(e);}}
    private static boolean has(String p){LoginUser u=SecurityUtils.getLoginUser();return u!=null&&u.getUser()!=null&&(u.getUser().isAdmin()||u.getPermissions()!=null&&(u.getPermissions().contains("*:*:*")||u.getPermissions().contains(p)));}
    private static ServiceException bad(String text,int code){return new ServiceException(text,code);}
    private static Map<String,Object> map(Object... pairs){Map<String,Object> result=new LinkedHashMap<>();for(int i=0;i+1<pairs.length;i+=2)result.put(String.valueOf(pairs[i]),pairs[i+1]);return result;}
    private RecordValue recordValue(String type,Long id,String field){if(id==null||id<1)throw bad("记录编号无效",400);RecordValue r=new RecordValue();String sql,linkSql;Object linkId=id;
        if("DISPATCH".equals(type)){if("supplierName".equals(field)){sql="SELECT supplier_name AS value,dispatch_id AS dispatchId FROM mes_plating_dispatch WHERE dispatch_id=? FOR UPDATE";linkSql="SELECT DISTINCT h.handoff_id FROM mes_plating_handoff h JOIN mes_plating_dispatch_line l ON l.dispatch_id=h.dispatch_id WHERE l.dispatch_id=?";}else if("sentQuantity".equals(field)){sql="SELECT sent_quantity AS value,dispatch_id AS dispatchId FROM mes_plating_dispatch_line WHERE dispatch_line_id=? FOR UPDATE";linkSql="SELECT DISTINCT h.handoff_id FROM mes_plating_handoff h JOIN mes_plating_dispatch_line l ON l.dispatch_id=h.dispatch_id JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line rl ON rl.return_line_id=i.return_line_id AND rl.dispatch_line_id=l.dispatch_line_id WHERE l.dispatch_line_id=?";}else throw bad("外发单仅允许更正供应商或外发数量",400);}
        else if("RETURN".equals(type)){if("receivedAt".equals(field)){sql="SELECT received_at AS value,dispatch_id AS dispatchId FROM mes_plating_return WHERE return_id=? FOR UPDATE";linkSql="SELECT DISTINCT h.handoff_id FROM mes_plating_handoff h JOIN mes_plating_return_line rl ON rl.return_id=h.return_id WHERE rl.return_id=?";}else if("quantity".equals(field)){sql="SELECT l.quantity AS value,r.dispatch_id AS dispatchId FROM mes_plating_return_line l JOIN mes_plating_return r ON r.return_id=l.return_id WHERE l.return_line_id=? FOR UPDATE";linkSql="SELECT DISTINCT h.handoff_id FROM mes_plating_handoff h JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id JOIN mes_plating_return_line rl ON rl.return_line_id=i.return_line_id WHERE rl.return_line_id=?";}else throw bad("回厂单仅允许更正时间或数量",400);}
        else if("INSPECTION".equals(type)){if(!Arrays.asList("quantity","qualifiedQuantity","replateQuantity","defectQuantity").contains(field))throw bad("检验记录仅允许更正数量分类",400);String col="quantity".equals(field)?"quantity":"qualifiedQuantity".equals(field)?"qualified_quantity":"replateQuantity".equals(field)?"replate_quantity":"defect_quantity";sql="SELECT i."+col+" AS value,d.dispatch_id AS dispatchId FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id WHERE i.inspection_id=? FOR UPDATE";linkSql="SELECT DISTINCT h.handoff_id FROM mes_plating_handoff h JOIN mes_plating_handoff_line hl ON hl.handoff_id=h.handoff_id WHERE hl.inspection_id=?";}
        else if("HANDOFF".equals(type)){if(!Arrays.asList("quantity","receivedQuantity").contains(field))throw bad("交接记录仅允许更正交接或实收数量",400);sql="SELECT "+("quantity".equals(field)?"l.quantity":"l.received_quantity")+" AS value,d.dispatch_id AS dispatchId,h.handoff_id AS handoffId FROM mes_plating_handoff_line l JOIN mes_plating_handoff h ON h.handoff_id=l.handoff_id JOIN mes_plating_dispatch d ON d.dispatch_id=h.dispatch_id WHERE l.handoff_line_id=? FOR UPDATE";linkSql=null;}
        else throw bad("更正记录类型无效",400);
        Map<String,Object> v=one(sql,id,"更正目标记录不存在");r.value=String.valueOf(v.get("value"));r.dispatchId=n(v.get("dispatchId"));if(v.get("handoffId")!=null)r.handoffId=n(v.get("handoffId"));if(linkSql!=null){List<Map<String,Object>> linked=jdbc.queryForList("SELECT h.handoff_id AS handoffId,h.next_stage_id AS nextStageId,next_receiver_id AS nextReceiverId FROM mes_plating_handoff h WHERE h.handoff_id IN ("+linkSql+") ORDER BY h.handoff_id",linkId);Set<Long> nextStages=new HashSet<>();for(Map<String,Object> item:linked)if(item.get("nextStageId")!=null)nextStages.add(n(item.get("nextStageId")));if(nextStages.size()>1)throw bad("该记录关联不同接收工序，暂不能合并更正；请先拆分并逐工序核对",409);if(!linked.isEmpty())r.handoffId=n(linked.get(0).get("handoffId"));}return r;}
    private void applyCorrection(String type,Long id,String field,String value){String sql;Object parsed=value;try{if("DISPATCH".equals(type)&&"supplierName".equals(field))sql="UPDATE mes_plating_dispatch SET supplier_name=? WHERE dispatch_id=?";else if("DISPATCH".equals(type)&&"sentQuantity".equals(field)){parsed=Long.parseLong(value);sql="UPDATE mes_plating_dispatch_line SET sent_quantity=? WHERE dispatch_line_id=?";}else if("RETURN".equals(type)&&"receivedAt".equals(field)){parsed=ts(LocalDateTime.parse(value));sql="UPDATE mes_plating_return SET received_at=? WHERE return_id=?";}else if("RETURN".equals(type)&&"quantity".equals(field)){parsed=Long.parseLong(value);sql="UPDATE mes_plating_return_line SET quantity=? WHERE return_line_id=?";}else if("INSPECTION".equals(type)){parsed=Long.parseLong(value);String col="quantity".equals(field)?"quantity":"qualifiedQuantity".equals(field)?"qualified_quantity":"replateQuantity".equals(field)?"replate_quantity":"defect_quantity";sql="UPDATE mes_plating_inspection SET "+col+"=? WHERE inspection_id=?";}else if("HANDOFF".equals(type)){
            parsed=Long.parseLong(value);
            if("quantity".equals(field)){
                sql="UPDATE mes_plating_handoff_line SET quantity=? WHERE handoff_line_id=? AND received_at IS NULL";
            }else{
                sql="UPDATE mes_plating_handoff_line hl JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                        +" JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                        +" JOIN badge_order_flow f ON f.workorder_id=l.workorder_id SET hl.received_quantity=?"
                        +" WHERE hl.handoff_line_id=? AND hl.received_at IS NOT NULL AND f.current_stage_id=l.stage_id";
            }
            if(jdbc.update(sql,parsed,id)!=1)throw bad("签收过的交出数量保留原值；实收数量只可在关联工序移交前更正",409);
            return;
        }else throw bad("记录类型与字段不匹配",400);}catch(NumberFormatException ex){throw bad("数量更正必须为非负整数",400);}catch(java.time.format.DateTimeParseException ex){throw bad("时间更正格式无效",400);}jdbc.update(sql,parsed,id);}
    private void validateCorrectionInvariants(long dispatchId){
        coating.validateCorrection(dispatchId);
        List<Map<String,Object>> scopedOrders=jdbc.queryForList("SELECT DISTINCT workorder_id AS workorderId,stage_id AS stageId FROM mes_plating_dispatch_line WHERE dispatch_id=?",dispatchId);for(Map<String,Object> scoped:scopedOrders){long workorderId=n(scoped.get("workorderId")),stageId=n(scoped.get("stageId"));long sent=jdbc.queryForObject("SELECT COALESCE(SUM(sent_quantity),0) FROM mes_plating_dispatch_line WHERE workorder_id=? AND stage_id=? AND is_remake=0",Long.class,workorderId,stageId);if(sent>stageCapacity(workorderId,stageId))throw bad("更正后累计外发超过本工序可加工数量",409);}
        int invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_dispatch_line l WHERE l.dispatch_id=? AND (l.sent_quantity<0 OR l.sent_quantity<COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r WHERE r.dispatch_line_id=l.dispatch_line_id AND r.is_replate=0),0)+COALESCE((SELECT SUM(r.quantity) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line c ON c.dispatch_line_id=r.dispatch_line_id WHERE c.remake_parent_line_id=l.dispatch_line_id AND r.is_replate=0),0)+COALESCE((SELECT SUM(s.settled_quantity) FROM mes_plating_shortage_resolution s WHERE s.dispatch_line_id=l.dispatch_line_id AND s.resolution_type='CLOSE_SHORT'),0))",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后累计回厂/补做/短数结案超过外发数",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.dispatch_id=? AND (r.quantity<0 OR r.quantity<COALESCE((SELECT SUM(i.quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id),0))",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后检验数超过该批实回数量",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_inspection i JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.dispatch_id=? AND (i.quantity<0 OR i.qualified_quantity<0 OR i.replate_quantity<0 OR i.defect_quantity<0 OR i.quantity<>i.qualified_quantity+i.replate_quantity+i.defect_quantity OR i.qualified_quantity<COALESCE((SELECT SUM(h.quantity) FROM mes_plating_handoff_line h WHERE h.inspection_id=i.inspection_id),0))",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后检验分类不平衡或合格数低于已交接数",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_handoff_line h JOIN mes_plating_handoff x ON x.handoff_id=h.handoff_id JOIN mes_plating_inspection i ON i.inspection_id=h.inspection_id JOIN mes_plating_return_line r ON r.return_line_id=i.return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.dispatch_id=? AND (h.quantity<0 OR h.received_quantity<0 OR h.received_quantity>h.quantity OR h.quantity>i.qualified_quantity)",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后交接数量与质检合格数量/实收数量不符",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT r.source_return_line_id FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id WHERE l.dispatch_id=? AND r.is_replate=1 GROUP BY r.source_return_line_id HAVING SUM(r.quantity)>COALESCE((SELECT SUM(i.replate_quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.source_return_line_id),0)) x",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后返镀回厂数量超过原批待返镀数量",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_return_line r JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" WHERE l.dispatch_id=? AND COALESCE((SELECT SUM(p.quantity) FROM mes_plating_replate_dispatch p WHERE p.source_return_line_id=r.return_line_id),0)"
                +"+COALESCE((SELECT SUM(ch.quantity) FROM mes_plating_return_line ch WHERE ch.source_return_line_id=r.return_line_id AND ch.is_replate=1 AND ch.replate_dispatch_id IS NULL),0)"
                +">COALESCE((SELECT SUM(i.replate_quantity) FROM mes_plating_inspection i WHERE i.return_line_id=r.return_line_id),0)",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后待返镀数量低于已送返镀数量",409);
        invalid=jdbc.queryForObject("SELECT COUNT(*) FROM mes_plating_replate_dispatch p"
                +" JOIN mes_plating_return_line r ON r.return_line_id=p.source_return_line_id JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                +" WHERE l.dispatch_id=? AND "+REPLATE_PENDING+"<0",Integer.class,dispatchId);
        if(invalid>0)throw bad("更正后返镀实收超过已送数量",409);
    }
    public static class DispatchInput {public String operationId,stageKey,supplierName,sentAt,expectedReturnAt;public List<DispatchLineInput> lines;}
    public static class DispatchLineInput {public Long workorderId,stageId,stageVersion,quantity;public Integer attemptNo;public String sourceBatch,platingColor,batchKind;}
    public static class ReturnInput {public String operationId,receivedAt;public List<ReturnLineInput> lines;}
    public static class ReturnLineInput {public Long dispatchLineId,quantity,sourceReturnLineId,replateDispatchId;public String sourceBatch,platingColor,supplierName;
        @JsonInclude(JsonInclude.Include.NON_NULL) public String reviewVersion;
    }
    public static class ReplateDispatchInput {public String operationId,targetType,supplierName,sentAt,expectedReturnAt;public Long returnLineId,quantity;}
    public static class InspectionInput {public String operationId,inspectedAt;public List<InspectionLineInput> lines;}
    public static class InspectionLineInput {
        public Long returnLineId,quantity,qualifiedQuantity,replateQuantity,defectQuantity;
        public String remark;
        @JsonInclude(JsonInclude.Include.NON_NULL) public Long resumeCheckId;
        @JsonInclude(JsonInclude.Include.NON_NULL) public String reviewVersion;
    }
    public static class HandoffInput {
        public String operationId,handoffAt;
        public List<HandoffLineInput> lines;
        @JsonInclude(JsonInclude.Include.NON_NULL) public Long nextReceiverId;
    }
    public static class HandoffLineInput {public Long inspectionId,quantity;}
    public static class ConfirmHandoffInput {
        public String operationId;
        public List<ConfirmHandoffLineInput> lines;
        // Keep the payload hash of ordinary receipts submitted before this field existed.
        @JsonInclude(JsonInclude.Include.NON_DEFAULT) public boolean adminOverride;
        @JsonSetter("adminOverride") public void setAdminOverride(Object value) {
            if(!(value instanceof Boolean))throw new IllegalArgumentException("代签标志必须为布尔值");
            adminOverride=Boolean.TRUE.equals(value);
        }
    }
    public static class ConfirmHandoffLineInput {public Long handoffLineId,receivedQuantity;public String remark;}
    public static class HandoffReviewInput {public String operationId,note;}
    public static class RouteConfirmationInput {public String operationId,note;public Long nextStageId;}
    public static class ShortageInput {public String operationId,resolutionType,reason;public Long dispatchLineId;public Boolean confirmedNoMoreSupply;}
    public static class ExceptionDecisionInput {public String operationId,note;}
    public static class CorrectionInput {public String operationId,recordType,field,newValue,reason;public Long recordId;}
    public static class CorrectionConfirmation {public String operationId,reason;public Boolean accepted;}
    private static class RecordValue {String value;Long handoffId,dispatchId;}
}
