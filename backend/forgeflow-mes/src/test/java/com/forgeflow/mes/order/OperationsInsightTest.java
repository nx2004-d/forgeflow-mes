package com.forgeflow.mes.order;

import org.junit.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static org.junit.Assert.*;

public class OperationsInsightTest {
    private static final String NOW="2026-12-30 08:00:00";
    private static final LocalDate DAY=LocalDate.of(2026,12,30);
    private static Map<String,Object> order() {
        return map("id",1,"template","explicit-v1","phase","BULK","revision",3,"sampleRound",0,
            "currentStage",7,"quantity",100,"flowStatus","ACTIVE","committedDate","2027-01-01");
    }
    private static Map<String,Object> step(int id,String code) {
        return map("stageId",id,"seq",id,"code",code,"status",id==7?"IN_PROGRESS":"BLOCKED","enabled","Y",
            "attempt",1,"name",code,"signed",id==7?1:0);
    }
    private static Map<String,Object> plan(int id,int days,int minutes) {
        return map("stageId",id,"applicable",1,"quantity",100,"minutes",minutes,"resourceId",21,
            "personId",22,"workDay",DAY.plusDays(days).toString());
    }
    private static Map<String,Object> duration(String code) {
        return map("code",code,"samples",2,"waitMinutes",30,"unitSeconds",60);
    }
    private static Map<Long,Map<LocalDate,Long>> capacity() {
        Map<Long,Map<LocalDate,Long>> result=new HashMap<>();
        for(long id:new long[]{21L,22L}) {
            Map<LocalDate,Long> days=new HashMap<>();
            days.put(DAY,id==21?120L:10L);
            days.put(DAY.plusDays(1),0L);
            days.put(DAY.plusDays(2),100L);
            days.put(DAY.plusDays(3),100L);
            result.put(id,days);
        }
        return result;
    }
    private static Map<String,Object> project(Map<String,Object> order,Map<Long,Map<LocalDate,Long>> days,
            List<Map<String,Object>> lots,List<Map<String,Object>> batches,String code) {
        return OperationsForecast.calculate(NOW,order,Arrays.asList(step(7,code),step(8,"FORGEFLOW-N021")),lots,
            Arrays.asList(plan(7,0,30),plan(8,3,100)),Arrays.asList(duration(code),duration("FORGEFLOW-N021")),batches,days);
    }

    @Test public void holidayAndSharedOperatorDelayShipmentWithoutMovingCommitment() {
        Map<String,Object> original=order();
        Map<Long,Map<LocalDate,Long>> days=capacity();
        Map<String,Object> result=project(original,days,Collections.emptyList(),Collections.emptyList(),"FORGEFLOW-N005");
        assertEquals("ESTIMATED",result.get("status"));
        assertEquals("2027-01-01",result.get("finishDate"));
        assertEquals("2027-01-02",result.get("shipDate"));
        assertEquals("AT_RISK",result.get("risk"));
        assertEquals("2027-01-01",original.get("committedDate"));
        assertEquals(Long.valueOf(0),days.get(22L).get(DAY));
        assertEquals(Long.valueOf(40),days.get(21L).get(DAY.plusDays(2)));
    }

    @Test public void unknownReceiptOrUnregisteredBomBlocksDatesButDoesNotChangeTheCommitment() {
        for(String field:Arrays.asList("unconfirmedMaterial","missingBom","shortages")) {
            Map<String,Object> current=order();
            current.put(field,1L);
            Map<String,Object> result=project(current,capacity(),Collections.emptyList(),Collections.emptyList(),"FORGEFLOW-N005");
            assertEquals("PENDING",result.get("status"));
            assertNull(result.get("shipDate"));
            assertNull(result.get("finishDate"));
            assertEquals("2027-01-01",result.get("committedDate"));
            assertTrue(result.get("reasons").toString().contains(
                "missingBom".equals(field)?"物料清单":"unconfirmedMaterial".equals(field)?"材料实收":"缺料"));
            current.put(field,0L);
            assertEquals("ESTIMATED",project(current,capacity(),Collections.emptyList(),Collections.emptyList(),"FORGEFLOW-N005").get("status"));
        }
    }

