package com.mycompany.entapp.snowman;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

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
    public void jdbcUrlRequiresMySqlHost() {
        var env = new HashMap<>(SETTINGS);
        for (String url : new String[]{"jdbc:mysql:invalid", "jdbc:mysql:///snowman", "jdbc:postgresql://db/snowman"}) {
            env.put("JDBC_URL", url);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.database(env));
            assertEquals("JDBC_URL must use jdbc:mysql:// with a host", error.getMessage());
        }
        String url = "jdbc:mysql://[::1]:3306/snowman?connectTimeout=2000&sslMode=REQUIRED";
        env.put("JDBC_URL", url);
        assertEquals(url, RuntimeSettings.database(env).url());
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
        for (String url : new String[]{"http://broker", "vm://broker", "tcp:broker", "failover:(tcp://broker,http://broker)"}) {
            env.put("JMS_BROKER_URL", url);
            var error = assertThrows(RuntimeSettings.InvalidSetting.class, () -> RuntimeSettings.load(env, null));
            assertEquals("JMS_BROKER_URL must use tcp, ssl, nio, nio+ssl or failover with those transports",
                    error.getMessage());
        }
    }
}
