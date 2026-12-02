/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.webapp.WebAppContext;

import java.net.URL;
import java.util.Map;
import java.util.Properties;

public class EnterpriseApplication {

    static final int DEFAULT_HTTP_PORT = 8090;
    static final int DEFAULT_HTTPS_PORT = 8443;
    static final String LOOPBACK_HOST = "127.0.0.1";
    static final String[] TLS_PROTOCOLS = {"TLSv1.3", "TLSv1.2"};
    static final String[] LEGACY_PROTOCOLS = {"SSL", "SSLv2", "SSLv2Hello", "SSLv3", "TLSv1", "TLSv1.1"};
    static final long HSTS_MAX_AGE_SECONDS = 31536000L;

    static final String KEYSTORE_PROPERTY = "ssl.keystore";
    static final String KEYSTORE_TYPE_PROPERTY = "ssl.keystore.type";
    static final String KEYSTORE_ENV = "SNOWMAN_SSL_KEYSTORE";
    static final String KEYSTORE_PASSWORD_ENV = "SNOWMAN_SSL_KEYSTORE_PASSWORD";

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {

        final Server server = new Server();

        configureConnector(server, System.getProperties(), System.getenv());

        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setDescriptor(getResource("webapp/WEB-INF/web.xml"));
        webAppContext.setResourceBase(getResource("webapp"));
        webAppContext.setContextPath("/");
        webAppContext.setParentLoaderPriority(true);

        server.setHandler(webAppContext);
        server.start();

        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                if (server.isStarted()) {
                    server.setStopAtShutdown(true);

                    try {
                        server.stop();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }
            }
        }));

        server.join();

    }

    private static String getResource(String resourceName) {
        URL resourceURL = EnterpriseApplication.class.getClassLoader().getResource(resourceName);
        if (resourceURL == null) {
            throw new RuntimeException("Unable to fetch specified resource: " + resourceName);
        }
        return resourceURL.toString();
    }

    /**
     * With a keystore configured, listens for HTTPS only (TLS 1.2+, HSTS) on all interfaces.
     * Without one, listens for plain HTTP on loopback only, for use behind a TLS-terminating proxy.
     */
    static ServerConnector configureConnector(Server server, Properties props, Map<String, String> env) {
        String keyStorePath = firstNonBlank(props.getProperty(KEYSTORE_PROPERTY), env.get(KEYSTORE_ENV));

        final ServerConnector connector;
        if (keyStorePath == null) {
            connector = new ServerConnector(server);
            connector.setHost(firstNonBlank(props.getProperty("host"), LOOPBACK_HOST));
            connector.setPort(resolvePort(props, DEFAULT_HTTP_PORT));
        } else {
            String keyStorePassword = env.get(KEYSTORE_PASSWORD_ENV);
            if (keyStorePassword == null || keyStorePassword.isEmpty()) {
                throw new IllegalStateException(KEYSTORE_PASSWORD_ENV + " must be set when a keystore is configured");
            }

            SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
            sslContextFactory.setKeyStorePath(keyStorePath);
            sslContextFactory.setKeyStoreType(firstNonBlank(props.getProperty(KEYSTORE_TYPE_PROPERTY), "PKCS12"));
            sslContextFactory.setKeyStorePassword(keyStorePassword);
            sslContextFactory.setIncludeProtocols(TLS_PROTOCOLS);
            sslContextFactory.addExcludeProtocols(LEGACY_PROTOCOLS);
            sslContextFactory.setRenegotiationAllowed(false);

            HttpConfiguration httpsConfig = new HttpConfiguration();
            httpsConfig.setSecureScheme("https");
            httpsConfig.setSendServerVersion(false);
            httpsConfig.addCustomizer(new SecureRequestCustomizer(true, HSTS_MAX_AGE_SECONDS, true));

            connector = new ServerConnector(server,
                new SslConnectionFactory(sslContextFactory, HttpVersion.HTTP_1_1.asString()),
                new HttpConnectionFactory(httpsConfig));
            connector.setHost(props.getProperty("host"));
            connector.setPort(resolvePort(props, DEFAULT_HTTPS_PORT));
        }

        server.setConnectors(new Connector[]{connector});
        return connector;
    }

    private static int resolvePort(Properties props, int defaultPort) {
        try {
            return Integer.parseInt(props.getProperty("port"));
        } catch (NumberFormatException ex) {
            return defaultPort;
        }
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.trim().isEmpty()) {
            return first.trim();
        }
        if (second != null && !second.trim().isEmpty()) {
            return second.trim();
        }
        return null;
    }
}
