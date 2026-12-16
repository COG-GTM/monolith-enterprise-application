/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.config.SnowmanApplicationConfig;
import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanAccessFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanErrorHandler;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.eclipse.jetty.ee10.servlet.FilterHolder;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

import java.util.EnumSet;

public class EnterpriseApplication {

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {
        try {
            boolean localDemo = args.length == 2 && "--local-demo".equals(args[1]);
            if ((args.length == 1 || localDemo) && "migrate".equals(args[0])) {
                DatabaseMigration.run(RuntimeSettings.database(System.getenv()), localDemo);
                return;
            }
            if (args.length != 0) {
                throw new RuntimeSettings.InvalidSetting("Usage: java -jar Snowman-jar-with-dependencies.jar [migrate [--local-demo]]");
            }
            serve(RuntimeSettings.load(System.getenv(), System.getProperty("port")), new SnowmanAccessFilter());
        } catch (RuntimeSettings.InvalidSetting e) {
            System.err.println("Configuration error: " + e.getMessage());
            System.exit(2);
        }
    }

    static void serve(RuntimeSettings settings, Filter accessFilter) throws Exception {
        Server server = new Server();
        server.setOpenEarly(false);
        server.setStopTimeout(8_000);
        server.setErrorHandler(new SnowmanErrorHandler());

        ServerConnector connector = new ServerConnector(server);
        connector.setHost("0.0.0.0");
        connector.setPort(settings.port());
        server.addConnector(connector);

        var spring = new AnnotationConfigWebApplicationContext();
        spring.register(SnowmanApplicationConfig.class);
        settings.configure(spring);

        ServletContextHandler web = new ServletContextHandler();
        web.setContextPath("/");
        web.setErrorHandler(new SnowmanErrorHandler());
        web.addFilter(new FilterHolder(accessFilter), "/*", EnumSet.of(DispatcherType.REQUEST));
        ServletHolder dispatcher = new ServletHolder(new DispatcherServlet(spring));
        dispatcher.setInitOrder(1);
        web.addServlet(dispatcher, "/");

        GracefulHandler graceful = new GracefulHandler();
        graceful.setHandler(web);
        server.setHandler(graceful);
        try {
            server.start();
        } catch (Exception | Error failure) {
            stop(server, spring);
            throw failure;
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(server, spring), "snowman-shutdown"));
        server.join();
    }

    private static void stop(Server server, AnnotationConfigWebApplicationContext spring) {
        try {
            try {
                server.stop();
            } finally {
                spring.close();
            }
            System.out.println("Shutdown complete: Jetty stopped and Spring context closed");
        } catch (Exception e) {
            System.err.println("Snowman shutdown failed: " + e.getClass().getSimpleName());
        }
    }
}
