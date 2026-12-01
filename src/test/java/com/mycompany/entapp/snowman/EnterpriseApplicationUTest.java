package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.domain.model.Project;
import com.mycompany.entapp.snowman.domain.service.ClientService;
import com.mycompany.entapp.snowman.domain.service.ProjectService;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ClientRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.endpoint.ProjectRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.security.RequestBodyLimitFilter;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import com.mycompany.entapp.snowman.infrastructure.management.HealthCheckRestEndpoint;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserHttpUTest;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.ArgumentCaptor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.handler.MappedInterceptor;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLStreamHandler;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class EnterpriseApplicationUTest {

    private static final String INVALID_PORT = "stop-before-spring";

    @Rule
    public TemporaryFolder files = new TemporaryFolder();

    @Test
    public void legacyPortUsesDecimalEvenWithLeadingZeros() {
        assertEquals(10000, EnterpriseApplication.resolvePort(null, "010000"));
        assertEquals(8090, EnterpriseApplication.resolvePort(null, "invalid"));
    }

    @Test
    public void rejectsDisabledOwnershipOnCloudRunAndInvalidOwnershipAtStartup() throws Exception {
        for (String value : new String[]{"false", "off"}) {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Path output = files.newFile().toPath();
            Path ready = output.resolveSibling(output.getFileName() + ".ready");
            var command = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                OwnershipStartupProbe.class.getName(), ready.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile());
            command.environment().put("PORT", INVALID_PORT);
            command.environment().put("MAINTENANCE_MODE", "true");
            command.environment().put("USER_OWNERSHIP_ENFORCED", value);
            if ("false".equals(value)) {
                command.environment().put("K_SERVICE", "snowman");
            } else {
                command.environment().remove("K_SERVICE");
            }
            var process = command.start();
            try {
                ForkedProbe.awaitReady(process, ready, output, "Ownership startup probe");
                assertTrue(Files.readString(output), process.waitFor(10, TimeUnit.SECONDS));
                assertTrue(process.exitValue() != 0);
                String log = Files.readString(output);
                assertTrue(log, log.contains("false".equals(value)
                    ? "USER_OWNERSHIP_ENFORCED must be true on Cloud Run"
                    : "USER_OWNERSHIP_ENFORCED must be true or false"));
            } finally {
                process.destroyForcibly();
            }
        }
    }

    @Test
    public void envPortTakesPriority() {
        assertEquals(8888, EnterpriseApplication.resolvePort("08888", "010000"));
    }

    @Test
    public void connectorBindsToLoopbackOnlyWhenConfigured() throws Exception {
        var server = new Server();
        assertEquals(null, EnterpriseApplication.httpConnector(server, 0, null).getHost());
        assertEquals(null, EnterpriseApplication.httpConnector(server, 0, " ").getHost());
        var connector = EnterpriseApplication.httpConnector(server, 0, "127.0.0.1");
        connector.open();
        try {
            var listener = (java.nio.channels.ServerSocketChannel) connector.getTransport();
            assertTrue(((InetSocketAddress) listener.getLocalAddress()).getAddress().isLoopbackAddress());
        } finally {
            connector.close();
        }
    }

    @Test
    public void drainOnlyAcceptsExplicitBooleanValues() {
        assertTrue(EnterpriseApplication.applicationHandler(null) instanceof WebAppContext);
        assertTrue(EnterpriseApplication.applicationHandler("false") instanceof WebAppContext);
        for (String invalid : new String[]{"", "TRUE", "yes"}) {
            assertEquals("MAINTENANCE_MODE must be true or false", assertThrows(IllegalArgumentException.class,
                () -> EnterpriseApplication.applicationHandler(invalid)).getMessage());
        }
    }

    @Test
    public void maintenanceOnlyDelegatesHealthRequests() throws Exception {
        var healthCalls = new AtomicInteger();
        var healthStatus = new AtomicInteger(200);
        var health = new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                healthCalls.incrementAndGet();
                response.setStatus(healthStatus.get());
            }
        };
        var context = new ServletContextHandler("/");
        context.addServlet(new ServletHolder(health), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(EnterpriseApplication.maintenanceHandler(context));
        server.start();
        try {
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            var client = HttpClient.newHttpClient();
            for (String path : new String[]{"/user/1", "/user/update", "/client", "/unknown?other=value"}) {
                for (String method : new String[]{"GET", "POST", "DELETE"}) {
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(3)).method(method, HttpRequest.BodyPublishers.noBody()).build();
                    var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    assertEquals(503, response.statusCode());
                    assertEquals("60", response.headers().firstValue("Retry-After").orElseThrow());
                    assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
                    assertEquals("{\"status\":\"DRAINED\"}", response.body());
                }
            }
            for (String path : new String[]{"/user/1", "/client", "/unknown", "/health", "/health/"}) {
                for (String key : new String[]{"password", "PASSWORD", "pass%77ord", "%2570assword",
                        "password1", "PassWord%32", "%2570assword%2533"}) {
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path + "?" + key + "=value"))
                        .timeout(Duration.ofSeconds(3)).build();
                    assertEquals(400, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
                }
            }
            assertEquals(0, healthCalls.get());
            var probe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                .timeout(Duration.ofSeconds(3)).build();
            assertEquals(200, client.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode());
            healthStatus.set(503);
            assertEquals(503, client.send(probe, HttpResponse.BodyHandlers.discarding()).statusCode());
            var trailingSlashProbe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health/"))
                .timeout(Duration.ofSeconds(3)).build();
            assertEquals(503, client.send(trailingSlashProbe, HttpResponse.BodyHandlers.discarding()).statusCode());
            healthStatus.set(200);
            assertEquals(200, client.send(trailingSlashProbe, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(4, healthCalls.get());
        } finally {
            server.stop();
        }
    }

    @Test
    public void trailingSlashHealthUsesTheRealMaintenanceController() throws Exception {
        String url = "jdbc:h2:mem:maintenance_health";
        try (var connection = DriverManager.getConnection(url, "sa", "fixture");
                var statement = connection.createStatement();
                var context = new XmlWebApplicationContext()) {
            statement.execute("CREATE TABLE app_info (version VARCHAR(20))");
            statement.execute("CREATE TABLE `user` (iap_subject VARCHAR(255))");
            context.setServletContext(new MockServletContext());
            context.setConfigLocation("classpath:META-INF/application-context-maintenance.xml");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("maintenanceHealthFixture",
                Map.of("jdbc.driverClassName", "org.h2.Driver", "jdbc.url", url, "jdbc.username", "sa",
                    "jdbc.password", "fixture", "jdbc.maximumPoolSize", "10")));
            context.refresh();

            assertEquals(Map.of("healthDataSource", context.getBean("healthDataSource")),
                context.getBeansOfType(HikariDataSource.class));
            assertEquals(1, context.getBean("healthDataSource", HikariDataSource.class).getMaximumPoolSize());
            MockMvcBuilders.webAppContextSetup(context).build().perform(get("/health/"))
                .andExpect(handler().handlerType(HealthCheckRestEndpoint.class))
                .andExpect(handler().methodName("checkStatus"))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"status\":\"UP\"}"));
        }
    }

    @Test
    public void cloudRunMaintenanceRejectsWritesAndServesDatabaseHealth() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        for (String scenario : new String[]{"quartz-off", "quartz-on", "missing-probe-table", "blank-revision",
                "revision-only", "blank-service"}) {
            boolean healthy = !"missing-probe-table".equals(scenario);
            boolean testAudiences = "quartz-off".equals(scenario);
            String service = switch (scenario) {
                case "revision-only" -> null;
                case "blank-service" -> " ";
                default -> "snowman";
            };
            String revision = switch (scenario) {
                case "quartz-off", "missing-probe-table", "revision-only", "blank-service" -> "snowman-00042-test";
                case "blank-revision" -> " ";
                default -> null;
            };
            var signingKey = testAudiences ? new ECKeyGenerator(Curve.P_256).keyID("startup-fixture").generate() : null;
            Path output = files.newFile().toPath();
            Path ready = output.resolveSibling(output.getFileName() + ".ready");
            var command = new ProcessBuilder(java, "-cp", classpath, MaintenanceProbe.class.getName(), scenario,
                ready.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile());
            var env = command.environment();
            env.remove("JDK_JAVA_OPTIONS");
            env.remove("JAVA_TOOL_OPTIONS");
            env.remove("_JAVA_OPTIONS");
            env.remove("IAP_AUDIENCE");
            if (testAudiences) {
                env.put("IAP_AUDIENCE", "primary, pre-dns");
                env.put("TEST_IAP_JWKS", new JWKSet(signingKey.toPublicJWK()).toString());
            }
            env.remove("K_SERVICE");
            if (service != null) {
                env.put("K_SERVICE", service);
            }
            env.remove("K_REVISION");
            if (revision != null) {
                env.put("K_REVISION", revision);
            }
            env.put("MAINTENANCE_MODE", "true");
            env.put("USER_OWNERSHIP_ENFORCED", "true");
            env.put("QUARTZ_ENABLED", Boolean.toString("quartz-on".equals(scenario)));
            env.put("PORT", "0");
            env.put("LOG_LEVEL", "INFO");
            env.put("JDBC_DRIVER_CLASS_NAME", "org.h2.Driver");
            env.put("JDBC_URL", "jdbc:h2:mem:cloud_run_maintenance");
            env.put("JDBC_USERNAME", "sa");
            env.put("JDBC_PASSWORD", "fixture");
            var process = command.start();
            try {
                ForkedProbe.awaitReady(process, ready, output, "Maintenance Jetty (" + scenario + ")");
                int port = Integer.parseInt(Files.readString(ready));
                String expectedHealth = "{\"status\":\"" + (healthy ? "UP" : "DOWN") + "\""
                    + (service == null || service.isBlank() || revision == null || revision.isBlank()
                        ? "" : ",\"revision\":\"" + revision + "\"") + "}";
                for (String path : new String[]{"/health", "/health/"}) {
                    assertMaintenanceResponse(client, port, "GET", path, healthy ? 200 : 503, expectedHealth);
                }
                if (service != null) {
                    assertMaintenanceResponse(client, port, "POST", "/user/update", 401, "");
                    assertMaintenanceResponse(client, port, "DELETE", "/project/1/delete", 401, "");
                    assertMaintenanceResponse(client, port, "DELETE", "/client/1", 401, "");
                    assertMaintenanceResponse(client, port, "GET", "/client/1", 401, "");
                }
                assertMaintenanceResponse(client, port, "GET", "/app/info", 503, "{\"status\":\"DRAINED\"}");
                if (testAudiences) {
                    String assertion = UserHttpUTest.maintenanceAssertion("primary", signingKey);
                    for (String method : new String[]{"TRACE", "TRACK"}) {
                        for (String path : new String[]{"/user/1", "/health", "/unknown"}) {
                            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                                .timeout(Duration.ofSeconds(5)).method(method, HttpRequest.BodyPublishers.noBody())
                                .header("X-Goog-IAP-JWT-Assertion", assertion).build();
                            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                            assertEquals(method + " " + path, 405, response.statusCode());
                            assertEquals("GET, HEAD, POST, DELETE, OPTIONS",
                                response.headers().firstValue("Allow").orElseThrow());
                            assertEquals("", response.body());
                            assertTrue(response.headers().firstValue("X-Goog-IAP-JWT-Assertion").isEmpty());
                        }
                    }
                    for (String audience : new String[]{"primary", "pre-dns", "wrong"}) {
                        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/user/1"))
                            .timeout(Duration.ofSeconds(5))
                            .header("X-Goog-IAP-JWT-Assertion", UserHttpUTest.maintenanceAssertion(audience, signingKey))
                            .header("Sec-Fetch-Site", "cross-site");
                        var response = client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
                        boolean allowed = !"wrong".equals(audience);
                        assertEquals(audience, allowed ? 503 : 401, response.statusCode());
                        assertEquals(audience, allowed ? "60" : null, response.headers().firstValue("Retry-After").orElse(null));
                        assertEquals(audience, allowed ? "{\"status\":\"DRAINED\"}" : "", response.body());
                    }
                    for (String site : new String[]{"cross-site", "same-site"}) {
                        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/user/update"))
                            .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody())
                            .header("X-Goog-IAP-JWT-Assertion", UserHttpUTest.maintenanceAssertion("pre-dns", signingKey))
                            .header("Sec-Fetch-Site", site).build();
                        var response = client.send(request, HttpResponse.BodyHandlers.discarding());
                        assertEquals(site, 403, response.statusCode());
                        assertTrue(response.headers().firstValue("Retry-After").isEmpty());
                    }
                }
            } finally {
                process.destroy();
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    process.waitFor(5, TimeUnit.SECONDS);
                }
            }
        }
    }

    @Test
    public void cloudRunVerificationHeadersSurviveJettyErrorResponses() throws Exception {
        var fixture = UserHttpUTest.signedFixture();
        var context = new ServletContextHandler("/");
        context.setErrorHandler(EnterpriseApplication.iapAwareErrorHandler());
        context.addFilter(new FilterHolder(fixture.filter()), "/*", EnumSet.of(DispatcherType.REQUEST));
        context.addServlet(new ServletHolder(new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                response.sendError(404);
            }
        }), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(context);
        server.start();
        try {
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            var client = HttpClient.newHttpClient();
            var signed = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/unknown"))
                .timeout(Duration.ofSeconds(3)).header("X-Goog-IAP-JWT-Assertion", fixture.token()).build(),
                HttpResponse.BodyHandlers.ofString());
            assertEquals(404, signed.statusCode());
            assertEquals("no-store", signed.headers().firstValue("Cache-Control").orElseThrow());
            assertEquals(List.of("X-Goog-IAP-JWT-Assertion"), signed.headers().allValues("Vary"));
        } finally {
            server.stop();
        }
    }

    @Test
    public void signedClientDatabaseFailureReturnsAnEmptyUncacheableError() throws Exception {
        var fixture = UserHttpUTest.signedFixture();
        var jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:client_error"));
        var service = mock(ClientService.class);
        when(service.getClient(1)).thenAnswer(call ->
            jdbc.queryForObject("SELECT id FROM fixture_missing_client_table", Integer.class));
        var spring = new GenericWebApplicationContext();
        spring.registerBean(ClientRestEndpoint.class, () -> {
            var endpoint = new ClientRestEndpoint();
            ReflectionTestUtils.setField(endpoint, "clientService", service);
            return endpoint;
        });
        var context = new ServletContextHandler("/");
        context.setErrorHandler(EnterpriseApplication.iapAwareErrorHandler());
        context.addFilter(new FilterHolder(fixture.filter()), "/*", EnumSet.of(DispatcherType.REQUEST));
        context.addServlet(new ServletHolder(new DispatcherServlet(spring)), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(context);
        server.start();
        try {
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            var client = HttpClient.newHttpClient();
            for (String accept : List.of("text/html", "text/plain", "application/json")) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/client/1"))
                    .timeout(Duration.ofSeconds(5)).header("Accept", accept)
                    .header("X-Goog-IAP-JWT-Assertion", fixture.token()).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertEquals(500, response.statusCode());
                assertEquals("", response.body());
                assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
                assertEquals(List.of("X-Goog-IAP-JWT-Assertion"), response.headers().allValues("Vary"));
            }
        } finally {
            server.stop();
            spring.close();
        }
    }

    @Test
    public void projectFormUsesRequestBodyLimitInsteadOfJettyDefaults() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var output = files.newFile("project-form-probe.log").toPath();
        var ready = output.resolveSibling("project-form-probe.ready");
        var command = new ProcessBuilder(java, "-cp", classpath, ProjectFormProbe.class.getName(),
            files.newFolder().toURI().toString(), ready.toString()).redirectErrorStream(true).redirectOutput(output.toFile());
        command.environment().put("REQUEST_BODY_MAX_BYTES", "210000");
        var process = command.start();
        try {
            ForkedProbe.awaitReady(process, ready, output, "Project form Jetty");
            assertTrue(Files.readString(output), process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(Files.readString(output), 0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    public static class ProjectFormProbe {
        public static void main(String[] args) throws Exception {
            verifyProjectForms(args[0], Path.of(args[1]));
        }
    }

    private static void verifyProjectForms(String webRoot, Path ready) throws Exception {
        int maxBytes = 210_000;
        var fixture = UserHttpUTest.signedFixture();
        var service = mock(ProjectService.class);
        var spring = new GenericWebApplicationContext();
        spring.registerBean(ProjectRestEndpoint.class, () -> {
            var endpoint = new ProjectRestEndpoint();
            ReflectionTestUtils.setField(endpoint, "projectService", service);
            return endpoint;
        });
        spring.registerBean(MappedInterceptor.class,
            () -> new MappedInterceptor(null, new RequestBodyLimitFilter.Enforce()));
        var context = (WebAppContext) EnterpriseApplication.applicationHandler("false");
        context.setDescriptor(null);
        context.setBaseResourceAsString(webRoot);
        context.addFilter(new FilterHolder(fixture.filter()), "/*", EnumSet.of(DispatcherType.REQUEST));
        context.addFilter(new FilterHolder(new RequestBodyLimitFilter()), "/*", EnumSet.of(DispatcherType.REQUEST));
        context.addServlet(new ServletHolder(new DispatcherServlet(spring)), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(context);
        server.start();
        try {
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            var uri = URI.create("http://127.0.0.1:" + port + "/project/update");
            var form = new StringBuilder("projectId=17&title=fixture");
            form.append("&padding=");
            form.append("x".repeat(maxBytes - 1 - form.length()));
            var manyKeys = new StringBuilder("projectId=17&title=fixture");
            for (int i = 0; i < 999; i++) {
                manyKeys.append("&unused").append(i).append("=x");
            }
            var client = HttpClient.newHttpClient();
            ForkedProbe.ready(ready);
            for (var testCase : Map.of(200, form.toString(), 413, form + "xx", 400, manyKeys.toString()).entrySet()) {
                var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                    .header("X-Goog-IAP-JWT-Assertion", fixture.token())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(testCase.getValue())).build();
                assertEquals(testCase.getKey().intValue(),
                    client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            var project = ArgumentCaptor.forClass(Project.class);
            verify(service).updateProject(project.capture());
            assertEquals(17, project.getValue().getId());
            assertEquals("fixture", project.getValue().getProjectTitle());
        } finally {
            server.stop();
            spring.close();
        }
    }

    @Test
    public void cloudRunMaintenanceDrainsOnlyAuthenticatedProtectedRequests() throws Exception {
        var fixture = UserHttpUTest.signedFixture();
        var context = new ServletContextHandler("/");
        context.addServlet(new ServletHolder(new HttpServlet() {}), "/");
        var server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(EnterpriseApplication.maintenanceHandler(context, fixture.filter()));
        server.start();
        try {
            int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
            var client = HttpClient.newHttpClient();
            for (String method : new String[]{"GET", "POST", "DELETE"}) {
                for (String path : new String[]{"/user/1", "/client/new", "/employee/1/delete"}) {
                    var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(3)).method(method, HttpRequest.BodyPublishers.noBody());
                    var unsigned = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
                    assertEquals(401, unsigned.statusCode());
                    assertTrue(unsigned.headers().firstValue("Retry-After").isEmpty());
                    var signed = client.send(request.header("X-Goog-IAP-JWT-Assertion", fixture.token()).build(),
                        HttpResponse.BodyHandlers.ofString());
                    assertEquals(503, signed.statusCode());
                    assertEquals("60", signed.headers().firstValue("Retry-After").orElseThrow());
                    assertEquals("{\"status\":\"DRAINED\"}", signed.body());
                }
            }
        } finally {
            server.stop();
        }
    }

    private static void assertMaintenanceResponse(HttpClient client, int port, String method, String path,
            int status, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5)).method(method, HttpRequest.BodyPublishers.noBody()).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(method + " " + path, status, response.statusCode());
        assertEquals(method + " " + path, body, response.body());
    }

    public static class MaintenanceProbe {
        public static void main(String[] args) throws Exception {
            if ("quartz-off".equals(args[0])) {
                byte[] jwks = System.getenv("TEST_IAP_JWKS").getBytes(StandardCharsets.UTF_8);
                URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
                    @Override
                    protected HttpURLConnection openConnection(URL url) throws IOException {
                        if (!"https://www.gstatic.com/iap/verify/public_key-jwk".equals(url.toExternalForm())) {
                            throw new IOException("Unexpected HTTPS request: " + url);
                        }
                        return new HttpURLConnection(url) {
                            @Override public void connect() {}
                            @Override public void disconnect() {}
                            @Override public boolean usingProxy() { return false; }
                            @Override public int getResponseCode() { return 200; }
                            @Override public ByteArrayInputStream getInputStream() { return new ByteArrayInputStream(jwks); }
                        };
                    }
                });
            }
            try (var connection = DriverManager.getConnection(System.getenv("JDBC_URL"),
                    System.getenv("JDBC_USERNAME"), System.getenv("JDBC_PASSWORD"));
                    var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE app_info (version VARCHAR(20))");
                if (!"missing-probe-table".equals(args[0])) {
                    statement.execute("CREATE TABLE `user` (iap_subject VARCHAR(255))");
                }
                EnterpriseApplication.run(port -> {
                    try {
                        ForkedProbe.ready(Path.of(args[1]), port);
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
            }
        }
    }

    @Test
    public void mainDisablesJdkHttpRetriesBeforeSpringStarts() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = files.newFile().toPath();
        Path ready = output.resolveSibling(output.getFileName() + ".ready");
        var command = new ProcessBuilder(java, "-Djdk.internal.httpclient.debug=true",
            "-cp", classpath, EarlyStartupProbe.class.getName(), ready.toString())
            .redirectErrorStream(true).redirectOutput(output.toFile());
        command.environment().put("PORT", INVALID_PORT);
        command.environment().remove("JDK_JAVA_OPTIONS");
        command.environment().remove("JAVA_TOOL_OPTIONS");
        command.environment().remove("_JAVA_OPTIONS");
        var process = command.start();
        try {
            ForkedProbe.awaitReady(process, ready, output, "Early startup probe");
            assertTrue(Files.readString(output), process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(Files.readString(output), 0, process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    @Test
    public void sigtermBoundsBlockedServerShutdown() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var folder = files.newFolder().toPath();
        var output = folder.resolve("shutdown.log");
        var process = new ProcessBuilder(java, "-cp", classpath, ShutdownProbe.class.getName(), folder.toString())
            .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assumeTrue(process.supportsNormalTermination());
            ForkedProbe.awaitReady(process, folder.resolve("ready"), output, "Shutdown probe");
            assertTrue("Shutdown probe exited before SIGTERM", process.isAlive());

            process.destroy();
            assertTrue("SIGTERM exceeded the Cloud Run shutdown window", process.waitFor(10, TimeUnit.SECONDS));
            assertTrue("The shutdown hook never attempted server cleanup", Files.exists(folder.resolve("stopping")));
            assertEquals("The watchdog must forcibly exit with an error", 1, process.exitValue());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    public static class ShutdownProbe {
        public static void main(String[] args) throws Exception {
            Path folder = Path.of(args[0]);
            var server = new Server() {
                @Override
                protected void doStop() throws Exception {
                    Files.createFile(folder.resolve("stopping"));
                    new CountDownLatch(1).await();
                }
            };
            server.start();
            EnterpriseApplication.registerShutdownHook(server);
            Files.createFile(folder.resolve("ready"));
            server.join();
        }
    }

    public static class OwnershipStartupProbe {
        public static void main(String[] args) throws Exception {
            ForkedProbe.ready(Path.of(args[0]));
            EnterpriseApplication.main(args);
        }
    }

    public static class EarlyStartupProbe {
        public static void main(String[] args) throws Exception {
            ForkedProbe.ready(Path.of(args[0]));
            var startupFailure = assertThrows(NumberFormatException.class, () -> EnterpriseApplication.main(args));
            assertTrue(startupFailure.getMessage().contains(INVALID_PORT));
            assertOneRefusedConnectAttempt();

            var requests = new AtomicInteger();
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (requests.incrementAndGet() > 1) {
                        exchange.sendResponseHeaders(204, -1);
                    }
                }
            });
            server.start();
            try {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort()))
                    .timeout(Duration.ofSeconds(3)).build();
                var client = HttpClient.newHttpClient();
                assertThrows(IOException.class, () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
                assertEquals(1, requests.get());
            } finally {
                server.stop(0);
            }
        }

        private static void assertOneRefusedConnectAttempt() throws IOException {
            var trace = new ByteArrayOutputStream();
            var stderr = System.err;
            try (var bound = new Socket(); var capture = new PrintStream(trace, true, StandardCharsets.UTF_8)) {
                bound.bind(new InetSocketAddress("127.0.0.1", 0));
                System.setErr(capture);
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + bound.getLocalPort()))
                    .timeout(Duration.ofSeconds(3)).build();
                var client = HttpClient.newHttpClient();
                assertThrows(ConnectException.class, () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
            } finally {
                System.setErr(stderr);
            }
            String log = trace.toString(StandardCharsets.UTF_8);
            assertEquals(log, 1, log.lines().filter(line -> line.endsWith(" registering connect event")).count());
        }
    }
}
