package com.forgeflow.mes.badge.domain;

import java.io.Serializable;

public class BadgeMiniWechatIdentity implements Serializable
{
    private static final long serialVersionUID = 1L;

    private String openId;
    private String unionId;

    public BadgeMiniWechatIdentity()
    {
    }

    public BadgeMiniWechatIdentity(String openId, String unionId)
    {
        this.openId = openId;
        this.unionId = unionId;
    }

    public String getOpenId()
    {
        return openId;
    }

    public void setOpenId(String openId)
    {
        this.openId = openId;
    }

    public String getUnionId()
    {
        return unionId;
    }

    public void setUnionId(String unionId)
    {
        this.unionId = unionId;
    }
}
