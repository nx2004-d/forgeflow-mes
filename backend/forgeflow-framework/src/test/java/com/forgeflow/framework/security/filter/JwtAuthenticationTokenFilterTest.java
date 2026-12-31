package com.forgeflow.framework.security.filter;

import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 上色作业账号的接口白名单回归测试。
 *
 * 背景：反馈流和打样决策是本次新增的上色接口。白名单没有登记时，请求会在
 * 进入控制器之前被过滤器拦下并返回 403，接口代码一次都跑不到，前端表现为
 * "提交反馈没反应"。这里锁定白名单必须覆盖控制器暴露的全部上色写入端点。
 */
public class JwtAuthenticationTokenFilterTest
{
    @Test
    public void dedicatedStationsCanPresentOnlyAnInspectionTicketForArtwork()
    {
        String endpoint="/mes/quality/artwork/original";
        assertTrue(JwtAuthenticationTokenFilter.qualityAllowed("POST",endpoint));
        assertFalse(JwtAuthenticationTokenFilter.qualityAllowed("GET",endpoint));
        assertFalse(JwtAuthenticationTokenFilter.qualityAllowed("POST",endpoint+"/1"));
        assertFalse(JwtAuthenticationTokenFilter.qualityAllowed("POST","/mes/quality/artwork"));
        assertFalse(JwtAuthenticationTokenFilter.qualityAllowed("GET","/mes/quality/artwork"));
        assertFalse(JwtAuthenticationTokenFilter.qualityAllowed("POST","/mes/mcp/grants"));
    }

    @Test
    public void coloringOperatorCanReadTheTaskBoard()
    {
        assertTrue(allowed("GET", "/api/coloring/task-board"));
        assertTrue(allowed("GET", "/api/coloring/jobs"));
        assertTrue(allowed("GET", "/api/coloring/design-snapshot"));
        assertTrue(allowed("GET", "/api/coloring/jobs/3"));
        assertTrue(allowed("GET", "/api/coloring/jobs/3/progress"));
        assertTrue(allowed("GET", "/api/coloring/jobs/3/artworks"));
        assertTrue(allowed("GET", "/api/coloring/design-orders/100001/artworks"));
        assertTrue(allowed("GET", "/api/coloring/photos/9/content"));
    }

