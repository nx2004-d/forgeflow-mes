package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import java.math.BigDecimal;
import org.junit.Test;
import static org.junit.Assert.*;

public class PackagingInspectionServiceTest {
    @Test public void acceptsVersionAndDistinctFinalProductEvidenceForTheReviewedLot() throws Exception {
        PackagingInspectionService.ReviewInput review = new ObjectMapper().readValue(
            "{\"batchNo\":\"FINAL-20\",\"attemptNo\":2,\"version\":0,\"photoId\":457}",
            PackagingInspectionService.ReviewInput.class);
        assertEquals("FINAL-20", review.batchNo);
        assertEquals(Integer.valueOf(2), review.attemptNo);
        assertEquals(Long.valueOf(0), review.version);
        assertEquals(Long.valueOf(457), review.photoId);
        assertThrows(ServiceException.class, () -> PackagingInspectionService.requireFinalPhoto(false, review.photoId));
        assertThrows(ServiceException.class, () -> PackagingInspectionService.requireFinalPhoto(true, null));
        assertThrows(ServiceException.class, () -> PackagingInspectionService.requireFinalPhoto(true, 0L));
        PackagingInspectionService.requireFinalPhoto(true, review.photoId);
        PackagingInspectionService.requireFinalPhoto(false, null);
    }

    @Test public void autoBoxOnlyAcceptsTheServersOwnOrderAndSources() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        PackagingInspectionController controller = new PackagingInspectionController(null);
        String base = "{\"version\":0,\"attemptNo\":1,\"operationId\":\"8ad10be2-6f18-46b6-b160-152867843757\"";
        for (String extra : new String[]{ "\"boxNo\":\"OTHER\"", "\"orderId\":51", "\"lines\":[]", "\"quantity\":200" }) {
            assertEquals(Integer.valueOf(400),assertThrows(ServiceException.class,
                () -> controller.box(1,mapper.readTree(base+","+extra+"}"))).getCode());
        }
        assertThrows(ServiceException.class,()->controller.box(1,mapper.readTree(base.replace(":0,",":0.5,")+"}")));
        assertThrows(ServiceException.class,()->controller.addFinalPhoto(1,mapper.readTree("{\"version\":0,\"attemptNo\":1,\"photoId\":1.1}")));
    }

    @Test public void supportsWholeAndPartialRejectionButNeverExceedsPhysicalCount() {
        PackagingInspectionService.ReviewInput input = new PackagingInspectionService.ReviewInput();
        input.photoPass = false;
        assertEquals(50, PackagingInspectionService.rejected(input, 50));
        input.rejected = BigDecimal.valueOf(3);
        assertEquals(3, PackagingInspectionService.rejected(input, 50));
        input.photoPass = true;
        assertThrows(ServiceException.class, () -> PackagingInspectionService.rejected(input, 50));
        input.photoPass = false;
        for (String count : new String[]{"-1", "0", "0.1", "51", "4294967299"}) {
            input.rejected = new BigDecimal(count);
            assertThrows(ServiceException.class, () -> PackagingInspectionService.rejected(input, 50));
        }
    }
}
