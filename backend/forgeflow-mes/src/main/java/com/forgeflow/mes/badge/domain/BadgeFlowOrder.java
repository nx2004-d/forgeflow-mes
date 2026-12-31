package com.forgeflow.mes.badge.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;
import java.util.Date;
import java.util.List;

/** Authoritative flow read model. The board projects a delivery reminder separately. */
@Data
public class BadgeFlowOrder {
    private Long flowId;
    private Long workorderId;
    private String orderNo;
    private String flowStatus;
    private String templateVersion;
    private Long currentStageId;
    private Long pendingReworkStageId;
    private Long returnStageId;
    private String qrPayload;
    private String qrWarning;
    private String createOperationId;
    private Long createdBy;
    private Long version;
    private Date createdAt;
    private Date updatedAt;
    private List<Stage> stages;
    private Stage currentStage;
    private int progressPercent;
    private boolean quantitySpecified;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer dueInDays;

    @Data
    public static class Stage {
        private Long stageId;
        private Long flowId;
        private Long workorderId;
        private Integer seqNo;
        private Long workshopId;
        private String workshopCodeSnapshot;
        private String workshopNameSnapshot;
        private String stageStatus;
        private Integer attemptNo;
        private Date handedOffAt;
        private Date receivedAt;
        private Date completedAt;
    }
}
