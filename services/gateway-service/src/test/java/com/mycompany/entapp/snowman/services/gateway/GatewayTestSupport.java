package com.mycompany.entapp.snowman.services.gateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.web.server.LocalServerPort;

abstract class GatewayTestSupport {
    static final String MONOLITH_APP_INFO = "{\"id\":1,\"source\":\"monolith\"}";
    static final String NOT_ACCEPTABLE_BODY = "{\"status\":406,\"message\":\"Request failed\"}";
    static final String DENIAL_BODY = "<html><body>Request failed (HTTP 401).</body></html>";
    static final String SERVICE_APP_INFO = "{\"id\":1,\"source\":\"app-info-service\"}";

    static final FakeUpstream MONOLITH = new FakeUpstream(GatewayTestSupport::monolith);
    static final FakeUpstream APP_INFO = new FakeUpstream(request -> new FakeUpstream.Reply(200,
            Map.of("Content-Type", "application/json", "Cache-Control", "no-store",
                    "X-Correlation-Id", String.valueOf(request.header("X-Correlation-Id"))), SERVICE_APP_INFO));

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @BeforeEach
    void clearRecordedRequests() {
        MONOLITH.requests.clear();
        APP_INFO.requests.clear();
    }

    HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpRequest.Builder get(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
    }

    private static FakeUpstream.Reply monolith(FakeUpstream.Received request) {
        var protectedHeaders = Map.of("Cache-Control", "no-store", "X-Content-Type-Options", "nosniff");
        var authorization = request.header("Authorization");
        if (authorization == null) {
            return new FakeUpstream.Reply(401, Map.of("WWW-Authenticate", "Bearer", "Cache-Control", "no-store"), "");
        }
        return switch (authorization) {
            case "Bearer local.synthetic.unprivileged" -> new FakeUpstream.Reply(403, protectedHeaders, "");
            case "Bearer verifier.unavailable" -> new FakeUpstream.Reply(503, protectedHeaders, "");
            case "Bearer local.synthetic.operator" -> "image/png".equals(request.header("Accept"))
                    ? new FakeUpstream.Reply(406, Map.of("Content-Type", "application/json", "Accept", "application/json"),
                            NOT_ACCEPTABLE_BODY)
                    : request.path().equals("/redirect")
                    ? new FakeUpstream.Reply(302, Map.of("Location", "/elsewhere"), "")
                    : request.path().equals("/app/info")
                    ? new FakeUpstream.Reply(200, Map.of("Content-Type", "application/json",
                            "Cache-Control", "no-store", "X-Content-Type-Options", "nosniff"), MONOLITH_APP_INFO)
                    : new FakeUpstream.Reply(200, Map.of("Content-Type", "text/plain", "Cache-Control", "no-store",
                            "X-Content-Type-Options", "nosniff"), "monolith " + request.method() + " " + request.path()
                            + (request.query() == null ? "" : "?" + request.query()) + " " + request.body());
            default -> new FakeUpstream.Reply(401, Map.of("WWW-Authenticate", "Bearer error=\"invalid_token\"",
                    "Cache-Control", "must-revalidate,no-cache,no-store", "Content-Type", "text/html;charset=iso-8859-1",
                    "X-Content-Type-Options", "nosniff"), DENIAL_BODY);
        };
    }
}
