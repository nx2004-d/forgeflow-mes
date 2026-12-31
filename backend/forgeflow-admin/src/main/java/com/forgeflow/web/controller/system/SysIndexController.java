package com.forgeflow.web.controller.system;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.forgeflow.common.config.ForgeflowConfig;
import com.forgeflow.common.utils.StringUtils;

/**
 * 首页
 *
 * @author ForgeFlow contributors
 */
@RestController
public class SysIndexController
{
    /** 系统基础配置 */
    @Autowired
    private ForgeflowConfig forgeflowConfig;

    /**
     * 访问首页，提示语
     */
    @RequestMapping("/")
    public String index()
    {
        return StringUtils.format("欢迎使用{}，当前版本：v{}，请通过前端地址访问。", forgeflowConfig.getName(), forgeflowConfig.getVersion());
    }
}
