package com.forgeflow.mes.order;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static com.forgeflow.mes.order.OperationsOutsourcing.n;
import static com.forgeflow.mes.order.RouteLotRules.*;

/** Conservative, day-level finite-capacity projection. It never writes a booking or advances a lot. */
final class OperationsForecast {
    private OperationsForecast() {}

    private static final String SHIPPING="FORGEFLOW-N021";
    private static final Set<String> HELD=new HashSet<>(Arrays.asList("DEFECT","DIFFERENCE","REPAIRING","PROVISIONAL"));

    static boolean dispatch(Object template,Object code) {
        return "explicit-v1".equals(template) && Arrays.asList("FORGEFLOW-N008","FORGEFLOW-N016").contains(code);
    }

    static long remaining(Map<String,Object> stage,long quantity,List<Map<String,Object>> lots) {
        if("DONE".equals(stage.get("status")))return 0;
        if(SHIPPING.equals(stage.get("code")))return quantity;
        long total=0,done=0;
        for(Map<String,Object> l:lots) {
            long amount=n(l,"quantity");
            total+=amount;
            if(n(l,"seq")>n(stage,"seq") || n(l,"stageId")==n(stage,"stageId") &&
                    Arrays.asList("PASS","PACKED").contains(l.get("state")))done+=amount;
        }
        if(lots.isEmpty())done=n(stage,"stampingPassed")+n(stage,"packingPassed");
        return Math.max(0,Math.max(total,quantity)-done);
    }

