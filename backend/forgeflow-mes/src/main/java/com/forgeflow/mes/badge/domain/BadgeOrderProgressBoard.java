package com.forgeflow.mes.badge.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Order progress board grouped by production department.
 */
public class BadgeOrderProgressBoard
{
    private long total;

    private List<Department> departments = new ArrayList<Department>();

    private List<OrderRow> rows = new ArrayList<OrderRow>();

    public long getTotal()
    {
        return total;
    }

    public void setTotal(long total)
    {
        this.total = total;
    }

    public List<Department> getDepartments()
    {
        return departments;
    }

    public void setDepartments(List<Department> departments)
    {
        this.departments = departments;
    }

    public List<OrderRow> getRows()
    {
        return rows;
    }

    public void setRows(List<OrderRow> rows)
    {
        this.rows = rows;
    }

    public static class Department
    {
        private Long departmentId;
        private String departmentCode;
        private String departmentName;
        private String enableFlag;
        private Long sortOrder;

        public Long getDepartmentId()
        {
            return departmentId;
        }

        public void setDepartmentId(Long departmentId)
        {
            this.departmentId = departmentId;
        }

        public String getDepartmentCode()
        {
            return departmentCode;
        }

        public void setDepartmentCode(String departmentCode)
        {
            this.departmentCode = departmentCode;
        }

        public String getDepartmentName()
        {
            return departmentName;
        }

        public void setDepartmentName(String departmentName)
        {
            this.departmentName = departmentName;
        }

        public String getEnableFlag()
        {
            return enableFlag;
        }

        public void setEnableFlag(String enableFlag)
        {
            this.enableFlag = enableFlag;
        }

        public Long getSortOrder()
        {
            return sortOrder;
        }

        public void setSortOrder(Long sortOrder)
        {
            this.sortOrder = sortOrder;
        }
    }

    public static class OrderRow
    {
        private Long workorderId;
        private String orderNo;
        private String orderTitle;
        private String customerName;
        private BigDecimal quantity;
        private BigDecimal quantityProduced;
        private String unitName;
        private String status;
        private String currentDepartment;
        private Integer progressPercent;
        private Boolean reworkOccurred = false;
        private String productionStatus;
        private String flowStatus;
        private boolean overdue;
        @JsonIgnore
        private Long currentStageId;

        private String dueDate;

        public String getProductionStatus() { return productionStatus; }
        public void setProductionStatus(String value) { productionStatus = value; }
        public String getFlowStatus() { return flowStatus; }
        public void setFlowStatus(String value) { flowStatus = value; }
        public boolean isOverdue() { return overdue; }
        public void setOverdue(boolean value) { overdue = value; }
        public Long getCurrentStageId() { return currentStageId; }
        public void setCurrentStageId(Long value) { currentStageId = value; }

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date lastUpdated;

        private Map<String, DepartmentProgress> departmentProgress = new LinkedHashMap<String, DepartmentProgress>();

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

        public String getOrderTitle()
        {
            return orderTitle;
        }

        public void setOrderTitle(String orderTitle)
        {
            this.orderTitle = orderTitle;
        }

        public String getCustomerName()
        {
            return customerName;
        }

        public void setCustomerName(String customerName)
        {
            this.customerName = customerName;
        }

        public BigDecimal getQuantity()
        {
            return quantity;
        }

        public void setQuantity(BigDecimal quantity)
        {
            this.quantity = quantity;
        }

        public BigDecimal getQuantityProduced()
        {
            return quantityProduced;
        }

        public void setQuantityProduced(BigDecimal quantityProduced)
        {
            this.quantityProduced = quantityProduced;
        }

        public String getUnitName()
        {
            return unitName;
        }

        public void setUnitName(String unitName)
        {
            this.unitName = unitName;
        }

        public String getStatus()
        {
            return status;
        }

        public void setStatus(String status)
        {
            this.status = status;
        }

        public String getCurrentDepartment()
        {
            return currentDepartment;
        }

        public void setCurrentDepartment(String currentDepartment)
        {
            this.currentDepartment = currentDepartment;
        }

        public Integer getProgressPercent()
        {
            return progressPercent;
        }

