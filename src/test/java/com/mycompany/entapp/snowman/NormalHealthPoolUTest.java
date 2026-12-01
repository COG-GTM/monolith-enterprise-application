package com.mycompany.entapp.snowman;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mycompany.entapp.snowman.infrastructure.rest.security.IapIdentity;
import com.zaxxer.hikari.HikariDataSource;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.junit.Test;
import org.quartz.Scheduler;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class NormalHealthPoolUTest {

    @Test
    public void healthChecksTheDatabaseWhileTheOnlyApiConnectionIsHeld() throws Exception {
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
                    "jdbc.username", "sa", "jdbc.password", "fixture", "jdbc.maximumPoolSize", "1",
                    "jdbc.connectionTimeoutMs", "500", "hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.H2Dialect", "iap.audience", "",
                    "QUARTZ_ENABLED", "false")));
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("healthRevisionFixture",
                Map.of("K_REVISION", "")));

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
                var user = client.send(userRequest, HttpResponse.BodyHandlers.ofString());
                assertEquals(user.body(), 200, user.statusCode());
                assertEquals(1, new ObjectMapper().readTree(user.body()).path("userId").asInt());
                var held = mainPool.getConnection();
                try {
                    assertEquals(1, mainPool.getHikariPoolMXBean().getActiveConnections());
                    assertEquals(0, mainPool.getHikariPoolMXBean().getIdleConnections());
                    assertHealth(client, request, 200, "{\"status\":\"UP\"}");

                    statement.execute("SHUTDOWN");
                    Thread.sleep(1100);
                    assertEquals(1, mainPool.getHikariPoolMXBean().getActiveConnections());
                    assertHealth(client, request, 503, "{\"status\":\"DOWN\"}");
                } finally {
                    mainPool.evictConnection(held);
                }
            } finally {
                server.stop();
            }
        }
    }

    private static void assertHealth(HttpClient client, HttpRequest request, int status, String body) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(response.body(), status, response.statusCode());
        assertEquals(body, response.body());
    }
}
