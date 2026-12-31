package com.forgeflow.mes.order.execution;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class MouldReportsTest {
    private static Map<String,Object> item(int number,Object photo) {
        Map<String,Object> set=new HashMap<>();
        set.put("setNo",number);
        set.put("photoId",photo);
        return set;
    }

    @Test public void singleOrCombinedReportsCountSetsIndependentlyOfOrderQuantity() {
        assertEquals(Collections.singletonMap(2,10L),MouldReports.sets(Collections.singletonList(item(2,"10")),2));
        assertEquals(2,MouldReports.sets(Arrays.asList(item(1,4L),item(2,8L)),2).size());
    }

    @Test public void rejectMissingPhotosRepeatsAndOutOfRangeNumbers() {
        for(Object invalid:Arrays.asList(null,Collections.emptyList(),Collections.singletonList(item(1,null)),
            Collections.singletonList(item(2,0)),Collections.singletonList(item(2,3)),
            Collections.singletonList(item(1,4.5)),Collections.singletonList(item(3,4)),
            Arrays.asList(item(1,4),item(2,4)),Arrays.asList(item(1,4),item(1,6))))
            assertThrows(ServiceException.class,()->MouldReports.sets(invalid,2));
        Map<String,Object> extra=item(1,4);
        extra.put("workorderId",108);
        assertThrows(ServiceException.class,()->MouldReports.sets(Collections.singletonList(extra),2));
    }
}
