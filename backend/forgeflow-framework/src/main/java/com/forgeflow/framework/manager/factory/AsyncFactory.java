package com.forgeflow.framework.manager.factory;

import java.util.TimerTask;
import com.forgeflow.framework.manager.AsyncManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.forgeflow.common.constant.Constants;
import com.forgeflow.common.utils.LogUtils;
import com.forgeflow.common.utils.ServletUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.common.utils.ip.AddressUtils;
import com.forgeflow.common.utils.ip.IpUtils;
import com.forgeflow.common.utils.spring.SpringUtils;
import com.forgeflow.system.domain.SysLogininfor;
import com.forgeflow.system.domain.SysOperLog;
import com.forgeflow.system.service.ISysLogininforService;
import com.forgeflow.system.service.ISysOperLogService;
import eu.bitwalker.useragentutils.UserAgent;

/**
 * 异步工厂（产生任务用）
 * 
 * @author ForgeFlow contributors
 */
public class AsyncFactory
{
    private static final Logger sys_user_logger = LoggerFactory.getLogger("sys-user");

    /**
     * 记录登录信息
     * 
     * @param username 用户名
     * @param status 状态
     * @param message 消息
     * @param args 列表
     * @return 任务task
     */
    public static TimerTask recordLogininfor(final String username, final String status, final String message,
            final Object... args)
    {
        final UserAgent userAgent = UserAgent.parseUserAgentString(ServletUtils.getRequest().getHeader("User-Agent"));
        final String ip = IpUtils.getIpAddr(ServletUtils.getRequest());
        return new TimerTask()
        {
            @Override
            public void run()
            {
                String address = AddressUtils.getRealAddressByIP(ip);
                StringBuilder s = new StringBuilder();
                s.append(LogUtils.getBlock(ip));
                s.append(address);
                s.append(LogUtils.getBlock(username));
                s.append(LogUtils.getBlock(status));
                s.append(LogUtils.getBlock(message));
                // 打印信息到日志
                sys_user_logger.info(s.toString(), args);
                // 获取客户端操作系统
                String os = userAgent.getOperatingSystem().getName();
                // 获取客户端浏览器
                String browser = userAgent.getBrowser().getName();
                // 封装对象
                SysLogininfor logininfor = new SysLogininfor();
                logininfor.setUserName(username);
                logininfor.setIpaddr(ip);
                logininfor.setLoginLocation(address);
                logininfor.setBrowser(browser);
                logininfor.setOs(os);
                logininfor.setMsg(message);
                // 日志状态
                if (StringUtils.equalsAny(status, Constants.LOGIN_SUCCESS, Constants.LOGOUT, Constants.REGISTER))
                {
                    logininfor.setStatus(Constants.SUCCESS);
                }
                else if (Constants.LOGIN_FAIL.equals(status))
                {
                    logininfor.setStatus(Constants.FAIL);
                }
                // 插入数据
                SpringUtils.getBean(ISysLogininforService.class).insertLogininfor(logininfor);
            }
        };
    }

    private static final OperLogBatcher OPER_LOGS = new OperLogBatcher(
        task -> AsyncManager.me().execute(task),
        logs -> {
            for (SysOperLog entry : logs)
            {
                entry.setOperLocation(AddressUtils.getRealAddressByIP(entry.getOperIp()));
            }
            SpringUtils.getBean(ISysOperLogService.class).insertOperlogs(logs);
        });

    public static void recordOper(SysOperLog log)
    {
        OPER_LOGS.add(log);
    }
}
