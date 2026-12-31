package com.forgeflow.mes.staff;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.forgeflow.mes.staff.StaffInput.*;

public class StaffGrantPolicyTest {
    private Map<String,Object> role(long id,String key,String... permissions) {
        return map("id",id,"key",key,"selectable",StaffGrantPolicy.safeRole(id,key,Arrays.asList(permissions)),
                "permissions",Arrays.asList(permissions));
    }
    private Map<String,Object> workshop(long id,String code,boolean enabled) {
        return map("id",id,"code",code,"enabled",enabled);
    }
    private List<Map<String,Object>> roles() {
        return Arrays.asList(role(1,"admin","*:*:*"),role(2,"plating_operator","mes:plating:work"),
            role(3,"staff_v1_receive","badge:flow:receive"),role(4,"route_inspector","mes:route:inspect","badge:flow:receive"),
            role(5,"stamping_operator","mes:stamping:work"),role(6,"stamping_alloy_operator","mes:stamping:work"),
            role(7,"coloring_operator","mes:coloring:work"),role(8,"plating_manager","mes:plating:work","mes:plating:manage"),
            role(9,"route_supervisor","mes:route:manage","badge:flow:rework:approve"),
            role(10,"staff_v1_board","badge:progress:board","mes:pro:workorder:list"));
    }
    private List<Map<String,Object>> workshops() {
        return Arrays.asList(workshop(8,"FORGEFLOW-N008",true),workshop(9,"FORGEFLOW-N009",true),workshop(5,"FORGEFLOW-N005",true),
            workshop(25,"FORGEFLOW-N025",true),workshop(26,"FORGEFLOW-N026",true),workshop(11,"FORGEFLOW-N011",true),
            workshop(99,"FORGEFLOW-N012",false));
    }
    private void validate(Long[] roleIds,Long... nodes) {
        StaffGrantPolicy.validate(Arrays.asList(roleIds),Arrays.asList(nodes),roles(),workshops());
    }
    private void rejected(Long[] roleIds,Long... nodes) {
        ServiceException ex=assertThrows(ServiceException.class,()->validate(roleIds,nodes));
        assertEquals(Integer.valueOf(400),ex.getCode());
    }
    @Test public void validTemplatesRetainRealRoleGroupsAndLegacyAlloyScope() {
        validate(new Long[]{2L,3L},8L,9L);
        validate(new Long[]{8L,4L},8L,9L);
        validate(new Long[]{6L,3L},5L,25L);
        validate(new Long[]{4L},26L);
        validate(new Long[]{9L,10L});
    }
    @Test public void dedicatedAccountsRejectIncompatibleOrUnsafeGrants(){
        rejected(new Long[]{1L},8L);
        rejected(new Long[]{2L},99L);
        rejected(new Long[]{5L,6L},5L,25L);
        rejected(new Long[]{6L,4L},5L,25L);
        rejected(new Long[]{2L,7L},8L,11L);
        rejected(new Long[]{2L,4L},8L,26L);
        rejected(new Long[]{2L,9L},8L,9L);
        rejected(new Long[]{6L},25L);
        rejected(new Long[]{3L});
    }
    @Test public void privilegedCapabilitiesAndInvalidIdsAreNotSelectable(){
        assertFalse(StaffGrantPolicy.safeRole(23L,"mixed",Arrays.asList("mes:plating:work","system:user:edit")));
        assertFalse(StaffGrantPolicy.safeRole(23L,"any",Collections.singleton("badge:progress:report:any")));
        assertFalse(StaffGrantPolicy.safeRole(23L,"ADMIN",Collections.singleton("mes:plating:work")));
        assertFalse(StaffGrantPolicy.safeRole(23L,"admin,work",Collections.singleton("mes:plating:work")));
        assertFalse(StaffGrantPolicy.safeRole(23L," admin",Collections.singleton("mes:plating:work")));
        assertTrue(StaffGrantPolicy.safeRole(23L,"route_department_review",Collections.emptyList()));
        assertThrows(ServiceException.class,()->ids(Arrays.asList(8L,"8"),"工序"));
        assertThrows(ServiceException.class,()->id(1.5,"角色",true));
    }
}
