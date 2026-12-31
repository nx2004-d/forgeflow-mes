package com.forgeflow.mes.badge.domain;

import java.io.Serializable;
import java.util.Date;

public class BadgeMiniBindCode implements Serializable
{
    private static final long serialVersionUID = 1L;

    private Long codeId;
    private Long userId;
    private String codeHash;
    private String status;
    private Date expireTime;
    private Date usedTime;
    private String createBy;
    private Date createTime;

    public Long getCodeId()
    {
        return codeId;
    }

    public void setCodeId(Long codeId)
    {
        this.codeId = codeId;
    }

    public Long getUserId()
    {
        return userId;
    }

    public void setUserId(Long userId)
    {
        this.userId = userId;
    }

    public String getCodeHash()
    {
        return codeHash;
    }

    public void setCodeHash(String codeHash)
    {
        this.codeHash = codeHash;
    }

    public String getStatus()
    {
        return status;
    }

    public void setStatus(String status)
    {
        this.status = status;
    }

    public Date getExpireTime()
    {
        return expireTime;
    }

    public void setExpireTime(Date expireTime)
    {
        this.expireTime = expireTime;
    }

    public Date getUsedTime()
    {
        return usedTime;
    }

    public void setUsedTime(Date usedTime)
    {
        this.usedTime = usedTime;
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
