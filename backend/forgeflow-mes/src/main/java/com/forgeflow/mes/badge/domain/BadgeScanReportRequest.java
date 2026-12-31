package com.forgeflow.mes.badge.domain;

import java.math.BigDecimal;

/**
 * Lightweight production progress submission from the badge scan page.
 */
public class BadgeScanReportRequest
{
    private Long workorderId;
    private String orderNo;
    private Long workshopId;
    private Long workstationId;
    private Long processId;
    private BigDecimal quantity;
    private String progressStatus;
    private String reporterName;
    private String remark;
    private String evidenceUrls;

    public Long getWorkorderId()
    {
        return workorderId;
    }

    public void setWorkorderId(Long workorderId)
    {
        this.workorderId = workorderId;
    }

    public String getOrderNo()
    {
        return orderNo;
    }

    public void setOrderNo(String orderNo)
    {
        this.orderNo = orderNo;
    }

    public Long getWorkstationId()
    {
        return workstationId;
    }

    public Long getWorkshopId()
    {
        return workshopId;
    }

    public void setWorkshopId(Long workshopId)
    {
        this.workshopId = workshopId;
    }

    public Long getDepartmentId()
    {
        return workshopId;
    }

    public void setDepartmentId(Long departmentId)
    {
        this.workshopId = departmentId;
    }

    public void setWorkstationId(Long workstationId)
    {
        this.workstationId = workstationId;
    }

    public Long getProcessId()
    {
        return processId;
    }

    public void setProcessId(Long processId)
    {
        this.processId = processId;
    }

    public BigDecimal getQuantity()
    {
        return quantity;
    }

    public void setQuantity(BigDecimal quantity)
    {
        this.quantity = quantity;
    }

    public String getProgressStatus()
    {
        return progressStatus;
    }

    public void setProgressStatus(String progressStatus)
    {
        this.progressStatus = progressStatus;
    }

    public String getReporterName()
    {
        return reporterName;
    }

    public void setReporterName(String reporterName)
    {
        this.reporterName = reporterName;
    }

    public String getRemark()
    {
        return remark;
    }

    public void setRemark(String remark)
    {
        this.remark = remark;
    }

    public String getEvidenceUrls()
    {
        return evidenceUrls;
    }

    public void setEvidenceUrls(String evidenceUrls)
    {
        this.evidenceUrls = evidenceUrls;
    }
}
