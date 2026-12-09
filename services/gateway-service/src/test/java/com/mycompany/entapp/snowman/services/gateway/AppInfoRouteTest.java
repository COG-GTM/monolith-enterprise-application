package com.mycompany.entapp.snowman.services.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "snowman.gateway.routes.app-info.enabled=true"})
class AppInfoRouteTest extends GatewayTestSupport {

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        registry.add("snowman.gateway.monolith-uri", MONOLITH::uri);
        registry.add("snowman.gateway.routes.app-info.uri", APP_INFO::uri);
    }

    @Test
    void authorizedOperatorIsServedByTheService() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator")
                .header("X-Correlation-Id", "smoke-1"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(SERVICE_APP_INFO);
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(MONOLITH.requests).singleElement().satisfies(check -> {
            assertThat(check.method()).isEqualTo("GET");
            assertThat(check.path()).isEqualTo("/app/info");
            assertThat(check.header("Authorization")).isEqualTo("Bearer local.synthetic.operator");
        });
        assertThat(APP_INFO.requests).singleElement().satisfies(forwarded -> {
            assertThat(forwarded.path()).isEqualTo("/app/info");
            assertThat(forwarded.header("Authorization")).isNull();
            assertThat(forwarded.header("X-Correlation-Id")).isEqualTo("smoke-1");
        });
    }

    @Test
    void unauthenticatedCallerIsRejectedBeforeTheService() throws Exception {
        var response = send(get("/app/info"));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void invalidTokenKeepsTheMonolithChallenge() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer forged.token.value"));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer error=\"invalid_token\"");
        assertThat(response.headers().firstValue("Content-Type")).hasValue("text/html;charset=iso-8859-1");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("must-revalidate,no-cache,no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(response.body()).isEqualTo(DENIAL_BODY);
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void callerWithoutTheOperatorRoleIsForbidden() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.unprivileged"));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).isEmpty();
        assertThat(response.headers().firstValue("Content-Type")).isEmpty();
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void failsClosedWhenTheMonolithCannotDecide() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer verifier.unavailable"));

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(APP_INFO.requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "HEAD", "DELETE"})
    void otherMethodsStayOnTheMonolith(String method) throws Exception {
        send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator")
                .method(method, HttpRequest.BodyPublishers.noBody()));

        assertThat(APP_INFO.requests).isEmpty();
        assertThat(MONOLITH.requests).singleElement().satisfies(r -> assertThat(r.method()).isEqualTo(method));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/app/info/", "/app/info/extra", "/app/infox", "/app", "/app/info;v=1",
            "/app;v=1/info", "/app/%69nfo"})
    void onlyTheExactPathIsRouted(String path) throws Exception {
        send(get(path).header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(APP_INFO.requests).isEmpty();
        assertThat(MONOLITH.requests).singleElement().satisfies(r -> assertThat(r.path()).isEqualTo(path));
    }

    @Test
    void otherPathsStillReachTheMonolith() throws Exception {
        var response = send(get("/employee/7").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(response.body()).isEqualTo("monolith GET /employee/7 ");
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void denialBodyFollowsTheCallersAcceptHeader() throws Exception {
        send(get("/app/info").header("Authorization", "Bearer forged.token.value")
                .header("Accept", "application/json").header("Accept-Charset", "utf-8"));

        assertThat(MONOLITH.requests).singleElement().satisfies(check -> {
            assertThat(check.header("Accept")).isEqualTo("application/json");
            assertThat(check.header("Accept-Charset")).isEqualTo("utf-8");
        });
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void unacceptableMediaTypeIsRelayedNotAnOutage() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator")
                .header("Accept", "image/png"));

        assertThat(response.statusCode()).isEqualTo(406);
        assertThat(response.body()).isEqualTo(NOT_ACCEPTABLE_BODY);
        assertThat(response.headers().firstValue("Accept")).contains("application/json");
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void serviceResponseCarriesOneCorrelationId() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator")
                .header("X-Correlation-Id", "smoke-2"));

        assertThat(response.headers().allValues("X-Correlation-Id")).containsExactly("smoke-2");
    }
}
