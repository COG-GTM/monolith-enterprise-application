/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.context.support.XmlWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;

public class EnterpriseApplication {

    private EnterpriseApplication() {
    }

    public static void main(String[] args) throws Exception {
        try {
            if (args.length == 1 && "migrate".equals(args[0])) {
                DatabaseMigration.run(RuntimeSettings.database(System.getenv()));
                return;
            }
            if (args.length != 0) {
                throw new RuntimeSettings.InvalidSetting("Usage: java -jar Snowman-jar-with-dependencies.jar [migrate]");
            }
            serve(RuntimeSettings.load(System.getenv(), System.getProperty("port")));
        } catch (RuntimeSettings.InvalidSetting e) {
            System.err.println("Configuration error: " + e.getMessage());
            System.exit(2);
        }
    }

    private static void serve(RuntimeSettings settings) throws Exception {
        Server server = new Server();
        server.setStopTimeout(8_000);

        ServerConnector connector = new ServerConnector(server);
        connector.setHost("0.0.0.0");
        connector.setPort(settings.port());
        server.addConnector(connector);

        XmlWebApplicationContext spring = new XmlWebApplicationContext();
        spring.setConfigLocation("classpath:/META-INF/application-context.xml");
        spring.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("snowmanRuntime", settings.properties()));

        ServletContextHandler web = new ServletContextHandler();
        web.setContextPath("/");
        ServletHolder dispatcher = new ServletHolder(new DispatcherServlet(spring));
        dispatcher.setInitOrder(1);
        web.addServlet(dispatcher, "/");

        GracefulHandler graceful = new GracefulHandler();
        graceful.setHandler(web);
        server.setHandler(graceful);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(server, spring), "snowman-shutdown"));
        server.start();
        server.join();
    }

    private static void stop(Server server, XmlWebApplicationContext spring) {
        try {
            server.stop();
            spring.close();
            System.out.println("Shutdown complete: Jetty stopped and Spring context closed");
        } catch (Exception e) {
            System.err.println("Snowman shutdown failed: " + e.getClass().getSimpleName());
        }
    }
}
