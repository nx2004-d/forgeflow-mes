package com.forgeflow.mes.badge.domain;

import lombok.Data;
import javax.validation.constraints.*;

@Data
public class BadgeFlowActionRequest {
    @NotBlank
    @Pattern(regexp="[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private String operationId;
    @NotNull @Min(0)
    private Long expectedVersion;
    private Long targetStageId;
    @Pattern(regexp="[0-9a-f]{64}")
    private String reviewVersion;
    @Min(1)
    private Integer handoffQuantity;
    @Size(max=1000)
    private String remark;
}