    @Test public void splitBookingsRespectCurrentBalanceAndIgnorePastOrSupersededCapacity() {
        List<Map<String,Object>> steps=Arrays.asList(step(7,"FORGEFLOW-N005"),step(8,"FORGEFLOW-N021"));
        List<Map<String,Object>> lines=Arrays.asList(
            map("stageId",7,"seq",7,"lotId",31,"revision",3,"state","PASS","quantity",60),
            map("stageId",7,"seq",7,"lotId",32,"revision",3,"state","WAIT_CHECK","quantity",40));
        Map<String,Object> today=plan(7,0,20),next=plan(7,2,20),old=plan(7,0,99);
        today.put("quantity",20);
        next.put("quantity",20);
        old.put("applicable",0);
        List<Map<String,Object>> plans=Arrays.asList(plan(7,-1,100),old,today,next,plan(8,3,100));
        List<Map<String,Object>> history=Arrays.asList(duration("FORGEFLOW-N005"),duration("FORGEFLOW-N021"));
        Map<String,Object> result=OperationsForecast.calculate(NOW,order(),steps,lines,plans,history,Collections.emptyList(),capacity());
        Map<?,?> first=(Map<?,?>)((List<?>)result.get("stages")).get(0);
        assertEquals(40L,first.get("remaining"));
        assertEquals(140L,first.get("planned"));
        assertEquals(40L,first.get("scheduledFromToday"));
        assertEquals("ESTIMATED",result.get("status"));
        next.put("quantity",21);
        result=OperationsForecast.calculate(NOW,order(),steps,lines,plans,history,Collections.emptyList(),capacity());
        assertNull(result.get("shipDate"));
        assertNull(result.get("finishDate"));
        assertTrue(result.get("reasons").toString().contains("今日及以后已排 41 件"));
        lines.get(0).put("quantity",59);
        lines.get(1).put("quantity",41);
        lines.get(1).put("state","REPAIRING");
        assertEquals(41,OperationsForecast.remaining(steps.get(0),100,lines));
        assertNull(OperationsForecast.calculate(NOW,order(),steps,lines,plans,history,Collections.emptyList(),capacity()).get("shipDate"));
        assertTrue(OperationsForecast.dispatch("explicit-v1","FORGEFLOW-N016"));
        assertFalse(OperationsForecast.dispatch("multi-v1","FORGEFLOW-N016"));
    }

    @Test public void unknownCalendarAndUnresolvedDefectsDoNotYieldDates() {
        Map<Long,Map<LocalDate,Long>> days=capacity();
        days.get(22L).remove(DAY.plusDays(1));
        assertNull(project(order(),days,Collections.emptyList(),Collections.emptyList(),"FORGEFLOW-N005").get("shipDate"));
        List<Map<String,Object>> lots=Arrays.asList(
            map("stageId",7,"seq",7,"lotId",31,"revision",3,"state","PASS","quantity",100),
            map("stageId",7,"seq",7,"lotId",32,"revision",3,"state","DEFECT","quantity",5));
        Map<String,Object> result=project(order(),capacity(),lots,Collections.emptyList(),"FORGEFLOW-N009");
        assertNull(result.get("finishDate"));
        assertTrue(result.get("reasons").toString().contains("B32"));
        assertEquals(5,OperationsForecast.remaining(step(7,"FORGEFLOW-N009"),100,lots));
    }

    @Test public void externalReturnRequiresCurrentAttemptAndDate() {
        List<Map<String,Object>> lots=Collections.singletonList(map("stageId",7,"seq",7,"lotId",50,"revision",3,
            "state","OUTSIDE","quantity",100));
        Map<String,Object> b=map("stageId",7,"attempt",1,"sourceId",50,"pending",100,"phase","BULK","revision",3,"sampleRound",0);
        List<Map<String,Object>> batches=Collections.singletonList(b);
        assertNull(project(order(),capacity(),lots,batches,"FORGEFLOW-N017").get("shipDate"));
        b.put("expectedAt","2026-12-30 09:00:00");
        assertEquals("ESTIMATED",project(order(),capacity(),lots,batches,"FORGEFLOW-N017").get("status"));
        b.put("attempt",2);
        assertNull(project(order(),capacity(),lots,batches,"FORGEFLOW-N017").get("shipDate"));
        b.put("attempt",1);b.put("expectedAt","2027-01-01 09:00:00");
        assertTrue(project(order(),capacity(),lots,batches,"FORGEFLOW-N017").get("reasons").toString().contains("早于上游"));
    }

    @Test public void sampleOrMissingHistoryIsNeverExtrapolatedAsBulk() {
        Map<String,Object> sample=order();sample.put("phase","SAMPLE");
        assertNull(project(sample,capacity(),Collections.emptyList(),Collections.emptyList(),"FORGEFLOW-N005").get("shipDate"));
        Map<String,Object> result=OperationsForecast.calculate(NOW,order(),Collections.singletonList(step(7,"FORGEFLOW-N005")),
            Collections.emptyList(),Collections.singletonList(plan(7,0,30)),Collections.emptyList(),Collections.emptyList(),capacity());
        assertNull(result.get("finishDate"));
        assertTrue(result.get("reasons").toString().contains("耗时"));
    }

