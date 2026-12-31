package com.forgeflow.mes.badge.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIncludeProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Sanitized customer-facing progress payload for badge orders.
 */
@JsonIncludeProperties({"orderNo", "title", "productName", "quantity", "unitName", "publicStatus",
    "dueDate", "etaDate", "lastUpdated", "batches"})
public class BadgePublicOrder
{
    private String orderNo;
    private String title;
    private String productName;
    private String specification;
    private BigDecimal quantity;
    private String unitName;
    private String customerName;
    private String internalStatus;
    private String publicStatus;
    private String logisticsNo;
    private String contactName;
    private String contactEmail;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private Date dueDate;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private Date etaDate;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date lastUpdated;

    private List<Batch> batches = new ArrayList<Batch>();

    public String getOrderNo()
    {
        return orderNo;
    }

    public void setOrderNo(String orderNo)
    {
        this.orderNo = orderNo;
    }

    public String getTitle()
    {
        return title;
    }

    public void setTitle(String title)
    {
        this.title = title;
    }

    public String getProductName()
    {
        return productName;
    }

    public void setProductName(String productName)
    {
        this.productName = productName;
    }

    public String getSpecification()
    {
        return specification;
    }

    public void setSpecification(String specification)
    {
        this.specification = specification;
    }

    public BigDecimal getQuantity()
    {
        return quantity;
    }

    public void setQuantity(BigDecimal quantity)
    {
        this.quantity = quantity;
    }

    public String getUnitName()
    {
        return unitName;
    }

    public void setUnitName(String unitName)
    {
        this.unitName = unitName;
    }

    public String getCustomerName()
    {
        return customerName;
    }

    public void setCustomerName(String customerName)
    {
        this.customerName = customerName;
    }

    public String getInternalStatus()
    {
        return internalStatus;
    }

    public void setInternalStatus(String internalStatus)
    {
        this.internalStatus = internalStatus;
    }

    public String getPublicStatus()
    {
        return publicStatus;
    }

    public void setPublicStatus(String publicStatus)
    {
        this.publicStatus = publicStatus;
    }

    public String getLogisticsNo()
    {
        return logisticsNo;
    }

    public void setLogisticsNo(String logisticsNo)
    {
        this.logisticsNo = logisticsNo;
    }

    public String getContactName()
    {
        return contactName;
    }

    public void setContactName(String contactName)
    {
        this.contactName = contactName;
    }

    public String getContactEmail()
    {
        return contactEmail;
    }

    public void setContactEmail(String contactEmail)
    {
        this.contactEmail = contactEmail;
    }

    public Date getDueDate()
    {
        return dueDate;
    }

    public void setDueDate(Date dueDate)
    {
        this.dueDate = dueDate;
    }

    public Date getEtaDate()
    {
        return etaDate;
    }

    public void setEtaDate(Date etaDate)
    {
        this.etaDate = etaDate;
    }

    public Date getLastUpdated()
    {
        return lastUpdated;
    }

    public void setLastUpdated(Date lastUpdated)
    {
        this.lastUpdated = lastUpdated;
    }

    public List<Batch> getBatches()
    {
        return batches;
    }

    public void setBatches(List<Batch> batches)
    {
        this.batches = batches;
    }

    @JsonIncludeProperties({"batchNo", "currentStep", "steps"})
    public static class Batch
    {
        private Long cardId;
        private String cardCode;
        private String batchNo;
        private String itemName;
        private BigDecimal quantity;
        private String status;
        private String currentStep;
        private List<Step> steps = new ArrayList<Step>();

        public Long getCardId()
        {
            return cardId;
        }

        public void setCardId(Long cardId)
        {
            this.cardId = cardId;
        }

        public String getCardCode()
        {
            return cardCode;
        }

        public void setCardCode(String cardCode)
        {
            this.cardCode = cardCode;
        }

        public String getBatchNo()
        {
            return batchNo;
        }

        public void setBatchNo(String batchNo)
        {
            this.batchNo = batchNo;
        }

        public String getItemName()
        {
            return itemName;
        }

        public void setItemName(String itemName)
        {
            this.itemName = itemName;
        }

        public BigDecimal getQuantity()
        {
            return quantity;
        }

        public void setQuantity(BigDecimal quantity)
        {
            this.quantity = quantity;
        }

        public String getStatus()
        {
            return status;
        }

        public void setStatus(String status)
        {
            this.status = status;
        }

        public String getCurrentStep()
        {
            return currentStep;
        }

        public void setCurrentStep(String currentStep)
        {
            this.currentStep = currentStep;
        }

        public List<Step> getSteps()
        {
            return steps;
        }

        public void setSteps(List<Step> steps)
        {
            this.steps = steps;
        }
    }

    @JsonIncludeProperties({"seqNum", "stepName", "status"})
    public static class Step
    {
        private Long seqNum;
        private String stepCode;
        private String stepName;
        private String status;
        private BigDecimal inputQty;
        private BigDecimal outputQty;
        private BigDecimal defectQty;

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date startedAt;

        @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
        private Date completedAt;

        public Long getSeqNum()
        {
            return seqNum;
        }

        public void setSeqNum(Long seqNum)
        {
            this.seqNum = seqNum;
        }

        public String getStepCode()
        {
            return stepCode;
        }

        public void setStepCode(String stepCode)
        {
            this.stepCode = stepCode;
        }

        public String getStepName()
        {
            return stepName;
        }

        public void setStepName(String stepName)
        {
            this.stepName = stepName;
        }

        public String getStatus()
        {
            return status;
        }

        public void setStatus(String status)
        {
            this.status = status;
        }

        public BigDecimal getInputQty()
        {
            return inputQty;
        }

        public void setInputQty(BigDecimal inputQty)
        {
            this.inputQty = inputQty;
        }

        public BigDecimal getOutputQty()
        {
            return outputQty;
        }

        public void setOutputQty(BigDecimal outputQty)
        {
            this.outputQty = outputQty;
        }

        public BigDecimal getDefectQty()
        {
            return defectQty;
        }

        public void setDefectQty(BigDecimal defectQty)
        {
            this.defectQty = defectQty;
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
    }
}
