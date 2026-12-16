package com.mycompany.entapp.snowman;

import com.mysql.cj.conf.ConnectionUrlParser;
import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.exceptions.WrongArgumentException;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.util.URISupport;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

public record RuntimeSettings(int port, Database database, Broker broker, Map<String, Object> properties) {

    private static final int DEFAULT_PORT = 8090;
    private static final Set<String> BROKER_TRANSPORTS = Set.of("tcp", "ssl", "nio", "nio+ssl");

    static RuntimeSettings load(Map<String, String> env, String localPort) {
        int port = port(env.getOrDefault("PORT", localPort));
        Map<String, Object> properties = new HashMap<>();
        Database database = database(env);
        Broker broker = new Broker(brokerUrl(env), env.get("JMS_USERNAME"), env.get("JMS_PASSWORD"));
        properties.put("client.system.url", clientUrl(env));
        properties.put("client.system.connectTimeout", timeout(env, "CLIENT_SYSTEM_CONNECT_TIMEOUT_MS", 2000));
        properties.put("client.system.readTimeout", timeout(env, "CLIENT_SYSTEM_READ_TIMEOUT_MS", 5000));
        String scheduler = env.getOrDefault("SNOWMAN_SCHEDULER_ENABLED", "true");
        if (!"true".equalsIgnoreCase(scheduler) && !"false".equalsIgnoreCase(scheduler)) {
            throw new InvalidSetting("SNOWMAN_SCHEDULER_ENABLED must be true or false");
        }
        properties.put("scheduler.enabled", Boolean.parseBoolean(scheduler));
        return new RuntimeSettings(port, database, broker, Map.copyOf(properties));
    }

    void configure(ConfigurableApplicationContext context) {
        var runtimeProperties = new HashMap<>(properties);
        runtimeProperties.put("snowman.runtime.port", port);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("snowmanRuntime", runtimeProperties));
        context.addBeanFactoryPostProcessor(factory -> factory.registerSingleton("snowmanSettings", this));
    }

    public DriverManagerDataSource dataSource() {
        var dataSource = new DriverManagerDataSource(database.url(), database.username(), database.password());
        dataSource.setDriverClassName("com.mysql.cj.jdbc.Driver");
        var defaults = new Properties();
        defaults.setProperty("connectTimeout", "2000");
        defaults.setProperty("socketTimeout", "3000");
        ConnectionUrlParser.parseConnectionString(database.url()).getProperties().keySet()
                .forEach(key -> defaults.remove(PropertyKey.normalizeCase(key)));
        dataSource.setConnectionProperties(defaults);
        return dataSource;
    }

    public ActiveMQConnectionFactory brokerConnectionFactory() {
        return new ActiveMQConnectionFactory(broker.username(), broker.password(), broker.url());
    }

    static Database database(Map<String, String> env) {
        String url = required(env, "JDBC_URL");
        if (!url.startsWith("jdbc:mysql://")) {
            throw new InvalidSetting("JDBC_URL must use jdbc:mysql:// with a host");
        }
        boolean valid;
        try {
            var parsed = ConnectionUrlParser.parseConnectionString(url);
            var hosts = parsed.getHosts();
            parsed.getProperties();
            valid = url.indexOf('#') < 0 && !hosts.isEmpty() && hosts.stream().allMatch(
                    host -> host.getHost() != null && !host.getHost().isBlank()
                            && host.getUser() == null && host.getPassword() == null);
        } catch (WrongArgumentException | IllegalArgumentException e) {
            throw new InvalidSetting("JDBC_URL must use jdbc:mysql:// with a host");
        }
        if (!valid) {
            throw new InvalidSetting("JDBC_URL must use jdbc:mysql:// with a host");
        }
        return new Database(url, required(env, "JDBC_USERNAME"), required(env, "JDBC_PASSWORD"));
    }

    private static String brokerUrl(Map<String, String> env) {
        String value = required(env, "JMS_BROKER_URL");
        URI uri = uri("JMS_BROKER_URL", value);
        if (!isBrokerTransport(uri) && !isFailoverTransport(uri)) {
            throw new InvalidSetting("JMS_BROKER_URL must use tcp, ssl, nio, nio+ssl or failover with a host and port for every endpoint");
        }
        return value;
    }

    private static boolean isBrokerTransport(URI uri) {
        return uri.getScheme() != null && BROKER_TRANSPORTS.contains(uri.getScheme())
                && uri.getHost() != null && uri.getPort() >= 1 && uri.getPort() <= 65535
                && uri.getUserInfo() == null;
    }

    private static boolean isFailoverTransport(URI uri) {
        if (!"failover".equals(uri.getScheme())) {
            return false;
        }
        try {
            URI[] endpoints = URISupport.parseComposite(uri).getComponents();
            return endpoints.length > 0 && Arrays.stream(endpoints).allMatch(RuntimeSettings::isBrokerTransport);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static String clientUrl(Map<String, String> env) {
        String value = required(env, "CLIENT_SYSTEM_URL");
        int authority = value.indexOf("://");
        int path = authority < 0 ? -1 : value.indexOf('/', authority + 3);
        if (path >= 0 && value.indexOf('?') < 0 && value.indexOf('#') < 0) {
            value = value.substring(0, path) + UriUtils.encodePath(value.substring(path), StandardCharsets.UTF_8)
                    .replaceAll("%25([0-9a-fA-F]{2})", "%$1");
        }
        URI uri = uri("CLIENT_SYSTEM_URL", value);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
            throw new InvalidSetting("CLIENT_SYSTEM_URL must be an HTTP(S) base URL without credentials, query, or fragment");
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static URI uri(String name, String value) {
        try {
            return URI.create(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidSetting(name + " must be a valid URL");
        }
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            throw new InvalidSetting("Missing required environment variable " + name);
        }
        return value;
    }

    private static int port(String value) {
        if (value == null) {
            return DEFAULT_PORT;
        }
        try {
            int port = Integer.parseInt(value);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new InvalidSetting("PORT (or -Dport) must be an integer from 1 to 65535");
    }

    private static int timeout(Map<String, String> env, String name, int defaultValue) {
        String value = env.get(name);
        if (value == null) {
            return defaultValue;
        }
        try {
            int millis = Integer.parseInt(value);
            if (millis > 0) {
                return millis;
            }
        } catch (NumberFormatException ignored) {
        }
        throw new InvalidSetting(name + " must be a positive integer in milliseconds");
    }

    record Database(String url, String username, String password) {
    }

    record Broker(String url, String username, String password) {
    }

    static final class InvalidSetting extends IllegalArgumentException {
        InvalidSetting(String message) {
            super(message);
        }
    }
}
