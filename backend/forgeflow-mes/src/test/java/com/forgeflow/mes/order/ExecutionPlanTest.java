package com.forgeflow.mes.order;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ExecutionPlanTest {
    private final Map<String,Object> input=new HashMap<>(), sheet=new HashMap<>(), spec=new HashMap<>();
    public ExecutionPlanTest() {
        input.put("productionSheet",sheet);
        input.put("serialNo","000123");
        input.put("execution",spec);
        sheet.put("designNo","TEST-1");
        sheet.put("quantity",1000);
        sheet.put("materialDescription","铁");
        spec.put("salesUserId",5);
        spec.put("craft","烤漆"); spec.put("material","铁");spec.put("blank",true);
        spec.put("mouldUserId",6);spec.put("mouldCount",2);
        spec.put("plating",true);spec.put("platingFactory","合成厂");
        spec.put("coloring",true);spec.put("print",false);spec.put("sample",false);
    }
    private ExecutionPlan plan(){return new ExecutionPlan(input);}
    private void route(String expected) {
        ExecutionPlan p=plan();
        assertTrue(p.issues.toString(),p.issues.isEmpty());
        assertEquals(expected,String.join(",",p.codes()).replace("FORGEFLOW-N",""));
    }
    private void pending() {
        ExecutionPlan p=plan();
        assertFalse(p.issues.isEmpty());
        assertTrue(p.codes().isEmpty());
    }
    @Test public void knownCraftsAndSamplesArePhases() {
        route("001,002,005,008,009,011,026,020,021");
        spec.put("material","锌合金");sheet.put("materialDescription","锌合金");
        spec.put("craft","仿珐琅");spec.put("print",true);spec.put("printMethod","丝网印刷");spec.put("printOperator","测试人员甲");
        route("001,002,025,011,026,008,009,016,017,020,021");
        spec.put("sample",true);pending();
        spec.put("sampleQuantity",5);spec.put("confirmation","STAGED");
        assertEquals("SAMPLE",plan().phase());
        route("001,002,025,011,026,008,009,016,017,020,021");
    }
    @Test public void skipsOnlyExplicitOperations() {
        spec.put("craft","Die-struck");spec.put("coloring",false);
        route("001,002,005,008,009,020,021");
        spec.put("plating",false);
        route("001,002,005,020,021");
        spec.put("plating",null);pending();
        spec.put("plating",true);spec.put("coloring",true);pending();
        spec.put("sequence","PLATE_FIRST");route("001,002,005,008,009,011,026,020,021");
        spec.put("craft","3D Enamels"); pending();
        spec.put("artwork3d",true); route("001,002,005,008,009,011,026,020,021");
    }
    @Test public void offsetDoesNotForceMetalAndConflictsAreHeld() {
        spec.put("craft","Offset Print");spec.put("material","无");sheet.remove("materialDescription");
        spec.put("blank",false);spec.put("plating",false);spec.put("coloring",false);
        spec.put("print",true);spec.put("printOperator","测试人员甲");spec.put("printMethod","胶印");
        route("001,016,017,020,021");
        sheet.put("processRequirements","无需印刷");pending();
        sheet.put("processRequirements","烤漆");pending();
        sheet.remove("processRequirements");spec.put("craft","");pending();
        spec.put("craft","UV");pending();
        spec.put("printMethod","UV");route("001,016,017,020,021");
        spec.put("printMethod","丝印,UV");pending();
    }
    @Test public void identityUsesContentNotFileNameOrOperation() {
        String hash=plan().contentHash();
        input.put("source","EXCEL");input.put("createOperationId",UUID.randomUUID().toString());
        spec.put("artworkSha256",String.join("",Collections.nCopies(64,"a")));
        assertEquals(hash,plan().contentHash());
        sheet.put("quantity","1000.00");assertEquals(hash,plan().contentHash());
        sheet.put("quantity",900);assertNotEquals(hash,plan().contentHash());
        sheet.put("quantity",900.5);pending();
    }

    @Test public void webAndWorkbookCheckWholePrintingTermsAndKeepConflictsOutOfProduction() {
        spec.put("printMethod","UV");
        spec.put("printOperator","测试人员甲");
        for (String source:Arrays.asList("WEB","EXCEL")) {
            input.put("source",source);
            for (String note:Arrays.asList("无需UV印刷","无需 uv 印刷","不印刷","不需要丝网印刷","免胶印")) {
                sheet.put("productionInstructions",note);
                spec.put("print",false);
                route("001,002,005,008,009,011,026,020,021");
                spec.put("print",true);
                pending();
            }
            sheet.put("productionInstructions","需要 UV 印刷");
            route("001,002,005,008,009,011,026,016,017,020,021");
            spec.put("print",false);
            pending();
            for (String note:Arrays.asList("仅印样","是否印刷","不印刷，改做胶印","UV印刷待定")) {
                sheet.put("productionInstructions",note);
                spec.put("print",true); pending();
                spec.put("print",false); pending();
                assertEquals(note, plan().sheet.get("productionInstructions"));
            }
        }
    }
    @Test public void printOperatorIsProvidedByTheUser() {
        spec.put("print",true);
        spec.put("printMethod","UV");
        pending();
        spec.put("printOperator","Team-42");
        assertTrue(plan().issues.isEmpty());
        spec.put("printOperator","team\n42");
        pending();
        spec.put("printOperator",String.join("",Collections.nCopies(65,"a")));
        pending();
    }
}
