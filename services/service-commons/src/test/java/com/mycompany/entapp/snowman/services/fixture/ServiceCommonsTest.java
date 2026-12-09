package com.mycompany.entapp.snowman.services.fixture;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ServiceCommonsTest.Fixture.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@ExtendWith(OutputCaptureExtension.class)
class ServiceCommonsTest {
    private static final String HEADER = "X-Correlation-Id";
    private final TestRestTemplate http = new TestRestTemplate();
    private final ObjectMapper json = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Test
    void reportsActuatorHealthAndProbes() throws Exception {
        for (String path : new String[]{"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"}) {
            var response = http.getForEntity(url(path), String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(json.readTree(response.getBody()).path("status").asText()).isEqualTo("UP");
        }
    }

    @Test
    void propagatesCorrelationIdAndIncludesItInJsonLogs(CapturedOutput output) throws Exception {
        var headers = new HttpHeaders();
        headers.set(HEADER, "example-request.123");
        var response = http.exchange(url("/forward"), HttpMethod.GET, new HttpEntity<>(headers), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HEADER)).isEqualTo("example-request.123");
        assertThat(response.getBody()).isEqualTo("example-request.123,example-request.123");
        var log = output.getOut().lines().filter(line -> line.contains("fixture outbound call")).findFirst().orElseThrow();
        var entry = json.readTree(log);
        assertThat(entry.path("message").asText()).isEqualTo("fixture outbound call");
        assertThat(entry.path("correlationId").asText()).isEqualTo("example-request.123");
    }

    @Test
    void generatesAndPropagatesAnIdWhenMissingOrInvalid() {
        var headers = new HttpHeaders();
        for (String incoming : new String[]{null, "invalid id"}) {
            if (incoming != null) {
                headers.set(HEADER, incoming);
            }
            var response = http.exchange(url("/forward"), HttpMethod.GET, new HttpEntity<>(headers), String.class);
            var generated = response.getHeaders().getFirst(HEADER);
            assertThat(generated).isEqualTo(UUID.fromString(generated).toString());
            assertThat(response.getBody()).isEqualTo(generated + "," + generated);
        }
    }

    @Test
    void returnsProblemJsonForFrameworkAndUnexpectedFailures(CapturedOutput output) throws Exception {
        var badRequest = http.getForEntity(url("/required-parameter"), String.class);
        assertThat(badRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badRequest.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(json.readTree(badRequest.getBody()).path("status").asInt()).isEqualTo(400);

        var failure = http.getForEntity(url("/failure"), String.class);
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(failure.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(failure.getHeaders().getFirst(HEADER)).isNotBlank();
        var problem = json.readTree(failure.getBody());
        assertThat(problem.path("status").asInt()).isEqualTo(500);
        assertThat(problem.path("instance").asText()).isEqualTo("/failure");
        assertThat(failure.getBody()).doesNotContain("fixture internal detail");
        assertThat(output.getOut()).doesNotContain("fixture internal detail");
    }

    @Test
    void preservesStatusOfDirectAndWrappedExceptions() throws Exception {
        var expectations = Map.of(
                "direct-annotation", HttpStatus.NOT_FOUND,
                "wrapped-annotation", HttpStatus.NOT_FOUND,
                "wrapped-error-response", HttpStatus.FORBIDDEN,
                "wrapped-method-not-allowed", HttpStatus.METHOD_NOT_ALLOWED,
                "wrapped-response-status", HttpStatus.CONFLICT
        );
        for (var expectation : expectations.entrySet()) {
            var response = http.getForEntity(url("/status-failure?kind=" + expectation.getKey()), String.class);
            assertThat(response.getStatusCode()).isEqualTo(expectation.getValue());
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(json.readTree(response.getBody()).path("status").asInt()).isEqualTo(expectation.getValue().value());
            if (expectation.getValue() == HttpStatus.METHOD_NOT_ALLOWED) {
                assertThat(response.getHeaders().getAllow()).containsExactlyInAnyOrder(HttpMethod.POST, HttpMethod.PUT);
            }
        }
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    @SpringBootApplication
    @RestController
    static class Fixture {
        private static final Logger LOG = LoggerFactory.getLogger(Fixture.class);

        private final RestClient restClient;
        private final RestTemplateBuilder restTemplateBuilder;

        Fixture(RestClient.Builder restClientBuilder, RestTemplateBuilder restTemplateBuilder) {
            this.restClient = restClientBuilder.build();
            this.restTemplateBuilder = restTemplateBuilder;
        }

        @GetMapping("/forward")
        String forward(HttpServletRequest request) {
            URI target = URI.create("http://127.0.0.1:" + request.getLocalPort() + "/echo");
            LOG.info("fixture outbound call");
            return restClient.get().uri(target).retrieve().body(String.class) + ","
                    + restTemplateBuilder.build().getForObject(target, String.class);
        }

        @GetMapping("/echo")
        String echo(@RequestHeader(HEADER) String id) {
            return id.equals(MDC.get("correlationId")) ? id : "MDC mismatch";
        }

        @GetMapping("/required-parameter")
        String requiredParameter(@RequestParam String parameter) {
            return parameter;
        }

        @GetMapping("/failure")
        void fail() {
            throw new IllegalStateException("fixture internal detail");
        }

        @GetMapping("/status-failure")
        void failWithStatus(@RequestParam String kind) {
            switch (kind) {
                case "direct-annotation" -> throw new MissingRecord();
                case "wrapped-annotation" -> throw new IllegalStateException(new MissingRecord());
                case "wrapped-error-response" -> throw new IllegalStateException(new ForbiddenRecord());
                case "wrapped-method-not-allowed" -> throw new IllegalStateException(
                        new HttpRequestMethodNotSupportedException("GET", List.of("POST", "PUT")));
                case "wrapped-response-status" -> throw new IllegalStateException(
                        new IllegalArgumentException(new ResponseStatusException(HttpStatus.CONFLICT)));
                default -> throw new IllegalArgumentException();
            }
        }
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    static class MissingRecord extends RuntimeException {
    }

    static class ForbiddenRecord extends RuntimeException implements ErrorResponse {
        @Override
        public HttpStatus getStatusCode() {
            return HttpStatus.FORBIDDEN;
        }

        @Override
        public ProblemDetail getBody() {
            return ProblemDetail.forStatus(getStatusCode());
        }
    }
}
