package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrl;
import com.mysql.cj.conf.ConnectionUrlParser;
import com.mysql.cj.conf.HostInfo;
import com.mysql.cj.conf.PropertyKey;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class MysqlTlsPolicy {

    private static final String CLOUD_SQL_SOCKET_FACTORY = "com.google.cloud.sql.mysql.SocketFactory";
    static final String URL_CREDENTIALS_ERROR = "Do not put credentials in JDBC_URL; use JDBC_USERNAME and JDBC_PASSWORD";

    private MysqlTlsPolicy() {
    }

    static void requireCredentials(String jdbcUrl, String username, String password) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("JDBC_URL must be set");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("JDBC_USERNAME must be set");
        }
        if ((password == null || password.isEmpty()) && !usesCloudSqlIam(jdbcUrl)) {
            throw new IllegalArgumentException("JDBC_PASSWORD must be set unless using Cloud SQL IAM authentication");
        }
    }

    private static boolean usesCloudSqlIam(String jdbcUrl) {
        if (!isMysqlUrl(jdbcUrl)) {
            return false;
        }
        ConnectionUrlParser parsed;
        try {
            parsed = ConnectionUrlParser.parseConnectionString(jdbcUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid MySQL JDBC_URL");
        }
        Map<String, String> options = parsed.getProperties();
        return CLOUD_SQL_SOCKET_FACTORY.equals(option(options, "socketFactory", null))
            && "true".equalsIgnoreCase(option(options, "enableIamAuth", null))
            && parsed.getHosts().stream().allMatch(host ->
                CLOUD_SQL_SOCKET_FACTORY.equals(option(host.getHostProperties(), "socketFactory", CLOUD_SQL_SOCKET_FACTORY))
                    && "true".equalsIgnoreCase(option(host.getHostProperties(), "enableIamAuth", "true")));
    }

    private static String option(Map<String, String> options, String key, String fallback) {
        for (var entry : options.entrySet()) {
            if (key.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return fallback;
    }

    static boolean isMysqlUrl(String jdbcUrl) {
        if (jdbcUrl == null) {
            return false;
        }
        if (!jdbcUrl.equals(jdbcUrl.trim())) {
            throw new IllegalArgumentException("JDBC_URL must not contain surrounding whitespace");
        }
        try {
            return ConnectionUrl.acceptsUrl(jdbcUrl);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid MySQL JDBC_URL");
        }
    }

    static ConnectionUrlParser parseAndValidate(String jdbcUrl, Properties properties) {
        if (!isMysqlUrl(jdbcUrl)) {
            return null;
        }
        ConnectionUrlParser parsed = parseCredentialFreeUrl(jdbcUrl);
        List<HostInfo> hosts;
        boolean dnsSrv;
        try {
            ConnectionUrl url = ConnectionUrl.getConnectionUrlInstance(jdbcUrl, properties);
            dnsSrv = switch (url.getType()) {
                case FAILOVER_DNS_SRV_CONNECTION, LOADBALANCE_DNS_SRV_CONNECTION, REPLICATION_DNS_SRV_CONNECTION -> true;
                default -> false;
            };
            hosts = switch (url.getType()) {
                case FAILOVER_DNS_SRV_CONNECTION, LOADBALANCE_DNS_SRV_CONNECTION -> List.of(url.getMainHost());
                default -> url.getHostsList();
            };
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid MySQL JDBC_URL");
        }

        for (HostInfo host : hosts) {
            String socketFactory = host.getProperty(PropertyKey.socketFactory.getKeyName());
            String sslMode = host.getProperty(PropertyKey.sslMode.getKeyName());
            if (!CLOUD_SQL_SOCKET_FACTORY.equals(socketFactory)
                    && (dnsSrv || !isLoopbackHost(host.getHost()))
                    && !"VERIFY_IDENTITY".equalsIgnoreCase(sslMode)) {
                throw new IllegalArgumentException("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY");
            }
        }
        String socketTimeout = PropertyKey.socketTimeout.getKeyName();
        if (parsed.getHosts().stream().anyMatch(host ->
                host.getHostProperties().keySet().stream().anyMatch(socketTimeout::equalsIgnoreCase))) {
            throw new IllegalArgumentException(
                "Per-host socketTimeout is not supported; set socketTimeout once in the JDBC_URL query");
        }
        return parsed;
    }

    static ConnectionUrlParser parseCredentialFreeUrl(String jdbcUrl) {
        ConnectionUrlParser parsed;
        try {
            parsed = ConnectionUrlParser.parseConnectionString(jdbcUrl);
            if (!parsed.getProperties().keySet().stream().anyMatch(MysqlTlsPolicy::isCredentialKey)
                    && parsed.getHosts().stream().noneMatch(host -> host.getUser() != null || host.getPassword() != null
                        || host.getHostProperties().keySet().stream().anyMatch(MysqlTlsPolicy::isCredentialKey))) {
                return parsed;
            }
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid MySQL JDBC_URL");
        }
        throw new IllegalArgumentException(URL_CREDENTIALS_ERROR);
    }

    static boolean isCredentialKey(String key) {
        return "user".equalsIgnoreCase(key) || "username".equalsIgnoreCase(key) || "password".equalsIgnoreCase(key)
            || "password1".equalsIgnoreCase(key) || "password2".equalsIgnoreCase(key) || "password3".equalsIgnoreCase(key);
    }

    private static boolean isLoopbackHost(String host) {
        if ("localhost".equalsIgnoreCase(host) || "localhost.".equalsIgnoreCase(host)) {
            return true;
        }
        if (host.indexOf(':') >= 0 || host.matches("127(?:\\.[0-9]{1,3}){3}")) {
            try {
                return InetAddress.getByName(host).isLoopbackAddress();
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return false;
    }
}
