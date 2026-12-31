package com.forgeflow.mes.order;

import com.forgeflow.mes.order.quality.QualityLots;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;

import static com.forgeflow.mes.order.OrderFields.bad;
import static com.forgeflow.mes.order.WorkshopQueue.*;

/** Daily totals use the Beijing calendar. Open queues are always live. */
@Service
public class WorkshopOverview {
    private final JdbcTemplate db;
    private final OrderAccess access;
    private final WorkshopQueue queue;
    static final String SHIPPED="COALESCE(proof.shipped_quantity,"+QTY+"+CASE sh.quantity_result WHEN 'SHORT' THEN -sh.quantity_difference"
        +" WHEN 'OVER' THEN sh.quantity_difference ELSE 0 END)";
    public WorkshopOverview(JdbcTemplate db,OrderAccess access,WorkshopQueue queue) {
        this.db=db;this.access=access;this.queue=queue;
    }

    static LocalDate day(String date,LocalDate today) {
        if(date.isEmpty())return today;
        try {
            LocalDate d=LocalDate.parse(date);
            if(d.isAfter(today)||d.getYear()<1000)throw bad("日期应在今天或以前");
            return d;
        } catch(DateTimeParseException e) {
            throw bad("请核对统计日期");
        }
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String lane,String search,int page,int hours,String date,String department) {
        return view(lane,search,page,hours,date,department,"","","");
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String lane,String search,int page,int hours,String date,String department,
                                   String issueType,String issueStage,String reworkStatus) {
        return view(lane,search,page,hours,date,department,issueType,issueStage,reworkStatus,"","");
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String lane,String search,int page,int hours,String date,String department,
                                   String issueType,String issueStage,String reworkStatus,String dateFrom,String dateTo) {
        access.permission("mes:route:manage");
        if(hours<1||hours>720||department.length()>80)throw bad("预警时长应为 1 到 720 小时，请核对工序");
        BusinessDateRange dates=BusinessDateRange.parse(dateFrom,dateTo);
        String asOf=db.queryForObject("SELECT DATE_FORMAT("+WorkshopTime.NOW+",'%Y-%m-%d %H:%i:%s')",String.class);
        LocalDate today=LocalDate.parse(asOf.substring(0,10));
        LocalDate selected=day(date,today);
        String start=selected.toString(),end=selected.plusDays(1).toString();
        Map<String,Object> result=queue.supervision(lane,search,page,hours,department,issueType,issueStage,reworkStatus,dates);
        result.put("day",start);result.put("today",today.toString());
        result.put("asOf",asOf);
        // Count a completed order once. Do not add partial releases, rechecks or upstream reports.
        result.put("received",db.queryForMap("SELECT COUNT(*) AS orders,COALESCE(SUM("+QTY+"),0) AS pieces,"
            +"COUNT(*)-COUNT("+QTY+") AS unknown FROM pro_workorder w WHERE w.order_date=? AND w.status<>'CANCELED' AND NOT EXISTS(SELECT 1 FROM mes_partial_rework_batch b WHERE b.workorder_id=w.workorder_id AND b.parent_order_id IS NOT NULL)",start));
        result.put("packed",db.queryForMap("SELECT COUNT(*) AS orders,COALESCE(SUM("+QTY+"),0) AS pieces,"
            +"COUNT(*)-COUNT("+QTY+") AS unknown FROM pro_workorder w JOIN (SELECT DISTINCT workorder_id"
            +" FROM badge_order_stage WHERE workshop_code_snapshot='FORGEFLOW-N020' AND stage_status='DONE'"
            +" AND seq_no>0 AND completed_at>="+WorkshopTime.MIDNIGHT+" AND completed_at<"+WorkshopTime.MIDNIGHT+") done ON done.workorder_id=w.workorder_id"
            +" WHERE w.status<>'CANCELED'",start,end));
        result.put("shipped",db.queryForMap("SELECT COUNT(*) AS orders,COALESCE(SUM("+SHIPPED+"),0) AS pieces,"
            +"COUNT(*)-COUNT("+SHIPPED+") AS unknown FROM mes_shipping_dispatch sh JOIN pro_workorder w"
            // Shipping always stores UTC, regardless of the session setting.
            +" ON w.workorder_id=sh.workorder_id LEFT JOIN mes_shipping_proof proof ON proof.workorder_id=sh.workorder_id"
            +" WHERE sh.closed_at>=DATE_SUB(?,INTERVAL 8 HOUR)"
            +" AND sh.closed_at<DATE_SUB(?,INTERVAL 8 HOUR) AND w.status<>'CANCELED'",start,end));
        result.put("quality",db.queryForMap("SELECT COALESCE(SUM(c.quantity),0) AS inspected,COALESCE(SUM(c.rejected),0) AS rejected,"
            +"COALESCE(SUM(IF("+QualityLots.legacyUnverifiedSql("c")+",c.quantity,0)),0) AS unverified"
            +" FROM mes_quality_check c JOIN badge_order_stage s ON s.stage_id=c.stage_id"
            +" JOIN pro_workorder w ON w.workorder_id=s.workorder_id WHERE c.created_at>="+WorkshopTime.MIDNIGHT+" AND c.created_at<"+WorkshopTime.MIDNIGHT
            +" AND w.status<>'CANCELED' AND "+QualityLots.initialSql("c"),start,end));
        List<Object> backlogBinds=new ArrayList<>();
        backlogBinds.add(hours);
        result.put("backlog",db.queryForList("SELECT s.workshop_code_snapshot AS code,MAX(s.workshop_name_snapshot) AS name,"
            +"COUNT(*) AS orders,COALESCE(SUM("+QTY+"),0) AS pieces,COUNT(*)-COUNT("+QTY+") AS unknown,"
            +"SUM(s.stage_status='WAIT_RECEIVE') AS waiting,COUNT(IF(w.request_date<"+WorkshopTime.TODAY+",1,NULL)) AS overdue,"
            +"COUNT(IF("+ARRIVED+"<=DATE_SUB(NOW(),INTERVAL ? HOUR),1,NULL)) AS stalled"
            +BASE+" WHERE "+OPEN_ORDERS+dates.dates("w.order_date",backlogBinds)
            +" GROUP BY s.workshop_code_snapshot ORDER BY orders DESC,code",backlogBinds.toArray()));
        if("ISSUE".equals(lane)) {
            List<Object> issueBinds=new ArrayList<>();
            result.put("issueStages",db.queryForList(
                "SELECT s.workshop_code_snapshot AS code,MAX(s.workshop_name_snapshot) AS name"
                +" FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id AND f.workorder_id=s.workorder_id"
                +" JOIN pro_workorder w ON w.workorder_id=s.workorder_id WHERE "+OPEN_ORDERS
                +dates.dates("w.order_date",issueBinds)+" GROUP BY s.workshop_code_snapshot ORDER BY code",issueBinds.toArray()));
        }
        return result;
    }
}
