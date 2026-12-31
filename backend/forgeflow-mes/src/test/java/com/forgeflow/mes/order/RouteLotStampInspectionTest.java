package com.forgeflow.mes.order;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

import static com.forgeflow.mes.order.RouteLotOrder.ownStampWork;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static org.junit.Assert.*;

public class RouteLotStampInspectionTest {
    private static Map<String,Object> waiting(String code,String source,long actor) {
        Map<String,Object> row=new HashMap<>();
        row.put("code",code);
        row.put("state","WAIT_CHECK");
        row.put("sourceState",source);
        row.put("actor",actor);
        return row;
    }

    @Test public void reportingAndBackfillFollowOriginalProducer() {
        Map<String,Object> lot=waiting(STAMP,"WORKING",8);
        lot.put("sourceOwner",8L);
        assertTrue(ownStampWork(lot,8));
        assertFalse(ownStampWork(lot,9));
        lot.put("sourceState","PROVISIONAL");
        lot.put("actor",9L);
        assertTrue(ownStampWork(lot,8));
        assertFalse(ownStampWork(lot,9));
    }

    @Test public void repairsKeepActualRepairerAndTheEarlierWorkersOnThisBatchSeparateFromInspectors() {
        Map<String,Object> lot=waiting(STAMP,"REPAIRING",9);
        assertTrue(ownStampWork(lot,9));
        assertFalse(ownStampWork(lot,10));
        lot.put("ownStampRepair",true);
        assertTrue(ownStampWork(lot,8));
        lot.put("state","PASS");
        assertFalse(ownStampWork(lot,8));
    }

    @Test public void receiptAndOtherStationsAreUnaffected() {
        assertFalse(ownStampWork(waiting(STAMP,"HANDOVER",8),8));
        for(String code:new String[]{ALLOY,PLATE,PRINT,COLOR,COLOR_QC,PACK}) {
            Map<String,Object> lot=waiting(code,"REPAIRING",8);
            lot.put("sourceOwner",8L);
            assertFalse(ownStampWork(lot,8));
        }
    }
}
