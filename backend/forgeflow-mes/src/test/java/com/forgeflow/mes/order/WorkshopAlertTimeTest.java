package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorkshopAlertTimeTest {
    private final LocalDateTime start=LocalDateTime.of(2026,12,22,23,50);

    @Test public void overlapOfPersonalAndOrderPausesCountsOnceAcrossMidnight() {
        List<LocalDateTime[]> intervals=Arrays.asList(
            new LocalDateTime[]{start.plusMinutes(8),start.plusMinutes(17)},
            new LocalDateTime[]{start.minusMinutes(20),start.plusMinutes(2)},
            new LocalDateTime[]{start.plusMinutes(6),start.plusMinutes(12)},
            new LocalDateTime[]{start.plusMinutes(19),null});
        assertEquals(14*60,WorkshopAlertTime.pausedSeconds(start,start.plusMinutes(20),intervals));
        assertEquals(0,WorkshopAlertTime.pausedSeconds(start,start,intervals));
    }

    @Test public void overdueStartsAtTheConfiguredMinuteWithNoImplicitBusinessLimit() {
        assertEquals(0,WorkshopAlertTime.level(999999L,start,null,null));
        int[] limits={10,20,60};
        assertEquals(0,WorkshopAlertTime.level(599,start,null,limits));
        assertEquals(1,WorkshopAlertTime.level(600,start,null,limits));
        assertEquals(2,WorkshopAlertTime.level(1200,start,null,limits));
        assertEquals(3,WorkshopAlertTime.level(3600,start,null,limits));
        assertEquals(0,WorkshopAlertTime.level(3600,start,null,new int[]{Integer.MAX_VALUE-2,Integer.MAX_VALUE-1,Integer.MAX_VALUE}));
    }

    @Test public void stageAdjustmentMovesTheFirstThresholdAndPreservesEscalationGaps() {
        int[] limits={30,45,90};
        LocalDateTime due=start.plusMinutes(5);
        assertEquals(0,WorkshopAlertTime.level(999999,start,due,limits));
        assertEquals(1,WorkshopAlertTime.level(0,due,due,limits));
        assertEquals(2,WorkshopAlertTime.level(0,due.plusMinutes(15),due,limits));
        assertEquals(3,WorkshopAlertTime.level(0,due.plusMinutes(60),due,limits));
        assertEquals(1,WorkshopAlertTime.level(0,due,due,null));
    }

    @Test public void deliveryRiskUsesTheBusinessDayEvenDuringPause() {
        LocalDate day=start.toLocalDate();
        assertEquals("",WorkshopAlertTime.risk(day,null));
        assertEquals("",WorkshopAlertTime.risk(day,day.plusDays(1)));
        assertEquals("TODAY",WorkshopAlertTime.risk(day,day));
        assertEquals("OVERDUE",WorkshopAlertTime.risk(day.plusDays(1),day));
    }

    @Test public void readAccessRequiresAnExistingGrantAndDoesNotTurnViewersIntoOperators() {
        assertFalse(WorkshopAlertService.canView(null));
        assertFalse(WorkshopAlertService.canView(login("mes:pro:workorder:query")));
        assertTrue(WorkshopAlertService.canView(login("badge:progress:board")));
        assertTrue(WorkshopAlertService.canView(login("mes:stamping:produce:iron")));
        assertTrue(WorkshopAlertService.canView(login("badge:flow:rework:approve")));
        assertTrue(WorkshopAlertService.canView(login("mes:route:manage")));
        assertTrue(WorkshopAlertService.canView(login("*:*:*")));
    }

    private static LoginUser login(String grant) {
        SysUser person=new SysUser();
        person.setUserId(910001L);
        person.setUserName("fixture");
        return new LoginUser(910001L,1L,person,Collections.singleton(grant));
    }

    @Test public void officeInboxOnlyAcceptsTheExistingActionGrants() {
        for(String permission:Arrays.asList("mes:sales:work","mes:pro:workorder:add","mes:service:judge","mes:shipping:work","mes:order:approve"))
            assertTrue(WorkshopAlertService.canView(login(permission)));
        for(String other:Arrays.asList("mes:pro:workorder:query","mes:shipping:list","mes:order:artwork:read","mes:order:finance:read"))
            assertFalse(WorkshopAlertService.canView(login(other)));
    }
}
