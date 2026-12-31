package com.forgeflow.common.exception.user;

/**
 * 验证码失效异常类
 * 
 * @author ForgeFlow contributors
 */
public class CaptchaExpireException extends UserException
{
    private static final long serialVersionUID = 1L;

    public CaptchaExpireException()
    {
        super("user.jcaptcha.expire", null);
    }
}
