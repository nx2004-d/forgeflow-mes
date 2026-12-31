package com.forgeflow.mes.order.routing;

import com.forgeflow.common.exception.ServiceException;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.forgeflow.mes.order.routing.RoutePlanService.*;

public class RoutePlanServiceTest {
    @Test public void onlyOneInspectionAndOnePackagingTailPerOrder() {
        for(String craft:CRAFTS) for(String method:Arrays.asList("压模","合金模"))
            for(boolean printing:new boolean[]{false,true}) for(boolean reuse:new boolean[]{false,true}) {
                List<String> stages=codes(craft,method,printing,reuse);
                assertEquals(stages.size(),new HashSet<>(stages).size());
                assertEquals("FORGEFLOW-N001",stages.get(0));
                assertEquals(!reuse,stages.contains("FORGEFLOW-N002"));
                assertEquals("压模".equals(method),stages.contains("FORGEFLOW-N005"));
                assertEquals("合金模".equals(method),stages.contains(ALLOY));
                assertEquals(Arrays.asList("FORGEFLOW-N020","FORGEFLOW-N021"),stages.subList(stages.size()-2,stages.size()));
                int plate=stages.indexOf("FORGEFLOW-N008"),color=stages.indexOf("FORGEFLOW-N011");
                assertEquals("烤漆".equals(craft),plate<color);
                assertEquals("FORGEFLOW-N009",stages.get(plate+1));
                assertEquals(Arrays.asList("FORGEFLOW-N013","FORGEFLOW-N014",SAMPLE),stages.subList(color+1,color+4));
                if(printing) assertEquals(PRINT,stages.subList(stages.size()-5,stages.size()-2));
                else assertTrue(Collections.disjoint(PRINT,stages));
                assertFalse(stages.contains("FORGEFLOW-N018"));
            }
    }

    @Test public void protectedGroupsCannotBeSplitOrImitated() {
        for(String code:Arrays.asList("008","011","013","014","015","016","020","021"))
            assertFalse(insertable("FORGEFLOW-N"+code));
        for(String code:Arrays.asList("001","002","005","009","017","025","026"))
            assertTrue(insertable("FORGEFLOW-N"+code));
        for(String name:Arrays.asList("包装品检"," 上色样品品检 ","合金胚子品检","印刷","出货","")) {
            try { customName(name); fail(name); }
            catch(ServiceException expected) { assertEquals(Integer.valueOf(400),expected.getCode()); }
        }
        assertEquals("激光刻字",customName(" 激光刻字 "));
    }

    @Test(expected=ServiceException.class)
    public void unmatchedCraftIsNeverSilentlyChanged() { codes("待核对","压模",false,false); }
}
