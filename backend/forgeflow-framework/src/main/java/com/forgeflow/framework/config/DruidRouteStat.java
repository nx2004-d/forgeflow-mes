package com.forgeflow.framework.config;

import com.alibaba.druid.support.http.stat.WebAppStat;
import com.alibaba.druid.support.http.stat.WebURIStat;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.HandlerMapping;

/** 只按 Spring MVC 匹配的路由模板建统计项，避免订单号、文件名和令牌占用独立条目。 */
final class DruidRouteStat extends WebAppStat
{
    private final String prefix;
    private int routeCount;

    DruidRouteStat(String contextPath, int maxSessions)
    {
        super(contextPath, maxSessions);
        prefix = "/".equals(contextPath) ? "" : contextPath;
    }

    @Override
    public WebURIStat getURIStat(String uri, boolean create)
    {
        // Druid 先查已有项，在请求结束后才创建新项，此时才有 MVC 的匹配结果。
        if (!create)
        {
            return super.getURIStat(uri, false);
        }
        String key = routeKey(uri);
        WebURIStat stat = super.getURIStat(key, false);
        return stat != null ? stat : registerRoute(key);
    }

    private String routeKey(String uri)
    {
        if ((getContextPath() + "error_404").equals(uri))
        {
            return uri;
        }
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        Object pattern = request == null ? null : request.getAttribute(
                HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return prefix + (pattern instanceof String ? pattern : "/__unmatched__");
    }

    private synchronized WebURIStat registerRoute(String key)
    {
        WebURIStat existing = super.getURIStat(key, false);
        if (existing != null)
        {
            return existing;
        }
        // 为超出容量的路由保留一项，避免并发首次访问耗尽 Druid 的 URI 表。
        if (routeCount >= getMaxStatUriCount() - 1)
        {
            return super.getURIStat(prefix + "/__other__", true);
        }
        routeCount++;
        return super.getURIStat(key, true);
    }

    @Override
    public synchronized void reset()
    {
        super.reset();
        routeCount = 0;
    }
}
