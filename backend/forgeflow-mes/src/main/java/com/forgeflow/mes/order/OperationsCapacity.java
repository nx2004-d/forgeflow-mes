package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.conflict;
import static com.forgeflow.mes.order.OperationsOutsourcing.n;

/** A machine/person pair consumes the same minutes in both calendars but produces one quantity. */
final class OperationsCapacity {
    private final JdbcTemplate db;
    OperationsCapacity(JdbcTemplate db) {this.db=db;}

    static final String LOADS="(SELECT resource_id,work_day,minutes_used FROM mes_ops_booking WHERE void_at IS NULL "+
        "UNION ALL SELECT x.person_resource_id,b.work_day,b.minutes_used FROM mes_ops_booking b "+
        "JOIN mes_ops_booking_scope x ON x.booking_id=b.id WHERE x.person_resource_id IS NOT NULL AND b.void_at IS NULL)";

    List<Map<String,Object>> available(String day) {
        return db.queryForList("SELECT r.id,r.code,r.name,r.owner_name owner,r.minutes_per_day nominal,"+
            "IF(p.user_id IS NULL,'MACHINE','PERSON') kind,COALESCE(l.occupied,0) used,"+
            "COALESCE((SELECT MAX(id) FROM mes_ops_calendar WHERE resource_id=r.id),0) calendarVersion,"+
            "COALESCE(c.minutes_available,r.minutes_per_day) capacity,c.id dayId "+
            "FROM mes_ops_resource r LEFT JOIN mes_ops_person p ON p.resource_id=r.id "+
            "LEFT JOIN mes_ops_calendar c ON c.id=(SELECT MAX(k.id) FROM mes_ops_calendar k WHERE k.resource_id=r.id "+
            "AND k.first_day<=? AND k.last_day>=?) LEFT JOIN (SELECT resource_id,SUM(minutes_used) occupied FROM "+
            LOADS+" occupied WHERE work_day=? GROUP BY resource_id) l ON l.resource_id=r.id "+
            "WHERE p.user_id IS NULL OR EXISTS(SELECT 1 FROM sys_user u WHERE u.user_id=p.user_id AND u.status='0' AND u.del_flag='0') "+
            "ORDER BY r.code",day,day,day);
    }

    private void lock(long resource) {
        if(db.queryForList("SELECT id FROM mes_ops_resource WHERE id=? FOR UPDATE",Long.class,resource).isEmpty())
            throw conflict("请先由管理员登记设备或在岗人员");
    }

    private static Map<String,Object> find(List<Map<String,Object>> available,long id) {
        return available.stream().filter(r->n(r,"id")==id).findFirst()
            .orElseThrow(()->conflict("设备或人员已不可用，请重新选择"));
    }

    void check(long resource,Long person,LocalDate day,long minutes) {
        if(person!=null && person==resource)throw conflict("请为设备选择另一项在岗人员资源");
        if(person==null) lock(resource);
        else {lock(Math.min(resource,person));lock(Math.max(resource,person));}
        List<Map<String,Object>> available=available(day.toString());
        Map<String,Object> primary=find(available,resource);
        checkDay(primary,minutes);
        if(person!=null) {
            Map<String,Object> worker=find(available,person);
            if(!"PERSON".equals(worker.get("kind")) || !"MACHINE".equals(primary.get("kind")))
                throw conflict("请选择设备与实际在岗人员");
            checkDay(worker,minutes);
        }
    }

    private static void checkDay(Map<String,Object> r,long minutes) {
        if(minutes+n(r,"used")>n(r,"capacity"))
            throw conflict(("PERSON".equals(r.get("kind"))?"人员":"设备")+"当日可用产能不足，已占 "+n(r,"used")+
                " / "+n(r,"capacity")+" 分钟，请调整日期或资源");
    }

    void change(long resource,long previous,LocalDate start,LocalDate end,long minutes,String note,long actor,String op,String digest) {
        lock(resource);
        Map<String,Object> row=find(available(start.toString()),resource);
        if(previous!=n(row,"calendarVersion"))throw conflict("日历已变更，请刷新后重新核对");
        if(minutes>n(row,"nominal"))throw conflict("可用分钟超过登记产能，请核对班次");
        if(!db.queryForList("SELECT work_day FROM "+LOADS+" occupied WHERE resource_id=? AND work_day BETWEEN ? AND ? "+
                "GROUP BY work_day HAVING SUM(minutes_used)>? LIMIT 1",resource,start.toString(),end.toString(),minutes).isEmpty())
            throw conflict("已有排产或维护超出调整后的产能，请先核对并撤销受影响的预约");
        db.update("INSERT INTO mes_ops_calendar(resource_id,first_day,last_day,minutes_available,note,created_by,created_at,operation_id,request_hash) "+
            "VALUES(?,?,?,?,?,?,"+WorkshopTime.NOW+",?,?)",resource,start.toString(),end.toString(),minutes,note,actor,op,digest);
    }

    // Forecast only across confirmed dates. Missing factory calendars never imply working weekends.
    Map<Long,Map<LocalDate,Long>> free(Set<Long> resources,LocalDate start) {
        Map<Long,Map<LocalDate,Long>> slots=new HashMap<>();
        if(resources.isEmpty()) return slots;
        String marks=String.join(",",Collections.nCopies(resources.size(),"?"));
        LocalDate end=start.plusDays(365);
        List<Object> binds=new ArrayList<>(resources);
        binds.add(start.toString());binds.add(end.toString());
        for(Map<String,Object> row:db.queryForList("SELECT c.resource_id resourceId,DATE_FORMAT(c.first_day,'%Y-%m-%d') firstDay,"+
                "DATE_FORMAT(c.last_day,'%Y-%m-%d') lastDay,c.minutes_available minutes FROM mes_ops_calendar c "+
                "LEFT JOIN mes_ops_person p ON p.resource_id=c.resource_id WHERE c.resource_id IN ("+marks+") "+
                "AND c.last_day>=? AND c.first_day<=? AND (p.user_id IS NULL OR EXISTS(SELECT 1 FROM sys_user u "+
                "WHERE u.user_id=p.user_id AND u.status='0' AND u.del_flag='0')) ORDER BY c.id DESC",binds.toArray())) {
            Map<LocalDate,Long> days=slots.computeIfAbsent(n(row,"resourceId"),k->new HashMap<>());
            LocalDate first=LocalDate.parse(row.get("firstDay").toString()),last=LocalDate.parse(row.get("lastDay").toString());
            for(LocalDate d=first.isBefore(start)?start:first;!d.isAfter(last) && !d.isAfter(end);d=d.plusDays(1))
                days.putIfAbsent(d,n(row,"minutes"));
        }
        for(Map<String,Object> row:db.queryForList("SELECT resource_id resourceId,DATE_FORMAT(work_day,'%Y-%m-%d') workDay,"+
                "SUM(minutes_used) used FROM "+LOADS+" occupied WHERE resource_id IN ("+marks+") AND work_day BETWEEN ? AND ? "+
                "GROUP BY resource_id,work_day",binds.toArray())) {
            Map<LocalDate,Long> days=slots.get(n(row,"resourceId"));
            if(days!=null)days.computeIfPresent(LocalDate.parse(row.get("workDay").toString()),(d,v)->v-n(row,"used"));
        }
        return slots;
    }
}
