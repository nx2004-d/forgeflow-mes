package com.forgeflow.mes.order;

import java.util.*;
import org.junit.Test;
import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static org.junit.Assert.*;

public class StageExceptionServiceTest {
    @Test public void correctedDeliveryAndApprovedSupplementUseTheSamePieceBalance() {
        List<Map<String,Object>> cases=new ArrayList<>();
        cases.add(map("kind","DELIVERY","unit","PIECE","quantity",9,"status","APPROVED"));
        assertEquals(Long.valueOf(9),StageExceptionService.pieceTotal(cases,false));
        Map<String,Object> extra=map("kind","EXCEPTION","unit","PIECE","quantity",1,"status","PENDING");
        cases.add(extra);
        assertEquals(Long.valueOf(9),StageExceptionService.pieceTotal(cases,false));
        assertEquals(Long.valueOf(10),StageExceptionService.pieceTotal(cases,true));
        extra.put("status","APPROVED");
        assertEquals(Long.valueOf(10),StageExceptionService.pieceTotal(cases,false));
    }

    @Test public void setsVoidsRejectedAndPrintingStartNeverCountAsReturnedPieces() {
        List<Map<String,Object>> cases=new ArrayList<>(Arrays.asList(
            map("kind","DELIVERY","unit","SET","quantity",3,"status","APPROVED"),
            map("kind","DELIVERY","unit","PIECE","quantity",10,"status","VOIDED"),
            map("kind","EXCEPTION","unit","PIECE","quantity",10,"status","REJECTED"),
            map("kind","DELIVERY","unit","PIECE","quantity",10,"status","APPROVED",
                "targetWorkshopCode","FORGEFLOW-N017","reason","正常工序签收")));
        assertNull(StageExceptionService.pieceTotal(cases,false));
        assertEquals(Long.valueOf(0),StageExceptionService.pieceTotal(cases,true));
        cases.add(map("kind","DELIVERY","unit","PIECE","quantity",8,"status","APPROVED",
            "targetWorkshopCode","FORGEFLOW-N017","reason","印刷实际回厂"));
        assertEquals(Long.valueOf(8),StageExceptionService.pieceTotal(cases,false));
    }
}
