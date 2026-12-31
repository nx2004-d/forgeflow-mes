package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.framework.security.filter.McpRequestAuthenticator;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Service-to-service only. No cookie, browser Origin, query parameters or shared login token. */
@Component
public class McpAuthentication implements McpRequestAuthenticator {
    private final McpGrants grants;
    private final RedisTemplate<Object,Object> redis;
    private final RedisScript<Long> limit;
    private static final Pattern KEY=Pattern.compile("Bearer hmcp_[A-Za-z0-9_-]{43}");
    public McpAuthentication(McpGrants grants,RedisTemplate<Object,Object> redis,RedisScript<Long> limit) {
        this.grants=grants;
        this.redis=redis;
        this.limit=limit;
    }

    @Override
    public Authentication authenticate(HttpServletRequest request,HttpServletResponse response) throws IOException {
        response.setHeader("Cache-Control","private, no-store");
        try {
            // Limit ingress before database lookups. Only the direct peer address is trusted.
            Long received=redis.execute(limit,Collections.singletonList("mes:mcp:ingress:"+request.getRemoteAddr()),600,60);
            if(received==null || received>600) {
                response.setHeader("Retry-After","60");
                response.setStatus(429);
                return null;
            }
            if(request.getHeader("Origin")!=null || request.getQueryString()!=null)
                return reject(response,null,403,"FORBIDDEN_TRANSPORT");
            if(!"POST".equals(request.getMethod())) {
                response.setHeader("Allow","POST");
                return reject(response,null,405,"METHOD_DENIED");
            }
            Enumeration<String> auth=request.getHeaders("Authorization");
            String header=auth!=null && auth.hasMoreElements()?auth.nextElement():"";
            if(!KEY.matcher(header).matches() || (auth!=null && auth.hasMoreElements()))
                return reject(response,null,401,"NO_GRANT");
            McpGrants.Grant grant;
            try {grant=grants.authenticate(header.substring(7));}
            catch(ServiceException ignored) {return reject(response,null,401,"INVALID_GRANT");}
            if(!grants.consume(grant)) {
                response.setHeader("Retry-After","60");
                return reject(response,grant,429,"RATE_LIMIT");
            }
            UsernamePasswordAuthenticationToken identity=new UsernamePasswordAuthenticationToken(
                grant.user,null,Collections.singletonList(new SimpleGrantedAuthority("MES_MCP_READ")));
            identity.setDetails(grant);
            return identity;
        } catch(RuntimeException unavailable) {
            response.setStatus(503);
            return null;
        }
    }

    private Authentication reject(HttpServletResponse response,McpGrants.Grant grant,int status,String reason) {
        grants.audit(grant==null?null:grant.id,grant==null?null:grant.user.getUserId(),"transport",reason,null,null);
        if(status==401) response.setHeader("WWW-Authenticate","Bearer realm=\"forgeflow-mes-read\"");
        response.setStatus(status);
        return null;
    }
}
