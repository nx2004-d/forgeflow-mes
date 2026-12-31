package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class PrintingPhotoMarkTest {
    private final String batch = "b9099f23-6786-4ecd-8ff9-be73f7070db8";

    @Test public void legacyRequestsCanBeReplayedAndClassifiedPayloadUsesCanonicalOrderIds() {
        assertNull(PrintingPhotoMark.parse(5L,null,null,null,null));
        PrintingPhotoMark mark = PrintingPhotoMark.parse(5L,"BULK","MULTI","9,6",batch);
        assertEquals(Arrays.asList(6L,9L),mark.targets);
        assertEquals(batch,mark.captureBatchId);
        assertEquals(1,PrintingPhotoMark.parse(5L,"SAMPLE","MULTI","6",batch).targets.size());
    }

    @Test public void singlePhotoMustNameItsEntryAndTargetsMustBeDistinct() {
        assertThrows(ServiceException.class,() -> PrintingPhotoMark.parse(5L,"SAMPLE","SINGLE","6",batch));
        assertThrows(ServiceException.class,() -> PrintingPhotoMark.parse(5L,"BULK","MULTI","6,6",batch));
        assertThrows(ServiceException.class,() -> PrintingPhotoMark.parse(5L,"SAMPLE",null,"5",batch));
        assertThrows(ServiceException.class,() -> PrintingPhotoMark.parse(5L,"BULK","MULTI","9223372036854775808",batch));
    }
}
