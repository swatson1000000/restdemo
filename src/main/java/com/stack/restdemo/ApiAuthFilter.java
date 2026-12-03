package com.stack.restdemo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Base64;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * Dual-mode auth for /api/customer/* and /api/user/* — the two CRUD
 * resources the browser pages now call directly (add-customer, customers,
 * password). Session takes precedence over BASIC; falls back to BASIC via
 * the container's file realm so curl/CLI callers keep working.
 *
 * Downstream code reads the attribute "auth.source" ("session" | "basic")
 * to decide whether to apply session-owner scoping.
 */
@WebFilter(urlPatterns = {"/api/customer/*", "/api/user/*"})
public class ApiAuthFilter implements Filter {

    public static final String ATTR_SOURCE = "auth.source";
    public static final String ATTR_SUPERUSER = "auth.superuser";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        HttpServletRequest http = (HttpServletRequest) request;
        HttpServletResponse res  = (HttpServletResponse) response;

        HttpSession session = http.getSession(false);
        String sessionUser  = session == null ? null : (String) session.getAttribute("username");
        if (sessionUser != null) {
            Boolean su = (Boolean) session.getAttribute("superuser");
            http.setAttribute(ATTR_SOURCE, "session");
            http.setAttribute(ATTR_SUPERUSER, su != null && su);
            chain.doFilter(wrapPrincipal(http, sessionUser), res);
            return;
        }

        String header = http.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, "Basic ", 0, 6)) {
            String[] parts = decodeBasic(header.substring(6));
            if (parts != null) {
                try {
                    http.login(parts[0], parts[1]);
                    http.setAttribute(ATTR_SOURCE, "basic");
                    chain.doFilter(http, res);
                    return;
                } catch (ServletException ignored) {
                    // fall through to 401
                }
            }
        }

        res.setHeader("WWW-Authenticate", "Basic realm=\"file\"");
        res.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        res.setContentType("application/json");
        res.getWriter().write("{\"message\":\"authentication required\"}");
    }

    private static String[] decodeBasic(String encoded) {
        try {
            String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon <= 0) return null;
            return new String[] {decoded.substring(0, colon), decoded.substring(colon + 1)};
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static HttpServletRequest wrapPrincipal(HttpServletRequest req, String username) {
        Principal p = () -> username;
        return new HttpServletRequestWrapper(req) {
            @Override public Principal getUserPrincipal()  { return p; }
            @Override public String getRemoteUser()        { return username; }
            @Override public String getAuthType()          { return "SESSION"; }
        };
    }
}
