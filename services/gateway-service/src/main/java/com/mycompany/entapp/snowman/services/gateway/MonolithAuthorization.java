package com.mycompany.entapp.snowman.services.gateway;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Delegates operator authentication and authorization to the monolith, which stays the only
 * verifier of caller identity. The caller's Authorization header is replayed as a GET on the
 * route's check path; only a 2xx answer lets the request through to the new service. A 401 or
 * 403 is relayed to the caller exactly as the monolith sent it; anything else fails closed (503).
 */
final class MonolithAuthorization {
    private static final Logger LOG = LoggerFactory.getLogger(MonolithAuthorization.class);

    private static final List<String> DENIAL_HEADERS = List.of(HttpHeaders.CONTENT_TYPE, HttpHeaders.CACHE_CONTROL,
            HttpHeaders.PRAGMA, HttpHeaders.EXPIRES, HttpHeaders.WWW_AUTHENTICATE, "X-Content-Type-Options", HttpHeaders.ACCEPT);
    // Accept and Accept-Charset select the monolith's error body format for a relayed denial.
    private static final List<String> CHECK_HEADERS = List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.ACCEPT,
            HttpHeaders.ACCEPT_CHARSET);
    // 406 means the caller was authorized but cannot accept the response; relay it like the monolith.
    private static final List<Integer> RELAYED = List.of(401, 403, 406);
    private static final int MAX_DENIAL_BODY = 8192;

    private final RestClient monolith;

    MonolithAuthorization(RestClient.Builder builder, URI monolithUri, Duration timeout) {
        var client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(timeout);
        this.monolith = builder.baseUrl(monolithUri.toString()).requestFactory(requestFactory).build();
    }

    HandlerFilterFunction<ServerResponse, ServerResponse> require(String routeId, String checkPath) {
        return (request, next) -> {
            var decision = check(checkPath, request.headers().asHttpHeaders());
            HttpStatusCode status = decision.status();
            if (status != null && status.is2xxSuccessful()) {
                return next.handle(request);
            }
            if (status != null && RELAYED.contains(status.value())) {
                LOG.info("event=gateway_access route={} outcome={} status={}", routeId,
                        status.value() == 406 ? "not_acceptable" : "denied", status.value());
                var relayed = ServerResponse.status(status).headers(headers -> headers.addAll(decision.headers()));
                return decision.body().length == 0 ? relayed.build() : relayed.body(decision.body());
            }
            LOG.warn("event=gateway_access route={} outcome=unavailable status=503", routeId);
            return ServerResponse.status(HttpStatus.SERVICE_UNAVAILABLE).headers(headers -> {
                headers.setCacheControl("no-store");
                headers.set("X-Content-Type-Options", "nosniff");
            }).build();
        };
    }

    private Decision check(String checkPath, HttpHeaders incoming) {
        try {
            return monolith.get()
                    .uri(checkPath)
                    .headers(headers -> CHECK_HEADERS.forEach(name -> {
                        var values = incoming.get(name);
                        if (values != null) {
                            headers.addAll(name, values);
                        }
                    }))
                    .exchange((check, response) -> {
                        var status = response.getStatusCode();
                        if (status.is2xxSuccessful()) {
                            return new Decision(status, HttpHeaders.EMPTY, new byte[0]);
                        }
                        var relayed = new HttpHeaders();
                        DENIAL_HEADERS.forEach(name -> {
                            var values = response.getHeaders().get(name);
                            if (values != null) {
                                relayed.addAll(name, values);
                            }
                        });
                        try (var body = response.getBody()) {
                            return new Decision(status, relayed, body.readNBytes(MAX_DENIAL_BODY));
                        }
                    });
        } catch (RestClientException e) {
            return new Decision(null, HttpHeaders.EMPTY, new byte[0]);
        }
    }

    private record Decision(HttpStatusCode status, HttpHeaders headers, byte[] body) {
    }
}