        public void setProgressPercent(Integer progressPercent)
        {
            this.progressPercent = progressPercent;
        }

        public Boolean getReworkOccurred()
        {
            return reworkOccurred;
        }

        public void setReworkOccurred(Boolean reworkOccurred)
        {
            this.reworkOccurred = reworkOccurred;
        }

        public String getDueDate()
        {
            return dueDate;
        }

        public void setDueDate(String dueDate)
        {
            this.dueDate = dueDate;
        }

        public Date getLastUpdated()
        {
            return lastUpdated;
        }

        public void setLastUpdated(Date lastUpdated)
        {
            this.lastUpdated = lastUpdated;
        }

        public Map<String, DepartmentProgress> getDepartmentProgress()
        {
            return departmentProgress;
        }

        public void setDepartmentProgress(Map<String, DepartmentProgress> departmentProgress)
        {
            this.departmentProgress = departmentProgress;
        }
    }

    public static class DepartmentProgress
    {
        @JsonIgnore
        private Long workorderId;
        private Long stageId;
        private Integer seqNo;
        private Long departmentId;
        private String departmentCode;
        private String departmentName;
        private String status;
        private String processName;
        private String workstationName;
        private String operatorName;
        private BigDecimal quantityReported;
        private BigDecimal quantityCompleted;
        private Integer scanCount = 0;

        public Long getWorkorderId() { return workorderId; }
        public void setWorkorderId(Long value) { workorderId = value; }
        public Long getStageId() { return stageId; }
        public void setStageId(Long value) { stageId = value; }
        public Integer getSeqNo() { return seqNo; }
        public void setSeqNo(Integer value) { seqNo = value; }

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date startedAt;

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date completedAt;

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date lastUpdated;

        @JsonIgnore
        private Date statusUpdatedAt;

        public Long getDepartmentId()
        {
            return departmentId;
        }

        public void setDepartmentId(Long departmentId)
        {
            this.departmentId = departmentId;
        }

        public String getDepartmentCode()
        {
            return departmentCode;
        }

        public void setDepartmentCode(String departmentCode)
        {
            this.departmentCode = departmentCode;
        }

        public String getDepartmentName()
        {
            return departmentName;
        }

        public void setDepartmentName(String departmentName)
        {
            this.departmentName = departmentName;
        }

        public String getStatus()
        {
            return status;
        }

        public void setStatus(String status)
        {
            this.status = status;
        }

        public String getProcessName()
        {
            return processName;
        }

        public void setProcessName(String processName)
        {
            this.processName = processName;
        }

        public String getWorkstationName()
        {
            return workstationName;
        }

        public void setWorkstationName(String workstationName)
        {
            this.workstationName = workstationName;
        }

        public String getOperatorName()
        {
            return operatorName;
        }

        public void setOperatorName(String operatorName)
        {
            this.operatorName = operatorName;
        }

        public BigDecimal getQuantityReported()
        {
            return quantityReported;
        }

        public void setQuantityReported(BigDecimal quantityReported)
        {
            this.quantityReported = quantityReported;
        }

        public BigDecimal getQuantityCompleted()
        {
            return quantityCompleted;
        }

        public void setQuantityCompleted(BigDecimal quantityCompleted)
        {
            this.quantityCompleted = quantityCompleted;
        }

        public Integer getScanCount()
        {
            return scanCount;
        }

        public void setScanCount(Integer scanCount)
        {
            this.scanCount = scanCount;
        }

        public Date getStartedAt()
        {
            return startedAt;
        }

        public void setStartedAt(Date startedAt)
        {
            this.startedAt = startedAt;
        }

        public Date getCompletedAt()
        {
            return completedAt;
        }

        public void setCompletedAt(Date completedAt)
        {
            this.completedAt = completedAt;
        }

        public Date getLastUpdated()
        {
            return lastUpdated;
        }

        public void setLastUpdated(Date lastUpdated)
        {
            this.lastUpdated = lastUpdated;
        }

        public Date getStatusUpdatedAt()
        {
            return statusUpdatedAt;
        }

        public void setStatusUpdatedAt(Date statusUpdatedAt)
        {
            this.statusUpdatedAt = statusUpdatedAt;
        }
    }
}
