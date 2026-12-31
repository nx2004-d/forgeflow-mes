package com.forgeflow.framework.security.filter;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.framework.web.service.SysPermissionService;
import com.forgeflow.framework.web.service.TokenService;
import com.forgeflow.system.service.ISysUserService;

/**
 * token过滤器 验证token有效性
 * 
 * @author ForgeFlow contributors
 */
@Component
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter
{
    private static final Set<String> MOULD_INTAKE_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals",
        "POST /mes/mould-intake/report", "GET /mes/mould-intake/lookup", "POST /mes/mould-intake/jump",
        "GET /mes/mould-intake/pending", "POST /mes/mould-intake/slot-photo", "POST /mes/mould-intake/slot-photo/remove",
        "POST /mes/mould-intake/finish", "POST /mes/mould-intake/reuse", "POST /mes/mould-intake/sets"
    ));
    private static final Set<String> PRINTING_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals", "GET /mes/printing/people",
        "GET /mes/printing/tasks", "GET /mes/printing/archive", "GET /mes/printing/reference", "POST /mes/printing/report",
        "GET /mes/printing/dispatch-queue", "GET /mes/printing/dispatch-queue/my-orders",
        "POST /mes/printing/dispatch-queue/receive"
    ));
    private static final Set<String> PLATING_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals", "GET /mes/plating/workbench",
        "GET /mes/plating/mobile/tasks", "POST /mes/plating/mobile/intake", "POST /mes/plating/mobile/intake-dispatch",
        "GET /mes/plating/dispatch-sources",
        "GET /mes/plating/tasks", "GET /mes/plating/eligible-orders", "POST /mes/plating/dispatches", "POST /mes/plating/corrections",
        "GET /mes/plating/scope", "GET /mes/plating/scan", "GET /mes/plating/scan-review", "POST /mes/plating/scan-review",
        "GET /mes/coating/workbench", "GET /mes/coating/lookup", "GET /mes/coating/reminders", "POST /mes/coating/unmatched"
    ));
    private static final Set<String> COLORING_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals", "GET /api/coloring/jobs",
        "GET /api/coloring/task-board", "POST /api/coloring/scan"
    ));
    private static final Set<String> STAMPING_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals", "GET /mes/stamping/orders"
    ));
    private static final Set<String> PACKAGING_QC_REQUESTS = new HashSet<>(Arrays.asList(
        "GET /getInfo", "GET /getRouters", "POST /logout", "GET /mes/production-arrivals",
        "GET /mes/packaging-qc/orders"
    ));
    private static final String PATH_ID = "[0-9]{1,19}";
    private static final String CONFIRM_HANDOFF = "/mes/plating/handoffs/[1-9][0-9]{0,18}/confirm";

    @Autowired
    private TokenService tokenService;

    @Autowired
    private ISysUserService userService;

    @Autowired
    private SysPermissionService permissionService;

    @Autowired(required = false)
    private McpRequestAuthenticator mcp;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException
    {
        String path = request.getServletPath();
        if ("/mcp/mes".equals(path))
        {
            // Neither a browser session nor a grant for another route can authorize an MCP call.
            if (mcp == null) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            org.springframework.security.core.Authentication identity = mcp.authenticate(request, response);
            if (identity == null) return;
            try {
                SecurityContextHolder.getContext().setAuthentication(identity);
                chain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
            }
            return;
        }
        LoginUser loginUser = tokenService.getLoginUser(request);
        boolean handoffRequest = stageHandoffAllowed(request.getMethod(), path);
        if (handoffRequest || path.startsWith("/mes/workshop/") || path.startsWith("/mes/quality/") || path.startsWith("/mes/routes/") || "/mes/production-arrivals".equals(path) || "/mes/printing/dispatch-queue".equals(path)
            || path.startsWith("/mes/mcp/") || path.startsWith("/mes/printing/dispatch-queue/")
            || path.startsWith("/mes/plating/") || path.startsWith("/mes/coating/") || path.startsWith("/mes/stamping/") || path.startsWith("/api/coloring/")
            || path.startsWith("/mes/packaging-qc/") || path.startsWith("/mes/shipping/")
            || isStampingUser(loginUser) || isPackagingUser(loginUser) || isShippingUser(loginUser))
        {
            loginUser = refreshWorkbenchAccess(loginUser);
        }
        boolean stampingUser = isStampingUser(loginUser);
        boolean packagingUser = isPackagingUser(loginUser);
        boolean shippingUser = isShippingUser(loginUser);
        boolean printingUser = loginUser != null && hasRole(loginUser, "printing_operator");
        boolean mouldUser = loginUser != null && hasRole(loginUser, "mould_intake");
        boolean platingUser = loginUser != null
            && (hasRole(loginUser, "plating_operator") || hasRole(loginUser, "plating_manager"));
        boolean canAccessPlating = loginUser != null && loginUser.getPermissions() != null
            && (loginUser.getPermissions().contains("mes:plating:work")
                || loginUser.getPermissions().contains("mes:plating:manage")
                || loginUser.getPermissions().contains("mes:coating:review")
                || loginUser.getPermissions().contains("mes:coating:reconcile")
                || loginUser.getPermissions().contains("badge:flow:receive"));
        boolean permittedPlatingRequest = canAccessPlating && platingAllowed(request);
        boolean coloringUser = loginUser != null && hasRole(loginUser, "coloring_operator");
        boolean receiptRequest = (packagingUser || printingUser)
            && assignedReceiptAllowed(loginUser, request.getMethod(), path);
        String forbiddenMessage = null;
        if (stampingUser || packagingUser || shippingUser)
        {
            boolean allowed = handoffRequest || receiptRequest || (stampingUser && stampingAllowed(request))
                || (packagingUser && packagingAllowed(request)) || (shippingUser && shippingAllowed(request));
            if (!allowed)
                forbiddenMessage = shippingUser ? "此账号仅可使用已分配的出货或品检工作台"
                    : stampingUser && packagingUser ? "此账号仅可使用冲压品检和包装品检"
                    : stampingUser ? "此账号仅可使用冲压品检" : "此账号仅可使用包装品检";
        }
        else if (coloringUser && !coloringAllowed(request) && !handoffRequest)
        {
            forbiddenMessage = "此账号仅可使用上色作业";
        }
        else if (!coloringUser && printingUser && !printingAllowed(request) && !permittedPlatingRequest
            && !handoffRequest && !receiptRequest)
        {
            forbiddenMessage = "此账号仅可使用印刷报工";
        }
        else if (!coloringUser && !printingUser && mouldUser && !mouldIntakeAllowed(request) && !permittedPlatingRequest && !handoffRequest)
        {
            forbiddenMessage = "此账号仅可提交刻模登记";
        }
        else if (!coloringUser && !printingUser && !mouldUser && platingUser && !platingAllowed(request) && !handoffRequest)
        {
            forbiddenMessage = "此账号仅可使用电镀工作台";
        }
        boolean personalQueue = "GET".equals(request.getMethod()) &&
            ("/mes/workshop/tasks".equals(path) || "/mes/workshop/alerts".equals(path));
        boolean alertChange = "POST".equals(request.getMethod()) && loginUser != null && loginUser.getPermissions() != null
            && ((loginUser.getPermissions().contains("mes:route:manage") && ("/mes/workshop/alerts/policy".equals(path)
                || path.matches("/mes/workshop/alerts/orders/"+PATH_ID+"/(pause|resume|deadline)")))
                || (loginUser.getPermissions().contains("badge:flow:rework:approve")
                    && path.matches("/mes/workshop/alerts/orders/"+PATH_ID+"/deadline")));
        // Access and approval scopes are checked independently by RouteWorkService.
        boolean reworkWorkbench=loginUser!=null && (("GET".equals(request.getMethod()) && ("/mes/routes/rework-workbench".equals(path) || "/mes/routes/rework-workbench/counts".equals(path)))
            || ("POST".equals(request.getMethod()) && path.matches("/mes/routes/rework-workbench/"+PATH_ID)));
        boolean lotRequest = ("GET".equals(request.getMethod()) || "POST".equals(request.getMethod()))
            && ("/mes/routes/lots".equals(path) || path.matches("/mes/routes/orders/"+PATH_ID+
                "/lots(/artwork|/photos(/"+PATH_ID+")?|/receipts/[a-fA-F0-9-]{36})?"));
        if (forbiddenMessage != null && !alertChange && !lotRequest && !personalQueue && !reworkWorkbench && !qualityAllowed(request.getMethod(),path))
        {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"code\":403,\"msg\":\"" + forbiddenMessage + "\"}");
            return;
        }
        if (StringUtils.isNotNull(loginUser) && StringUtils.isNull(SecurityUtils.getAuthentication()))
        {
            tokenService.verifyToken(loginUser);
            UsernamePasswordAuthenticationToken authenticationToken = new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities());
            authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authenticationToken);
        }
        chain.doFilter(request, response);
    }

    // 只开放签收页所需的读取和确认。工单归属、指定签收人和数量由业务服务逐次核对。
    static boolean assignedReceiptAllowed(LoginUser loginUser, String method, String path)
    {
        if (loginUser == null || loginUser.getPermissions() == null
            || !loginUser.getPermissions().contains("badge:flow:receive"))
        {
            return false;
        }
        if ("GET".equals(method))
        {
            return "/mes/plating/assigned-receipts".equals(path) || "/mes/routes/config".equals(path)
                || "/mes/routes/orders".equals(path) || path.matches("/mes/routes/orders/[1-9][0-9]{0,18}");
        }
        return "POST".equals(method) && path.matches(CONFIRM_HANDOFF);
    }

    // Workbench accounts use scoped quality records. Policy administration stays restricted.
    static boolean qualityAllowed(String method,String path)
    {
        String check="/mes/quality/checks/[1-9][0-9]{0,18}/";
        return "GET".equals(method) && ("/mes/quality/center".equals(path) || path.matches(check+"(photo|recheck|resume)"))
            || "POST".equals(method) && ("/mes/quality/checks".equals(path)
                || "/mes/quality/artwork/original".equals(path) || path.matches(check+"action"));
    }

    static boolean stageHandoffAllowed(String method, String path)
    {
        String prefix = "/mes/(?:stage-handoffs|flow-trial)";
        if ("GET".equals(method))
        {
            return path.matches(prefix + "/orders/[1-9][0-9]*") || path.equals("/mes/stage-handoffs/plating-orders")
                || path.equals("/mes/stage-handoffs/workbench-orders");
        }
        return "POST".equals(method) && path.matches(prefix + "/orders/[1-9][0-9]*/actions/"
                + "(request-first-stage|approve-first-stage|exception-receive|approve-exception|request-correction|confirm-correction)");
    }

    private LoginUser refreshWorkbenchAccess(LoginUser loginUser)
    {
        if (loginUser == null)
        {
            return null;
        }
        SysUser current = userService.selectUserById(loginUser.getUserId());
        if (current == null || !"0".equals(current.getStatus()) || !"0".equals(current.getDelFlag())
            || !SysPermissionService.retainActiveRoles(current))
        {
            tokenService.delLoginUser(loginUser.getToken());
            return null;
        }
        loginUser.setUser(current);
        loginUser.setDeptId(current.getDeptId());
        loginUser.setPermissions(permissionService.getMenuPermission(current));
        return loginUser;
    }

    private boolean isStampingUser(LoginUser loginUser)
    {
        return loginUser != null && (hasRole(loginUser, "stamping_operator")
            || hasRole(loginUser, "stamping_alloy_operator") || hasRole(loginUser, "stamping_other_operator"));
    }

    private boolean isPackagingUser(LoginUser loginUser)
    {
        return loginUser != null && hasRole(loginUser, "packaging_qc_operator");
    }

    private boolean isShippingUser(LoginUser loginUser)
    {
        return loginUser != null && hasRole(loginUser, "shipping_operator");
    }

    private boolean shippingAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        String order = "/mes/shipping/orders/" + PATH_ID;
        return "GET".equals(method) && ("/getInfo".equals(path) || "/getRouters".equals(path)
            || "/mes/shipping/orders".equals(path) || path.matches(order + "/(artworks|photos)/" + PATH_ID))
            || "POST".equals(method) && ("/logout".equals(path)
            || path.matches(order + "/(ship|photos|close|payment-reminder)"));
    }

    private boolean packagingAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        String order = "/mes/packaging-qc/orders/" + PATH_ID;
        return PACKAGING_QC_REQUESTS.contains(method + " " + path)
            || "GET".equals(method) && path.matches("/mes/(packaging-qc|shipping)/orders/" + PATH_ID + "/photos/" + PATH_ID)
            || "POST".equals(method) && (path.matches(order + "/(reviews|boxes|final-photo)")
                || path.matches("/mes/shipping/orders/" + PATH_ID + "/photos"));
    }

    private boolean stampingAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        String order = "/mes/stamping/orders/" + PATH_ID;
        return STAMPING_REQUESTS.contains(method + " " + path)
            || "GET".equals(method) && (path.matches(order + "/photos/" + PATH_ID)
                || path.matches(order + "/inspection-photos(?:/" + PATH_ID + ")?"))
            || "POST".equals(method) && path.matches(order + "/(reviews|mould-receipt|inspection-photos)");
    }

    private boolean hasRole(LoginUser loginUser, String key)
    {
        if (loginUser.getUser() == null || loginUser.getUser().isAdmin() || loginUser.getUser().getRoles() == null)
        {
            return false;
        }
        return loginUser.getUser().getRoles().stream()
            .map(SysRole::getRoleKey)
            .anyMatch(key::equals);
    }

    private boolean printingAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        return PRINTING_REQUESTS.contains(method + " " + path)
            || "GET".equals(method) && path.matches("/badge/flow/orders/[1-9][0-9]{0,18}/allowed-actions")
            || "POST".equals(method) && path.matches("/badge/flow/stages/[1-9][0-9]{0,18}/(receive-start|complete)")
            || ("GET".equals(method) || "POST".equals(method)) && path.matches("/mes/printing/orders/[0-9]{1,19}/photos(/workflow)?")
            || "POST".equals(method) && path.matches("/mes/printing/orders/[0-9]{1,19}/photos/(recognize|complete)")
            || "GET".equals(method) && path.matches("/mes/printing/orders/[0-9]{1,19}/(artwork|photos/(targets|[0-9]{1,19}))")
            || "GET".equals(method) && path.matches("/mes/printing/reference/[0-9]{1,9}/screens/[0-9]{1,19}")
            || "GET".equals(method) && path.matches("/mes/printing/tasks/[0-9]{1,19}/(history|screens(/[0-9]{1,19})?)");
    }

    private boolean mouldIntakeAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        return MOULD_INTAKE_REQUESTS.contains(method + " " + path)
            || "GET".equals(method) && (path.matches("/mes/mould-intake/pending/[0-9]{1,18}/artworks?")
                || path.matches("/mes/mould-intake/slot-photo/[0-9]{1,19}"));
    }

    private boolean platingAllowed(HttpServletRequest request)
    {
        String method = request.getMethod();
        String path = request.getServletPath();
        if (PLATING_REQUESTS.contains(method + " " + path))
        {
            return true;
        }
        if ("GET".equals(method))
        {
            return path.matches("/mes/plating/mobile/orders/[1-9][0-9]{0,18}(/artworks?)?")
                || path.matches("/mes/plating/dispatches/" + PATH_ID)
                || path.matches("/mes/coating/lots/" + PATH_ID)
                || path.matches("/mes/coating/lots/" + PATH_ID + "/proof-photos/" + PATH_ID + "/content")
                || path.matches("/mes/plating/eligible-orders/[1-9][0-9]{0,18}/artworks?")
                || path.matches("/mes/plating/returns/" + PATH_ID + "/photos/" + PATH_ID + "/content");
        }
        return "POST".equals(method)
            && (path.matches("/mes/plating/dispatches/" + PATH_ID + "/(returns|shortage-resolution)")
                || path.matches("/mes/coating/routes/" + PATH_ID)
                || path.matches("/mes/coating/lots/" + PATH_ID + "/(receive|makeup|proof|review|report|forward|exception-receive|reconcile)")
                || path.matches("/mes/plating/returns/" + PATH_ID + "/(inspect|handoffs|photos|replate-dispatches)")
                || path.matches("/mes/plating/inspections/" + PATH_ID + "/exception-decision")
                || path.matches("/mes/plating/handoff-lines/" + PATH_ID + "/review")
                || path.matches("/mes/plating/stages/" + PATH_ID + "/route-confirmation")
                || path.matches(CONFIRM_HANDOFF)
                || path.matches("/mes/plating/corrections/" + PATH_ID + "/confirm"));
    }

    private boolean coloringAllowed(HttpServletRequest request)
    {
        if (("GET".equals(request.getMethod()) && "/mes/routes/department-rework".equals(request.getServletPath()))
            || ("POST".equals(request.getMethod()) && request.getServletPath().matches("/mes/routes/department-rework/" + PATH_ID)))
            return true;
        String method = request.getMethod();
        String path = request.getServletPath();
        if (("GET".equals(method) && "/mes/plating/coloring-receipts".equals(path))
            || ("POST".equals(method) && path.matches(CONFIRM_HANDOFF))
            || COLORING_REQUESTS.contains(method + " " + path))
        {
            return true;
        }
        String job = "/api/coloring/jobs/" + PATH_ID;
        if ("GET".equals(method))
        {
            return path.matches(job + "(/progress|/artworks(/" + PATH_ID + "/content)?|/feedbacks)?")
                || "/api/coloring/design-snapshot".equals(path)
                || path.matches("/api/coloring/design-orders/" + PATH_ID + "/artworks(/" + PATH_ID + "/content)?")
                || path.matches("/api/coloring/photos/" + PATH_ID + "/content");
        }
        return "POST".equals(method)
            && (path.matches(job + "/(receive|assignments|inspections|progress/photos|progress/complete|reports|feedbacks|sample-decision)")
                || path.matches(job + "/assignments/" + PATH_ID + "(/void)?")
                || path.matches(job + "/progress/photos/" + PATH_ID + "/(replace|delete)"));
    }
}
