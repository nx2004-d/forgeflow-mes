package com.forgeflow.mes.badge;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService.Action;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.Arrays;
import static org.junit.Assert.*;

public class HistoricalUnknownFlowTest {
    private final BadgeFlowActionService actions = new BadgeFlowActionService(null, null, null, true);

    private Stage stage(long id, int seq, String code, String state) {
        Stage s = new Stage(); s.setStageId(id); s.setSeqNo(seq);
        s.setWorkshopCodeSnapshot(code); s.setStageStatus(state); return s;
    }
    private void validate(BadgeFlowOrder order, Stage current, Action action) {
        ReflectionTestUtils.invokeMethod(actions, "validate", order, current, action);
    }
    @Test public void unknownHistoricalArtworkAllowsSubsequentWorkButCannotImplyCustomerReceipt() {
        Stage artwork=stage(1,1,"FORGEFLOW-N001","HISTORICAL_UNKNOWN");
        Stage mould=stage(2,2,"FORGEFLOW-N002","DONE");
        Stage next=stage(3,3,"FORGEFLOW-N003","WAIT_RECEIVE");
        BadgeFlowOrder order=new BadgeFlowOrder(); order.setFlowStatus("ACTIVE");
        order.setStages(Arrays.asList(artwork,mould,next)); order.setCurrentStageId(3L);
        order.setCurrentStage(next);
        validate(order,next,Action.RECEIVE_START);
        next.setStageStatus("IN_PROGRESS"); validate(order,next,Action.COMPLETE);
        validate(order,next,Action.REQUEST_REWORK);
        next.setStageStatus("DONE"); order.setFlowStatus("WAIT_CLOSE"); order.setCurrentStageId(null);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,()->validate(order,null,Action.CLOSE)).getCode());
        assertEquals("KNOWN_STAGES_COMPLETED",ReflectionTestUtils.invokeMethod(actions,"completionEvent",order));
        assertEquals("HISTORICAL_UNKNOWN",artwork.getStageStatus());
        assertNull(artwork.getCompletedAt());
    }
    @Test public void unknownOtherStagesAndIncompleteRegularArtworkRemainBlocking() {
        Stage artwork=stage(1,1,"FORGEFLOW-N001","WAIT_RECEIVE");
        Stage mould=stage(2,2,"FORGEFLOW-N002","HISTORICAL_UNKNOWN");
        Stage next=stage(3,3,"FORGEFLOW-N003","WAIT_RECEIVE");
        BadgeFlowOrder order=new BadgeFlowOrder(); order.setFlowStatus("ACTIVE");
        order.setStages(Arrays.asList(artwork,mould,next)); order.setCurrentStageId(3L);
        order.setCurrentStage(next);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
            () -> validate(order,next,Action.RECEIVE_START)).getCode());
        artwork.setStageStatus("DONE");
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
            () -> validate(order,next,Action.RECEIVE_START)).getCode());
        next.setStageStatus("DONE"); order.setFlowStatus("WAIT_CLOSE"); order.setCurrentStageId(null);
        assertEquals(Integer.valueOf(409),assertThrows(ServiceException.class,
            () -> validate(order,null,Action.CLOSE)).getCode());
    }
}
