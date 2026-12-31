package com.forgeflow.web.controller.system;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.model.RegisterBody;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.framework.web.service.SysRegisterService;
import com.forgeflow.system.service.ISysConfigService;

/**
 * 注册验证
 * 
 * @author ForgeFlow contributors
 */
@RestController
public class SysRegisterController extends BaseController
{
    @Autowired
    private SysRegisterService registerService;

    @Autowired
    private ISysConfigService configService;

    @PostMapping("/register")
    public AjaxResult register(@RequestBody RegisterBody user)
    {
        if (!("true".equals(configService.selectConfigByKey("sys.account.registerUser"))))
        {
            return error("当前系统没有开启注册功能！");
        }
        String msg = registerService.register(user);
        return StringUtils.isEmpty(msg) ? success() : error(msg);
    }
}