    static Map<String,Object> calculate(String asOf,Map<String,Object> order,List<Map<String,Object>> stages,
            List<Map<String,Object>> lots,List<Map<String,Object>> plans,List<Map<String,Object>> history,
            List<Map<String,Object>> outside,Map<Long,Map<LocalDate,Long>> free) {
        LocalDateTime now=LocalDateTime.parse(asOf.replace(' ','T')),cursor=now;
        List<String> reasons=new ArrayList<>();
        List<Map<String,Object>> result=new ArrayList<>();
        String due=(String)order.get("committedDate");
        boolean archived=Arrays.asList("CLOSED","SHIPPED","CANCELED").contains(order.get("flowStatus")) ||
            Arrays.asList("CANCELED","FINISHED","HISTORICAL_UNACTIVATED").contains(order.get("status"));
        if(archived)reasons.add("已出货、归档或停用，请核对实际履历");
        else if(!"ACTIVE".equals(order.get("flowStatus")) || (order.get("state")!=null && !"ACTIVE".equals(order.get("state"))))
            reasons.add("流程暂停或变更待审，请主管核对生效版本");
        if("SAMPLE".equals(order.get("phase")))reasons.add("样品待确认，放行大货后再预测出货");
        if(stages.isEmpty() || stages.stream().noneMatch(s->n(s,"stageId")==n(order,"currentStage")))
            reasons.add("请核对当前工序与生效路线");
        if(n(order,"quantity")<=0)reasons.add("请开单员核对实际件数");
        if(n(order,"exceptions")>0 || n(order,"shortages")>0)reasons.add("请主管先核对未结交接、缺料或替代申请");
        if(n(order,"missingBom")>0)reasons.add("物料清单仍有未登记行，请材料岗先补录齐套需求");
        if(n(order,"unconfirmedMaterial")>0)reasons.add("材料实收数量待核，请材料岗在齐套记录中确认");
        boolean blocked=!reasons.isEmpty(),shipping=false;
        String finish=null,ship=null;
        long observed=0,heaviest=0;
        String bottleneck=null;
        long active=lots.stream().mapToLong(l->n(l,"quantity")).sum();
        if(!lots.isEmpty() && active<n(order,"quantity")) {
            blocked=true;reasons.add("在制批次不足开单数，请主管核对补产");
        }
        for(Map<String,Object> s:stages) {
            String code=Objects.toString(s.get("code"),"");
            boolean dispatch=dispatch(order.get("template"),code);
            boolean shipped=SHIPPING.equals(code);
            long id=n(s,"stageId"),remaining=remaining(s,n(order,"quantity"),lots);
            Map<String,Object> h=history.stream().filter(r->code.equals(r.get("code"))).findFirst().orElse(Collections.emptyMap());
            long count=n(h,"samples");
            observed+=count;
            List<Long> ids=new ArrayList<>();
            List<String> gaps=new ArrayList<>();
            long onsite=0;
            for(Map<String,Object> l:lots) if(n(l,"stageId")==id) {
                ids.add(n(l,"lotId"));
                if("WAIT_CHECK".equals(l.get("state")))onsite+=n(l,"quantity");
                if(n(l,"revision")!=n(order,"revision"))gaps.add("旧版在制批次待核");
                if(n(l,"paused")>0 || n(l,"issue")>0 || HELD.contains(l.get("state")))gaps.add("批次 B"+n(l,"lotId")+" 暂停或异常待处理");
            }
            long pending=0;
            LocalDateTime eta=null;
            for(Map<String,Object> b:outside) {
                if(n(b,"attempt")!=n(s,"attempt") || !Objects.equals(b.get("phase"),order.get("phase")))continue;
                if(n(b,"stageId")!=id)continue;
                if(b.get("phase")!=null && (n(b,"revision")!=n(order,"revision") || n(b,"sampleRound")!=n(order,"sampleRound")))continue;
                if(b.get("pending")==null)gaps.add("请外协经办人核对签收差额");
                if(n(b,"pending")<=0)continue;
                pending+=n(b,"pending");
                String expected=(String)b.get("expectedAt");
                if(expected==null || expected.compareTo(asOf)<0)gaps.add("请主管核实外协批次 "+b.get("sourceId")+" 的预计回厂时间");
                else {
                    LocalDateTime d=LocalDateTime.parse(expected.replace(' ','T'));
                    if(eta==null || d.isAfter(eta))eta=d;
                }
            }
            List<Map<String,Object>> scheduled=new ArrayList<>();
            long planned=0,scheduledFromToday=0;
            for(Map<String,Object> b:plans) if(n(b,"stageId")==id && n(b,"applicable")==1) {
                planned+=n(b,"quantity");
                if(b.get("workDay").toString().compareTo(asOf.substring(0,10))>=0) {
                    scheduled.add(b);
                    scheduledFromToday+=n(b,"quantity");
                }
            }
            Map<String,Object> row=map("stageId",id,"code",code,"name",s.get("name"),"attempt",s.get("attempt"),
                "status",s.get("status"),"remaining",order.get("quantity")==null?null:remaining,"planned",planned,
                "scheduledFromToday",scheduledFromToday,
                "lotIds",ids,"outside",pending,"waitMinutes",s.get("waited"),"historyCount",count,
                "historyWaitMinutes",h.get("waitMinutes"),"estimatedDate",null,"reason",null,"dispatch",dispatch);
            result.add(row);
            if(shipped)shipping=true;
            if(dispatch) {row.put("reason","外发交接，随实际回厂工序计算");continue;}
            if(n(s,"unresolved")>0)gaps.add("专检异常或复检未结，请质检员处理");
            if("DONE".equals(s.get("status")) && pending>0)gaps.add("工序虽已完成，仍有在外批次待主管核实");
            if("DONE".equals(s.get("status")) && gaps.isEmpty()) {
                if(!shipped && !blocked && s.get("completedDate")!=null)finish=s.get("completedDate").toString();
                continue;
            }
            if(!"Y".equals(s.get("enabled")))gaps.add("工序已停用，请主管核对路线");
            if(remaining>0) {
                if(scheduledFromToday>Math.min(remaining,n(order,"quantity")))
                    gaps.add("今日及以后已排 "+scheduledFromToday+" 件，超过本轮可排数量，请主管核对已完成部分并调整预约");
                if(EXTERNAL.contains(code) && order.get("phase")!=null && pending+onsite<remaining)
                    gaps.add("尚有未发出批次，待外发后确认回厂时间");
                if(count==0)gaps.add("同路线工序缺少有效完工、签收耗时");
                if(scheduled.isEmpty())gaps.add("请主管确认工序资源、日期及产能");
            }
            if(gaps.isEmpty() && remaining>0 && !blocked) {
                LocalDateTime before=cursor;
                long wait=n(s,"signed")==1?0:Math.max(0,n(h,"waitMinutes")-Math.max(0,n(s,"waited")));
                if(eta!=null)cursor=eta.isAfter(cursor)?eta:cursor;
                else cursor=cursor.plusMinutes(wait);
                double seconds=((Number)h.get("unitSeconds")).doubleValue();
                long needed=(long)Math.ceil(remaining*seconds/60.0);
                row.put("workMinutes",needed);
                LocalDateTime next=allocate(cursor,needed,scheduled,free,gaps);
                if(next!=null) {
                    long elapsed=java.time.Duration.between(before,next).toMinutes();
                    if(elapsed>heaviest) {heaviest=elapsed;bottleneck=Objects.toString(s.get("name"),code);}
                    cursor=next;
                }
            }
            if(!gaps.isEmpty()) {
                String reason=String.join("，",new LinkedHashSet<>(gaps));
                row.put("reason",reason);
                reasons.add(s.get("name")+" · "+reason);
                blocked=true;
            } else if(blocked) row.put("reason","待上游条件核实");
            if(!blocked) {
                String date=cursor.toLocalDate().toString();
                row.put("estimatedDate",date);
                if(shipped)ship=date;else finish=date;
            } else if(!shipped)finish=null;
        }
        if(!shipping && !archived)reasons.add("路线未提供出货工序，请主管核对");
        if(!archived && due==null)reasons.add("承诺交期待开单员核实");
        if(!archived && bottleneck!=null)reasons.add("预计占时最长的工序为"+bottleneck+"，含排队及日历等待");
        boolean late=due!=null && due.compareTo(asOf.substring(0,10))<0;
        String risk=archived?"CLOSED":late?"LATE":due==null?"UNKNOWN":ship==null?
            (finish!=null && finish.compareTo(due)>0?"AT_RISK":"UNKNOWN"):ship.compareTo(due)>0?"AT_RISK":"ON_TRACK";
        if("AT_RISK".equals(risk))reasons.add("预计日期晚于承诺交期，请主管评估调度");
        if("LATE".equals(risk))reasons.add("承诺交期已过，尚未出货");
        return map("asOf",asOf,"scope","工单 "+order.get("id")+" · 生效工序与批次 · 近365天同模板同阶段",
            "sourceRecords",stages.size()+lots.size()+plans.size()+outside.size()+observed,
            "status",archived?"ARCHIVED":ship!=null && finish!=null?"ESTIMATED":"PENDING",
            "finishDate",finish,"shipDate",ship,"committedDate",due,"risk",risk,"reasons",reasons,"stages",result);
    }

