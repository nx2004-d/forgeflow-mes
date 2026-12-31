package com.forgeflow.mes.order.execution;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class SampleServiceTest {
    @Test public void stagedColorAndPrintingHoldWhileFinalOnlyWaitsForLastInspection() {
        assertTrue(SampleService.required("STAGED","FORGEFLOW-N026",false));
        assertTrue(SampleService.required("STAGED","FORGEFLOW-N017",true));
        assertFalse(SampleService.required("FINAL","FORGEFLOW-N026",false));
        assertFalse(SampleService.required("STAGED","FORGEFLOW-N009",false));
        assertTrue(SampleService.required("FINAL","FORGEFLOW-N009",true));
        assertTrue(SampleService.required("STAGED","FORGEFLOW-N025",true));
        assertThrows(ServiceException.class,()->SampleService.required("","FORGEFLOW-N017",true));
    }

    @Test public void onlyRealManufacturingStepsCanBeSelectedForRework() {
        for(String n:Arrays.asList("002","005","025","008","011","016"))
            assertTrue(SampleService.production("FORGEFLOW-N"+n));
        for(String n:Arrays.asList("001","009","017","026","020","021"))
            assertFalse(SampleService.production("FORGEFLOW-N"+n));
    }

    private SampleService.Evidence proof(int id,int quantity) {
        return new SampleService.Evidence("QUALITY",id,91,quantity,"uploads/fixture.jpg",String.join("", Collections.nCopies(64,"b")));
    }

    @Test public void evidenceMustCoverFiveSamplesOnceWithoutCountingBulk() {
        SampleService.checkProofs(5,Arrays.asList(proof(1,2),proof(2,3)));
        assertThrows(ServiceException.class,()->SampleService.checkProofs(5,Collections.emptyList()));
        assertThrows(ServiceException.class,()->SampleService.checkProofs(5,Arrays.asList(proof(1,2),proof(1,3))));
        assertThrows(ServiceException.class,()->SampleService.checkProofs(5,Collections.singletonList(proof(1,1000))));
        assertThrows(ServiceException.class,()->SampleService.checkProofs(5,Collections.singletonList(proof(1,4))));
        assertThrows(ServiceException.class,()->SampleService.checkProofs(5,Collections.singletonList(
            new SampleService.Evidence("QUALITY",1,91,5,null,null))));
    }
}
