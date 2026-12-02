/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.AbstractHandler;
import org.eclipse.jetty.server.handler.HandlerList;
import org.eclipse.jetty.util.URIUtil;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.webapp.WebAppContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URL;

/**
 * Starts Snowman on embedded Jetty.
 * <p>
 * When a keystore is configured ({@code -Dssl.keystore.path} / {@code SNOWMAN_SSL_KEYSTORE_PATH} and
 * {@code -Dssl.keystore.password} / {@code SNOWMAN_SSL_KEYSTORE_PASSWORD}) the API is served over HTTPS
 * (TLS 1.2+ only, HSTS) on {@code https.port} (default 8443) and the plain HTTP port only redirects to HTTPS.
 * Without a keystore the server falls back to local development mode: plain HTTP bound to 127.0.0.1 only.
 */
public class EnterpriseApplication {

    private static final Logger LOGGER = LoggerFactory.getLogger(EnterpriseApplication.class);

    static final int DEFAULT_PORT = 8090;
    static final int DEFAULT_HTTPS_PORT = 8443;
    static final String LOOPBACK_HOST = "127.0.0.1";
    static final String DEFAULT_KEYSTORE_TYPE = "PKCS12";
    static final String[] TLS_PROTOCOLS = {"TLSv1.2", "TLSv1.3"};
    static final long HSTS_MAX_AGE_SECONDS = 31536000L;

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {

        final ServerSettings settings = ServerSettings.fromEnvironment();
        final Server server = createServer(settings);

        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setDescriptor(getResource("webapp/WEB-INF/web.xml"));
        webAppContext.setResourceBase(getResource("webapp"));
        webAppContext.setContextPath("/");
        webAppContext.setParentLoaderPriority(true);

        server.setHandler(createHandler(settings, webAppContext));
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

    static Server createServer(ServerSettings settings) {
        final Server server = new Server();

        if (!settings.isTlsEnabled()) {
            LOGGER.warn("No TLS keystore configured: serving plain HTTP on {}:{} for local development only. "
                    + "Set SNOWMAN_SSL_KEYSTORE_PATH and SNOWMAN_SSL_KEYSTORE_PASSWORD to enable HTTPS.",
                    LOOPBACK_HOST, settings.getHttpPort());
            ServerConnector localConnector = new ServerConnector(server);
            localConnector.setHost(LOOPBACK_HOST);
            localConnector.setPort(settings.getHttpPort());
            server.setConnectors(new Connector[]{localConnector});
            return server;
        }

        HttpConfiguration httpConfig = new HttpConfiguration();
        httpConfig.setSecureScheme("https");
        httpConfig.setSecurePort(settings.getHttpsPort());
        httpConfig.setSendServerVersion(false);

        HttpConfiguration httpsConfig = new HttpConfiguration(httpConfig);
        SecureRequestCustomizer secureRequestCustomizer = new SecureRequestCustomizer();
        secureRequestCustomizer.setStsMaxAge(HSTS_MAX_AGE_SECONDS);
        secureRequestCustomizer.setStsIncludeSubDomains(true);
        httpsConfig.addCustomizer(secureRequestCustomizer);

        ServerConnector httpsConnector = new ServerConnector(server,
                new SslConnectionFactory(createSslContextFactory(settings), HttpVersion.HTTP_1_1.asString()),
                new HttpConnectionFactory(httpsConfig));
        httpsConnector.setHost(settings.getHost());
        httpsConnector.setPort(settings.getHttpsPort());

        ServerConnector httpRedirectConnector = new ServerConnector(server, new HttpConnectionFactory(httpConfig));
        httpRedirectConnector.setHost(settings.getHost());
        httpRedirectConnector.setPort(settings.getHttpPort());

        server.setConnectors(new Connector[]{httpsConnector, httpRedirectConnector});
        return server;
    }

    static SslContextFactory.Server createSslContextFactory(ServerSettings settings) {
        SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
        sslContextFactory.setKeyStorePath(settings.getKeyStorePath());
        sslContextFactory.setKeyStorePassword(settings.getKeyStorePassword());
        sslContextFactory.setKeyStoreType(settings.getKeyStoreType());
        if (settings.getKeyManagerPassword() != null) {
            sslContextFactory.setKeyManagerPassword(settings.getKeyManagerPassword());
        }
        sslContextFactory.setIncludeProtocols(TLS_PROTOCOLS);
        sslContextFactory.addExcludeProtocols("SSLv2Hello", "SSLv3", "TLSv1", "TLSv1.1");
        sslContextFactory.setRenegotiationAllowed(false);
        return sslContextFactory;
    }

    /**
     * With TLS enabled, no request that arrives over plain HTTP reaches the application, so no API data is served
     * over cleartext.
     */
    static Handler createHandler(ServerSettings settings, Handler applicationHandler) {
        if (!settings.isTlsEnabled()) {
            return applicationHandler;
        }
        HandlerList handlers = new HandlerList();
        handlers.setHandlers(new Handler[]{new HttpsOnlyHandler(settings.getHttpsPort()), applicationHandler});
        return handlers;
    }

    /**
     * Redirects GET/HEAD requests received on a non-TLS connector to HTTPS and rejects every other method with 403,
     * so writes fail loudly instead of being silently replayed as GETs. The check uses the connector the request
     * arrived on, not {@code Request.isSecure()}, which Jetty derives from an absolute request URI.
     */
    static final class HttpsOnlyHandler extends AbstractHandler {

        private final int httpsPort;

        HttpsOnlyHandler(int httpsPort) {
            this.httpsPort = httpsPort;
        }

        @Override
        public void handle(String target, Request baseRequest, HttpServletRequest request,
                           HttpServletResponse response) throws IOException {
            if (baseRequest.getHttpChannel().getConnector().getConnectionFactory(SslConnectionFactory.class) != null) {
                return;
            }
            baseRequest.setHandled(true);
            String method = request.getMethod();
            if (!HttpMethod.GET.is(method) && !HttpMethod.HEAD.is(method)) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "HTTPS is required");
                return;
            }
            response.setContentLength(0);
            response.sendRedirect(URIUtil.newURI("https", baseRequest.getServerName(), httpsPort,
                    baseRequest.getRequestURI(), baseRequest.getQueryString()));
        }
    }

    private static String getResource(String resourceName) {
        URL resourceURL = EnterpriseApplication.class.getClassLoader().getResource(resourceName);
        if (resourceURL == null) {
            throw new RuntimeException("Unable to fetch specified resource: " + resourceName);
        }
        return resourceURL.toString();
    }

    static final class ServerSettings {

        private final String host;
        private final int httpPort;
        private final int httpsPort;
        private final String keyStorePath;
        private final String keyStorePassword;
        private final String keyManagerPassword;
        private final String keyStoreType;

        ServerSettings(String host, int httpPort, int httpsPort, String keyStorePath, String keyStorePassword,
                       String keyManagerPassword, String keyStoreType) {
            if (isBlank(keyStorePath) && !isBlank(keyStorePassword)) {
                throw new IllegalStateException("A keystore password is set but no keystore path is configured");
            }
            if (!isBlank(keyStorePath) && isBlank(keyStorePassword)) {
                throw new IllegalStateException("A keystore path is configured but no keystore password is set");
            }
            this.host = isBlank(host) ? null : host;
            this.httpPort = httpPort;
            this.httpsPort = httpsPort;
            this.keyStorePath = isBlank(keyStorePath) ? null : keyStorePath;
            this.keyStorePassword = keyStorePassword;
            this.keyManagerPassword = isBlank(keyManagerPassword) ? null : keyManagerPassword;
            this.keyStoreType = isBlank(keyStoreType) ? DEFAULT_KEYSTORE_TYPE : keyStoreType;
        }

        static ServerSettings fromEnvironment() {
            return new ServerSettings(
                    setting("host", "SNOWMAN_HOST"),
                    parsePort(setting("port", "SNOWMAN_PORT"), DEFAULT_PORT),
                    parsePort(setting("https.port", "SNOWMAN_HTTPS_PORT"), DEFAULT_HTTPS_PORT),
                    setting("ssl.keystore.path", "SNOWMAN_SSL_KEYSTORE_PATH"),
                    setting("ssl.keystore.password", "SNOWMAN_SSL_KEYSTORE_PASSWORD"),
                    setting("ssl.keymanager.password", "SNOWMAN_SSL_KEYMANAGER_PASSWORD"),
                    setting("ssl.keystore.type", "SNOWMAN_SSL_KEYSTORE_TYPE"));
        }

        private static String setting(String systemProperty, String environmentVariable) {
            String value = System.getProperty(systemProperty);
            return isBlank(value) ? System.getenv(environmentVariable) : value;
        }

        static int parsePort(String value, int defaultPort) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ex) {
                return defaultPort;
            }
        }

        private static boolean isBlank(String value) {
            return value == null || value.trim().isEmpty();
        }

        boolean isTlsEnabled() {
            return keyStorePath != null;
        }

        String getHost() {
            return host;
        }

        int getHttpPort() {
            return httpPort;
        }

        int getHttpsPort() {
            return httpsPort;
        }

        String getKeyStorePath() {
            return keyStorePath;
        }

        String getKeyStorePassword() {
            return keyStorePassword;
        }

        String getKeyManagerPassword() {
            return keyManagerPassword;
        }

        String getKeyStoreType() {
            return keyStoreType;
        }
    }
}
