package com.mycompany.entapp.snowman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.domain.service.ApplicationInfoService;
import com.mycompany.entapp.snowman.infrastructure.db.health.DBHealthCheck;
import com.mycompany.entapp.snowman.infrastructure.management.HealthCheckRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.SmokeAccessFixture;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.AppInfoRestEndpoint;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OperationalEndpointsTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void servesStatusOnlyProbesAndAdministratorOnlyOpenApi() throws Exception {
        var application = EnterpriseApplication.webApplication(0, SmokeAccessFixture.filter(), ProbeTestMvc.class);
        application.setRegisterShutdownHook(false);
        try (var context = (ServletWebServerApplicationContext) application.run();
             var client = HttpClient.newHttpClient()) {
            var base = URI.create("http://127.0.0.1:" + context.getWebServer().getPort());

            for (String probe : List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
                assertEquals(401, get(client, base, probe, null).statusCode(), probe);
                var response = get(client, base, probe, "operator");
                assertEquals(200, response.statusCode(), probe);
                assertRedactedStatus(response, "UP");
            }
            assertEquals(403, get(client, base, "/actuator/health/db", "operator").statusCode());
            assertEquals(401, get(client, base, "/health", null).statusCode());
            assertEquals(401, get(client, base, "/app/info", null).statusCode());
            assertEquals(404, get(client, base, "/actuator/env", "admin").statusCode());

            for (String docs : List.of("/v3/api-docs", "/v3/api-docs.yaml")) {
                assertEquals(401, get(client, base, docs, null).statusCode());
                assertEquals(403, get(client, base, docs, "operator").statusCode());
            }
            var response = get(client, base, "/v3/api-docs", "admin");
            assertEquals(200, response.statusCode());
            JsonNode spec = json.readTree(response.body());
            assertTrue(spec.path("openapi").asText().startsWith("3."));
            assertTrue(spec.at("/paths/~1health/get").isObject());
            assertTrue(spec.at("/paths/~1app~1info/get").isObject());
            assertFalse(spec.path("paths").has("/actuator/health"));
            assertEquals("bearer", spec.at("/components/securitySchemes/googleIdToken/scheme").asText());
            assertEquals(200, get(client, base, "/v3/api-docs.yaml", "admin").statusCode());

            AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
            var refusing = get(client, base, "/actuator/health/readiness", "operator");
            assertEquals(503, refusing.statusCode());
            assertRedactedStatus(refusing, "OUT_OF_SERVICE");
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            when(context.getBean(DBHealthCheck.class).getDBStatus()).thenReturn(false);
            var down = get(client, base, "/actuator/health/readiness", "operator");
            assertEquals(503, down.statusCode());
            assertRedactedStatus(down, "DOWN");
            var live = get(client, base, "/actuator/health/liveness", "operator");
            assertEquals(200, live.statusCode());
            assertRedactedStatus(live, "UP");
        }
    }

    private void assertRedactedStatus(HttpResponse<String> response, String expected) throws Exception {
        JsonNode body = json.readTree(response.body());
        assertEquals(expected, body.path("status").asText());
        assertFalse(body.has("components"));
        assertFalse(body.has("details"));
    }

    private static HttpResponse<String> get(HttpClient client, URI base, String path, String role) throws Exception {
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(5));
        if (role != null) {
            request.header("Authorization", "Bearer local.synthetic." + role);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @EnableWebMvc
    @Import({HealthCheck.class, HealthCheckRestEndpoint.class, AppInfoRestEndpoint.class})
    static class ProbeTestMvc {

        @Bean
        DBHealthCheck dbHealthCheck() {
            DBHealthCheck dbHealthCheck = mock(DBHealthCheck.class);
            when(dbHealthCheck.getDBStatus()).thenReturn(true);
            return dbHealthCheck;
        }

        @Bean
        ApplicationInfoService applicationInfoService() {
            return mock(ApplicationInfoService.class);
        }
    }
}