    static LocalDateTime allocate(LocalDateTime start,long minutes,List<Map<String,Object>> bookings,
            Map<Long,Map<LocalDate,Long>> free,List<String> gaps) {
        LocalDateTime cursor=start;
        for(Map<String,Object> b:bookings) {
            LocalDate day=LocalDate.parse(b.get("workDay").toString());
            if(day.isBefore(cursor.toLocalDate())) {gaps.add("预约早于上游预计到达，请重新排产");return null;}
            if(day.isAfter(cursor.toLocalDate()))cursor=day.atStartOfDay();
            for(long resource:new long[]{n(b,"resourceId"),n(b,"personId")}) if(resource>0) {
                Long available=free.getOrDefault(resource,Collections.emptyMap()).get(day);
                if(available==null || available<0) {gaps.add("请核实 "+day+" 设备、人员日历与预约负荷");return null;}
            }
            long used=n(b,"minutes");
            if(cursor.plusMinutes(used).isAfter(day.plusDays(1).atStartOfDay())) {
                gaps.add("当日剩余时间不足，请主管调整预约");return null;
            }
            minutes-=used;
            cursor=cursor.plusMinutes(used);
        }
        // Extrapolate only with the last confirmed resource pair, consuming their joint unbooked time.
        Map<String,Object> last=bookings.get(bookings.size()-1);
        long machine=n(last,"resourceId"),person=n(last,"personId");
        while(minutes>0) {
            LocalDate day=cursor.toLocalDate();
            Long available=free.getOrDefault(machine,Collections.emptyMap()).get(day);
            Long labor=person==0?available:free.getOrDefault(person,Collections.emptyMap()).get(day);
            if(available==null || labor==null || available<0 || labor<0) {
                gaps.add("请主管补全 "+day+" 设备及人员日历，核对节假日或超负荷");return null;
            }
            long dayLeft=java.time.Duration.between(cursor,day.plusDays(1).atStartOfDay()).toMinutes();
            long take=Math.min(minutes,Math.min(dayLeft,Math.min(available,labor)));
            free.get(machine).put(day,available-take);
            if(person!=0)free.get(person).put(day,labor-take);
            minutes-=take;
            cursor=minutes==0?cursor.plusMinutes(take):day.plusDays(1).atStartOfDay();
        }
        return cursor;
    }
}
