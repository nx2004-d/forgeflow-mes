package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static com.forgeflow.mes.order.OperationsOutsourcing.n;
import static com.forgeflow.mes.order.WorkshopTime.*;

/** Read projections for already-authorized orders. Each entry point applies its own principal and order checks. */
@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class OperationsInsightService {
    private final JdbcTemplate db;
    public OperationsInsightService(JdbcTemplate db) {this.db=db;}

    String now() {
        return db.queryForObject("SELECT DATE_FORMAT("+NOW+",'%Y-%m-%d %H:%i:%s')",String.class);
    }

    public Map<String,Object> outsourcing(long orderId) {
        String asOf=now();
        return OperationsOutsourcing.summarize(batches(orderId,asOf),"工单 "+orderId+" · 全部外发批次，分开统计样品与大货",asOf);
    }

    List<Map<String,Object>> batches(long id,String now) {
        return new OperationsOutsourcing(db,id,null,null).batches(now);
    }

    Map<String,Object> suppliers(String first,String end,String asOf) {
        List<Map<String,Object>> batches=new OperationsOutsourcing(db,null,first,end).batches(asOf);
        Map<String,Object> report=OperationsOutsourcing.summarize(batches,first+" 至 "+LocalDate.parse(end).minusDays(1)+" · 按发出日",asOf);
        report.put("undatedAlloy",db.queryForObject("SELECT COUNT(*) FROM mes_route_receipt r JOIN badge_order_stage s "+
            "ON s.stage_id=r.stage_id WHERE s.workshop_code_snapshot='FORGEFLOW-N025' AND r.sent>0",Long.class));
        return report;
    }

    private static final String SCOPE_MATCH="x.revision <=> e.revision AND x.phase <=> e.phase AND x.sample_round <=> e.sample_round";

    private Map<String,Object> order(long id) {
        List<Map<String,Object>> result=db.queryForList("SELECT w.workorder_id id,w.status,f.flow_status flowStatus,"+
            "f.template_version template,f.current_stage_id currentStage,f.version,e.revision,e.phase,e.sample_round sampleRound,e.state,"+
            "IF(e.phase='SAMPLE',e.sample_quantity,IF(w.quantity_specified=1,w.quantity,NULL)) quantity,"+
            "DATE_FORMAT(w.request_date,'%Y-%m-%d') committedDate,"+
            "(SELECT COUNT(*) FROM mes_stage_exception_case c WHERE c.workorder_id=w.workorder_id AND c.status='PENDING') exceptions,"+
            "(SELECT COUNT(*) FROM mes_order_kitting k WHERE k.workorder_id=w.workorder_id AND "+
            "(k.substitution_status='PENDING' OR k.confirmed_qty<k.required_qty)) shortages,"+
            "EXISTS(SELECT 1 FROM mes_order_kitting k WHERE k.workorder_id=w.workorder_id AND k.confirmed_qty IS NULL) unconfirmedMaterial,"+
            "EXISTS(SELECT 1 FROM pro_workorder_bom b WHERE b.workorder_id=w.workorder_id AND NOT EXISTS "+
            "(SELECT 1 FROM mes_order_kitting k WHERE k.workorder_id=b.workorder_id AND k.bom_line_id=b.line_id)) missingBom "+
            "FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id "+
            "LEFT JOIN mes_order_execution e ON e.workorder_id=w.workorder_id WHERE w.workorder_id=?",id);
        if(result.isEmpty())throw new ServiceException("未找到工单",404);
        return result.get(0);
    }

    private List<Map<String,Object>> stages(long id) {
        return db.queryForList("SELECT s.stage_id stageId,s.seq_no seq,s.attempt_no attempt,s.workshop_code_snapshot code,"+
            "s.workshop_name_snapshot name,s.stage_status status,w.enable_flag enabled,f.template_version template,"+
            "DATE_FORMAT("+local("s.completed_at")+",'%Y-%m-%d') completedDate,"+
            "TIMESTAMPDIFF(MINUTE,"+local("s.handed_off_at")+",COALESCE("+STAGE_RECEIPT+","+NOW+")) waited,"+
            "IF(s.received_at IS NULL,0,1) signed,"+
            "(SELECT COUNT(*) FROM mes_quality_check q WHERE q.stage_id=s.stage_id AND q.attempt_no=s.attempt_no "+
            "AND (q.status IN ('OPEN','REPAIRED') OR q.origin='PENDING') AND q.origin NOT IN ('REQUEST','CANCELED')) unresolved,"+
            "(SELECT COALESCE(SUM(b.actual_quantity),0) FROM mes_stamping_batch b WHERE b.stage_id=s.stage_id "+
            "AND b.workorder_id=s.workorder_id AND b.attempt_no=s.attempt_no AND b.photo_pass=1 AND b.quantity_pass=1) stampingPassed,"+
            // Legacy split releases count the accepted portions once, including a later successful recheck.
            "(SELECT COALESCE(SUM(b.actual_quantity),0) FROM mes_packaging_qc_batch b "+
            "LEFT JOIN mes_packaging_qc_batch p ON p.batch_id=b.source_batch_id AND p.stage_id=b.stage_id "+
            "AND p.attempt_no=b.attempt_no AND p.workorder_id=b.workorder_id "+
            "WHERE b.workorder_id=s.workorder_id AND b.stage_id=s.stage_id AND b.attempt_no=s.attempt_no "+
            "AND b.photo_pass=1 AND b.quantity_pass=1 AND (b.source_batch_id IS NULL OR "+
            "(p.source_batch_id IS NULL AND p.photo_pass=0 AND p.quantity_pass=1 AND b.actual_quantity="+
            "CASE b.release_kind WHEN 'INITIAL' THEN p.actual_quantity-COALESCE(p.rejected_quantity,p.actual_quantity) "+
            "WHEN 'RECHECK' THEN COALESCE(p.rejected_quantity,p.actual_quantity) END))) packingPassed "+
            "FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=s.workorder_id "+
            "LEFT JOIN md_workshop w ON w.workshop_id=s.workshop_id WHERE s.workorder_id=? AND s.seq_no>0 "+
            "AND s.stage_status NOT IN ('SKIPPED','CANCELED') ORDER BY s.seq_no",id);
    }

    void checkRemaining(long order,long stage,long quantity,long required) {
        Map<String,Object> step=stages(order).stream().filter(s->n(s,"stageId")==stage).findFirst()
            .orElseThrow(()->ExecutionRegistry.conflict("请核对生效工序"));
        if(!"Y".equals(step.get("enabled")) || OperationsForecast.dispatch(step.get("template"),step.get("code")))
            throw ExecutionRegistry.conflict("工序已停用或为外发交接，请按实际加工和回厂工序排产");
        // The caller holds this order's flow and stage locks. Past bookings are history, not unprocessed pieces.
        long scheduled=db.queryForObject("SELECT COALESCE(SUM(b.quantity),0) FROM mes_ops_booking b "+
            "LEFT JOIN mes_ops_booking_scope x ON x.booking_id=b.id LEFT JOIN mes_order_execution e ON e.workorder_id=b.workorder_id "+
            "WHERE b.workorder_id=? AND b.stage_id=? AND b.attempt_no=? AND b.void_at IS NULL AND b.work_day>="+TODAY+
            " AND "+SCOPE_MATCH,Long.class,order,stage,step.get("attempt"));
        long remaining=OperationsForecast.remaining(step,required,lots(order));
        if(quantity>Math.min(required,remaining)-scheduled)
            throw ExecutionRegistry.conflict("今日及以后已排 "+scheduled+" 件，本轮待加工 "+remaining+" 件，请核对开单数量、已完成批次和有效预约后再排产");
    }

    private List<Map<String,Object>> lots(long id) {
        return db.queryForList("SELECT l.lot_id lotId,l.stage_id stageId,s.seq_no seq,l.state,l.quantity,l.revision,"+
            "IF(l.paused_at IS NULL,0,1) paused,EXISTS(SELECT 1 FROM mes_route_issue i WHERE i.workorder_id=l.workorder_id "+
            "AND i.lot_id=l.lot_id AND i.status='OPEN' AND i.kind<>'APPROVED') issue FROM mes_route_lot l "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id AND s.attempt_no=l.attempt_no "+
            "JOIN mes_order_execution e ON e.workorder_id=l.workorder_id AND e.phase=l.phase AND e.sample_round=l.sample_round "+
            "WHERE l.workorder_id=? AND s.seq_no>0 AND l.quantity>0 AND l.state NOT IN ('LOSS','ISOLATED')",id);
    }

    private List<Map<String,Object>> plans(long id) {
        return db.queryForList("SELECT b.id,b.stage_id stageId,b.attempt_no attempt,b.resource_id resourceId,r.code,"+
            "p.code personCode,x.person_resource_id personId,b.minutes_used minutes,b.quantity,DATE_FORMAT(b.work_day,'%Y-%m-%d') workDay,"+
            "IF("+SCOPE_MATCH+" AND b.attempt_no=s.attempt_no AND s.seq_no>0,1,0) applicable "+
            "FROM mes_ops_booking b JOIN mes_ops_resource r ON r.id=b.resource_id LEFT JOIN mes_ops_booking_scope x ON x.booking_id=b.id "+
            "LEFT JOIN mes_ops_resource p ON p.id=x.person_resource_id LEFT JOIN mes_order_execution e ON e.workorder_id=b.workorder_id "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=b.stage_id AND s.workorder_id=b.workorder_id "+
            "WHERE b.workorder_id=? AND b.void_at IS NULL ORDER BY b.work_day,b.id",id);
    }

    private List<Map<String,Object>> history(Map<String,Object> order) {
        // A missing duration or a negative interval is never a zero-minute observation.
        return db.queryForList("SELECT code,COUNT(*) samples,CEIL(AVG(waitSeconds)/60) waitMinutes,"+
            "SUM(secondsWorked)/SUM(quantity) unitSeconds FROM (SELECT s.workshop_code_snapshot code,"+
            "TIMESTAMPDIFF(SECOND,"+local("s.handed_off_at")+","+STAGE_RECEIPT+") waitSeconds,"+
            "TIMESTAMPDIFF(SECOND,"+STAGE_RECEIPT+","+local("s.completed_at")+") secondsWorked,"+
            "IF(e.phase='SAMPLE',e.sample_quantity,w.quantity) quantity FROM badge_order_stage s "+
            "JOIN badge_order_flow f ON f.flow_id=s.flow_id JOIN pro_workorder w ON w.workorder_id=s.workorder_id "+
            "LEFT JOIN mes_order_execution e ON e.workorder_id=s.workorder_id WHERE s.workorder_id<>? "+
            "AND s.seq_no>0 AND s.stage_status='DONE' AND s.completed_at BETWEEN DATE_SUB(NOW(),INTERVAL 365 DAY) AND NOW() "+
            "AND w.quantity_specified=1 AND w.status<>'CANCELED' AND f.flow_status<>'CANCELED' "+
            "AND f.template_version <=> ? AND e.phase <=> ? AND s.workshop_code_snapshot IN "+
            "(SELECT workshop_code_snapshot FROM badge_order_stage WHERE workorder_id=? AND seq_no>0)) h "+
            "WHERE h.waitSeconds>=0 AND h.secondsWorked>0 AND h.quantity>0 GROUP BY code",
            order.get("id"),order.get("template"),order.get("phase"),order.get("id"));
    }

    private Map<String,Object> predict(Map<String,Object> order,List<Map<String,Object>> plans,List<Map<String,Object>> outside,String now) {
        long id=n(order,"id");
        Set<Long> resources=new HashSet<>();
        for(Map<String,Object> plan:plans) {
            resources.add(n(plan,"resourceId"));
            if(plan.get("personId")!=null)resources.add(n(plan,"personId"));
        }
        return OperationsForecast.calculate(now,order,stages(id),lots(id),plans,history(order),outside,
            new OperationsCapacity(db).free(resources,LocalDate.parse(now.substring(0,10))));
    }

    public Map<String,Object> forecast(long orderId) {
        String now=now();
        return predict(order(orderId),plans(orderId),batches(orderId,now),now);
    }

    Map<String,Object> planning(long id) {
        String now=now();
        List<Map<String,Object>> outside=batches(id,now),plans=plans(id);
        Map<String,Object> order=order(id);
        order.put("forecast",predict(order,plans,outside,now));
        order.put("outsourcing",OperationsOutsourcing.summarize(outside,"工单 "+id+" · 全部外发批次",now));
        order.put("plans",plans);
        return order;
    }
}
