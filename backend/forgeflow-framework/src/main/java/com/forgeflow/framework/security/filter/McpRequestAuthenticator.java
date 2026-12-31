package com.forgeflow.framework.security.filter;

import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;

/** A separate credential may authenticate the single, read-only MCP transport only. */
public interface McpRequestAuthenticator {
    Authentication authenticate(HttpServletRequest request, HttpServletResponse response) throws IOException;
}
