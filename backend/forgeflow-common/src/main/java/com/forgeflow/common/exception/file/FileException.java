package com.forgeflow.common.exception.file;

import com.forgeflow.common.exception.base.BaseException;

/**
 * 文件信息异常类
 * 
 * @author ForgeFlow contributors
 */
public class FileException extends BaseException
{
    private static final long serialVersionUID = 1L;

    public FileException(String code, Object[] args)
    {
        super("file", code, args, null);
    }

}