    @Test public void rechecksAndOpenOrdersNeverInflateFirstPassOrOnTimeResults() {
        Map<String,Object> first=map("kind","PLATING","source","LOT","supplier","A","round",1,
            "sentAt","2026-12-29 01:00:00","dueAt","2026-12-29 04:00:00","expectedAt","2026-12-30 04:00:00",
            "receivedAt","2026-12-29 05:00:00","sent",100,"received",100,"pending",0,"inspected",100,
            "passed",90,"reworked",6,"undecided",4,"rejected",10,"supplierFault",6);
        Map<String,Object> repeat=map("kind","PLATING","source","LOT","supplier","A","round",2,
            "sentAt","2026-12-29 06:00:00","receivedAt","2026-12-29 09:00:00","sent",6,"received",4,"pending",2,
            "rechecked",4,"recheckPassed",4);
        OperationsOutsourcing.calculate(first,NOW);
        OperationsOutsourcing.calculate(repeat,NOW);
        Map<String,Object> report=OperationsOutsourcing.summarize(Arrays.asList(first,repeat),"test",NOW);
        Map<?,?> group=(Map<?,?>)((List<?>)report.get("summary")).get(0);
        assertEquals(1L,group.get("dated"));
        assertEquals(new BigDecimal("0.0"),group.get("onTimeRate"));
        assertEquals(new BigDecimal("90.0"),group.get("firstPassRate"));
        assertEquals(new BigDecimal("6.3"),group.get("reworkRate"));
        assertEquals(96L,group.get("reworkBase"));
        assertEquals(2L,group.get("pending"));
        assertEquals(new BigDecimal("4.00"),group.get("avgHours"));
        assertEquals(4L,group.get("unknownFault"));
        assertEquals(4L,group.get("rechecked"));
    }

    @Test public void onlyOverdueTruthfulReceiptsEnterTheDenominator() {
        List<Map<String,Object>> batches=new ArrayList<>();
        for(String time:Arrays.asList("2026-12-28 09:00:00","2026-12-30 09:00:00",
                "2026-12-29 09:00:00",null,"2026-12-29 15:00:00")) {
            Map<String,Object> b=map("source","LOT","kind","ALLOY","sent",20,"received",time==null?0:10,
                "pending",time==null?20:10,"sentAt","2026-12-29 08:00:00","receivedAt",time,
                "dueAt",batches.size()==4?"2026-12-31 13:00:00":"2026-12-29 17:00:00");
            OperationsOutsourcing.calculate(b,NOW);
            batches.add(b);
        }
        assertNull(batches.get(0).get("onTime"));
        assertNull(batches.get(1).get("onTime"));
        assertEquals(Boolean.FALSE,batches.get(2).get("onTime"));
        assertEquals(Boolean.FALSE,batches.get(3).get("onTime"));
        assertEquals(Boolean.TRUE,batches.get(4).get("notYetDue"));
        Map<?,?> group=(Map<?,?>)((List<?>)OperationsOutsourcing.summarize(batches,"test",NOW).get("summary")).get(0);
        assertEquals(2L,group.get("dated"));
        assertEquals(0L,group.get("onTime"));
    }

    @Test public void reviewMustStillReferToTheSameOpenFindingsEvenWhenCountDoesNotChange() {
        Map<String,Object> raw=map("source","LOT","orderId",7,"sourceId",9,"attempt",1,"round",1,
            "sent",20,"received",20,"pending",0,"inspected",20,"passed",15,"rejected",5,
            "reviewFacts","[\"12:2\",null,\"7:3\"]");
        Map<String,Object> before=new HashMap<>(raw);
        OperationsOutsourcing.calculate(before,NOW);
        String basis=(String)before.get("reviewBasis");
        assertNotNull(basis);
        assertFalse(before.containsKey("reviewFacts"));
        raw.put("reviewId",1);raw.put("reviewedBase",5);raw.put("reviewedTransport",5);
        raw.put("storedBasis",basis);
        raw.put("reviewFacts","[\"7:3\",\"12:2\",null]");
        Map<String,Object> same=new HashMap<>(raw);
        OperationsOutsourcing.calculate(same,NOW);
        assertEquals(5L,same.get("transportDifference"));
        assertEquals(0L,same.get("unknownFault"));
        for(String other:Arrays.asList("[\"17:3\",\"12:2\"]","[\"7:2\",\"12:3\"]","[\"7:2\"]",null)) {
            Map<String,Object> changed=new HashMap<>(raw);
            if(other==null)changed.remove("storedBasis"); else changed.put("reviewFacts",other);
            OperationsOutsourcing.calculate(changed,NOW);
            assertEquals(Boolean.TRUE,changed.get("reviewStale"));
            assertFalse(changed.containsKey("reviewedTransport"));
            assertFalse(changed.containsKey("transportDifference"));
            assertFalse(changed.containsKey("storedBasis"));
            assertEquals(5L,changed.get("unknownFault"));
        }
    }

    @Test public void shortageReviewSeparatesTransportFromUnprovenSupplierResponsibility() {
        Map<String,Object> b=map("source","PLATING","round",1,"sent",20,"received",15,"pending",0,"reviewId",1,
            "reviewedBase",5,"reviewedTransport",2,"reviewedInternal",1,"shortageFacts","[\"9:5\"]");
        Map<String,Object> before=new HashMap<>(b);
        OperationsOutsourcing.calculate(before,NOW);
        b.put("storedBasis",before.get("reviewBasis"));
        OperationsOutsourcing.calculate(b,NOW);
        assertNull(b.get("onTime"));
        assertNull(b.get("cycleSeconds"));
        assertNull(b.get("passed"));
        assertEquals(2L,b.get("transportDifference"));
        assertEquals(1L,b.get("internalFault"));
        assertEquals(2L,b.get("unknownFault"));
        assertEquals(0L,b.get("supplierFault"));
    }
}
