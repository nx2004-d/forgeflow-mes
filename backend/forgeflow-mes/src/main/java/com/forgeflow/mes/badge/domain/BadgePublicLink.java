package com.forgeflow.mes.badge.domain;

/**
 * Publish result shown in the MES admin page.
 */
public class BadgePublicLink
{
    private String token;
    private String publicUrl;
    private String iframeCode;
    private String qrCodeUrl;

    public String getToken()
    {
        return token;
    }

    public void setToken(String token)
    {
        this.token = token;
    }

    public String getPublicUrl()
    {
        return publicUrl;
    }

    public void setPublicUrl(String publicUrl)
    {
        this.publicUrl = publicUrl;
    }

    public String getIframeCode()
    {
        return iframeCode;
    }

    public void setIframeCode(String iframeCode)
    {
        this.iframeCode = iframeCode;
    }

    public String getQrCodeUrl()
    {
        return qrCodeUrl;
    }

    public void setQrCodeUrl(String qrCodeUrl)
    {
        this.qrCodeUrl = qrCodeUrl;
    }
}
