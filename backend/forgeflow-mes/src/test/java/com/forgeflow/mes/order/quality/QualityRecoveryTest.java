package com.forgeflow.mes.order.quality;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.forgeflow.mes.order.quality.QualityPolicy.map;
import static org.junit.Assert.*;

public class QualityRecoveryTest {
    private static void rejected(Runnable call) {
        try {call.run();fail("需要拒绝本次操作");}
        catch(ServiceException expected) {assertTrue(expected.getCode()==400||expected.getCode()==409);}
    }

    @Test public void returnListsQuantitiesResponsiblePeopleAndNextActions() {
        assertNull(QualityGate.returnIssue(Collections.emptyList()));
        String text=QualityGate.returnIssue(Arrays.asList(
            map("batchKey","ALLOY","sourceName","合金胚子品检","targetName","冲压","disposition","REWORK","rejected",3),
            map("batchKey","R1","sourceName","电镀后","origin","PENDING","actor","测试甲","rejected",2),
            map("batchKey","R2","sourceName","包装","status","REPAIRED","actor","测试乙","rejected",1)));
        for(String value:Arrays.asList("6 件","ALLOY 3 件","冲压返工","测试甲","续交原表","测试乙","复检"))assertTrue(text,text.contains(value));
        String pending=QualityGate.returnIssue(Collections.singletonList(
            map("batchKey","R3","sourceName","包装","origin","PENDING","quantity",50,"rejected",0)));
        assertTrue(pending.contains("实检 50 件")&&pending.contains("待提交的质检原表"));
        assertFalse(pending.contains("0 件不良"));
    }

    @Test public void sourceCountsCannotBeRedistributedBetweenReplateAndOtherDefects() {
        Map<String,Object> source=map("replateQuantity",3,"defectQuantity",0,"remark","待处理");
        QualityHandoff.verifySource(source,map("replateQuantity",3L,"defectQuantity",0L,"remark","换班后重新核对"));
        rejected(()->QualityHandoff.verifySource(source,map("replateQuantity",2,"defectQuantity",1)));
        rejected(()->QualityHandoff.verifySource(map("quantityPass",false),map("quantityPass",true)));
        rejected(()->QualityHandoff.verifySource(map("expected",10),map("expected",11)));
        rejected(()->QualityHandoff.verifySource(map("reworkQty",3),map("reworkQty",2)));
        QualityHandoff.verifySource(Collections.emptyMap(),source);
    }

    @Test public void scrapNeedsExactPhysicalCountAndCompletedApproval() {
        assertEquals(3L,QualityService.confirmQuantity(3,3));
        for(Object value:Arrays.asList(null,0,-1,1,4,"3.0",true))rejected(()->QualityService.confirmQuantity(value,3));
        for(Object value:Arrays.asList(null," ","--","待定","未审批","单号\n编号",23))rejected(()->QualityService.documentField(value,"原单据"));
        assertEquals("QA-BF/2026-001",QualityService.documentField(" QA-BF/2026-001 ","外部单号"));
        assertEquals("张师傅",QualityService.documentField("张师傅","批准人"));
    }

    @Test public void recoveryStoresOnlyBoundedFormFields() {
        assertEquals("待核",QualityHandoff.sourceFields(map("reason"," 待核 ")).get("reason"));
        rejected(()->QualityHandoff.sourceFields(map("file","extra")));
        rejected(()->QualityHandoff.sourceFields(map("expected",-1)));
        rejected(()->QualityHandoff.sourceFields(map("quantityPass","yes")));
        rejected(()->QualityHandoff.sourceFields(map("remark",String.join("",Collections.nCopies(501,"件")))));
    }

    @Test public void theLatestLockedEventReplacesAnOlderGrantAndResumeClosesIt() {
        Map<String,Object> event=map("id",6L,"assigneeId",73L);
        JdbcTemplate db=new JdbcTemplate() {
            @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
                assertTrue(sql.contains("ORDER BY h.id DESC LIMIT 1 FOR UPDATE"));
                assertEquals(55L,args[0]);
                return Collections.singletonList(event);
            }
        };
        Map<String,Object> row=map("id",55L,"handoffId",4L,"assigneeId",54L);
        QualityHandoff.lockGrant(db,row);
        assertEquals(6L,row.get("handoffId"));
        assertEquals(73L,row.get("assigneeId"));
        event.put("id",7L);
        event.put("assigneeId",null);
        QualityHandoff.lockGrant(db,row);
        assertNull(row.get("handoffId"));
        assertNull(row.get("assigneeId"));
    }

    @Test public void resumedFormsCannotUseASupersededCheckOrSkipAnExistingLotWithZeroPieces() {
        JdbcTemplate db=new JdbcTemplate() {
            @Override public <T> T queryForObject(String sql,Class<T> type) {
                assertTrue(sql.contains("information_schema.tables"));
                return type.cast(Boolean.TRUE);
            }
            @Override public <T> List<T> queryForList(String sql,Class<T> type,Object... args) {
                assertTrue(sql.contains("s.attempt_no=c.attempt_no")&&sql.contains("batch_key=BINARY ?"));
                assertTrue(sql.contains("origin='PENDING'")&&sql.endsWith("FOR UPDATE"));
                return Objects.equals(args[0],14L)&&Objects.equals(args[1],"ASSIGN-8-10")
                    ?Collections.singletonList(type.cast(99L)):Collections.emptyList();
            }
        };
        QualityGate.requirePending(db,14,"ASSIGN-8-10",99L);
        QualityGate.requirePending(db,14,"ASSIGN-8-10",null);
        QualityGate.requireNoPending(db,14,"ASSIGN-8-11");
        rejected(()->QualityGate.requirePending(db,14,"ASSIGN-8-10",98L));
        rejected(()->QualityGate.requirePending(db,14,"ASSIGN-8-11",99L));
        rejected(()->QualityGate.requirePending(db,13,"ASSIGN-8-10",99L));
        rejected(()->QualityGate.requireNoPending(db,14,"ASSIGN-8-10"));
    }

    @Test public void ordinaryRouteShiftsRequireAVisibleInspectionQueueWhileRechecksKeepLegacyDepartmentRights() {
        List<String> queries=new ArrayList<>();
        JdbcTemplate db=new JdbcTemplate() {
            @Override public List<Map<String,Object>> queryForList(String sql,Object... args) {
                assertArrayEquals(new Object[]{12L,9L,10L},args);
                assertTrue(sql.contains("d.user_id IS NOT NULL")&&sql.contains("mes:route:inspect"));
                queries.add(sql);
                return Collections.emptyList();
            }
        };
        for(String code:Arrays.asList("FORGEFLOW-N025","FORGEFLOW-N026")) {
            Map<String,Object> row=map("sourceCode",code,"sourceDept",12L,"inspector",9L);
            QualityHandoff.candidates(db,row,10L);
            row.put("requireDepartment",true);
            QualityHandoff.candidates(db,row,10L);
        }
        assertEquals(4,queries.size());
        for(int i=0;i<queries.size();i++)assertEquals(i%2==0,queries.get(i).contains("badge:flow:complete"));
    }
}
