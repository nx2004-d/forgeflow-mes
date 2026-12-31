package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import java.math.BigDecimal;
import java.util.*;
import org.junit.After;
import org.junit.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static com.forgeflow.mes.order.OperationsCostVariance.*;
import static org.junit.Assert.*;

public class OperationsCostTest {
    private static final String OP="dedbc947-e4dd-40cd-a6d1-7608db9a7c43";

    private static Map<String,Object> order() {
        return map("items",2,"missingBom",0,"knownMaterial","10.00","materialCost","10.00",
            "scopeQty","20","revision",1,"phase","BULK","sampleRound",0);
    }

    private static Map<String,Object> budget() {
        Map<String,Object> amounts=new LinkedHashMap<>();
        for(String kind:KINDS) amounts.put(kind,"0.00");
        amounts.put("MATERIAL","15.00");
        amounts.put("LABOR","20.00");
        return amounts;
    }

    private static List<Map<String,Object>> costs() {
        List<Map<String,Object>> costs=new ArrayList<>();
        for(String kind:KINDS) if(!"MATERIAL".equals(kind))
            costs.add(map("kind",kind,"amount","LABOR".equals(kind)?"12.525":"0.00"));
        costs.add(map("kind","LABOR","amount","12.525"));
        costs.add(map("kind","LABOR","amount","200","voidAt","2026-12-30 08:01:00"));
        return costs;
    }

