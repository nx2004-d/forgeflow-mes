package com.forgeflow.mes.order;

import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class MouldIntakeAccessTest {
    @Test public void assignmentActionsUseTheExistingMouldIntakePermission() {
        assertEquals("@ss.hasPermi('mes:mould:intake')",MouldIntakeController.class
            .getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value());
        java.util.Set<String> endpoints = new java.util.HashSet<>();
        for (java.lang.reflect.Method method:MouldIntakeController.class.getMethods()) {
            org.springframework.web.bind.annotation.PostMapping route=
                method.getAnnotation(org.springframework.web.bind.annotation.PostMapping.class);
            if (route!=null) Collections.addAll(endpoints,route.value());
        }
        org.junit.Assert.assertTrue("需在刻模工作台逐套对稿并核实旧模",
            endpoints.contains("/sets") && endpoints.contains("/reuse"));
    }

}
