package com.forgeflow.web;
import com.forgeflow.framework.security.handle.AuthenticationEntryPointImpl;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import static org.junit.Assert.*;
public class OrderAuthenticationContractTest {
    @Test public void newPrivateApiReturnsReal401WithoutChangingLegacyContract()throws Exception{
        AuthenticationEntryPointImpl entry=new AuthenticationEntryPointImpl();
        MockHttpServletRequest request=new MockHttpServletRequest();request.setServletPath("/mes/orders/1/artworks/1/content");
        MockHttpServletResponse response=new MockHttpServletResponse();entry.commence(request,response,new InsufficientAuthenticationException("test"));
        assertEquals(401,response.getStatus());assertTrue(response.getContentAsString().contains("401"));
        request.setServletPath("/badge/flow/orders/1");response=new MockHttpServletResponse();entry.commence(request,response,new InsufficientAuthenticationException("test"));assertEquals(200,response.getStatus());assertTrue(response.getContentAsString().contains("401"));
    }
}
