package com.forgeflow.mes.order.quality;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.mes.order.OrderAccess;
import java.util.*;
import org.junit.After;
import org.junit.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import static com.forgeflow.mes.order.quality.QualityPolicy.map;
import static org.junit.Assert.*;

public class QualityPermissionsTest {
    private final QualityService service=new QualityService(null,new OrderAccess(null,null),null,null);
    private final List<Long> assigned=Arrays.asList(10L,20L);

    @After public void clear() { SecurityContextHolder.clearContext(); }

    private void login(String role,String... permissions) {
        SysRole profile=new SysRole();
        profile.setRoleKey(role);
        profile.setStatus("0");
        profile.setDelFlag("0");
        SysUser user=new SysUser();
        user.setUserId(42L);
        user.setUserName("test-operator");
        user.setRoles(Collections.singletonList(profile));
        LoginUser actor=new LoginUser(42L,1L,user,new HashSet<>(Arrays.asList(permissions)));
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(actor,null,Collections.emptyList()));
    }

    private Map<String,Object> row(String code) {
        return map("status","OPEN","currentAttempt",true,"disposition","REWORK","inspector",42L,
            "sourceCode","FORGEFLOW-"+code,"targetCode","FORGEFLOW-"+code,"sourceDept",10L,"targetDept",20L);
    }

    private void check(Map<String,Object> row,List<Long> departments,boolean repair,boolean recheck) {
        row.put("status","OPEN");
        service.permissions(row,departments);
        assertEquals(row.toString(),repair,row.get("canRepair"));
        assertEquals(false,row.get("canRecheck"));
        row.put("status","REPAIRED");
        service.permissions(row,departments);
        assertEquals(false,row.get("canRepair"));
        assertEquals(row.toString(),recheck,row.get("canRecheck"));
    }

    @Test public void receiptOrUnrelatedRoleDoesNotGrantWork() {
        login("receiver","badge:flow:receive");
        for(String code:Arrays.asList("N001","N002","N005","N008","N009","N011","N013","N014",
                "N015","N016","N017","N020","N021","N025","N026","EXTRA"))check(row(code),assigned,false,false);
        login("packaging_qc_operator","mes:packaging-qc:work","badge:flow:receive");
        check(row("N026"),assigned,false,false);
        check(row("N020"),Collections.emptyList(),false,false);
        check(row("N020"),assigned,true,true);
    }

    @Test public void repairUsesTargetAndRecheckUsesOriginalInspectorAndSource() {
        Map<String,Object> row=row("N020");
        row.put("targetCode","FORGEFLOW-N025");
        login("inspection","mes:route:inspect");
        check(row,assigned,true,false);
        check(row,Collections.singletonList(10L),false,false);
        login("packaging_qc_operator","mes:packaging-qc:work");
        check(row,assigned,false,true);
        row.put("inspector",99L);
        check(row,assigned,false,false);
        login("supervisor","badge:progress:report:any");
        check(row,Collections.emptyList(),true,true);
        row.put("currentAttempt",false);
        check(row,assigned,false,false);
    }

    @Test public void coloringOperatorDoesNotNeedSubstageDepartment() {
        login("coloring_operator","mes:coloring:work");
        for(String code:Arrays.asList("N011","N013","N014"))check(row(code),Collections.emptyList(),true,true);
        Map<String,Object> row=row("N013");
        row.put("inspector",99L);
        check(row,assigned,true,false);
        login("unrelated","mes:coloring:work");
        check(row("N013"),assigned,false,false);
    }

    @Test public void specializedWorkUsesItsActualScope() {
        login("stamping_operator","mes:stamping:work");
        Map<String,Object> stamp=row("N005");
        stamp.put("materialGroup","OTHER");
        check(stamp,assigned,false,false);
        stamp.put("materialGroup","IRON");
        check(stamp,assigned,true,true);
        login("plating_operator","mes:plating:work");
        Map<String,Object> plating=row("N009");
        plating.put("dispatchDept",80L);
        check(plating,Collections.singletonList(80L),false,true);
        login("printing_operator","mes:printing:work");
        check(row("N015"),Collections.emptyList(),false,true);
        check(row("N016"),Collections.emptyList(),false,false);
    }

    @Test public void pendingChecksAreOnlyForSupervisorsAndThePeopleHandlingThisForm() {
        login("fixture","mes:route:manage");
        String filter=ReflectionTestUtils.invokeMethod(service,"visibility",new ArrayList<>(),assigned);
        assertEquals("1=1",filter);
        login("fixture","badge:flow:receive");
        List<Object> args=new ArrayList<>();
        filter=ReflectionTestUtils.invokeMethod(service,"visibility",args,assigned);
        assertTrue(filter.contains("c.origin NOT IN ('PENDING','CANCELED') OR (c.actor=? OR hand.assignee_id=?) AND (1=0)"));
        assertEquals(Arrays.asList(42L,42L),args.subList(0,2));
    }

    @Test public void handoffKeepsOriginalAndRequiresNamedCurrentRoleAndDepartment() {
        Map<String,Object> row=row("N020");
        row.put("origin","PENDING");
        row.put("status","CLOSED");
        login("packaging_qc_operator","mes:packaging-qc:work");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canResume"));
        assertEquals(false,row.get("canHandoff"));
        row.put("inspector",7L);
        service.permissions(row,assigned);
        assertEquals(false,row.get("canResume"));
        row.put("assigneeId",42L);
        service.permissions(row,assigned);
        assertEquals(true,row.get("canResume"));
        service.permissions(row,Collections.singletonList(20L));
        assertEquals(false,row.get("canResume"));
        login("supervisor","badge:flow:rework:approve");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canHandoff"));
        assertEquals(true,row.get("canCancel"));
        assertEquals(false,row.get("canResume"));
        row.put("origin","NATIVE");
        row.put("status","REPAIRED");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canHandoff"));
        assertEquals(false,row.get("canCancel"));
        assertEquals(false,row.get("canRecheck"));
        login("packaging_qc_operator","mes:packaging-qc:work");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canRecheck"));
        row.put("assigneeId",99L);
        service.permissions(row,assigned);
        assertEquals(false,row.get("canRecheck"));
    }

    @Test public void scrapAndHandoffAreRestrictedToCurrentOpenCases() {
        login("supervisor","mes:route:manage");
        Map<String,Object> row=row("N025");
        row.put("disposition","SCRAP");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canScrap"));
        assertEquals(false,row.get("canHandoff"));
        row.put("disposition","HOLD");
        service.permissions(row,assigned);
        assertEquals(false,row.get("canScrap"));
        row.put("currentAttempt",false);
        row.put("status","REPAIRED");
        service.permissions(row,assigned);
        assertEquals(false,row.get("canHandoff"));
        assertEquals(false,row.get("canRecheck"));
    }

    @Test public void pendingPlatingFormRequiresTheOriginalInspectionPermission() {
        Map<String,Object> row=row("N009");
        row.put("origin","PENDING");
        row.put("status","CLOSED");
        row.put("inspector",7L);
        row.put("assigneeId",42L);
        login("plating_operator","mes:plating:work");
        service.permissions(row,assigned);
        assertEquals(false,row.get("canResume"));
        login("plating_manager","mes:plating:manage");
        service.permissions(row,assigned);
        assertEquals(true,row.get("canResume"));
        assertEquals(false,row.get("canHandoff"));
    }

    @Test public void sourceVisibilityBindsEveryRoleAndDepartmentFilter() {
        for(String[] permissions:Arrays.asList(new String[]{"mes:packaging-qc:work","mes:stamping:work"},
                new String[]{"mes:plating:work","mes:plating:manage"},new String[]{"mes:coloring:work"},
                new String[]{"badge:progress:report:any","mes:packaging-qc:work"})) {
            login("coloring_operator",permissions);
            for(List<Long> depts:Arrays.asList(assigned,Collections.<Long>emptyList())) {
                List<Object> args=new ArrayList<>();
                String filter=ReflectionTestUtils.invokeMethod(service,"visibility",args,depts);
                assertEquals(filter,args.size(),filter.chars().filter(c->c=='?').count());
            }
        }
    }
}
