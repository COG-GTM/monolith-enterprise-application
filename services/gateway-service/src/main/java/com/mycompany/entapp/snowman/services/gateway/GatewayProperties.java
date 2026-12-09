package com.mycompany.entapp.snowman.services.gateway;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Edge routing table. Every request goes to the monolith unless an enabled service route matches;
 * service routes are GET-only and always require the monolith to authorize the caller first.
 */
@ConfigurationProperties("snowman.gateway")
record GatewayProperties(URI monolithUri, @DefaultValue("5s") Duration authCheckTimeout,
                         Map<String, ServiceRoute> routes) {

    GatewayProperties {
        requireAbsoluteHttp("snowman.gateway.monolith-uri", monolithUri);
        if (authCheckTimeout.isNegative() || authCheckTimeout.isZero()) {
            throw new IllegalArgumentException("snowman.gateway.auth-check-timeout must be positive");
        }
        routes = routes == null ? Map.of() : new TreeMap<>(routes);
        routes.forEach((id, route) -> {
            if (route.enabled()) {
                String prefix = "snowman.gateway.routes." + id;
                requireAbsoluteHttp(prefix + ".uri", route.uri());
                requirePath(prefix + ".path", route.path());
                requirePath(prefix + ".auth-check-path", route.authCheckPath());
            }
        });
    }

    record ServiceRoute(boolean enabled, String path, URI uri, String authCheckPath) {
    }

    private static void requireAbsoluteHttp(String name, URI uri) {
        if (uri == null || uri.getHost() == null || uri.getUserInfo() != null
                || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || !(uri.getRawPath() == null || uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            // The proxy keeps the caller's path, so a path prefix on the target would be dropped.
            throw new IllegalArgumentException(name + " must be an absolute http(s) origin without credentials or path");
        }
    }

    private static void requirePath(String name, String path) {
        if (path == null || !path.matches("(/[A-Za-z0-9._~-]+)+")) {
            throw new IllegalArgumentException(name + " must be a literal absolute path");
        }
    }
}
