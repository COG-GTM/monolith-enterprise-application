/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.rest.ClientSystemHttpConfiguration;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.eclipse.jetty.util.Callback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;

public class EnterpriseApplication {

    private static final Logger LOGGER = LoggerFactory.getLogger(EnterpriseApplication.class);
    private static final int DEFAULT_PORT = 8090;
    private static final long SHUTDOWN_DEADLINE_MS = 8500;

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {
        ClientSystemHttpConfiguration.disableAutomaticRetries();

        final Server server = new Server();

        final ServerConnector serverConnector = new ServerConnector(server);

        serverConnector.setPort(resolvePort(System.getenv("PORT"), System.getProperty("port")));

        server.setConnectors(new Connector[]{serverConnector});

        server.setHandler(new GracefulHandler(applicationHandler(System.getenv("APP_DRAINED"))));
        server.setStopTimeout(8000);
        registerShutdownHook(server);
        server.start();
        server.join();
    }

    static Handler applicationHandler(String drained) {
        if ("true".equals(drained)) {
            return new Handler.Abstract() {
                @Override
                public boolean handle(Request request, Response response, Callback callback) {
                    response.setStatus(503);
                    response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
                    response.getHeaders().put(HttpHeader.RETRY_AFTER, "60");
                    response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
                    Content.Sink.write(response, true, "{\"status\":\"DRAINED\"}", callback);
                    return true;
                }
            };
        }
        if (drained != null && !"false".equals(drained)) {
            throw new IllegalArgumentException("APP_DRAINED must be true or false");
        }
        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setDescriptor(getResource("webapp/WEB-INF/web.xml"));
        webAppContext.setBaseResourceAsString(getResource("webapp"));
        webAppContext.setContextPath("/");
        webAppContext.setParentLoaderPriority(true);
        webAppContext.setThrowUnavailableOnStartupException(true);

        return webAppContext;
    }

    static void registerShutdownHook(Server server) {
        Runtime runtime = Runtime.getRuntime();
        runtime.addShutdownHook(new Thread(() -> {
            var watchdog = new Thread(() -> {
                try {
                    Thread.sleep(SHUTDOWN_DEADLINE_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                runtime.halt(1);
            }, "snowman-shutdown-deadline");
            watchdog.setDaemon(true);
            watchdog.start();
            try {
                server.stop();
            } catch (Exception e) {
                LOGGER.error("Server shutdown failed", e);
            }
        }, "snowman-shutdown"));
    }

    private static String getResource(String resourceName) {
        URL resourceURL = EnterpriseApplication.class.getClassLoader().getResource(resourceName);
        if (resourceURL == null) {
            throw new RuntimeException("Unable to fetch specified resource: " + resourceName);
        }
        return resourceURL.toString();
    }

    static int resolvePort(String port, String legacyPort) {
        if (port != null && !port.isBlank()) {
            return Integer.parseInt(port);
        }
        try {
            return Integer.parseInt(legacyPort);
        } catch (NumberFormatException e) {
            return DEFAULT_PORT;
        }
    }
}
