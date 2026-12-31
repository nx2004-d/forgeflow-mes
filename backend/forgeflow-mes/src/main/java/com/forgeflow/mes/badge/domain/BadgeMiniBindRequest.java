package com.forgeflow.mes.badge.domain;

public class BadgeMiniBindRequest
{
    private String sessionTicket;
    private String bindCode;

    public String getSessionTicket()
    {
        return sessionTicket;
    }

    public void setSessionTicket(String sessionTicket)
    {
        this.sessionTicket = sessionTicket;
    }

    public String getBindCode()
    {
        return bindCode;
    }

    public void setBindCode(String bindCode)
    {
        this.bindCode = bindCode;
    }
}
