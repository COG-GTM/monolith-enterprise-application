/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.config.SnowmanConfiguration;
import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanAccessFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanErrorHandler;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.eclipse.jetty.ee10.webapp.AbstractConfiguration;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.LifecycleAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.web.embedded.jetty.JettyServletWebServerFactory;
import org.springframework.boot.web.embedded.jetty.JettyWebServer;
import org.springframework.boot.web.server.GracefulShutdownCallback;
import org.springframework.boot.web.server.GracefulShutdownResult;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.MapPropertySource;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
                throw new RuntimeSettings.InvalidSetting("Usage: java -jar Snowman.jar [migrate [--local-demo]]");
            }
            serve(RuntimeSettings.load(System.getenv(), System.getProperty("port")), new SnowmanAccessFilter());
        } catch (RuntimeSettings.InvalidSetting e) {
            System.err.println("Configuration error: " + e.getMessage());
            System.exit(2);
        }
    }

    static void serve(RuntimeSettings settings, Filter accessFilter) {
        var application = webApplication(settings.port(), accessFilter, ApplicationComponents.class);
        application.addInitializers(settings::configure);
        var webBootstrap = application.run().getBean(WebBootstrap.class);
        SpringApplication.getShutdownHandlers().add(webBootstrap::reportShutdown);
    }

    static SpringApplication webApplication(int port, Filter accessFilter, Class<?> mvcConfiguration) {
        var application = new SpringApplication(mvcConfiguration, WebBootstrap.class, OperationalEndpoints.class);
        application.setBannerMode(Banner.Mode.OFF);
        application.addInitializers((ConfigurableApplicationContext context) -> {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("snowmanWebRuntime", Map.of(
                    "server.address", "0.0.0.0",
                    "server.port", port,
                    "server.shutdown", "graceful",
                    "spring.lifecycle.timeout-per-shutdown-phase", "7500ms",
                    "spring.mvc.servlet.load-on-startup", 1
            )));
            OperationalEndpoints.configure(context.getEnvironment(), port);
            var registration = new FilterRegistrationBean<>(accessFilter);
            registration.setName("snowmanAccessFilter");
            registration.setUrlPatterns(List.of("/*"));
            registration.setDispatcherTypes(DispatcherType.REQUEST);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            context.addBeanFactoryPostProcessor(factory ->
                    factory.registerSingleton("snowmanAccessFilterRegistration", registration));
        });
        return application;
    }

    @ComponentScan(basePackageClasses = EnterpriseApplication.class)
    @Import(SnowmanConfiguration.class)
    static class ApplicationComponents {
    }

    @ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            LifecycleAutoConfiguration.class})
    static class WebBootstrap {
        private final ShutdownThreadPool workers = new ShutdownThreadPool();
        private volatile boolean jettyStopFailed;

        void reportShutdown() {
            if (jettyStopFailed) {
                return;
            }
            if (workers.hasLiveThreads()) {
                System.err.println("Shutdown incomplete: Jetty workers still running");
            } else {
                System.out.println("Shutdown resources closed: Jetty and Spring context");
            }
        }

        @Bean
        JettyServletWebServerFactory jettyServletWebServerFactory() {
            var factory = new JettyServletWebServerFactory() {
                @Override
                protected JettyWebServer getJettyWebServer(Server server) {
                    var graceful = new GracefulHandler(server.getHandler());
                    server.setHandler(graceful);
                    return new JettyWebServer(server, getPort() >= 0) {
                        @Override
                        public void shutDownGracefully(GracefulShutdownCallback callback) {
                            var drain = graceful.shutdown();
                            for (var connector : server.getConnectors()) {
                                if (connector instanceof ServerConnector listener) {
                                    listener.setAccepting(false);
                                    listener.close();
                                }
                            }
                            System.out.println("Shutdown drain started");
                            drain.copy().orTimeout(7, TimeUnit.SECONDS).whenComplete((ignored, failure) -> {
                                if (failure == null) {
                                    System.out.println("Shutdown drain completed");
                                    callback.shutdownComplete(GracefulShutdownResult.IDLE);
                                } else {
                                    System.err.println(failure instanceof TimeoutException
                                            ? "Shutdown drain timed out" : "Shutdown drain failed");
                                    callback.shutdownComplete(GracefulShutdownResult.REQUESTS_ACTIVE);
                                }
                            });
                        }

                        @Override
                        public void stop() {
                            try {
                                try {
                                    super.stop();
                                } finally {
                                    destroy();
                                }
                            } catch (RuntimeException | Error failure) {
                                jettyStopFailed = true;
                                System.err.println("Shutdown Jetty stop failed: " + failure.getClass().getSimpleName());
                                throw failure;
                            }
                        }
                    };
                }
            };
            workers.setStopTimeout(1_000);
            factory.setThreadPool(workers);
            return factory;
        }

        @Bean
        WebServerFactoryCustomizer<JettyServletWebServerFactory> snowmanJettyErrors() {
            return factory -> {
                factory.addServerCustomizers(server -> server.setErrorHandler(new SnowmanErrorHandler()));
                factory.addConfigurations(new AbstractConfiguration(new AbstractConfiguration.Builder()) {
                    @Override
                    public void configure(WebAppContext context) {
                        context.setErrorHandler(new SnowmanErrorHandler());
                    }
                });
            };
        }
    }

    private static final class ShutdownThreadPool extends QueuedThreadPool {
        private final Set<Thread> threads = ConcurrentHashMap.newKeySet();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = super.newThread(runnable);
            threads.add(thread);
            return thread;
        }

        @Override
        protected void removeThread(Thread thread) {
            super.removeThread(thread);
            threads.remove(thread);
        }

        boolean hasLiveThreads() {
            return threads.stream().anyMatch(Thread::isAlive);
        }
    }
}
