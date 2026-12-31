package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.forgeflow.mes.order.McpTools.map;

public class McpToolsTest {
    private Map<String,Object> read(String value) throws IOException {
        return McpController.decode(new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test public void callsHaveOneRootAndUniqueBoundedArguments() throws Exception {
        assertEquals("2.0",read("{\"jsonrpc\":\"2.0\"}").get("jsonrpc"));
        assertThrows(IOException.class,()->read("{\"params\":{\"serialNo\":\"100\",\"serialNo\":\"200\"}}"));
        assertThrows(McpController.RpcError.class,()->read("{} {}"));
        assertThrows(McpController.RpcError.class,()->read("[{}]"));
        assertThrows(McpController.RpcError.class,()->read("{\"k\":[[[[[[[[[[[[[]]]]]]]]]]]]]}"));
        assertThrows(McpController.RpcError.class,()->read("{\"k\":\""+String.join("",Collections.nCopies(16384,"x"))+"\"}"));
    }

    @Test public void exactOrderIdsAndRealDatesOnly() {
        assertEquals(1245L,McpTools.positiveId("1245"));
        for(String id:new String[]{"0","01","1.2"," 12","-1","*","9223372036854775808","12,13"})
            assertThrows(ServiceException.class,()->McpTools.positiveId(id));
        assertEquals(29,McpTools.day("2024-02-29").getDayOfMonth());
        assertThrows(ServiceException.class,()->McpTools.day("2025-02-29"));
        assertThrows(ServiceException.class,()->McpGrants.values(Arrays.asList("1","1"),20));
        assertThrows(ServiceException.class,()->McpGrants.values(Arrays.asList("1","2"),1));
    }

    @Test public void allToolSchemasForbidAdditionalPropertiesAndDeclareReadOnly() {
        assertEquals(7,McpTools.TOOLS.size());
        for(String name:McpTools.TOOLS.keySet()) {
            Map<String,Object> tool=McpController.descriptor(name);
            Map<?,?> schema=(Map<?,?>)tool.get("inputSchema");
            assertEquals(false,schema.get("additionalProperties"));
            assertEquals(Collections.singletonList("daily_production".equals(name)?"date":"serialNo"),schema.get("required"));
            assertEquals(true,((Map<?,?>)tool.get("annotations")).get("readOnlyHint"));
        }
    }

    @Test public void projectionNeverForwardsTheWholeOperationsResponse() {
        Map<String,Object> original=map("supplier","restricted","actor","restricted","note","restricted",
            "name","冲压","stageId",2,"expectedAt","2026-12-30","sourceId",7,
            "status","PENDING","historyCount",3,"outside",5,"firstPassRate",null,
            "reason",Collections.singletonMap("hidden","restricted"));
        Map<String,Object> report=map("stages",Collections.singletonList(original),"summary",Collections.singletonList(original),
            "batches",Collections.singletonList(original),"supplier","restricted","photo","restricted","sourceRecords",1,
            "reasons",Arrays.asList("可用工时待核",original));
        Map<String,Object> out=new LinkedHashMap<>();
        McpTools.forecast(out,report);
        assertFalse(OrderFields.json(out).contains("historyCount"));
        assertTrue(out.get("sourceRecords") instanceof List);
        McpTools.outside(out,report);
        assertFalse(OrderFields.json(out).contains("restricted"));
        assertEquals(1,out.get("sourceRecords"));
        assertEquals(Collections.singletonList("可用工时待核"),out.get("reasons"));
        assertTrue(OrderFields.json(out).contains("冲压"));
    }
}
