package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.coloring.v2.ColoringV2Service;
import com.forgeflow.mes.order.quality.QualityLots;
import com.forgeflow.mes.order.quality.QualityService;
import com.forgeflow.mes.order.routing.ReworkLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.forgeflow.mes.order.OrderFields.bad;

/** Worklists only project existing records. The respective workshop still authorizes every action. */
@Service
public class WorkshopQueue {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final QualityService quality;
    private final PlatingService plating;
    static final int PAGE_SIZE=25;
    static final String OPEN_ORDERS="f.flow_status IN ('ACTIVE','ON_HOLD','WAIT_CLOSE') AND w.status NOT IN ('FINISHED','CANCELED')"
        +" AND NOT EXISTS(SELECT 1 FROM mes_partial_rework_batch parked WHERE parked.workorder_id=w.workorder_id AND parked.state='SPLIT')";
    static final String BASE=" FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
        +" JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id";
    static final String ARRIVED="COALESCE(s.handed_off_at,s.received_at)";
    static final String INFO="SELECT w.workorder_id AS orderId,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo,"
        +"s.stage_id AS stageId,s.workshop_name_snapshot AS stageName,s.workshop_code_snapshot AS code,s.attempt_no AS attemptNo,";
    static final String QTY="IF(w.quantity_specified=1,w.quantity,NULL)";
    static final String CONTACT="COALESCE(NULLIF(owner.nick_name,''),owner.user_name)";
    static final String OWNERS=WorkshopShift.LATEST+" LEFT JOIN sys_user owner ON owner.user_id="+WorkshopShift.CURRENT_OWNER;
    static final String REFERENCE="DATE_FORMAT(w.request_date,'%Y-%m-%d') AS dueDate,";
    static final String CONDITION=" AND (LOCATE(?,w.workorder_code)>0 OR LOCATE(?,CAST(w.serial_no AS CHAR))>0 OR EXISTS(SELECT 1 FROM mes_partial_rework_batch batch JOIN pro_workorder original ON original.workorder_id=batch.root_order_id WHERE batch.workorder_id=w.workorder_id AND (LOCATE(?,CAST(original.serial_no AS CHAR))>0 OR LOCATE(?,batch.batch_code)>0)))";
    static boolean enabled(Object f){return Boolean.TRUE.equals(f)||"1".equals(String.valueOf(f));}

    public WorkshopQueue(JdbcTemplate db,OrderAccess access,QualityService quality,PlatingService plating) {
        this.db=db;this.access=access;this.quality=quality;this.plating=plating;
    }

    static final class IssueFilter {
        final String type,stage,reworkStatus;
        IssueFilter(String type,String stage,String reworkStatus) {
            this.type=type;this.stage=stage;this.reworkStatus=reworkStatus;
            if(!type.isEmpty()&&!Arrays.asList("RETURN_HOLD","PAUSED","RESUME","RECHECK","SCRAP","REPAIR","DECIDE",
                "COLOR_REWORK","REPLATE","DEFECT","DIFFERENCE","SHORTAGE","ROUTE","CORRECTION","FIRST","EXCEPTION").contains(type)
                ||stage.length()>80||!reworkStatus.isEmpty()&&!Arrays.asList("PENDING","WAIT_RETURN","WAIT_RECEIVE","IN_PROGRESS","WAIT_REINSPECT").contains(reworkStatus))
                throw bad("请核对生产异常类型、工序和返工状态");
        }
        boolean matches(Map<String,Object> row) {
            return (type.isEmpty()||type.equals(row.get("kind")))
                && (stage.isEmpty()||stage.equalsIgnoreCase(Objects.toString(row.get("code"),"")))
                && (reworkStatus.isEmpty()||reworkStatus.equals(row.get("reworkStatus")));
        }
        String restrict(String sql,List<Object> bind,boolean hasReworkStatus) {
            if(type.isEmpty()&&stage.isEmpty()&&reworkStatus.isEmpty())return sql;
            String filtered="SELECT issue.* FROM ("+sql+") issue WHERE 1=1";
            if(!type.isEmpty()){filtered+=" AND issue.kind=?";bind.add(type);}
            if(!stage.isEmpty()){filtered+=" AND issue.code=?";bind.add(stage);}
            if(!reworkStatus.isEmpty()) {
                if(hasReworkStatus){filtered+=" AND issue.reworkStatus=?";bind.add(reworkStatus);}
                else filtered+=" AND 1=0";
            }
            return filtered;
        }
    }