    @Test
    public void coloringOperatorCanWriteFeedback()
    {
        assertTrue(allowed("GET", "/api/coloring/jobs/3/feedbacks"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/feedbacks"));
    }

    @Test
    public void coloringOperatorCanRegisterSampleDecision()
    {
        assertTrue(allowed("POST", "/api/coloring/jobs/3/sample-decision"));
    }

    @Test
    public void coloringOperatorKeepsTheEarlierWriteEndpoints()
    {
        assertTrue(allowed("POST", "/api/coloring/scan"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/receive"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/assignments"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/assignments/7"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/assignments/7/void"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/inspections"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/progress/photos"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/progress/photos/9/replace"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/progress/photos/9/delete"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/progress/complete"));
        assertTrue(allowed("POST", "/api/coloring/jobs/3/reports"));
    }

    @Test
    public void coloringOperatorCannotReachOtherModules()
    {
        assertFalse(allowed("GET", "/system/user/list"));
        assertFalse(allowed("POST", "/system/user"));
        assertFalse(allowed("GET", "/mes/plating/workbench"));
        assertFalse(allowed("GET", "/mes/stamping/orders"));
        assertFalse(allowed("POST", "/mes/packaging-qc/orders"));
    }

    @Test
    public void coloringOperatorCannotForgePathsOutsideColoring()
    {
        assertFalse(allowed("POST", "/api/coloring/jobs/3/feedbacks/../../admin"));
        assertFalse(allowed("POST", "/api/coloring/jobs/abc/feedbacks"));
        assertFalse(allowed("GET", "/api/coloring/jobs/3/feedbacks/extra"));
        assertFalse(allowed("DELETE", "/api/coloring/jobs/3/feedbacks"));
    }

    @Test
    public void stampingOperatorCanUploadAndReadOnlyScopedInspectionPhotos()
    {
        String photos = "/mes/stamping/orders/12/inspection-photos";
        assertTrue(allowed("stampingAllowed", "GET", photos));
        assertTrue(allowed("stampingAllowed", "POST", photos));
        assertTrue(allowed("stampingAllowed", "GET", photos + "/32"));
        assertFalse(allowed("stampingAllowed", "POST", photos + "/32"));
        assertFalse(allowed("stampingAllowed", "GET", "/mes/orders/12/stage-photos/32/content"));
    }

    @Test
    public void platingOperatorCanReadOnlyScopedCoatingProofContent()
    {
        String photo = "/mes/coating/lots/12/proof-photos/32/content";
        assertTrue(allowed("platingAllowed", "GET", "/mes/plating/tasks"));
        assertTrue(allowed("platingAllowed", "POST", "/mes/coating/lots/12/proof"));
        assertTrue(allowed("platingAllowed", "GET", photo));
        assertFalse(allowed("platingAllowed", "POST", photo));
        assertFalse(allowed("platingAllowed", "GET", "/mes/orders/12/stage-photos/32/content"));
    }

    @Test
    public void platingOperatorCanSelectSourcesAndQuickDispatchOnlyOnTheScopedRoutes()
    {
        String base = "/mes/plating/";
        assertTrue(allowed("platingAllowed", "GET", base + "dispatch-sources"));
        assertFalse(allowed("platingAllowed", "POST", base + "dispatch-sources"));
        assertFalse(allowed("platingAllowed", "GET", base + "dispatch-sources/12"));
        assertTrue(allowed("platingAllowed", "POST", base + "mobile/intake-dispatch"));
        assertFalse(allowed("platingAllowed", "GET", base + "mobile/intake-dispatch"));
        assertFalse(allowed("platingAllowed", "POST", base + "mobile/intake-dispatch/extra"));
        assertFalse(allowed("platingAllowed", "GET", "/mes/orders/12/artworks"));
        assertFalse(allowed("GET", base + "dispatch-sources"));
        assertFalse(allowed("POST", base + "mobile/intake-dispatch"));
        for (String resource : new String[]{"eligible-orders/", "mobile/orders/"})
        {
            String path = base + resource;
            assertTrue(allowed("platingAllowed", "GET", path + "129001/artwork"));
            assertTrue(allowed("platingAllowed", "GET", path + "5390000003290/artworks"));
            assertFalse(allowed("platingAllowed", "GET", path + "0/artworks"));
            assertFalse(allowed("platingAllowed", "GET", path + "12345678901234567890/artworks"));
            assertFalse(allowed("platingAllowed", "GET", path + "x/artworks"));
            assertFalse(allowed("platingAllowed", "GET", path + "12/artworks/5"));
            assertFalse(allowed("platingAllowed", "POST", path + "12/artworks"));
            assertFalse(allowed("GET", path + "12/artworks"));
        }
    }

    @Test
    public void workbenchRolesCanReachOnlyScopedStageHandoffRoutes()
    {
        assertTrue(JwtAuthenticationTokenFilter.stageHandoffAllowed("GET", "/mes/stage-handoffs/orders/12"));
        assertTrue(JwtAuthenticationTokenFilter.stageHandoffAllowed("GET", "/mes/stage-handoffs/plating-orders"));
        assertTrue(JwtAuthenticationTokenFilter.stageHandoffAllowed("POST", "/mes/stage-handoffs/orders/12/actions/confirm-correction"));
        assertFalse(JwtAuthenticationTokenFilter.stageHandoffAllowed("POST", "/mes/stage-handoffs/plating-orders"));
        assertFalse(JwtAuthenticationTokenFilter.stageHandoffAllowed("POST", "/mes/stage-handoffs/orders/12/actions/delete"));
    }

    @Test
    public void mobilePlatingAndColoringKeepSeparateQueues()
    {
        String base = "/mes/plating/mobile/";
        assertTrue(allowed("platingAllowed", "GET", base + "tasks"));
        assertTrue(allowed("platingAllowed", "GET", base + "orders/12/artwork"));
        assertTrue(allowed("platingAllowed", "GET", base + "orders/12"));
        assertTrue(allowed("platingAllowed", "POST", base + "intake"));
        assertFalse(allowed("platingAllowed", "POST", base + "orders/12/artwork"));
        assertFalse(allowed("platingAllowed", "GET", base + "orders/12/other"));
        assertFalse(allowed("GET", base + "tasks"));
        assertFalse(allowed("POST", base + "intake"));
        assertTrue(allowed("GET", "/mes/plating/coloring-receipts"));
        assertTrue(allowed("POST", "/mes/plating/handoffs/42/confirm"));
        assertFalse(allowed("POST", "/mes/plating/corrections/42/confirm"));
        assertFalse(allowed("GET", "/mes/plating/handoffs/42/confirm"));
    }

    @Test
    public void shippingDoesNotGrantSalesOrBoxPermissions()
    {
        String pack="/mes/packaging-qc/orders/8/";
        String ship="/mes/shipping/orders/8/";
        for (String role : new String[]{"packagingAllowed","shippingAllowed"}) {
            assertTrue(allowed(role,"POST",ship+"photos"));
            assertTrue(allowed(role,"GET",ship+"photos/9"));
            assertFalse(allowed(role,"POST","/mes/shipping/customers/8/confirm"));
            assertFalse(allowed(role,"GET","/mes/shipping/customers"));
            assertFalse(allowed(role,"POST",ship+"photos/9"));
        }
        assertTrue(allowed("packagingAllowed","POST",pack+"boxes"));
        assertTrue(allowed("packagingAllowed","POST",pack+"final-photo"));
        assertTrue(allowed("shippingAllowed","POST",ship+"ship"));
        assertFalse(allowed("shippingAllowed","POST",pack+"boxes"));
        assertFalse(allowed("packagingAllowed","POST",ship+"ship"));
    }

    private boolean allowed(String method, String path)
    {
        return allowed("coloringAllowed", method, path);
    }

    private boolean allowed(String guard, String method, String path)
    {
        HttpServletRequest request = (HttpServletRequest)Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
            new Class<?>[]{HttpServletRequest.class}, (proxy, call, args) -> {
                if ("getMethod".equals(call.getName())) return method;
                if ("getServletPath".equals(call.getName())) return path;
                throw new AssertionError("Unexpected request method " + call.getName());
            });
        try {
            Method predicate = JwtAuthenticationTokenFilter.class.getDeclaredMethod(guard, HttpServletRequest.class);
            predicate.setAccessible(true);
            return (Boolean)predicate.invoke(new JwtAuthenticationTokenFilter(), request);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("Could not exercise the workbench route predicate", ex);
        }
    }
}
