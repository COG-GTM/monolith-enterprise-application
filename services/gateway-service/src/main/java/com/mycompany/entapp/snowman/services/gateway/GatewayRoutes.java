package com.mycompany.entapp.snowman.services.gateway;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.setResponseHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.removeRequestHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

@Configuration(proxyBeanMethods = false)
class GatewayRoutes {
    private static final Logger LOG = LoggerFactory.getLogger(GatewayRoutes.class);

    @Bean
    RouterFunction<ServerResponse> edgeRoutes(GatewayProperties properties, RestClient.Builder restClients) {
        var authorization = new MonolithAuthorization(restClients, properties.monolithUri(),
                properties.authCheckTimeout());
        RouterFunction<ServerResponse> routes = null;
        for (var entry : properties.routes().entrySet()) {
            var id = entry.getKey();
            var service = entry.getValue();
            LOG.info("event=gateway_route route={} enabled={} path={} target={}", id, service.enabled(),
                    service.path(), service.enabled() ? service.uri() : properties.monolithUri());
            if (!service.enabled()) {
                continue;
            }
            RouterFunction<ServerResponse> serviceRoute = route(id)
                    .route(RequestPredicates.method(HttpMethod.GET).and(exactPath(service.path())), http())
                    .filter(authorization.require(id, service.authCheckPath()))
                    .before(removeRequestHeader(HttpHeaders.AUTHORIZATION))
                    .before(removeRequestHeader("X-Serverless-Authorization"))
                    .before(uri(service.uri()))
                    .after(setResponseHeader("X-Content-Type-Options", "nosniff"))
                    .build();
            routes = routes == null ? serviceRoute : routes.and(serviceRoute);
        }
        LOG.info("event=gateway_route route=monolith enabled=true path=/** target={}", properties.monolithUri());
        RouterFunction<ServerResponse> monolith = route("monolith")
                .route(RequestPredicates.all(), http())
                .before(uri(properties.monolithUri()))
                .build();
        // The proxy collapses repeated slashes when it rebuilds the upstream URI, but the monolith's
        // Jetty rejects them as ambiguous; reject them here instead of serving the collapsed path.
        RouterFunction<ServerResponse> ambiguous = route("ambiguous-path")
                .route(request -> request.servletRequest().getRequestURI().contains("//"),
                        request -> ServerResponse.badRequest().build())
                .build();
        return ambiguous.and(routes == null ? monolith : routes.and(monolith));
    }

    // The monolith authorizes on the raw request URI, so matrix parameters, encoded characters or
    // a trailing slash must not reach a service under the authorization of its literal path.
    private static RequestPredicate exactPath(String path) {
        return request -> path.equals(request.servletRequest().getRequestURI());
    }
}
