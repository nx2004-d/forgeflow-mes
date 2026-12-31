package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.After;
import org.junit.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static org.junit.Assert.*;

public class RouteLotExactLookupTest {
    private final ExactJdbc db=new ExactJdbc();
    private final RouteLotService service=new RouteLotService(db,null,null,null);

    private void login(String permission,String... departments) {
        db.departments=Arrays.asList(departments);
        LoginUser user=new LoginUser(7L,1L,new SysUser(),Collections.singleton(permission));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,Collections.emptyList()));
    }
    @After public void logout() {SecurityContextHolder.clearContext();}

    @Test public void serialIsBoundAsBigintAndMatchesDetailWithOnlyPermittedInstructions() {
        login("mes:packaging-qc:work",PACK);
        db.fields.put("serialNo","900719925474099301");
        db.issues.add(map("lotId",31L,"kind","DISPUTE","reason","核对实收","actor",8L));
        Map<String,Object> detail=service.detail(1);
        db.queries=0;
        Map<String,Object> result=service.list(" 900719925474099301 ",null).get(0);
        assertEquals(5,db.queries);
        assertArrayEquals(new Object[]{900719925474099301L,PACK},db.bound);
        assertTrue(db.sql.contains("w.serial_no=?"));
        assertEquals("900719925474099301",result.get("serialNo"));
        assertTrue(db.sql.contains("s.seq_no>0 AND s.workshop_code_snapshot IN (?)"));
        assertEquals(detail,result);
        Map<?,?> instructions=(Map<?,?>)result.get("instructions");
        assertEquals("包装要求",instructions.get("packagingRequirements"));
        assertFalse(instructions.containsKey("platingColor"));
        assertFalse(result.containsKey("planned"));
        assertFalse(result.containsKey("notes"));
    }

    @Test public void receiptAndReplayKeepTheSameDigitsForNewAndLegacyOperationsWithoutRewritingHistory() {
        login("mes:route:manage");
        db.fields.put("serialNo","900719925474099301");
        db.lots.get(0).putAll(map("quantity",1000L,"initialQty",1000L));
        String op=UUID.randomUUID().toString();
        Map<String,Object> request=map("action","RESTART","operationId",op,"expectedVersion",5L,"revision",1L,
            "attemptNo",1L,"stageId",3L,"lotId",31L,"targetStageId",3L,"reason","重新核对实物");
        Map<String,Object> created=service.act(1,request);
        assertEquals("900719925474099301",created.get("serialNo"));
        String expected=RouteLotService.json(created);
        int writes=db.writes;
        assertEquals(expected,RouteLotService.json(service.receipt(1,op)));
        assertEquals(expected,RouteLotService.json(service.act(1,request)));
        Map<String,Object> legacy=new LinkedHashMap<>(created);
        legacy.put("serialNo",900719925474099301L);
        String original=RouteLotService.json(legacy);
        db.movements.get(0).put("result_json",original);
        assertEquals(expected,RouteLotService.json(service.receipt(1,op)));
        assertEquals(expected,RouteLotService.json(service.act(1,request)));
        assertEquals(original,db.movements.get(0).get("result_json"));
        assertEquals(writes,db.writes);
    }

    @Test public void chiefCanScanAnEndedRouteWithoutDepartmentAndCodeStaysText() {
        login("mes:route:manage");
        db.fields.putAll(map("state","COMPLETED","flowStatus","COMPLETED"));
        Map<String,Object> result=service.list(""," 0007-A/01 ").get(0);
        assertArrayEquals(new Object[]{"0007-A/01"},db.bound);
        assertTrue(db.sql.contains("w.workorder_code=?"));
        assertFalse(db.sql.contains("s.workshop_code_snapshot IN"));
        assertFalse(db.sql.contains("f.flow_status='ACTIVE'"));
        assertEquals(service.detail(1),result);
        assertEquals(Collections.emptyList(),result.get("actions"));
    }

    @Test public void departmentApproverCanFindPastStepsButDoesNotGainChiefScope() {
        db.fields.putAll(map("state","COMPLETED","flowStatus","COMPLETED"));
        login("badge:flow:rework:approve",PRINT);
        assertTrue(service.list("123",null).isEmpty());
        assertEquals(3,db.queries);
        login("badge:flow:rework:approve",STAMP);
        Map<String,Object> result=service.list("123",null).get(0);
        assertArrayEquals(new Object[]{123L,STAMP},db.bound);
        assertEquals(service.detail(1),result);
        assertNull(result.get("artworkUrl"));
        assertFalse(result.containsKey("restartReason"));
        assertFalse(((Map<?,?>)result.get("instructions")).containsKey("packagingRequirements"));
    }

    @Test public void wrongMaterialStopsBeforeLotsAndMatchingUnstartedRouteKeepsClaim() {
        login("mes:stamping:produce:iron",STAMP);
        db.spec=OrderFields.json(map("material","铜"));
        assertTrue(service.list("123",null).isEmpty());
        assertEquals(3,db.queries);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->service.detail(1)).getCode());
        assertEquals(6,db.queries);
        db.queries=0;
        db.spec=OrderFields.json(map("material","铁","mouldCount",2));
        db.lots.clear();
        db.fields.put("currentStage",1L);
        db.steps.get(0).put("status","WAIT_RECEIVE");
        Map<String,Object> result=service.list("123",null).get(0);
        assertEquals(4,db.queries);
        assertEquals(Collections.singletonList("CLAIM"),result.get("actions"));
        assertEquals(2,result.get("mouldCount"));
        assertFalse(((Map<?,?>)result.get("instructions")).containsKey("packagingRequirements"));
    }

    @Test public void mouldIntakeUsesAlloyRouteButStillChecksTheAssignedUser() {
        login("mes:mould:intake","FORGEFLOW-N002");
        db.steps.get(0).putAll(map("code",ALLOY,"status","WAIT_RECEIVE"));
        db.fields.putAll(map("currentStage",1L,"mouldUserId",8L));
        db.lots.clear();
        assertTrue(service.list("123",null).isEmpty());
        assertEquals(3,db.queries);
        assertArrayEquals(new Object[]{123L,ALLOY},db.bound);
        db.fields.put("mouldUserId",7L);
        assertEquals(Collections.singletonList("SEND"),service.list("123",null).get(0).get("actions"));
    }

    @Test public void unassignedColorWorkerCannotSeePreloadedInstructions() {
        login("mes:coloring:work",COLOR);
        db.steps.get(0).put("code",COLOR);
        Map<String,Object> result=service.list("123",null).get(0);
        assertEquals(service.detail(1),result);
        assertNull(result.get("artworkUrl"));
        assertFalse(((Map<?,?>)result.get("instructions")).containsKey("notes"));
        assertFalse(result.containsValue("生产要求"));
    }

    @Test public void unrelatedDepartmentAndInvalidSearchStopBeforeLookingUpOrders() {
        login("mes:packaging-qc:work",STAMP);
        assertTrue(service.list("123",null).isEmpty());
        login("mes:route:manage");
        assertTrue(service.list("123","0007").isEmpty());
        assertTrue(service.list("1234567890123456789",null).isEmpty());
        assertTrue(service.list("","  ").isEmpty());
        assertEquals(4,db.queries);
        assertNull(db.sql);
    }

    private static class ExactJdbc extends RouteLotServiceTest.Jdbc {
        int queries;
        String sql;
        Object[] bound;
        final Map<String,Object> fields=map();
        final Map<String,Object> sheet=map("notes","生产要求","platingColor","镀色",
            "accessoryRequirements","配件要求","packagingRequirements","包装要求");

        @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... args) {
            queries++;
            if(sql.startsWith("SELECT result_json")) {
                assertTrue(sql.contains("AND workorder_id=? AND actor=?"));
                assertEquals(1L,args[1]);
                assertEquals(7L,args[2]);
                return Collections.singletonList(type.cast(movements.get(0).get("result_json")));
            }
            return super.queryForList(sql,type,args);
        }
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            queries++;
            List<Map<String,Object>> rows=super.queryForList(sql,args);
            if(sql.startsWith("SELECT e.workorder_id")) {
                assertTrue(sql.contains("CAST(w.serial_no AS CHAR) serialNo"));
                Map<String,Object> order=rows.get(0);
                order.putAll(fields);
                if(sql.contains("w.serial_no=?") || sql.contains("w.workorder_code=?")) {
                    this.sql=sql;
                    bound=args;
                    assertTrue(sql.contains("a.status='READY'"));
                    assertTrue(sql.contains("f.template_version='explicit-v1'"));
                    assertTrue(sql.endsWith("ORDER BY f.updated_at DESC,e.workorder_id DESC"));
                    assertTrue(sql.contains("m.workorder_id=e.workorder_id AND m.phase=e.phase"));
                    assertTrue(sql.contains("s.attempt_no=m.attempt_no"));
                    assertTrue(sql.contains("w.production_instructions"));
                    order.putAll(sheet);
                    order.put("planned",1000L);
                }
            }
            return rows;
        }
        @Override public Map<String,Object> queryForMap(String sql,Object... args) {
            queries++;
            assertTrue(sql.contains("production_instructions"));
            return sheet;
        }
        @Override public <T> T queryForObject(String sql,Class<T> type,Object... args) {
            queries++;
            return super.queryForObject(sql,type,args);
        }
    }
}
