/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.rest.ClientSystemHttpConfiguration;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.GracefulHandler;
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

        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setDescriptor(getResource("webapp/WEB-INF/web.xml"));
        webAppContext.setBaseResourceAsString(getResource("webapp"));
        webAppContext.setContextPath("/");
        webAppContext.setParentLoaderPriority(true);
        webAppContext.setThrowUnavailableOnStartupException(true);

        server.setHandler(new GracefulHandler(webAppContext));
        server.setStopTimeout(8000);
        registerShutdownHook(server);
        server.start();

        server.join();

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
