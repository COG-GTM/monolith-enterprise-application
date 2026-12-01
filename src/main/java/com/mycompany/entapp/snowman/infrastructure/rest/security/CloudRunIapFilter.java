package com.mycompany.entapp.snowman.infrastructure.rest.security;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.MalformedURLException;
import java.util.Arrays;
import java.util.Collections;
import java.util.function.Function;

public class CloudRunIapFilter implements Filter {

    public static final String ASSERTION_HEADER = "X-Goog-IAP-JWT-Assertion";
    private static final String VERIFIED_CALLER = CloudRunIapFilter.class.getName() + ".verifiedCaller";

    private IapIdentity identity;

    public CloudRunIapFilter() {
    }

    CloudRunIapFilter(IapIdentity identity) {
        this.identity = identity;
    }

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        if (identity == null && System.getenv("K_SERVICE") != null) {
            try {
                identity = new IapIdentity(System.getenv().getOrDefault("IAP_AUDIENCE", ""),
                    System.getenv().getOrDefault("IAP_ADMIN_SUBJECTS", ""));
            } catch (MalformedURLException e) {
                throw new ServletException(e);
            }
        }
    }

    public static IapIdentity.Caller verifiedCaller(HttpServletRequest request) {
        return (IapIdentity.Caller) request.getAttribute(VERIFIED_CALLER);
    }

    public static boolean hasVerifiedCaller(Function<String, Object> requestAttribute) {
        return requestAttribute.apply(VERIFIED_CALLER) instanceof IapIdentity.Caller;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (request instanceof HttpServletRequest httpRequest) {
            String assertion = httpRequest.getHeader(ASSERTION_HEADER);
            if (identity != null && !isPublicPath(httpRequest.getRequestURI())) {
                var httpResponse = (HttpServletResponse) response;
                preventCaching(httpResponse);
                try {
                    request.setAttribute(VERIFIED_CALLER, identity.authenticate(assertion));
                } catch (ResponseStatusException e) {
                    httpResponse.setStatus(e.getStatusCode().value());
                    return;
                }
            }
            if (assertion != null && isCrossOriginWrite(httpRequest)) {
                var httpResponse = (HttpServletResponse) response;
                preventCaching(httpResponse);
                httpResponse.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    static void preventCaching(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (response.getHeaders(HttpHeaders.VARY).stream().flatMap(value -> Arrays.stream(value.split(",")))
                .noneMatch(value -> ASSERTION_HEADER.equalsIgnoreCase(value.trim()))) {
            response.addHeader(HttpHeaders.VARY, ASSERTION_HEADER);
        }
    }

    private static boolean isPublicPath(String path) {
        return "/health".equals(path) || "/health/".equals(path) || "/app/info".equals(path);
    }

    private static boolean isCrossOriginWrite(HttpServletRequest request) {
        if (HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())) {
            return false;
        }
        return Collections.list(request.getHeaders("Sec-Fetch-Site")).stream()
            .anyMatch(site -> "cross-site".equalsIgnoreCase(site) || "same-site".equalsIgnoreCase(site));
    }
}
