/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.rest.ClientSystemHttpConfiguration;
import com.mycompany.entapp.snowman.infrastructure.rest.security.PasswordQueryFilter;
import jakarta.servlet.DispatcherType;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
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
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import java.net.URL;
import java.util.EnumSet;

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

        server.setHandler(new GracefulHandler(applicationHandler(System.getenv("MAINTENANCE_MODE"))));
        server.setStopTimeout(8000);
        registerShutdownHook(server);
        server.start();
        server.join();
    }

    static Handler applicationHandler(String maintenance) {
        if ("true".equals(maintenance)) {
            var applicationContext = new XmlWebApplicationContext();
            applicationContext.setConfigLocation("classpath:META-INF/application-context-maintenance.xml");
            var servletContext = new ServletContextHandler("/");
            var dispatcher = new ServletHolder(new DispatcherServlet(applicationContext));
            dispatcher.setInitOrder(1);
            servletContext.addServlet(dispatcher, "/");
            servletContext.addFilter(new FilterHolder(new PasswordQueryFilter()), "/health",
                EnumSet.of(DispatcherType.REQUEST));
            return maintenanceHandler(servletContext);
        }
        if (maintenance != null && !"false".equals(maintenance)) {
            throw new IllegalArgumentException("MAINTENANCE_MODE must be true or false");
        }
        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setDescriptor(getResource("webapp/WEB-INF/web.xml"));
        webAppContext.setBaseResourceAsString(getResource("webapp"));
        webAppContext.setContextPath("/");
        webAppContext.setParentLoaderPriority(true);
        webAppContext.setThrowUnavailableOnStartupException(true);

        return webAppContext;
    }

    static Handler maintenanceHandler(Handler healthHandler) {
        return new Handler.Wrapper(healthHandler) {
            @Override
            public boolean handle(Request request, Response response, Callback callback) throws Exception {
                String path = request.getHttpURI().getCanonicalPath();
                if ("/health".equals(path) || "/health/".equals(path)) {
                    return super.handle(request, response, callback);
                }
                response.setStatus(503);
                response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
                response.getHeaders().put(HttpHeader.RETRY_AFTER, "60");
                response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
                Content.Sink.write(response, true, "{\"status\":\"DRAINED\"}", callback);
                return true;
            }
        };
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
