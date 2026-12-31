package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static org.junit.Assert.*;

public class RouteLotServiceTest {
    private final Jdbc db=new Jdbc();
    private final RouteLotService service=new RouteLotService(db,null,null,null);
    private final Map<String,Object> request=map("action","RESTART","operationId",UUID.randomUUID().toString(),
        "expectedVersion",5L,"revision",1L,"attemptNo",1L,"stageId",3L,"lotId",31L,"targetStageId",3L,"reason","重新核对实物");

    @Before public void login() {
        login(7L,"mes:route:manage");
    }
    private void login(long id,String permission) {
        LoginUser user=new LoginUser(id,1L,new SysUser(),Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Collections.emptyList()));
    }
    @After public void logout() { SecurityContextHolder.clearContext(); }

    @Test public void historyExplainsActualFlowWithoutReopeningProduction() {
        db.lots.get(0).put("state","PACKED");
        for(String[] status:new String[][]{{"CLOSED","已关单"},{"SHIPPED","已发货"},
                {"WAIT_CLOSE","等待关单"},{"CANCELED","已取消"},{"ON_HOLD","已暂停"}}) {
            db.flow=status[0];
            Map<String,Object> order=service.detail(1);
            assertTrue(order.get("reason").toString().contains(status[1]));
            assertEquals(Collections.emptyList(),order.get("actions"));
            Map<?,?> lot=(Map<?,?>)((List<?>)order.get("lots")).get(0);
            assertTrue(lot.get("reason").toString().contains("箱单"));
        }
        db.steps.get(2).put("status","SAMPLE_HOLD");
        assertTrue(service.detail(1).get("reason").toString().contains("开单员放行"));
        assertEquals(0,db.writes);
    }

    @Test public void allSourcesMustHaveReachedRestartTargetBeforeAnyWrite() {
        db.lots.add(lot(11,1,STAMP,400));
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->service.act(1,request)).getCode());
        assertEquals(0,db.writes);
        Map<String,Object> order=service.detail(1);
        assertEquals(1000L,order.get("restartQuantity"));
        assertEquals(Arrays.asList(map("stageId",1L,"quantity",400L),map("stageId",3L,"quantity",600L)),order.get("restartSources"));
        assertEquals(Collections.singletonList(1L),order.get("restartTargetStageIds"));
        assertTrue(order.get("restartReason").toString().contains("冲压"));
        request.put("targetStageId",1L);
        assertEquals(1000L,service.act(1,request).get("quantity"));
        assertEquals(1L,db.repairStage);
    }

    @Test public void sameStageRestartCountsOnlyPassAndReplaysOriginalReceiptOnce() {
        db.lots.add(lot(32,3,PACK,400));
        Map<String,Object> loss=lot(33,3,PACK,10);
        loss.put("state","LOSS");
        db.lots.add(loss);
        Map<String,Object> before=service.detail(1);
        assertEquals(Arrays.asList(1L,3L),before.get("restartTargetStageIds"));
        assertEquals(Collections.singletonList(map("stageId",3L,"quantity",1000L)),before.get("restartSources"));
        Map<String,Object> result=service.act(1,request);
        assertEquals(1000L,result.get("quantity"));
        assertEquals(3L,db.repairStage);
        assertEquals(Arrays.asList(31L,32L),db.consumed);
        int writes=db.writes;
        assertEquals(1000L,number(service.act(1,request).get("quantity")));
        assertEquals(writes,db.writes);
        assertEquals(1,db.movements.size());
    }

    @Test public void pausedUnsettledAndOutstandingLotsBlockRestart() {
        Map<String,Object> other=lot(11,1,STAMP,400);
        db.lots.add(other);
        request.put("targetStageId",1L);
        other.put("pausedAt","now");
        assertThrows(ServiceException.class,()->service.act(1,request));
        other.remove("pausedAt");
        other.put("state","OUTSIDE");
        assertThrows(ServiceException.class,()->service.act(1,request));
        other.put("state","PASS");
        db.issues.add(map("lotId",11L,"kind","PARTIAL"));
        assertThrows(ServiceException.class,()->service.act(1,request));
        assertEquals(0,db.writes);
    }

    @Test public void makeupUsesApprovedDispatchAndOriginalPrinterForOnlyTheShortfall() {
        db.steps=Arrays.asList(step(1,"FORGEFLOW-N016","送印"),step(2,PRINT,"印刷"),step(3,PACK,"包装"));
        db.spec=OrderFields.json(map("printOperator","原加工方"));
        db.lots.get(0).put("quantity",998L);
        Map<String,Object> loss=lot(32,3,PACK,2);
        loss.put("state","LOSS");
        db.lots.add(loss);
        request.put("action","MAKEUP");
        request.put("quantity",2);
        assertEquals(Collections.singletonList(1L),service.detail(1).get("makeupTargetStageIds"));
        assertThrows(ServiceException.class,()->service.act(1,request));
        request.put("targetStageId",1L);
        request.put("quantity",3);
        assertThrows(ServiceException.class,()->service.act(1,request));
        assertEquals(0,db.writes);
        request.put("quantity",2);
        service.act(1,request);
        assertEquals("MAKEUP",db.inserted.get(0).get("state"));
        assertEquals(1L,db.repairStage);

        Map<String,Object> extra=lot(50,1,"FORGEFLOW-N016",2);
        extra.put("state","MAKEUP");
        db.lots.add(extra);
        db.movements.clear();
        db.departments=Collections.singletonList(PRINT);
        login(8L,"mes:route:inspect");
        request.putAll(map("action","SEND","stageId",1L,"lotId",50L,"operationId",UUID.randomUUID().toString()));
        request.remove("targetStageId");
        service.act(1,request);
        assertEquals("OUTSIDE",db.inserted.get(1).get("state"));
        assertEquals(2L,db.repairStage);
        assertEquals(2L,db.inserted.get(1).get("quantity"));
        assertEquals("原加工方",db.inserted.get(1).get("supplier"));
    }

    @Test public void firstReceiptMayIncreaseOrDecreaseWithinUnprocessedBalanceOnly() {
        firstColorReceipt(10,20,95);
        Map<String,Object> order=service.detail(1);
        Map<?,?> difference=(Map<?,?>)((List<?>)order.get("issues")).get(0);
        assertEquals(70L,difference.get("correctionMin"));
        assertEquals(100L,difference.get("correctionMax"));
        assertEquals(90L,difference.get("receivedQuantity"));
        Map<String,Object> result=service.act(1,request);
        assertEquals(95L,result.get("receivedQuantity"));
        assertEquals(5L,result.get("differenceQuantity"));
        assertEquals(Arrays.asList("WORKING","DIFFERENCE"),states());
        assertEquals(5L,db.inserted.get(0).get("quantity"));
        assertEquals(5L,db.inserted.get(1).get("quantity"));
        assertEquals(8L,db.inserted.get(0).get("ownerId"));
        int writes=db.writes;
        assertEquals(95L,number(service.act(1,request).get("receivedQuantity")));
        assertEquals(writes,db.writes);
    }

    @Test public void downwardCorrectionKeepsProcessedQuantityAndRestoresMissingBalance() {
        firstColorReceipt(10,20,69);
        assertThrows(ServiceException.class,()->service.act(1,request));
        assertEquals(0,db.writes);
        db.issues.get(1).put("quantity",80);
        service.act(1,request);
        assertEquals(Arrays.asList(31L,32L),db.consumed);
        assertEquals(Collections.singletonList("DIFFERENCE"),states());
        assertEquals(20L,db.inserted.get(0).get("quantity"));
    }

    @Test public void fullReceiptMayBeCorrectedByAssignedWorkerOnlyBeforeConsumption() {
        firstColorReceipt(0,25,95);
        login(8L,"mes:coloring:work");
        db.issues.clear();
        request.put("action","CORRECT");
        request.remove("issueId");
        request.put("quantity",74);
        assertThrows(ServiceException.class,()->service.act(1,request));
        request.put("quantity",101);
        assertThrows(ServiceException.class,()->service.act(1,request));
        request.put("quantity",95);
        login(9L,"mes:coloring:work");
        assertThrows(ServiceException.class,()->service.act(1,request));
        assertEquals(0,db.writes);
        login(8L,"mes:coloring:work");
        service.act(1,request);
        assertTrue(db.inserted.isEmpty());
        assertTrue(db.consumed.isEmpty());
    }

    @Test public void pausingReleasedColorSampleKeepsNextStageAndDoesNotReopenCustomerReview() {
        Jdbc staged=new Jdbc() {
            @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
                if(sql.startsWith("SELECT request_hash")) return movements.stream()
                    .filter(row->args[0].equals(row.get("op"))).collect(java.util.stream.Collectors.toList());
                List<Map<String,Object>> result=super.queryForList(sql,args);
                if(sql.contains("FROM mes_order_execution")) result.get(0).putAll(map("phase","SAMPLE","sampleRound",2L,
                    "artworkId",88L,"firstProduction",1L,"requiredQty",5L,"currentStage",2L));
                return result;
            }
            @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
                if(sql.contains("FROM mes_sample_checkpoint")) {
                    assertTrue(sql.contains("status='RELEASED' AND released_by IS NOT NULL"));
                    assertArrayEquals(new Object[]{1L,1L,1L,2L,88L},args);
                    return type.cast(true);
                }
                return super.queryForObject(sql,type,args);
            }
            @Override public int update(String sql,Object... args) {
                assertFalse(sql.startsWith("UPDATE badge_order_stage"));
                if(sql.startsWith("UPDATE badge_order_flow SET current_stage_id=")) assertEquals(2L,args[0]);
                if(sql.startsWith("UPDATE mes_route_lot SET paused_at=NOW()"))
                    lots.get(0).putAll(map("pausedAt","now","pausedBy",args[0]));
                if(sql.startsWith("UPDATE mes_route_lot SET paused_seconds=")) lots.get(0).remove("pausedAt");
                int count=super.update(sql,args);
                if(sql.startsWith("INSERT INTO mes_route_movement(")) movements.get(movements.size()-1).put("op",args[0]);
                return count;
            }
        };
        staged.departments=Collections.singletonList(COLOR_QC);
        staged.steps=Arrays.asList(step(1,COLOR_QC,"上色品检"),step(2,"FORGEFLOW-N016","送印"),step(3,PRINT,"印刷品检"));
        staged.steps.get(0).put("status","DONE");
        staged.steps.get(1).put("status","WAIT_RECEIVE");
        staged.steps.get(2).put("status","BLOCKED");
        staged.spec=OrderFields.json(map("confirmation","STAGED","printOperator","原印刷人"));
        staged.lots.set(0,lot(31,1,COLOR_QC,5));
        staged.lots.get(0).put("ownerId",8L);
        login(8L,"mes:route:inspect");
        RouteLotService lots=new RouteLotService(staged,null,null,null);
        for(String action:Arrays.asList("PAUSE","RESUME")) {
            Map<String,Object> body=map("action",action,"operationId",UUID.randomUUID().toString(),"expectedVersion",5L+staged.movements.size(),
                "revision",1L,"attemptNo",1L,"stageId",1L,"lotId",31L,"reason","核对已放行上色样品");
            Map<String,Object> result=lots.act(1,body);
            int writes=staged.writes;
            assertEquals(result.get("operationId"),lots.act(1,body).get("operationId"));
            assertEquals(writes,staged.writes);
            assertEquals("PAUSE".equals(action),staged.lots.get(0).get("pausedAt")!=null);
        }
        assertEquals(2,staged.movements.size());
        assertTrue(staged.consumed.isEmpty());
        assertTrue(staged.inserted.isEmpty());
    }

    private List<Object> states() {
        List<Object> result=new ArrayList<>();
        for(Map<String,Object> row:db.inserted) result.add(row.get("state"));
        return result;
    }
    private void firstColorReceipt(long missing,long working,long corrected) {
        db.steps=Arrays.asList(step(1,COLOR,"上色"),step(2,COLOR_QC,"上色品检"),step(3,PACK,"包装"));
        db.departments=Collections.singletonList(COLOR);
        db.lots.clear();
        if(missing>0) {
            db.lots.add(lot(31,1,COLOR,missing));
            db.issues.add(map("lotId",31L,"issueId",6L,"kind","DIFFERENCE","quantity",missing,"actor",8L));
        }
        db.lots.add(lot(32,1,COLOR,working));
        for(Map<String,Object> row:db.lots) row.putAll(map("state",row.get("lotId").equals(31L)?"DIFFERENCE":"WORKING",
            "parentId",30L,"sourceQty",100L,"directReceipt",1,"ownerId",8L));
        long lot=missing==0?32L:31L;
        db.issues.add(map("lotId",lot,"issueId",7L,"kind","CORRECT","quantity",corrected,"actor",8L));
        request.putAll(map("action","APPROVE","stageId",1L,"lotId",lot,"issueId",7L));
        request.remove("targetStageId");
    }

    private static Map<String,Object> lot(long id,long stage,String code,long count) {
        return map("lotId",id,"stageId",stage,"code",code,"quantity",count,"initialQty",count,"roundNo",1,
            "state","PASS","attemptNo",1L);
    }
    private static Map<String,Object> step(long id,String code,String name) {
        return map("stageId",id,"seq",id,"code",code,"name",name,"enabled","Y","status","IN_PROGRESS","attemptNo",1L);
    }
    static class Jdbc extends JdbcTemplate {
        String flow="ACTIVE";
        List<Map<String,Object>> steps=Arrays.asList(step(1,STAMP,"冲压"),step(2,PLATE,"电镀"),step(3,PACK,"包装"));
        String spec="{}";
        List<String> departments=Collections.emptyList();
        final List<Map<String,Object>> inserted=new ArrayList<>();
        final List<Map<String,Object>> lots=new ArrayList<>(Collections.singletonList(lot(31,3,PACK,600)));
        final List<Map<String,Object>> issues=new ArrayList<>(),movements=new ArrayList<>();
        final List<Long> consumed=new ArrayList<>();
        int writes;
        long repairStage;
        @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... args) {
            if(sql.contains("badge_user_department")) {
                List<T> codes=new ArrayList<>();
                for(String c:departments) codes.add(type.cast(c));
                return codes;
            }
            if(sql.contains("action='ASSIGN'")) return Collections.singletonList(type.cast(8L));
            throw new AssertionError(sql);
        }
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            if(sql.startsWith("SELECT flow_id")) return Collections.singletonList(map("flow_id",1L));
            if(sql.contains("FROM mes_order_execution")) return Collections.singletonList(map("workorderId",1L,"serialNo","123",
                "spec_json",spec,"requiredQty",1000L,"version",5L+movements.size(),"revision",1L,"phase","BULK",
                "flowStatus",flow,"state","ACTIVE","currentStage",3L));
            if(sql.startsWith("SELECT s.stage_id")) return forOrder(steps);
            if(sql.startsWith("SELECT l.lot_id")) return forOrder(lots);
            if(sql.contains("FROM mes_route_issue")) return forOrder(issues);
            if(sql.startsWith("SELECT request_hash")) return movements;
            throw new AssertionError(sql);
        }
        private List<Map<String,Object>> forOrder(List<Map<String,Object>> rows) {
            List<Map<String,Object>> result=new ArrayList<>();
            for(Map<String,Object> row:rows) {
                Map<String,Object> copy=new LinkedHashMap<>(row);
                copy.put("routeOrderId",1L);
                result.add(copy);
            }
            return result;
        }
        @Override public Map<String,Object> queryForMap(String sql,Object... args) {
            if(sql.contains("production_instructions")) return map();
            throw new AssertionError(sql);
        }
        @Override public <T> T queryForObject(String sql,Class<T> type) {
            if(sql.contains("LAST_INSERT_ID()")) return type.cast(50L);
            throw new AssertionError(sql);
        }
        @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
            if(sql.contains("SUM(m.quantity)")) return type.cast(1000L);
            if(sql.contains("nick_name FROM sys_user")) return type.cast("合成人员");
            throw new AssertionError(sql);
        }
        @Override public int update(String sql,Object... args) {
            writes++;
            if(sql.startsWith("UPDATE mes_route_lot SET quantity=quantity-")) consumed.add(number(args[1]));
            if(sql.startsWith("INSERT INTO mes_route_lot(")) {
                repairStage=number(args[2]);
                inserted.add(map("state",args[8],"quantity",args[10],"ownerId",args[12],"supplier",args[13]));
            }
            if(sql.startsWith("INSERT INTO mes_route_movement(")) movements.add(map("request_hash",args[1],"result_json",args[12]));
            return 1;
        }
    }

    @Test public void inboxReadsTwoPagesInStableOrderWithoutPerOrderQueriesOrExtraAccess() {
        QueueJdbc queue=new QueueJdbc();
        queue.departments=Collections.singletonList(PACK);
        login(8L,"mes:packaging-qc:work");
        RouteLotService list=new RouteLotService(queue,null,null,null);
        List<Map<String,Object>> orders=list.list("",null);
        assertEquals(107,orders.size());
        assertEquals(12,queue.queries);
        assertEquals(109L,orders.get(0).get("workorderId"));
        assertEquals(106L,orders.get(1).get("workorderId"));
        assertEquals(1L,orders.get(106).get("workorderId"));
        assertEquals(107,orders.stream().map(row->row.get("workorderId")).distinct().count());
        Map<String,Object> exact=list.list("109",null).get(0);
        assertEquals(16,queue.queries);
        assertEquals(exact.get("totals"),orders.get(0).get("totals"));
        assertEquals(exact.get("lots"),orders.get(0).get("lots"));
        assertTrue(list.list("108",null).isEmpty());
        assertEquals(18,queue.queries);
        Map<Long,Set<Long>> receivable=RouteLotService.receivableLotIds(queue,Arrays.asList(109L,108L,107L,109L));
        assertEquals(Collections.singletonMap(109L,Collections.singleton(1090L)),receivable);
        login(8L,"mes:sales:work");
        assertTrue(RouteLotService.receivableLotIds(queue,Collections.singleton(109L)).isEmpty());
    }

    private static class QueueJdbc extends Jdbc {
        int queries;
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            queries++;
            List<Map<String,Object>> result=new ArrayList<>();
            if(sql.contains("f.updated_at sortAt")) {
                assertEquals(PACK,args[0]);
                assertTrue(sql.contains("ORDER BY f.updated_at DESC,e.workorder_id DESC LIMIT 100"));
                long start=args.length==1?109:number(args[3])-1;
                if(start!=109) assertEquals(9,start);
                for(long id=start;id>0 && result.size()<100;id--) result.add(map("workorderId",id,"sortAt","same-time"));
                return result;
            }
            boolean exact=sql.contains("w.serial_no=?");
            if(exact) {
                assertEquals(2,args.length);
                assertEquals(PACK,args[1]);
                args=new Object[]{args[0]};
            }
            assertTrue(args.length<=100);
            for(Object arg:args) {
                long id=number(arg);
                if(sql.startsWith("SELECT e.workorder_id")) {
                    result.add(map("workorderId",id,"serialNo",Long.toString(id),"spec_json","{}","requiredQty",1000L,
                        "version",5L,"revision",1L,"phase","BULK","flowStatus","ACTIVE","state","ACTIVE","currentStage",id));
                    if(exact) result.get(result.size()-1).put("planned",1000L);
                }
                else if(sql.startsWith("SELECT s.stage_id")) {
                    Map<String,Object> step=step(id,id==108?STAMP:PACK,"工序");
                    step.put("routeOrderId",id);
                    result.add(step);
                } else if(id==108) throw new AssertionError("未授权工单仍在读取明细 "+sql);
                else if(sql.startsWith("SELECT l.lot_id")) {
                    Map<String,Object> lot=lot(id*10,id,id==108?STAMP:PACK,1000);
                    lot.put("routeOrderId",id);
                    lot.put("state","HANDOVER");
                    if(id==107) lot.put("pausedAt","now");
                    result.add(lot);
                } else if(sql.startsWith("SELECT t.workorder_id")) result.add(map("workorder_id",id,"planned",1000));
                else if(!sql.contains("FROM mes_route_issue")) throw new AssertionError(sql);
            }
            return result;
        }
    }
}
