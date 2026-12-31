package com.forgeflow.mes.order.quality;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;

public class QualityPolicyTest {
    @Test public void protectDedicatedInspections() {
        List<Map<String,Object>> data=describe(map("modes","{}"));
        Map<String,Object> policy=validate(data);
        assertEquals(16,policy.size());
        assertEquals(5,Collections.frequency(policy.values(),"SPECIAL"));
        assertEquals("SELF",policy.get("FORGEFLOW-N011"));
        assertEquals("PEER",policy.get("FORGEFLOW-N017"));
        for(Map<String,Object> item:data) {
            if(!yes(item.get("mandatory")))continue;
            item.put("mode","SELF");
            assertThrows(ServiceException.class,()->validate(data));
            item.put("mode","SPECIAL");
        }
        data.remove(0);
        assertThrows(ServiceException.class,()->validate(data));
    }
    @Test public void neverAutoPassARejectedLot() {
        QualityService.validateResult(50,0,"","","",0,false,false);
        QualityService.validateResult(50,3,"其他","REWORK","边缘缺损",3,false,true);
        assertThrows(ServiceException.class,()->QualityService.validateResult(50,0,"","","",3,false,true));
        assertThrows(ServiceException.class,()->QualityService.validateResult(50,0,"","","",0,true,false));
        assertThrows(ServiceException.class,()->QualityService.validateResult(50,3,"划痕","HOLD","",0,false,false));
        assertThrows(ServiceException.class,()->QualityService.validateResult(3,4,"划痕","REWORK","",0,true,true));
        assertThrows(ServiceException.class,()->QualityService.validateResult(3,1,"其他","SCRAP","",0,false,true));
    }
}
