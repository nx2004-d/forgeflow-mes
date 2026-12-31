package com.forgeflow.mes.order;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.*;

public class CustomerServiceTest {
    private static Map<String,Object> complaint(Number creator,String status) {
        Map<String,Object> issue=new HashMap<>();
        issue.put("createdBy",creator);
        issue.put("status",status);
        return issue;
    }

    @Test public void dualRoleCannotJudgeOwnComplaintEvenAlongsideAnotherOpenCase() {
        Map<String,Object> own=complaint(7,"OPEN"),other=complaint(8L,"OPEN");
        assertTrue(CustomerService.judgementAccess(Arrays.asList(own,other),true,7L,12L));
        assertEquals(false,own.get("canJudge"));
        assertTrue(own.get("judgeBlockedReason").toString().contains("另一名"));
        assertEquals(true,other.get("canJudge"));
        assertFalse(other.containsKey("judgeBlockedReason"));
    }

    @Test public void noOpenIndependentCaseMeansNoOrderLevelJudgement() {
        Map<String,Object> own=complaint(7L,"OPEN"),unknown=complaint(null,"OPEN");
        Map<String,Object> judged=complaint(8L,"JUDGED"),resolved=complaint(8L,"RESOLVED");
        assertFalse(CustomerService.judgementAccess(Arrays.asList(own,unknown,judged,resolved),true,7L,9L));
        assertEquals(false,unknown.get("canJudge"));
        assertTrue(unknown.get("judgeBlockedReason").toString().contains("待核"));
        assertEquals(false,judged.get("canJudge"));
        assertEquals(false,resolved.get("canJudge"));
        Map<String,Object> other=complaint(8L,"OPEN");
        assertFalse(CustomerService.judgementAccess(Collections.singletonList(other),false,7L,9L));
        assertEquals(false,other.get("canJudge"));
        assertFalse(other.containsKey("judgeBlockedReason"));
    }

    @Test public void currentAssigneeCannotJudgeAnEarlierOwnersCase() {
        Map<String,Object> previous=complaint(8L,"OPEN"),own=complaint(7L,"OPEN");
        assertFalse(CustomerService.judgementAccess(Arrays.asList(previous,own),true,7L,7));
        assertEquals(false,previous.get("canJudge"));
        assertTrue(previous.get("judgeBlockedReason").toString().contains("当前业务员"));
        assertTrue(own.get("judgeBlockedReason").toString().contains("本人登记"));
    }

    @Test public void reassignmentDoesNotAllowTheJudgeToResolveTheirCaseOrBlockOtherCases() {
        Map<String,Object> own=complaint(8L,"JUDGED"),other=complaint(8L,"JUDGED");
        own.put("judgedBy",7);
        other.put("judgedBy",10L);
        assertTrue(CustomerService.resolutionAccess(Arrays.asList(own,other),true,7L));
        assertEquals(false,own.get("canResolve"));
        assertTrue(own.get("resolveBlockedReason").toString().contains("改派"));
        assertEquals(true,other.get("canResolve"));
        assertFalse(other.containsKey("resolveBlockedReason"));
        assertFalse(CustomerService.resolutionAccess(Collections.singletonList(other),false,7L));
        assertEquals(false,other.get("canResolve"));
    }

    @Test public void unresolvedIdentityAndCompletedCasesNeverEnableResolution() {
        Map<String,Object> unknown=complaint(7L,"JUDGED"),closed=complaint(7L,"RESOLVED"),open=complaint(7L,"OPEN");
        closed.put("judgedBy",9L);
        assertFalse(CustomerService.resolutionAccess(Arrays.asList(unknown,closed,open),true,7L));
        assertTrue(unknown.get("resolveBlockedReason").toString().contains("待核"));
        assertFalse(closed.containsKey("resolveBlockedReason"));
        assertFalse(open.containsKey("resolveBlockedReason"));
    }
}
