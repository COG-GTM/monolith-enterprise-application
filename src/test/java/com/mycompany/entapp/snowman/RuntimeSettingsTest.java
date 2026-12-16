package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.config.RestClientConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class RuntimeSettingsTest {
    private static final Map<String, String> SETTINGS = Map.of(
            "JDBC_URL", "jdbc:mysql://mysql/snowman",
            "JDBC_USERNAME", "fixture-user",
            "JDBC_PASSWORD", "fixture-password",
            "JMS_BROKER_URL", "tcp://broker:61616",
            "CLIENT_SYSTEM_URL", "http://client-system:8080/client-system/");

    @Test
    public void platformPortOverridesLocalPort() {
        var env = new HashMap<>(SETTINGS);
        env.put("PORT", "8080");
        assertEquals(8080, RuntimeSettings.load(env, "8123").port());
        assertEquals(8123, RuntimeSettings.load(SETTINGS, "8123").port());
        assertEquals(8090, RuntimeSettings.load(SETTINGS, null).port());
    }

    @Test
    public void platformPortIsUsedWithoutLocalPort() {
        var env = new HashMap<>(SETTINGS);
        env.put("PORT", "9090");
        assertEquals(9090, RuntimeSettings.load(env, null).port());
    }

    @Test
    public void invalidPlatformPortDoesNotFallBackToLocalPort() {
        var env = new HashMap<>(SETTINGS);
        for (String value : new String[]{"", "0", "65536", "not-a-port"}) {
            env.put("PORT", value);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, "8090"));
            assertEquals("PORT (or -Dport) must be an integer from 1 to 65535", error.getMessage());
        }
    }

    @Test
    public void bootBindsValidatedPortInsteadOfServerPortEnvironmentVariable() {
        var env = new HashMap<>(SETTINGS);
        env.put("PORT", "8080");
        env.put("SERVER_PORT", "8181");
        try (var context = new AnnotationConfigApplicationContext()) {
            var sources = context.getEnvironment().getPropertySources();
            var name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            sources.replace(name, new SystemEnvironmentPropertySource(name, new HashMap<>(env)));
            RuntimeSettings.load(env, "8123").configure(context);

            assertEquals(8080, Binder.get(context.getEnvironment()).bind("server.port", Integer.class).get());
        }
    }

    @Test
    public void requiredSettingsFailBeforeStartingJetty() {
        for (String key : SETTINGS.keySet()) {
            var env = new HashMap<>(SETTINGS);
            env.remove(key);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, null));
            assertEquals("Missing required environment variable " + key, error.getMessage());
        }
    }

    @Test
    public void malformedSettingsDoNotEchoValues() {
        var env = new HashMap<>(SETTINGS);
        env.put("CLIENT_SYSTEM_URL", "http://user:secret@client-system");
        var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, null));
        assertEquals("CLIENT_SYSTEM_URL must be an HTTP(S) base URL without credentials, query, or fragment",
                error.getMessage());
    }

    @Test
    public void encodesAnUnescapedClientSystemPathWithoutReencodingExistingEscapes() {
        var env = new HashMap<>(SETTINGS);
        env.put("CLIENT_SYSTEM_URL", "http://client-system/café%20projects [demo]/");
        assertEquals("http://client-system/caf%C3%A9%20projects%20%5Bdemo%5D",
                RuntimeSettings.load(env, null).properties().get("client.system.url"));
    }

    @Test
    public void jdbcUrlRequiresMySqlHost() {
        var env = new HashMap<>(SETTINGS);
        for (String url : new String[]{"jdbc:mysql:invalid", "jdbc:mysql:///snowman", "jdbc:mysql://h1,,h2/db",
                "jdbc:mysql://user:secret@db/db", "jdbc:postgresql://db/snowman", "jdbc:mysql://db/snowman?x=%zz"}) {
            env.put("JDBC_URL", url);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.database(env));
            assertEquals("JDBC_URL must use jdbc:mysql:// with a host", error.getMessage());
        }
        for (String url : new String[]{"jdbc:mysql://[::1]:3306/snowman?connectTimeout=2000&sslMode=REQUIRED",
                "jdbc:mysql://h1:3306,h2:3306/db"}) {
            env.put("JDBC_URL", url);
            assertEquals(url, RuntimeSettings.database(env).url());
        }
    }

    @Test
    public void dataSourceDefaultsBoundAStalledMysqlHandshake() throws Exception {
        try (var stalledDb = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var env = new HashMap<>(SETTINGS);
            env.put("JDBC_URL", "jdbc:mysql://127.0.0.1:" + stalledDb.getLocalPort() + "/snowman");
            var dataSource = RuntimeSettings.load(env, null).dataSource();
            assertEquals("2000", dataSource.getConnectionProperties().getProperty("connectTimeout"));
            assertEquals("3000", dataSource.getConnectionProperties().getProperty("socketTimeout"));
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var connection = executor.submit(() -> assertThrows(SQLException.class, dataSource::getConnection));
                stalledDb.setSoTimeout(5000);
                try (var peer = stalledDb.accept()) {
                    var error = connection.get(8, TimeUnit.SECONDS);
                    Throwable cause = error;
                    while (cause != null && !(cause instanceof SocketTimeoutException)) {
                        cause = cause.getCause();
                    }
                    assertTrue(cause != null, "Expected a socket timeout in the JDBC exception chain");
                }
            }
        }
    }

    @Test
    public void explicitJdbcTimeoutsTakePrecedenceOverDataSourceDefaults() {
        var env = new HashMap<>(SETTINGS);
        String url = SETTINGS.get("JDBC_URL") + "?socketTimeout=1000";
        env.put("JDBC_URL", url);
        var dataSource = RuntimeSettings.load(env, null).dataSource();
        assertEquals(url, dataSource.getUrl());
        assertEquals("2000", dataSource.getConnectionProperties().getProperty("connectTimeout"));
        assertNull(dataSource.getConnectionProperties().getProperty("socketTimeout"));
    }

    @Test
    public void clientSystemTimeoutsApplyToConfiguredRestTemplate() throws Exception {
        var defaults = RuntimeSettings.load(SETTINGS, null).properties();
        assertEquals(2000, defaults.get("client.system.connectTimeout"));
        assertEquals(5000, defaults.get("client.system.readTimeout"));
        var env = new HashMap<>(SETTINGS);
        env.put("CLIENT_SYSTEM_READ_TIMEOUT_MS", "100");
        env.put("CLIENT_SYSTEM_CONNECT_TIMEOUT_MS", "900");
        var settings = RuntimeSettings.load(env, null);
        assertEquals(900, settings.properties().get("client.system.connectTimeout"));
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var context = new AnnotationConfigApplicationContext()) {
            context.register(RestClientConfig.class);
            settings.configure(context);
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.refresh();
            String url = "http://127.0.0.1:" + server.getLocalPort();
            var failure = assertThrows(ResourceAccessException.class,
                    () -> context.getBean(RestTemplate.class).getForObject(url, String.class));
            assertTrue(failure.getCause() instanceof SocketTimeoutException);
        }
        env.put("CLIENT_SYSTEM_READ_TIMEOUT_MS", "0");
        assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, null));
    }

    @Test
    public void clientUrlAndSchedulerArePassedToSpring() {
        var env = new HashMap<>(SETTINGS);
        env.put("SNOWMAN_SCHEDULER_ENABLED", "false");
        var properties = RuntimeSettings.load(env, null).properties();
        assertEquals("http://client-system:8080/client-system", properties.get("client.system.url"));
        assertEquals(false, properties.get("scheduler.enabled"));
    }

    @Test
    public void credentialsArePassedLiterallyToConnectionFactories() {
        var env = new HashMap<>(SETTINGS);
        env.put("JDBC_USERNAME", "db-${x}");
        env.put("JDBC_PASSWORD", "db-password-${x}");
        env.put("JMS_USERNAME", "broker-${x}");
        env.put("JMS_PASSWORD", "broker-password-${x}");
        var settings = RuntimeSettings.load(env, null);
        assertEquals("db-${x}", settings.dataSource().getUsername());
        assertEquals("db-password-${x}", settings.dataSource().getPassword());
        assertEquals("broker-${x}", settings.brokerConnectionFactory().getUserName());
        assertEquals("broker-password-${x}", settings.brokerConnectionFactory().getPassword());
    }

    @Test
    public void unsetCredentialsAllowAnonymousBrokerAccess() {
        var factory = RuntimeSettings.load(SETTINGS, null).brokerConnectionFactory();
        assertNull(factory.getUserName());
        assertNull(factory.getPassword());
    }

    @Test
    public void acceptsOnlySupportedOpenWireTransportSchemes() {
        var env = new HashMap<>(SETTINGS);
        for (String url : new String[]{"tcp://broker:61616", "ssl://broker:61617", "nio://broker:61616",
                "nio+ssl://broker:61617", "failover:(ssl://primary:61617,tcp://secondary:61616)"}) {
            env.put("JMS_BROKER_URL", url);
            assertEquals(url, RuntimeSettings.load(env, null).broker().url());
        }
        for (String url : new String[]{"http://broker", "vm://broker", "tcp:broker", "tcp://broker",
                "ssl://:61617", "nio://broker:0", "nio+ssl://broker:65536",
                "failover:(tcp://broker:61616,http://broker:80)", "failover:(tcp://broker:61616,ssl://secondary)"}) {
            env.put("JMS_BROKER_URL", url);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, null));
            assertEquals("JMS_BROKER_URL must use tcp, ssl, nio, nio+ssl or failover with a host and port for every endpoint",
                    error.getMessage());
        }
    }
}
