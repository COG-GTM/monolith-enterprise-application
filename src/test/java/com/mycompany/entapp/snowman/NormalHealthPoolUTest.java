package com.mycompany.entapp.snowman;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.zaxxer.hikari.HikariDataSource;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.quartz.Scheduler;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class NormalHealthPoolUTest {

    @Test
    public void testJvmDoesNotInheritDeploymentDatabaseOrBrokerSettings() {
        for (String key : new String[]{"JDBC_URL", "JDBC_USERNAME", "JDBC_PASSWORD",
                "JMS_BROKER_URL", "JMS_USERNAME", "JMS_PASSWORD"}) {
            assertTrue(key + " must not reach the test JVM", !System.getenv().containsKey(key));
        }
    }

    @Rule
    public TemporaryFolder files = new TemporaryFolder();

    @Test
    public void healthChecksTheDatabaseWhileTheOnlyApiConnectionIsHeld() throws Exception {
        runNormalHealthProbe("snowman", null, null);
    }

    @Test
    public void normalHealthReportsRevisionOnSuccessAndFailure() throws Exception {
        runNormalHealthProbe("snowman", "snowman-00042-normal", "snowman-00042-normal");
    }

    @Test
    public void normalHealthOmitsRevisionWithoutANonblankService() throws Exception {
        runNormalHealthProbe(null, "snowman-00042-normal", null);
        runNormalHealthProbe(" ", "snowman-00042-normal", null);
    }

    private void runNormalHealthProbe(String service, String revision, String expectedRevision) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = files.newFile().toPath();
        Path ready = output.resolveSibling(output.getFileName() + ".ready");
        var command = new ProcessBuilder(java, "-cp", classpath, NormalHealthProbe.class.getName(),
            expectedRevision == null ? "" : expectedRevision, ready.toString())
            .redirectErrorStream(true).redirectOutput(output.toFile());
        var env = command.environment();
        env.remove("K_SERVICE");
        if (service != null) {
            env.put("K_SERVICE", service);
        }
        env.put("MAINTENANCE_MODE", "false");
        env.put("JDBC_PASSWORD", "fixture");
        env.remove("K_REVISION");
        if (revision != null) {
            env.put("K_REVISION", revision);
        }
        var process = command.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
            while (!Files.exists(ready) && process.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            if (!Files.exists(ready)) {
                String phase = process.isAlive() ? "did not become ready" : "exited before readiness";
                throw new AssertionError("Normal health fixture " + phase + ":\n" + Files.readString(output));
            }
            if (!process.waitFor(35, TimeUnit.SECONDS)) {
                throw new AssertionError("Normal health assertions or cleanup timed out:\n" + Files.readString(output));
            }
            assertEquals(Files.readString(output), 0, process.exitValue());
        } finally {
            process.destroyForcibly();
        }
    }

    public static class NormalHealthProbe {
        public static void main(String[] args) throws Exception {
            checkNormalHealthPool(args[0].isEmpty() ? null : args[0], Path.of(args[1]));
        }
    }

    private static void checkNormalHealthPool(String revision, Path ready) throws Exception {
        String url = "jdbc:h2:mem:normal_health_pool;MODE=MySQL;NON_KEYWORDS=USER";
        try (var db = DriverManager.getConnection(url, "sa", "fixture");
                var statement = db.createStatement();
                var context = new XmlWebApplicationContext()) {
            statement.execute("CREATE TABLE app_info (version VARCHAR(20))");
            statement.execute("CREATE TABLE `user` (id INT PRIMARY KEY, firstname VARCHAR(20), secondname VARCHAR(20), "
                + "username VARCHAR(20), password VARCHAR(20), email VARCHAR(80), iap_subject VARCHAR(255))");
            statement.execute("INSERT INTO `user` (id, iap_subject) VALUES (1, 'accounts.google.com:1001')");
            var identity = mock(IapIdentity.class);
            when(identity.authenticate("fixture-assertion"))
                .thenReturn(new IapIdentity.Caller("accounts.google.com:1001", false));
            context.addBeanFactoryPostProcessor(factory -> factory.registerSingleton("iapIdentity", identity));
            context.setConfigLocation("classpath:META-INF/application-context.xml");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("healthPoolFixture",
                Map.of("jdbc.driverClassName", "org.h2.Driver", "jdbc.url", url + ";IFEXISTS=TRUE",
                    "jdbc.username", "sa", "jdbc.maximumPoolSize", "1",
                    "jdbc.connectionTimeoutMs", "500", "hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.H2Dialect", "iap.audience", "",
                    "QUARTZ_ENABLED", "false")));

            var servletContext = new ServletContextHandler("/");
            var servlet = new ServletHolder(new DispatcherServlet(context));
            servlet.setInitOrder(1);
            servletContext.addServlet(servlet, "/");
            var server = new Server(0);
            server.setHandler(servletContext);
            try {
                server.start();
                assertTrue(context.getBeansOfType(Scheduler.class).isEmpty());
                var mainPool = context.getBean("dataSource", HikariDataSource.class);
                int port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                    .timeout(Duration.ofSeconds(8)).build();
                var client = HttpClient.newHttpClient();
                var userRequest = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/user/1"))
                    .timeout(Duration.ofSeconds(8)).header("X-Goog-IAP-JWT-Assertion", "fixture-assertion").build();
                Files.createFile(ready);
                var user = client.send(userRequest, HttpResponse.BodyHandlers.ofString());
                assertEquals(user.body(), 200, user.statusCode());
                assertEquals(1, new ObjectMapper().readTree(user.body()).path("userId").asInt());
                var held = mainPool.getConnection();
                try {
                    assertEquals(1, mainPool.getHikariPoolMXBean().getActiveConnections());
                    assertEquals(0, mainPool.getHikariPoolMXBean().getIdleConnections());
                    assertHealth(client, request, 200, "UP", revision);

                    statement.execute("SHUTDOWN");
                    Thread.sleep(1100);
                    assertEquals(1, mainPool.getHikariPoolMXBean().getActiveConnections());
                    assertHealth(client, request, 503, "DOWN", revision);
                } finally {
                    mainPool.evictConnection(held);
                }
            } finally {
                server.stop();
            }
        }
    }

    private static void assertHealth(HttpClient client, HttpRequest request, int status, String health,
            String revision) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(response.body(), status, response.statusCode());
        String body = "{\"status\":\"" + health + "\"" + (revision == null ? "" : ",\"revision\":\"" + revision + "\"") + "}";
        assertEquals(body, response.body());
    }
}