    // A limited, globally sorted merge keeps unrelated rows out of the response, with exact counts per source.
    static final class Page {
        final String lane,term;
        final Map<String,Integer> totals=new LinkedHashMap<>();
        final List<Map<String,Object>> rows=new ArrayList<>();
        final int page;
        final JdbcTemplate db;
        final IssueFilter issueFilter;
        final BusinessDateRange dates;
        final boolean byOrderDate;
        Page(JdbcTemplate db,String lane,String search,int page,String... lanes) {
            this(db,lane,search,page,new IssueFilter("","",""),lanes);
        }
        Page(JdbcTemplate db,String lane,String search,int page,IssueFilter issueFilter,String... lanes) {
            this(db,lane,search,page,issueFilter,BusinessDateRange.UNFILTERED,false,lanes);
        }
        Page(JdbcTemplate db,String lane,String search,int page,IssueFilter issueFilter,BusinessDateRange dates,
             boolean byOrderDate,String... lanes) {
            this.db=db;this.term=search.trim();this.page=page;this.lane=lane;
            this.issueFilter=issueFilter;
            this.dates=dates;this.byOrderDate=byOrderDate;
            for(String key:lanes)totals.put(key,0);
            if(!totals.containsKey(lane)||term.length()>80||page<1||page>10000)throw bad("请核对任务分类、页码和搜索条件");
        }
        void add(String key,Map<String,Object> row) {
            if("ISSUE".equals(key)&&!issueFilter.matches(row))return;
            if(!term.isEmpty() && !Arrays.asList("serialNo","orderNo").stream().anyMatch(k->
                Objects.toString(row.get(k),"").toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT))))return;
            totals.merge(key,1,Integer::sum);
            if(lane.equals(key))rows.add(row);
        }
        void query(String key,String sql,Object... args) {
            queryRows(key,sql,false,args);
        }
        void queryRows(String key,String sql,boolean hasReworkStatus,Object... args) {
            List<Object> bind=new ArrayList<>(Arrays.asList(args));
            if(!term.isEmpty()){sql+=CONDITION;Collections.addAll(bind,term,term,term,term);}
            sql += byOrderDate ? dates.dates("w.order_date",bind) : dates.stageArrivals("s",bind);
            if("ISSUE".equals(key))sql=issueFilter.restrict(sql,bind,hasReworkStatus);
            if(!lane.equals(key)) {
                totals.merge(key,db.queryForObject("SELECT COUNT(*) FROM ("+sql+") counted",Integer.class,bind.toArray()),Integer::sum);
                return;
            }
            bind.add(page*PAGE_SIZE);
            List<Map<String,Object>> list=db.queryForList("SELECT source.*,COUNT(*) OVER() AS rowCount,"
                +"root.serial_no AS rootSerialNo,batch.batch_code AS batchCode,"
                +"GREATEST(0,TIMESTAMPDIFF(MINUTE,source.sinceAt,"+WorkshopTime.NOW+")) AS waitingMinutes FROM ("+sql
                +") source LEFT JOIN mes_partial_rework_batch batch ON batch.workorder_id=source.orderId AND batch.parent_order_id IS NOT NULL"
                +" LEFT JOIN pro_workorder root ON root.workorder_id=batch.root_order_id"
                +" ORDER BY source.sinceAt IS NULL,source.sinceAt,source.orderId,source.stageId,source.refId LIMIT ?",bind.toArray());
            if(list.isEmpty())return;
            totals.merge(key,((Number)list.get(0).get("rowCount")).intValue(),Integer::sum);
            for(Map<String,Object> row:list) {
                row.remove("rowCount");
                rows.add(row);
            }
        }
        static long id(Map<String,Object> row,String key) {
            return row.get(key) instanceof Number?((Number)row.get(key)).longValue():0;
        }
        Map<String,Object> result() {
            // The merge must match the SQL prefix ordering, including numeric IDs and missing dates.
            rows.sort(Comparator.<Map<String,Object>,String>comparing(x->Objects.toString(x.get("sinceAt"),"9999").replace('T',' '))
                .thenComparingLong(x->id(x,"orderId")).thenComparingLong(x->id(x,"stageId"))
                .thenComparingLong(x->id(x,"refId")));
            int start=Math.min(rows.size(),(page-1)*PAGE_SIZE);
            Map<String,Object> data=new LinkedHashMap<>();
            data.put("rows",rows.subList(start,Math.min(rows.size(),start+PAGE_SIZE)));
            data.put("page",page);data.put("pageSize",PAGE_SIZE);data.put("counts",totals);
            data.put("total",totals.get(lane));
            return data;
        }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> tasks(String lane,String search,int page,String dateFrom,String dateTo) {
        boolean manager=access.has("mes:route:manage");
        boolean qualityUser=manager||access.has("badge:flow:rework:approve")||access.has("badge:progress:report:any")
            || Arrays.asList("badge:flow:receive","badge:flow:complete","mes:route:inspect","mes:printing:work",
                "mes:printing:manage","mes:plating:work","mes:plating:manage","mes:coloring:work","mes:mould:intake",
                "mes:stamping:work","mes:packaging-qc:work","mes:shipping:work").stream().anyMatch(access::has);
        if(!qualityUser&&!access.has("mes:pro:workorder:list")&&!access.has("badge:progress:board"))
            throw new ServiceException("当前账号没有车间任务权限",403);
        BusinessDateRange dates=BusinessDateRange.parse(dateFrom,dateTo);
        Page list=new Page(db,lane,search,page,new IssueFilter("","",""),dates,false,"WAIT","WORK","SEND","ISSUE");
        if(qualityUser) {
            employeeStages(list);
            if(access.has("badge:flow:receive")) assigned(list);
            if(access.has("mes:plating:work")||access.has("mes:plating:manage")) platingTasks(list);
            if(ColoringV2Service.canOperateColoring(SecurityUtils.getLoginUser())) coloring(list,true);
            qualityIssues(list);
            transferIssues(list,false);
        }
        Map<String,Object> result=list.result();
        result.put("manager",manager);
        result.put("trace",manager||access.has("badge:progress:board")||access.has("mes:pro:workorder:list"));
        return result;
    }

    private void employeeStages(Page page) {
        String material=StampingInspectionService.materialGroup(SecurityUtils.getLoginUser());
        if(StampingInspectionService.stampingRoleAccount(SecurityUtils.getLoginUser())
            &&(material==null||!access.has("mes:stamping:work")))throw new ServiceException("请核对冲压材料组",403);
        List<Object> args=new ArrayList<>();
        String scope=ProductionArrivalsController.recipientScope(SecurityUtils.getLoginUser(),material,args);
        if(access.has("mes:shipping:work")&&!SecurityUtils.getLoginUser().getUser().isAdmin()) {
            scope=" AND ((1=1"+scope+") OR (s.workshop_code_snapshot='FORGEFLOW-N021' AND EXISTS("
                +"SELECT 1 FROM badge_user_department ud WHERE ud.workshop_id=s.workshop_id AND ud.user_id=?)))";
            args.add(SecurityUtils.getUserId());
        }
        String stage=" FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
            +" JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id"
            +" JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y'"
            +" LEFT JOIN badge_order_flow_event e ON e.event_id=(SELECT MAX(b.event_id) FROM badge_order_flow_event b"
            +" WHERE b.stage_id=s.stage_id AND b.attempt_no=s.attempt_no AND b.event_type IN"
            +" ('HANDOFF_READY','PRINTING_TASK_ASSIGNED','REWORK_RESET','STAMPING_MATERIAL_ROUTED'))"+OWNERS
            +" WHERE f.flow_status='ACTIVE' AND w.status NOT IN ('CANCELED','FINISHED') AND s.seq_no>0"
            +" AND "+PlatingService.PLATING_STAGE_AVAILABLE+scope;
        String send="("+ProductionArrivalsController.PRINTING_DISPATCH+")";
        String fields=INFO+REFERENCE+"s.stage_id AS refId,"+QTY+" AS quantity,"+WorkshopTime.local(ARRIVED)+" AS sinceAt,"
            +CONTACT+" AS owner,"+WorkshopShift.CURRENT_OWNER+" AS ownerId,";
        String noPrinting=access.has("mes:printing:manage")?" AND NOT COALESCE("+send+",FALSE)":"";
        if(access.has("mes:printing:manage"))page.query("SEND",fields+"'PRINT' AS kind"+stage+
            " AND s.stage_status IN ('IN_PROGRESS','WAIT_RECEIVE') AND "+send,args.toArray());
        page.query("WAIT",fields+"'STAGE' AS kind"+stage+" AND s.stage_status='WAIT_RECEIVE'"+noPrinting,args.toArray());
        page.query("WORK",fields+"'STAGE' AS kind"+stage+" AND s.stage_status='IN_PROGRESS'"+noPrinting,args.toArray());
    }

    @SuppressWarnings("unchecked")
    private void assigned(Page page) {
        for(Map<String,Object> receipt:(List<Map<String,Object>>)plating.assignedReceipts(page.dates).get("rows")) {
            Map<String,Object> task=new LinkedHashMap<>();
            for(String k:Arrays.asList("serialNo","orderNo","quantity","sourceBatch","handoffLineId"))task.put(k,receipt.get(k));
            task.put("kind","RECEIPT");task.put("refId",receipt.get("handoffId"));task.put("orderId",receipt.get("workorderId"));
            task.put("owner",receipt.get("nextReceiverName"));task.put("stageName",receipt.get("nextStageName"));
            task.put("code",receipt.get("nextStageCode"));task.put("sinceAt",receipt.get("handoffAt"));
            page.add("WAIT",task);
        }
    }
    private void platingTasks(Page page) {
        List<Object> bind=new ArrayList<>();
        String scope=PlatingMobileQueries.scope(bind);
        String qty="("+PlatingService.HANDOFF_PENDING+")";
        page.query("SEND",INFO+"'PLATING' AS kind,i.inspection_id AS refId,i.inspected_at AS sinceAt,"
            +"l.source_batch AS sourceBatch,"+qty+" AS quantity"
            +" FROM mes_plating_inspection i JOIN mes_plating_return_line rl ON rl.return_line_id=i.return_line_id"
            +" JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=rl.dispatch_line_id"
            +" JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.stage_attempt_no"
            +" JOIN badge_order_flow f ON s.flow_id=f.flow_id AND f.workorder_id=l.workorder_id"
            +" JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
            +" WHERE f.flow_status='ACTIVE' AND w.status NOT IN ('CANCELED','FINISHED') AND s.stage_status='IN_PROGRESS'"
            +" AND NOT EXISTS(SELECT 1 FROM mes_coat_route co WHERE co.source_stage_id=s.stage_id AND co.arrival_only=0)"
            +" AND "+qty+">0"+scope,bind.toArray());
        if(PlatingMobileService.supervisor()) platingIssues(page);
    }
    private void qualityIssues(Page page) {
        List<Object> bind=new ArrayList<>();
        String scope=quality.workshopScope(bind);
        page.query("ISSUE",INFO+"c.id AS refId,"+WorkshopTime.local("c.created_at")+" AS sinceAt,c.rejected AS quantity,c.quantity AS inspected,"
            +"c.batch_key AS sourceBatch,c.reason AS note,CASE"
            +" WHEN f.flow_status='ON_HOLD' AND route.return_stage_id IS NOT NULL THEN 'RETURN_HOLD'"
            +" WHEN f.flow_status='ON_HOLD' THEN 'PAUSED' WHEN c.origin='PENDING' THEN 'RESUME'"
            +" WHEN c.status='REPAIRED' THEN 'RECHECK' WHEN c.disposition='SCRAP' THEN 'SCRAP'"
            +" WHEN c.disposition='REWORK' THEN 'REPAIR' ELSE 'DECIDE' END AS kind,"
            +"CASE WHEN f.flow_status='ON_HOLD' THEN '路线主管'"
            +" WHEN c.origin='PENDING' OR c.status='REPAIRED' THEN COALESCE(NULLIF(receiver.nick_name,''),"
            +"receiver.user_name,NULLIF(u.nick_name,''),u.user_name) WHEN c.disposition='REWORK' THEN t.workshop_name_snapshot"
            +" ELSE '质量主管' END AS owner"+QualityService.FROM
            +" LEFT JOIN mes_order_route route ON route.workorder_id=w.workorder_id WHERE "+QualityService.OUTSTANDING
            +" AND "+OPEN_ORDERS+" AND ("+scope+")",bind.toArray());
    }
    private void coloring(Page page,boolean employee) {
        String from=" FROM mes_coloring_job j JOIN pro_workorder w ON w.workorder_id=j.workorder_id"
            +" JOIN badge_order_stage s ON s.stage_id=j.stage_id AND s.workorder_id=w.workorder_id"
            +" JOIN badge_order_flow f ON f.flow_id=s.flow_id";
        String amount="(COALESCE(j.received_qty,j.quantity)-COALESCE((SELECT SUM(a.quantity) FROM mes_coloring_assignment a"
            +" WHERE a.job_id=j.job_id AND a.voided=0),0))";
        if(employee)page.query("SEND",INFO+"j.job_id AS refId,'COLOR' AS kind,"+WorkshopTime.local("j.updated_at")+" AS sinceAt,"+amount+" AS quantity"
            +from+" WHERE j.status='WAIT_ASSIGN' AND "+amount+">0 AND "+OPEN_ORDERS);
        // A recheck supersedes the preceding result for an assignment. Do not sum all prior defects.
        page.query("ISSUE",INFO+"j.job_id AS refId,'COLOR_REWORK' AS kind,"+WorkshopTime.local("i.created_at")+" AS sinceAt,i.rework_qty AS quantity,"
            +"a.worker_name AS owner,i.reason AS note"+from
            +" JOIN mes_coloring_assignment a ON a.job_id=j.job_id AND a.voided=0"
            +" JOIN mes_coloring_inspection i ON i.inspection_id=(SELECT MAX(last_i.inspection_id) FROM mes_coloring_inspection last_i"
            +" WHERE last_i.assignment_id=a.assignment_id AND last_i.job_id=j.job_id)"
            +" WHERE j.status='REWORK' AND i.rework_qty>0 AND "+OPEN_ORDERS);
    }

    private void platingIssues(Page page) {
        List<Map<String,Object>> pending=QualityLots.pendingPlating(db,page.term,page.dates,page.byOrderDate);
        WorkshopTime.localCreatedAt(db,pending);
        for(Map<String,Object> item:pending) {
            // Decisions have their own inspection record below. Only mobile return tasks belong here.
            long replate=Page.id(item,"remaining")-Page.id(item,"pendingDecision");
            if(replate<1)continue;
            Map<String,Object> row=new LinkedHashMap<>(item);
            row.put("kind","REPLATE");row.put("refId",row.get("returnLineId"));
            row.put("orderId",item.get("orderId"));row.put("owner","电镀主管");
            row.put("sinceAt",row.get("createdAt"));row.put("quantity",replate);
            if(item.containsKey("replateStatus"))row.put("lotStatus",item.get("replateStatus"));
            page.add("ISSUE",row);
        }
        String lines=" JOIN mes_plating_dispatch_line l ON l.workorder_id=w.workorder_id"
            +" JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.attempt_no=l.stage_attempt_no"
            +" JOIN badge_order_flow f ON f.flow_id=s.flow_id";
        page.query("ISSUE",INFO+"'DEFECT' AS kind,i.inspection_id AS refId,"+WorkshopTime.local("i.created_at")+" AS sinceAt,"
            +"i.defect_quantity AS quantity,'电镀主管' AS owner,i.remark AS note,l.source_batch AS sourceBatch,"
            +"(SELECT COUNT(*) FROM mes_plating_exception_decision de WHERE de.inspection_id=i.inspection_id) AS reviewCount"
            +" FROM pro_workorder w"+lines+" JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id"
            +" JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id"
            +" WHERE i.defect_quantity>0 AND s.stage_status NOT IN ('DONE','CANCELED','SKIPPED','ROUTE_HOLD') AND "+OPEN_ORDERS);
        page.query("ISSUE",INFO+"'DIFFERENCE' AS kind,hl.handoff_line_id AS refId,"+WorkshopTime.receipt("hl")+" AS sinceAt,"
            +"(hl.quantity-hl.received_quantity) AS quantity,'电镀主管' AS owner,hl.receiver_remark AS note,"
            +"(SELECT COUNT(*) FROM mes_plating_handoff_review rev WHERE rev.handoff_line_id=hl.handoff_line_id) AS reviewCount"
            +" FROM pro_workorder w"+lines+" JOIN mes_plating_return_line rl ON rl.dispatch_line_id=l.dispatch_line_id"
            +" JOIN mes_plating_inspection i ON i.return_line_id=rl.return_line_id"
            +" JOIN mes_plating_handoff_line hl ON hl.inspection_id=i.inspection_id"
            +" WHERE hl.received_at IS NOT NULL AND hl.received_quantity<hl.quantity AND "+OPEN_ORDERS);
        page.query("ISSUE",INFO+"'SHORTAGE' AS kind,l.dispatch_line_id AS refId,d.expected_return_at AS sinceAt,"
            +"("+PlatingService.FIRST_PENDING+") AS quantity,'电镀主管' AS owner,l.source_batch AS sourceBatch"
            +" FROM pro_workorder w"+lines+" JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id"
            +" WHERE d.expected_return_at<"+WorkshopTime.NOW+" AND l.is_remake=0 AND ("+PlatingService.FIRST_PENDING+")>0 AND "+OPEN_ORDERS);
    }

    private void transferIssues(Page page,boolean all) {
        if(all||access.has("badge:flow:rework:approve")) {
            page.query("ISSUE",INFO+"'ROUTE' AS kind,q.id AS refId,"+WorkshopTime.local("q.created_at")+" AS sinceAt,q.reason AS note,"
                +"'路线主管' AS owner,"+QTY+" AS quantity"+BASE
                +" JOIN mes_route_request q ON q.workorder_id=w.workorder_id AND q.stage_id=s.stage_id"
                +" AND q.attempt_no=s.attempt_no WHERE q.status='PENDING' AND "+OPEN_ORDERS+(all?" AND q.kind<>'REWORK'":""));
        }
        if(all) reworkIssues(page);
        // A worker sees a discrepancy only on a participating, currently authorized department.
        if(!all&&!access.has("badge:flow:receive")&&!access.has("badge:flow:complete"))return;
        String from=" FROM mes_stage_exception_case x JOIN pro_workorder w ON w.workorder_id=x.workorder_id"
            +" JOIN badge_order_stage s ON s.stage_id=x.target_stage_id AND s.attempt_no=x.target_attempt_no"
            +" JOIN badge_order_flow f ON f.flow_id=s.flow_id"
            +" LEFT JOIN badge_order_stage prev ON prev.stage_id=x.source_stage_id AND prev.attempt_no=x.source_attempt_no"
            +" LEFT JOIN mes_stage_delivery_correction cor ON cor.case_id=x.case_id AND cor.status='PENDING'";
        String visible="";
        List<Object> args=new ArrayList<>();
        if(!all) {
            visible=" AND EXISTS(SELECT 1 FROM badge_user_department ud JOIN md_workshop md ON md.workshop_id=ud.workshop_id"
                +" WHERE ud.user_id=? AND md.enable_flag='Y' AND ud.workshop_id IN (s.workshop_id,prev.workshop_id))";
            args.add(SecurityUtils.getUserId());
            if(StampingInspectionService.stampingRoleAccount(SecurityUtils.getLoginUser())) {
                visible+=" AND EXISTS(SELECT 1 FROM mes_stamping_order so WHERE so.workorder_id=w.workorder_id AND so.material_group=?)";
                args.add(StampingInspectionService.materialGroup(SecurityUtils.getLoginUser()));
            }
        }
        page.query("ISSUE",INFO+"x.case_id AS refId,"+WorkshopTime.local("COALESCE(cor.requested_at,x.requested_at)")+" AS sinceAt,"
            +"CASE WHEN cor.correction_id IS NOT NULL THEN 'CORRECTION' WHEN x.kind='FIRST' THEN 'FIRST' ELSE 'EXCEPTION' END AS kind,"
            +"CASE WHEN cor.correction_id IS NOT NULL THEN ABS(cor.old_quantity-cor.new_quantity)"
            +" WHEN x.kind<>'FIRST' THEN x.quantity END AS quantity,COALESCE(cor.reason,x.reason) AS note,"
            +"COALESCE(prev.workshop_name_snapshot,s.workshop_name_snapshot) AS owner"+from
            +" WHERE (x.status='PENDING' OR cor.correction_id IS NOT NULL) AND "+OPEN_ORDERS+visible,args.toArray());
    }

    private void reworkIssues(Page page) {
        // Rank only unresolved requests. A rejected later request must not hide an unfinished earlier round.
        String latest="SELECT q.id,ROW_NUMBER() OVER(PARTITION BY q.workorder_id ORDER BY q.id DESC) AS priority"
            +ReworkLifecycle.FROM+" WHERE q.kind='REWORK' AND "+ReworkLifecycle.UNRESOLVED+" AND "+OPEN_ORDERS;
        String receiver="COALESCE(NULLIF(receiver.nick_name,''),receiver.user_name)";
        page.queryRows("ISSUE","SELECT w.workorder_id AS orderId,CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS orderNo,"
            +"cur.stage_id AS stageId,cur.workshop_name_snapshot AS stageName,cur.workshop_code_snapshot AS code,cur.attempt_no AS attemptNo,"
            +"'ROUTE' AS kind,q.id AS refId,"+WorkshopTime.local("q.created_at")+" AS sinceAt,q.reason AS note,"+QTY+" AS quantity,"
            +ReworkLifecycle.STATUS+" AS reworkStatus,s.workshop_name_snapshot AS sourceName,t.workshop_name_snapshot AS targetName,"
            +receiver+" AS receiverName,CASE WHEN ("+ReworkLifecycle.STATUS+")='PENDING' THEN '路线主管' "
            +"WHEN cur.stage_id=t.stage_id THEN COALESCE("+receiver+",cur.workshop_name_snapshot) ELSE cur.workshop_name_snapshot END AS owner"
            +ReworkLifecycle.FROM+" JOIN ("+latest+") active ON active.id=q.id AND active.priority=1"
            +" JOIN badge_order_stage cur ON cur.stage_id=f.current_stage_id AND cur.flow_id=f.flow_id"
            +" LEFT JOIN sys_user receiver ON receiver.user_id=q.receiver_id WHERE "+OPEN_ORDERS,true);
    }

    Map<String,Object> supervision(String lane,String search,int page,int hours,String department,String issueType,String issueStage,
                                   String reworkStatus,BusinessDateRange dates) {
        access.permission("mes:route:manage");
        IssueFilter filter="ISSUE".equals(lane)?new IssueFilter(issueType,issueStage,reworkStatus):new IssueFilter("","","");
        Page list=new Page(db,lane,search,page,filter,dates,true,"ISSUE","LATE","DUE","SHIFT","TRACK");
        qualityIssues(list);
        coloring(list,false);
        platingIssues(list);
        transferIssues(list,true);
        String stage=INFO+REFERENCE+"s.stage_id AS refId,"+QTY+" AS quantity,"+WorkshopTime.local(ARRIVED)+" AS sinceAt,"
            +CONTACT+" AS owner,"+WorkshopShift.CURRENT_OWNER+" AS ownerId,s.stage_status AS stageStatus,";
        String open=BASE+OWNERS+" WHERE "+OPEN_ORDERS;
        list.query("LATE",stage+"'LATE' AS kind"+open+" AND "+ARRIVED+"<=DATE_SUB(NOW(),INTERVAL ? HOUR)",hours);
        list.query("DUE",stage+"'DUE' AS kind"+open+" AND w.request_date<"+WorkshopTime.TODAY);
        list.query("SHIFT",stage+"'STAGE' AS kind"+open+" AND s.stage_status='IN_PROGRESS' AND f.flow_status='ACTIVE'"
            +" AND s.received_by IS NOT NULL");
        list.query("SHIFT",INFO+"h.handoff_id AS refId,'RECEIPT' AS kind,h.handoff_at AS sinceAt,"
            +CONTACT+" AS owner,h.next_receiver_id AS ownerId,"
            +"(SELECT SUM(r.quantity) FROM mes_plating_handoff_line r WHERE r.handoff_id=h.handoff_id AND r.received_at IS NULL) AS quantity"
            +WorkshopShift.UNSIGNED);
        String tracking=stage+"'TRACK' AS kind,f.flow_status AS flowStatus"
            +" FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
            +" LEFT JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id"+OWNERS
            +" WHERE 1=1";
        if(!department.isEmpty())list.query("TRACK",tracking+" AND "+OPEN_ORDERS+" AND s.workshop_code_snapshot=?",department);
        else list.query("TRACK",tracking+(list.term.isEmpty()?" AND "+OPEN_ORDERS:""));
        return list.result();
    }
}