    private static Map<String,Object> summary(Map<String,Object> order,List<Map<String,Object>> lines,
            Map<String,Object> budget,boolean stale) {
        return summarize(order,"current",lines,Collections.singletonList(map("amounts",budget,"version",2L,"stale",stale)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> item(Map<String,Object> result,String kind) {
        List<Map<String,Object>> rows=(List<Map<String,Object>>)result.get("rows");
        assertEquals(7,rows.size());
        return rows.get(KINDS.indexOf(kind));
    }

    @Test public void completeAmountsRoundPerLineAndExcludeReversedRows() {
        Map<String,Object> result=summary(order(),costs(),budget(),false);
        assertEquals(2L,result.get("budgetVersion"));
        assertEquals("-5.00",item(result,"MATERIAL").get("variance"));
        assertEquals("5.06",item(result,"LABOR").get("variance"));
        assertEquals("0.00",item(result,"REWORK").get("actual"));
        assertEquals(map("budget","35.00","knownBudget","35.00","actual","35.06","knownActual","35.06","variance","0.06"),
            result.get("totals"));
    }

    @Test public void incompleteKittingRetainsKnownPaymentsWithoutInventingMaterialOrOrderVariance() {
        for(String key:Arrays.asList("missingBom","unknowns","shortages","pending","items","materialCost")) {
            Map<String,Object> order=order();
            order.put(key,"materialCost".equals(key)?null:"items".equals(key)?0:1);
            Map<String,Object> result=summary(order,costs(),budget(),false);
            assertNull(item(result,"MATERIAL").get("actual"));
            assertNull(item(result,"MATERIAL").get("variance"));
            assertFalse(((List<?>)item(result,"MATERIAL").get("missing")).isEmpty());
            assertEquals("10.00",item(result,"MATERIAL").get("knownActual"));
            assertEquals("5.06",item(result,"LABOR").get("variance"));
            Map<String,Object> totals=OrderFields.object(result.get("totals"));
            assertNull(totals.get("actual"));
            assertNull(totals.get("variance"));
            assertEquals("35.06",totals.get("knownActual"));
        }
    }

    @Test public void blankBudgetAndReversedZeroAreMissingUntilExplicitlyRecorded() {
        Map<String,Object> estimate=budget();
        estimate.put("OTHER",null);
        List<Map<String,Object>> lines=costs();
        lines.stream().filter(c->"SCRAP".equals(c.get("kind"))).forEach(c->c.put("voidAt","2026-12-30"));
        Map<String,Object> result=summary(order(),lines,estimate,false);
        assertNull(item(result,"OTHER").get("budget"));
        assertNull(item(result,"SCRAP").get("actual"));
        assertNull(item(result,"SCRAP").get("variance"));
        Map<String,Object> totals=OrderFields.object(result.get("totals"));
        assertNull(totals.get("budget"));
        assertNull(totals.get("variance"));
        assertEquals("35.00",totals.get("knownBudget"));
        Map<String,Object> empty=summarize(map(),"scope",Collections.emptyList(),Collections.emptyList());
        assertEquals(0L,empty.get("budgetVersion"));
        assertNull(OrderFields.object(empty.get("totals")).get("knownActual"));
        assertNull(OrderFields.object(empty.get("totals")).get("knownBudget"));
    }

    @Test public void oldScopeDoesNotAuthoriseExactDifferencesOrDuplicateOldAmounts() {
        Map<String,Object> old=summary(order(),costs(),budget(),true);
        assertNull(item(old,"LABOR").get("variance"));
        assertNull(OrderFields.object(old.get("totals")).get("budget"));
        List<Map<String,Object>> lines=costs();
        lines.get(0).put("stale",true);
        Map<String,Object> current=summary(order(),lines,budget(),false);
        assertEquals("25.06",item(current,"LABOR").get("knownActual"));
        assertNull(item(current,"LABOR").get("actual"));
        assertNull(OrderFields.object(current.get("totals")).get("variance"));
        lines.get(0).put("voidAt","2026-12-30");
        assertEquals("12.53",item(summary(order(),lines,budget(),false),"LABOR").get("actual"));
    }

    @Test public void sevenBudgetKeysDistinguishBlankFromZeroAndRejectRoundingOrExtraFields() {
        Map<String,Object> values=budget();
        values.put("MATERIAL","9999999999999999.99");
        values.put("OTHER","  ");
        values.put("SCRAP",null);
        values.put("REWORK","0");
        Map<String,BigDecimal> parsed=amounts(values);
        assertEquals(new BigDecimal("9999999999999999.99"),parsed.get("MATERIAL"));
        assertNull(parsed.get("OTHER"));
        assertNull(parsed.get("SCRAP"));
        assertEquals(new BigDecimal("0.00"),parsed.get("REWORK"));
        values.remove("LABOR");
        assertThrows(ServiceException.class,()->amounts(values));
        for(Object invalid:Arrays.asList("1e3","-1","0.001","10000000000000000",true,1.5D)) {
            values.put("LABOR",invalid);
            assertThrows(ServiceException.class,()->amounts(values));
        }
        values.put("LABOR","0");
        values.put("EXTRA","0");
        assertThrows(ServiceException.class,()->amounts(values));
        assertEquals(new BigDecimal("999999999.9999"),OperationsCost.decimal("999999999.9999",true));
        assertEquals(BigDecimal.ZERO,OperationsCost.decimal("0",false));
        for(String invalid:Arrays.asList("0","-1","1.00001","1000000000","1e3"))
            assertThrows(ServiceException.class,()->OperationsCost.decimal(invalid,true));
    }

    @Test public void scopeDependsOnTheOrderAndExecutionBasisButNotRoutineFlowProgress() {
        Map<String,Object> row=order();
        String hash=OperationsCost.scopeVersion(8,row);
        row.put("version",100L);
        row.put("flowStatus","CLOSED");
        assertEquals(hash,OperationsCost.scopeVersion(8,row));
        assertNotEquals(hash,OperationsCost.scopeVersion(9,row));
        for(String field:Arrays.asList("scopeQty","revision","phase","sampleRound","sampleQty","scopeArtwork")) {
            Map<String,Object> changed=order();
            changed.put(field,42);
            assertNotEquals(hash,OperationsCost.scopeVersion(8,changed));
        }
    }

    @Test public void replayBindsActorOrderActionAndCanonicalPayload() {
        Map<String,Object> original=map("workorder_id",7L,"created_by",1L,"action_name","costBudget","request_hash","abc");
        OperationsCost.verifyReceipt(original,7,1,"costBudget","abc");
        assertThrows(ServiceException.class,()->OperationsCost.verifyReceipt(original,7,2,"costBudget","abc"));
        assertThrows(ServiceException.class,()->OperationsCost.verifyReceipt(original,8,1,"costBudget","abc"));
        assertThrows(ServiceException.class,()->OperationsCost.verifyReceipt(original,7,1,"voidCost","abc"));
        assertThrows(ServiceException.class,()->OperationsCost.verifyReceipt(original,7,1,"costBudget","xyz"));
        assertEquals(OrderFields.hash(map("amounts",budget())),OrderFields.hash(map("amounts",new TreeMap<>(budget()))));
    }

    @Test public void paddedActionsCannotFallThroughToAReversal() {
        OperationsCost cost=new OperationsCost(null);
        for(String action:Arrays.asList(" cost","cost ","costBudget "," voidCost","voidCost\n","unknown")) {
            ServiceException error=assertThrows(ServiceException.class,()->cost.record(
                map("action",action,"id",42),order(),7,1,OP,"核实","old"));
            assertEquals(Integer.valueOf(400),error.getCode());
        }
    }

    @Test public void legacyClientsCannotCertifyAmountsOrUseNewActionsWithoutTheCurrentScope() {
        String current=OperationsCost.scopeVersion(7,order());
        Map<String,Object> cancel=map("action","voidCost","id",9L);
        for(String kind:Arrays.asList("LABOR","MACHINE","OUTSOURCE","OTHER")) {
            Map<String,Object> cost=map("action","cost","kind",kind);
            assertEquals("LEGACY_UNVERIFIED",OperationsCost.scopeForWrite(cost,current,null));
            assertEquals("LEGACY_UNVERIFIED",OperationsCost.scopeForWrite(cancel,current,kind));
            cost.put("scopeVersion",null);
            assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(cost,current,null));
            cost.put("scopeVersion",current);
            assertEquals(current,OperationsCost.scopeForWrite(cost,current,null));
        }
        for(String kind:Arrays.asList("SCRAP","REWORK")) {
            assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(cancel,current,kind));
            Map<String,Object> cost=map("action","cost","kind",kind);
            ServiceException missing=assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(cost,current,null));
            assertEquals(Integer.valueOf(409),missing.getCode());
            cost.put("scopeVersion",current);
            assertEquals(current,OperationsCost.scopeForWrite(cost,current,null));
        }
        Map<String,Object> correction=map("action","cost","kind","LABOR","replacesId",9L);
        assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(correction,current,"LABOR"));
        assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(map("action","costBudget"),current,null));
        cancel.put("scopeVersion","LEGACY_UNVERIFIED");
        assertThrows(ServiceException.class,()->OperationsCost.scopeForWrite(cancel,current,"LABOR"));
    }

    @Test public void oldReceiptsReplayBeforeCurrentScopeCheckingAndNeverAddAnotherExpense() {
        for(String action:Arrays.asList("cost","voidCost")) {
            Map<String,Object> body=map("action",action,"orderId",7,"operationId",OP,"note","核实");
            if("cost".equals(action)) body.putAll(map("kind","LABOR","units","1.25","unitPrice","10.02"));
            else body.put("id",17);
            JdbcTemplate ledger=new JdbcTemplate() {
                @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
                    if(sql.contains("FROM mes_ops_cost_operation")) return Collections.emptyList();
                    return Collections.singletonList(map("id",17L,"workorder_id",7L,"created_by",1L,
                        "operation_id","cost".equals(action)?OP:"old","request_hash","legacy",
                        "void_operation",OP,"void_by",1L,"void_reason","核实"));
                }
                @Override public int update(String sql,Object... args) {
                    throw new AssertionError("A replay attempted to write");
                }
            };
            OperationsCost costs=new OperationsCost(ledger);
            costs.record(body,order(),7,1,OP,"核实","legacy");
            assertThrows(ServiceException.class,()->costs.record(body,order(),7,2,OP,"核实","legacy"));
            assertThrows(ServiceException.class,()->costs.record(body,order(),8,1,OP,"核实","legacy"));
        }
    }

    private static final class ReceiptRace extends JdbcTemplate {
        final RuntimeException failure;
        int writes;
        ReceiptRace(RuntimeException failure) {this.failure=failure;}
        @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
            return Collections.emptyList();
        }
        @Override public int update(String sql,Object... args) {
            writes++;
            assertTrue(sql.startsWith("INSERT INTO mes_ops_cost_operation"));
            throw failure;
        }
    }

    @Test public void twoOrdersRacingForOneIdOnlyConvertReceiptUniquenessFailures() {
        Map<String,Object> body=map("action","cost","kind","LABOR","units","1","unitPrice","0");
        ReceiptRace race=new ReceiptRace(new DuplicateKeyException("same ID"));
        ServiceException conflict=assertThrows(ServiceException.class,()->
            new OperationsCost(race).record(body,order(),7,1,OP,"核实","old"));
        assertEquals(Integer.valueOf(409),conflict.getCode());
        assertEquals(1,race.writes);
        ReceiptRace invalid=new ReceiptRace(new DataIntegrityViolationException("other database error"));
        assertSame(invalid.failure,assertThrows(DataIntegrityViolationException.class,()->
            new OperationsCost(invalid).record(body,order(),7,1,OP,"核实","old")));
    }

    @After public void clear() { SecurityContextHolder.clearContext(); }

    @Test public void aNonAdministratorCannotReadOrWriteEvenWithManagementGrants() {
        LoginUser manager=new LoginUser(18L,1L,new SysUser(),new HashSet<>(Arrays.asList(
            "mes:route:manage","mes:pro:workorder:query","*:*:*")));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(manager,null,Collections.emptyList()));
        OperationsController controller=new OperationsController(null,null,null);
        assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->controller.detail(10)).getCode());
        for(String action:Arrays.asList("costBudget","cost","voidCost"))
            assertEquals(Integer.valueOf(403),assertThrows(ServiceException.class,()->
                controller.record(map("action",action,"orderId",10))).getCode());
    }
}
