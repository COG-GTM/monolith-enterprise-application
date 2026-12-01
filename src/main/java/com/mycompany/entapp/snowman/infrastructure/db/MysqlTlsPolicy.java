package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrl;
import com.mysql.cj.conf.ConnectionUrlParser;
import com.mysql.cj.conf.HostInfo;
import com.mysql.cj.conf.PropertyKey;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Properties;

final class MysqlTlsPolicy {

    private static final String CLOUD_SQL_SOCKET_FACTORY = "com.google.cloud.sql.mysql.SocketFactory";

    private MysqlTlsPolicy() {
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
        ConnectionUrlParser parsed;
        List<HostInfo> hosts;
        boolean dnsSrv;
        try {
            parsed = ConnectionUrlParser.parseConnectionString(jdbcUrl);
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
