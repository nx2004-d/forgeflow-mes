package com.forgeflow.mes.order;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class JdbcJsonTest {
    @Test
    public void jsonColumnsAcceptBothTextAndUtf8Bytes() {
        String json = "{\"name\":\"测试工单①\"}";
        for (Object value : new Object[]{json, json.getBytes(StandardCharsets.UTF_8)}) {
            Map<?, ?> result = ExecutionRegistry.parse(value, Map.class);
            assertEquals("测试工单①", result.get("name"));
        }
    }

    @Test(expected = IllegalStateException.class)
    public void invalidJsonStillFails() {
        ExecutionRegistry.parse(new byte[]{123}, Map.class);
    }
}
