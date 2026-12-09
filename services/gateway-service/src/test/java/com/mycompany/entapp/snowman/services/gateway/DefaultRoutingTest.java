package com.mycompany.entapp.snowman.services.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
class DefaultRoutingTest extends GatewayTestSupport {

    @DynamicPropertySource
    static void upstreams(DynamicPropertyRegistry registry) {
        registry.add("snowman.gateway.monolith-uri", MONOLITH::uri);
        registry.add("snowman.gateway.routes.app-info.uri", APP_INFO::uri);
    }

    @Test
    void forwardsEveryPathToTheMonolithUnchanged() throws Exception {
        var response = send(get("/employee/7?verbose=true").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("monolith GET /employee/7?verbose=true ");
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).hasValue("nosniff");
        assertThat(MONOLITH.requests).singleElement()
                .satisfies(r -> assertThat(r.header("Authorization")).isEqualTo("Bearer local.synthetic.operator"));
    }

    @Test
    void forwardsBodiesAndMethods() throws Exception {
        var response = send(get("/user/create").header("Authorization", "Bearer local.synthetic.operator")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"a\"}")));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("monolith POST /user/create {\"name\":\"a\"}");
    }

    @Test
    void passesMonolithRejectionsThroughUnchanged() throws Exception {
        var response = send(get("/employee/7"));

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
    }

    @Test
    void appInfoStaysOnTheMonolithWhileTheRouteIsDisabled() throws Exception {
        var response = send(get("/app/info").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(MONOLITH_APP_INFO);
        assertThat(MONOLITH.requests).hasSize(1);
        assertThat(APP_INFO.requests).isEmpty();
    }

    @Test
    void redirectsArePassedToTheCallerNotFollowed() throws Exception {
        var response = send(get("/redirect").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(response.statusCode()).isEqualTo(302);
        assertThat(response.headers().firstValue("Location")).hasValue("/elsewhere");
        assertThat(MONOLITH.requests).hasSize(1);
    }

    @Test
    void gatewayActuatorIsNotServedOnTheTrafficPort() throws Exception {
        send(get("/actuator/health").header("Authorization", "Bearer local.synthetic.operator"));

        assertThat(MONOLITH.requests).singleElement().satisfies(r -> assertThat(r.path()).isEqualTo("/actuator/health"));
    }

    @Test
    void formBodiesAreForwardedByteForByte() throws Exception {
        byte[] body = "name=caf\u00e9&role=dev".getBytes(StandardCharsets.ISO_8859_1);
        var response = send(get("/employee/create?source=form&tag=a%26b")
                .header("Authorization", "Bearer local.synthetic.operator")
                .header("Content-Type", "application/x-www-form-urlencoded; charset=ISO-8859-1")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MONOLITH.requests).singleElement().satisfies(forwarded -> {
            assertThat(forwarded.rawBody()).isEqualTo(body);
            assertThat(forwarded.query().split("&")).containsExactlyInAnyOrder("source=form", "tag=a%26b");
            assertThat(forwarded.header("Content-Type"))
                    .isEqualTo("application/x-www-form-urlencoded; charset=ISO-8859-1");
        });
    }

    @Test
    void generatedCorrelationIdIsSentToTheMonolith() throws Exception {
        var response = send(get("/health").header("Authorization", "Bearer local.synthetic.operator"));

        var id = response.headers().firstValue("X-Correlation-Id");
        assertThat(id).isPresent();
        assertThat(MONOLITH.requests).singleElement()
                .satisfies(forwarded -> assertThat(forwarded.header("X-Correlation-Id")).isEqualTo(id.get()));
    }

    @Test
    void putFormBodiesStayInTheBody() throws Exception {
        byte[] body = "title=Snow&clientId=1".getBytes(StandardCharsets.UTF_8);
        var response = send(get("/project/create")
                .header("Authorization", "Bearer local.synthetic.operator")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body)));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(MONOLITH.requests).singleElement().satisfies(forwarded -> {
            assertThat(forwarded.method()).isEqualTo("PUT");
            assertThat(forwarded.rawBody()).isEqualTo(body);
            assertThat(forwarded.query()).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"//user/4", "/app//info", "/user//4"})
    void repeatedSlashesAreRejectedNotCollapsed(String path) throws Exception {
        var response = send(get(path).header("Authorization", "Bearer local.synthetic.admin"));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(MONOLITH.requests).isEmpty();
    }
}
