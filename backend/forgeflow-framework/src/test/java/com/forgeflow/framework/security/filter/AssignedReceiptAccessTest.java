package com.forgeflow.framework.security.filter;

import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.framework.web.service.SysPermissionService;
import com.forgeflow.framework.web.service.TokenService;
import com.forgeflow.system.service.ISysUserService;
import org.junit.Test;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.servlet.DispatcherType;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class AssignedReceiptAccessTest {
    private static final String RECEIVE = "badge:flow:receive";
    private static final String[] ROLES = {"printing_operator", "packaging_qc_operator"};
    private static final String[] RECEIPTS = {
        "GET /mes/routes/config",
        "GET /mes/routes/orders",
        "GET /mes/routes/orders/486",
        "GET /mes/plating/assigned-receipts",
        "POST /mes/plating/handoffs/15/confirm"
    };

    @Test
    public void bothOperatorsCanAccessReceiptsAfterPermissionIsGranted() throws Exception {
        for (String role : ROLES) {
            for (String request : RECEIPTS) {
                check(role, false, true, request, true);
            }
        }
    }

    @Test
    public void cachedPermissionCannotOutliveRevocation() throws Exception {
        for (String role : ROLES) {
            for (String request : RECEIPTS) {
                check(role, true, false, request, false);
                check(role, false, false, request, false);
            }
        }
    }

    @Test
    public void receiptPermissionDoesNotGrantManagementOrOtherRoutes() throws Exception {
        for (String role : ROLES) {
            for (String request : new String[]{
                    "POST /mes/routes/templates", "POST /mes/routes/presets",
                    "POST /mes/routes/orders/486/action", "POST /mes/routes/orders",
                    "POST /mes/routes/config", "GET /mes/routes/orders/0",
                    "GET /mes/routes/orders/12/logs", "GET /mes/routes/orders/abc",
                    "GET /mes/plating/assigned-receipts/15", "POST /mes/plating/assigned-receipts",
                    "GET /mes/plating/handoffs/15/confirm", "POST /mes/plating/handoffs/0/confirm",
                    "POST /mes/plating/handoffs/15/confirm/extra", "GET /system/user/list"}) {
                check(role, true, true, request, false);
            }
        }
    }

    @Test
    public void restrictedRolesOutsidePrintingAndPackagingKeepTheirScope() throws Exception {
        for (String role : new String[]{"stamping_operator", "shipping_operator", "coloring_operator", "mould_intake"}) {
            check(role, true, true, "GET /mes/routes/config", false);
            check(role, true, true, "GET /mes/plating/assigned-receipts", false);
        }
    }

    private static void check(String roleKey, boolean cached, boolean granted, String request, boolean allowed)
            throws Exception {
        String[] parts = request.split(" ", 2);
        String context = roleKey + " " + request;
        SysRole role = new SysRole();
        role.setRoleKey(roleKey);
        role.setStatus("0");
        SysUser user = new SysUser();
        user.setUserId(217L);
        user.setDeptId(8L);
        user.setStatus("0");
        user.setDelFlag("0");
        user.setRoles(Collections.singletonList(role));
        LoginUser login = new LoginUser(user.getUserId(), 8L, user, permissions(cached));

        JwtAuthenticationTokenFilter filter = new JwtAuthenticationTokenFilter();
        inject(filter, "tokenService", new TokenService() {
            @Override public LoginUser getLoginUser(HttpServletRequest ignored) { return login; }
            @Override public void verifyToken(LoginUser principal) { assertSame(login, principal); }
        });
        inject(filter, "userService", Proxy.newProxyInstance(ISysUserService.class.getClassLoader(),
                new Class<?>[]{ISysUserService.class}, (proxy, method, args) -> {
                    assertEquals("selectUserById", method.getName());
                    assertEquals(user.getUserId(), args[0]);
                    return user;
                }));
        inject(filter, "permissionService", new SysPermissionService() {
            @Override public Set<String> getMenuPermission(SysUser current) {
                assertSame(user, current);
                return permissions(granted);
            }
        });

        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getMethod": return parts[0];
                        case "getServletPath":
                        case "getRequestURI": return parts[1];
                        case "getDispatcherType": return DispatcherType.REQUEST;
                        case "getRemoteAddr": return "127.0.0.1";
                        case "isAsyncStarted": return false;
                        default: return null;
                    }
                });
        AtomicInteger status = new AtomicInteger(200);
        StringWriter body = new StringWriter();
        HttpServletResponse res = (HttpServletResponse) Proxy.newProxyInstance(HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class}, (proxy, method, args) -> {
                    if ("setStatus".equals(method.getName())) status.set((Integer) args[0]);
                    if ("getWriter".equals(method.getName())) return new PrintWriter(body);
                    return null;
                });

        SecurityContextHolder.clearContext();
        try {
            AtomicInteger calls = new AtomicInteger();
            filter.doFilter(req, res, (incoming, outgoing) -> {
                calls.incrementAndGet();
                assertSame(context, login, SecurityContextHolder.getContext().getAuthentication().getPrincipal());
            });
            assertEquals(context, allowed ? 1 : 0, calls.get());
            assertEquals(context, allowed ? 200 : HttpServletResponse.SC_FORBIDDEN, status.get());
            if (!allowed) assertTrue(context, body.toString().contains("\"code\":403"));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static Set<String> permissions(boolean granted) {
        return granted ? Collections.singleton(RECEIVE) : Collections.emptySet();
    }

    private static void inject(JwtAuthenticationTokenFilter filter, String fieldName, Object value) throws Exception {
        Field field = JwtAuthenticationTokenFilter.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(filter, value);
    }
}
