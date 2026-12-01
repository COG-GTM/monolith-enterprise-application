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
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

public class CloudRunIapFilter implements Filter {

    public static final String ASSERTION_HEADER = "X-Goog-IAP-JWT-Assertion";
    private static final String VERIFIED_CALLER = CloudRunIapFilter.class.getName() + ".verifiedCaller";

    private IapIdentity identity;
    private Set<Origin> audienceOrigins;

    public CloudRunIapFilter() {
    }

    CloudRunIapFilter(IapIdentity identity) {
        this(identity, "");
    }

    CloudRunIapFilter(IapIdentity identity, String audiences) {
        this.identity = identity;
        this.audienceOrigins = audienceOrigins(audiences);
    }

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        String audiences = System.getenv().getOrDefault("IAP_AUDIENCE", "");
        if (audienceOrigins == null) {
            audienceOrigins = audienceOrigins(audiences);
        }
        if (identity == null && System.getenv("K_SERVICE") != null) {
            try {
                identity = new IapIdentity(audiences,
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

    private boolean isCrossOriginWrite(HttpServletRequest request) {
        if (HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())) {
            return false;
        }
        var sites = Collections.list(request.getHeaders("Sec-Fetch-Site"));
        if (!sites.isEmpty()) {
            return sites.stream().anyMatch(site -> "cross-site".equalsIgnoreCase(site) || "same-site".equalsIgnoreCase(site));
        }
        var headers = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
        boolean hasOrigin = !headers.isEmpty();
        if (!hasOrigin) {
            headers = Collections.list(request.getHeaders(HttpHeaders.REFERER));
        }
        if (headers.isEmpty()) {
            return false;
        }
        Origin source = headers.size() == 1 ? Origin.parse(headers.get(0), !hasOrigin) : null;
        return source == null
            || (!source.equals(Origin.of(request.getScheme(), request.getServerName(), request.getServerPort()))
                && !audienceOrigins.contains(source));
    }

    private static Set<Origin> audienceOrigins(String audiences) {
        return Arrays.stream(audiences.split(",")).map(String::trim).map(value -> Origin.parse(value, true))
            .filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet());
    }

    private record Origin(String scheme, String host, int port) {
        static Origin parse(String value, boolean allowPath) {
            try {
                URI uri = new URI(value);
                if (uri.getHost() == null || uri.getRawUserInfo() != null || (!allowPath
                        && (!uri.getRawPath().isEmpty() || uri.getRawQuery() != null || uri.getRawFragment() != null))) {
                    return null;
                }
                return of(uri.getScheme(), uri.getHost(), uri.getPort());
            } catch (URISyntaxException e) {
                return null;
            }
        }

        static Origin of(String scheme, String host, int port) {
            if (host == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || port == 0 || port > 65535) {
                return null;
            }
            return new Origin(scheme.toLowerCase(Locale.ROOT), host.toLowerCase(Locale.ROOT),
                port == -1 ? ("https".equalsIgnoreCase(scheme) ? 443 : 80) : port);
        }
    }
}
