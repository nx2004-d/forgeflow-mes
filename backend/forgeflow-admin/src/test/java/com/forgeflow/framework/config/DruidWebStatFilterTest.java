package com.forgeflow.framework.config;

import com.alibaba.druid.spring.boot.autoconfigure.properties.DruidStatProperties;
import com.alibaba.druid.spring.boot.autoconfigure.stat.DruidWebStatFilterConfiguration;
import com.alibaba.druid.support.http.WebStatFilter;
import com.alibaba.druid.support.http.stat.WebAppStat;
import com.alibaba.druid.support.http.stat.WebURIStatValue;
import java.util.stream.IntStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.filter.OrderedRequestContextFilter;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;
import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

public class DruidWebStatFilterTest
{
    private final OrderedRequestContextFilter context = new OrderedRequestContextFilter();
    private WebStatFilter filter;
    private WebAppStat stats;

    @Before public void setUp() throws Exception
    {
        DruidStatProperties properties = new DruidStatProperties();
        properties.getWebStatFilter().setSessionStatMaxCount("23");
        FilterRegistrationBean<?> registration =
                new DruidWebStatFilterConfiguration().webStatFilterRegistrationBean(properties);
        MockServletContext servlet = new MockServletContext();
        new DruidConfig().druidRouteStatistics(registration).onStartup(servlet);
        MockFilterConfig config = new MockFilterConfig(servlet);
        registration.getInitParameters().forEach(config::addInitParameter);
        filter = (WebStatFilter) registration.getFilter();
        filter.init(config);
        stats = filter.getWebAppStat();
    }

    @After public void tearDown()
    {
        filter.destroy();
    }

    @RestController
    public class Orders
    {
        @GetMapping("/mes/orders/{id}")
        public String order(@PathVariable("id") Long id, HttpServletRequest request)
        {
            return id + " " + request.getRequestURI();
        }
    }

    @Test public void mvcRetainsTheOriginalUriForAudit() throws Exception
    {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Orders()).addFilters(context, filter).build();
        assertEquals("42 /mes/orders/42", mvc.perform(get("/mes/orders/42")).andReturn().getResponse().getContentAsString());
        assertEquals(1, stats.getURIStat("/mes/orders/{id}").getRequestCount());
        assertNull(stats.getURIStat("/mes/orders/42"));
        assertEquals(23, stats.getMaxStatSessionCount());
    }

    @Test public void thousandsOfOrdersAndTokensShareOnlyTheirOwnRoutes() throws Exception
    {
        String route = "/mes/orders/{id}/artworks/{fileId}/content";
        for (int i = 1; i <= 3000; i++)
        {
            request("/mes/orders/" + i + "/artworks/" + (i + 1) + "/content", route, 200);
        }
        request("/badge/public/orders/sample-token", "/badge/public/orders/{token}", 200);
        request("/assets/main.js", null, 200);
        request("/unknown/1", null, 403);
        request("/unknown/2", null, 403);
        request("/missing", null, 404);
        assertEquals(3004, stats.getRequestCount());
        assertEquals(4, stats.getURIStatValueList(false).size());
        assertEquals(3000, stats.getURIStat(route).getRequestCount());
        assertEquals(1, stats.getURIStat("/badge/public/orders/{token}").getRequestCount());
        assertNull(stats.getURIStat("/badge/public/orders/sample-token"));
        assertEquals(2, stats.getURIStat("/__unmatched__").getRequestCount());
        assertEquals(1, stats.getURIStat("/error_404").getRequestCount());
    }

    @Test public void concurrentNewRoutesOverflowIntoOneBucketAndResetRestoresCapacity() throws Exception
    {
        stats.setMaxStatUriCount(4);
        IntStream.range(0, 64).parallel().forEach(i -> {
            try
            {
                request("/route" + i + "/1", "/route" + i + "/{id}", 200);
            }
            catch (Exception e)
            {
                throw new AssertionError(e);
            }
        });
        assertEquals(4, stats.getURIStatValueList(false).size());
        assertEquals(61, stats.getURIStat("/__other__").getRequestCount());
        assertEquals(64, stats.getURIStatValueList(false).stream().mapToLong(WebURIStatValue::getRequestCount).sum());
        stats.reset();
        request("/mes/orders/7", "/mes/orders/{id}", 200);
        assertEquals(1, stats.getURIStat("/mes/orders/{id}").getRequestCount());
        assertNull(stats.getURIStat("/__other__"));
    }

    private void request(String uri, String pattern, int status) throws Exception
    {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        context.doFilter(request, response, (req, res) -> filter.doFilter(req, res, (actual, result) -> {
            assertSame(request, actual);
            if (pattern != null)
            {
                actual.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
            }
            ((HttpServletResponse) result).setStatus(status);
        }));
        assertEquals(status, response.getStatus());
    }
}
