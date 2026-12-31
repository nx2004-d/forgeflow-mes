package com.forgeflow.mes.badge.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.forgeflow.common.core.domain.BaseEntity;

import java.util.Date;

/**
 * Customer-facing badge progress token.
 */
public class BadgePublicToken extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    private Long tokenId;
    private String token;
    private Long workorderId;
    private Long cardId;
    private String scope;
    private String isActive;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date expiresAt;

    private String publicTitle;
    private String publicStatus;

    @JsonFormat(pattern = "yyyy-MM-dd")
    private Date etaDate;

    private String logisticsNo;
    private String contactName;
    private String contactEmail;

    public Long getTokenId()
    {
        return tokenId;
    }

    public void setTokenId(Long tokenId)
    {
        this.tokenId = tokenId;
    }

    public String getToken()
    {
        return token;
    }

    public void setToken(String token)
    {
        this.token = token;
    }

    public Long getWorkorderId()
    {
        return workorderId;
    }

    public void setWorkorderId(Long workorderId)
    {
        this.workorderId = workorderId;
    }

    public Long getCardId()
    {
        return cardId;
    }

    public void setCardId(Long cardId)
    {
        this.cardId = cardId;
    }

    public String getScope()
    {
        return scope;
    }

    public void setScope(String scope)
    {
        this.scope = scope;
    }

    public String getIsActive()
    {
        return isActive;
    }

    public void setIsActive(String isActive)
    {
        this.isActive = isActive;
    }

    public Date getExpiresAt()
    {
        return expiresAt;
    }

    public void setExpiresAt(Date expiresAt)
    {
        this.expiresAt = expiresAt;
    }

    public String getPublicTitle()
    {
        return publicTitle;
    }

    public void setPublicTitle(String publicTitle)
    {
        this.publicTitle = publicTitle;
    }

    public String getPublicStatus()
    {
        return publicStatus;
    }

    public void setPublicStatus(String publicStatus)
    {
        this.publicStatus = publicStatus;
    }

    public Date getEtaDate()
    {
        return etaDate;
    }

    public void setEtaDate(Date etaDate)
    {
        this.etaDate = etaDate;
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
}
