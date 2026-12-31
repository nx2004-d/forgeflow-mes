package com.forgeflow.mes.badge.domain;

import java.io.Serializable;
import java.util.Date;

/**
 * Production department authorization for a MES user.
 */
public class BadgeUserDepartment implements Serializable
{
    private static final long serialVersionUID = 1L;

    private Long userId;
    private Long workshopId;
    private String workshopCode;
    private String workshopName;
    private String primaryFlag;
    private Long sortOrder;
    private String createBy;
    private Date createTime;

    public Long getUserId()
    {
        return userId;
    }

    public void setUserId(Long userId)
    {
        this.userId = userId;
    }

    public Long getWorkshopId()
    {
        return workshopId;
    }

    public void setWorkshopId(Long workshopId)
    {
        this.workshopId = workshopId;
    }

    public String getWorkshopCode()
    {
        return workshopCode;
    }

    public void setWorkshopCode(String workshopCode)
    {
        this.workshopCode = workshopCode;
    }

    public String getWorkshopName()
    {
        return workshopName;
    }

    public void setWorkshopName(String workshopName)
    {
        this.workshopName = workshopName;
    }

    public String getPrimaryFlag()
    {
        return primaryFlag;
    }

    public void setPrimaryFlag(String primaryFlag)
    {
        this.primaryFlag = primaryFlag;
    }

    public Long getSortOrder()
    {
        return sortOrder;
    }

    public void setSortOrder(Long sortOrder)
    {
        this.sortOrder = sortOrder;
    }

    public String getCreateBy()
    {
        return createBy;
    }

    public void setCreateBy(String createBy)
    {
        this.createBy = createBy;
    }

    public Date getCreateTime()
    {
        return createTime;
    }

    public void setCreateTime(Date createTime)
    {
        this.createTime = createTime;
    }
}
