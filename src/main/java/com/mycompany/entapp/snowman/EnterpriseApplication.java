/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.rest.ClientSystemHttpConfiguration;
import com.mycompany.entapp.snowman.infrastructure.rest.security.CloudRunIapFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.PasswordQueryFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.RequestBodyLimitFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.security.UserOwnership;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.servlet.ErrorHandler;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.http.HttpFields;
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
import java.nio.ByteBuffer;
import java.util.EnumSet;
import java.util.function.IntConsumer;

public class EnterpriseApplication {

    private static final Logger LOGGER = LoggerFactory.getLogger(EnterpriseApplication.class);
    private static final int DEFAULT_PORT = 8090;
    private static final long SHUTDOWN_DEADLINE_MS = 8500;

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {
        run(port -> {});
    }

    static void run(IntConsumer onListening) throws Exception {
        UserOwnership.fromEnvironment();
        ClientSystemHttpConfiguration.disableAutomaticRetries();

        final Server server = new Server();
        server.setErrorHandler(iapAwareErrorHandler());

        final ServerConnector serverConnector = httpConnector(server,
            resolvePort(System.getenv("PORT"), System.getProperty("port")), System.getenv("HTTP_BIND_ADDRESS"));

        server.setConnectors(new Connector[]{serverConnector});

        server.setHandler(new GracefulHandler(rejectTraceMethods(applicationHandler(System.getenv("MAINTENANCE_MODE")))));
        server.setStopTimeout(8000);
        registerShutdownHook(server);
        server.start();
        onListening.accept(serverConnector.getLocalPort());
        server.join();
    }

    private static Handler rejectTraceMethods(Handler handler) {
        return new Handler.Wrapper(handler) {
            @Override
            public boolean handle(Request request, Response response, Callback callback) throws Exception {
                String method = request.getMethod();
                if ("TRACE".equalsIgnoreCase(method) || "TRACK".equalsIgnoreCase(method)) {
                    response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                    response.getHeaders().put(HttpHeader.ALLOW, "GET, HEAD, POST, DELETE, OPTIONS");
                    callback.succeeded();
                    return true;
                }
                return super.handle(request, response, callback);
            }
        };
    }

    static Handler applicationHandler(String maintenance) {
        if ("true".equals(maintenance)) {
            var applicationContext = new XmlWebApplicationContext();
            applicationContext.setConfigLocation("classpath:META-INF/application-context-maintenance.xml");
            var servletContext = new ServletContextHandler("/");
            var dispatcher = new ServletHolder(new DispatcherServlet(applicationContext));
            dispatcher.setInitOrder(1);
            servletContext.addServlet(dispatcher, "/");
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
        webAppContext.setErrorHandler(iapAwareErrorHandler());
        webAppContext.setMaxFormContentSize(RequestBodyLimitFilter.configuredMaxBytes());
        return webAppContext;
    }

    static ErrorHandler iapAwareErrorHandler() {
        var errorHandler = new ErrorHandler() {
            private final String defaultCacheControl = getCacheControl();

            @Override
            public boolean handle(Request request, Response response, Callback callback) {
                if (CloudRunIapFilter.hasVerifiedCaller(request::getAttribute)) {
                    response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
                    response.getHeaders().add(HttpHeader.VARY, CloudRunIapFilter.ASSERTION_HEADER);
                } else if (defaultCacheControl != null) {
                    response.getHeaders().put(HttpHeader.CACHE_CONTROL, defaultCacheControl);
                }
                response.write(true, null, callback);
                return true;
            }

            @Override
            public ByteBuffer badMessageError(int status, String message, HttpFields.Mutable headers) {
                return null;
            }
        };
        errorHandler.setCacheControl(null);
        return errorHandler;
    }

    static Handler maintenanceHandler(ServletContextHandler context) {
        return maintenanceHandler(context, new CloudRunIapFilter());
    }

    static Handler maintenanceHandler(ServletContextHandler context, CloudRunIapFilter iapFilter) {
        context.setErrorHandler(iapAwareErrorHandler());
        var dispatchers = EnumSet.of(DispatcherType.REQUEST);
        context.addFilter(new FilterHolder(new PasswordQueryFilter()), "/*", dispatchers);
        context.addFilter(new FilterHolder(iapFilter), "/*", dispatchers);
        Filter maintenance = (request, response, chain) -> {
            String path = ((HttpServletRequest) request).getServletPath();
            if ("/health".equals(path) || "/health/".equals(path)) {
                chain.doFilter(request, response);
                return;
            }
            var httpResponse = (HttpServletResponse) response;
            httpResponse.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            httpResponse.setContentType("application/json");
            httpResponse.setHeader(HttpHeader.RETRY_AFTER.asString(), "60");
            httpResponse.setHeader(HttpHeader.CACHE_CONTROL.asString(), "no-store");
            httpResponse.getWriter().write("{\"status\":\"DRAINED\"}");
        };
        context.addFilter(new FilterHolder(maintenance), "/*", dispatchers);
        return context;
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

    static ServerConnector httpConnector(Server server, int port, String address) {
        var connector = new ServerConnector(server);
        connector.setPort(port);
        if (address != null && !address.isBlank()) {
            connector.setHost(address.trim());
        }
        return connector;
    }
}
