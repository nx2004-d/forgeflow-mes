package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class RecognitionLoopTest {
    @Test public void ocrCodesAreCandidateOnlyAndDeduplicated(){
        assertEquals(Arrays.asList("970104G01","970105V01"),RecognitionLoopService.extractCodes("970104g01 970104G01 970105V01 xx970104G01Z"));
    }
    @Test public void rejectsIncompleteAndOutOfBoundsRoi(){
        assertNull(RecognitionLoopService.roi(null,null,null,null));
        assertEquals(500,RecognitionLoopService.roi(100,100,500,500).get("width"));
        assertThrows(ServiceException.class,()->RecognitionLoopService.roi(0,null,100,100));
        assertThrows(ServiceException.class,()->RecognitionLoopService.roi(900,100,101,100));
    }
    @Test public void modelCannotInventCandidatesOrReportCalibratedConfidence(){
        Map<String,Object> allowed=new LinkedHashMap<>();allowed.put("workorderId",7);allowed.put("artworkId",11);
        Map<String,Object> valid=new LinkedHashMap<>();valid.put("workorderId",7);valid.put("artworkId",11);valid.put("verdict","相似");
        Map<String,Object> invented=new LinkedHashMap<>();invented.put("workorderId",8);invented.put("artworkId",12);invented.put("verdict","相似");
        Map<String,Object> answer=new LinkedHashMap<>();answer.put("summary","test");answer.put("references",Arrays.asList(valid,invented));
        Map<String,Object> result=RecognitionLoopService.sanitizeApi(answer,Collections.singletonList(allowed));
        assertEquals(false,result.get("confidenceCalibrated"));assertEquals(true,result.get("complete"));assertEquals(1,((List<?>)result.get("references")).size());
        answer.put("references",Collections.singletonList(invented));result=RecognitionLoopService.sanitizeApi(answer,Collections.singletonList(allowed));
        assertEquals(false,result.get("complete"));assertTrue(((List<?>)result.get("references")).isEmpty());
    }
}
