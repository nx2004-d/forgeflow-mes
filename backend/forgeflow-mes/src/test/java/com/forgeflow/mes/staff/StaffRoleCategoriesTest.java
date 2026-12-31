package com.forgeflow.mes.staff;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class StaffRoleCategoriesTest {
    @Test public void builtInBusinessIdentitiesRemainDistinct() {
        assertEquals("PLATING",StaffRoleCategories.role("plating_manager",Arrays.asList("mes:plating:manage","mes:order:artwork:read")));
        assertEquals("QUALITY",StaffRoleCategories.role("route_inspector",Arrays.asList("mes:route:inspect","badge:flow:receive")));
        assertEquals("STAMPING",StaffRoleCategories.role("stamping_alloy_operator",Arrays.asList("mes:stamping:work")));
        assertEquals("SYSTEM",StaffRoleCategories.role("other",Arrays.asList("system:role:edit","mes:plating:work")));
        assertEquals("SYSTEM",StaffRoleCategories.permission("badge:progress:report:any","跨部门报工"));
        assertTrue(StaffRoleCategories.reserved("PLATING_MANAGER"));
        assertTrue(StaffRoleCategories.reserved("staff_v1_new"));
        assertFalse(StaffRoleCategories.reserved("custom_plater"));
    }
}
