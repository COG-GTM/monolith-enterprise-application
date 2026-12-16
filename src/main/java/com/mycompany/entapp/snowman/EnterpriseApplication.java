/*
 * |-------------------------------------------------
 * | Copyright © 2017 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman;

import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanAccessFilter;
import com.mycompany.entapp.snowman.infrastructure.rest.SnowmanErrorHandler;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import org.eclipse.jetty.ee10.webapp.AbstractConfiguration;
import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.embedded.jetty.JettyServletWebServerFactory;
import org.springframework.boot.web.server.PortInUseException;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class EnterpriseApplication {

    private static final String SHUTDOWN_COMPLETE = "Shutdown complete: Jetty stopped and Spring context closed";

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
        var application = new SpringApplication(EnterpriseApplication.class);
        application.setApplicationContextFactory(webApplicationType -> new SnowmanWebContext());
        application.addInitializers(context -> {
            settings.configure(context);
            var registration = new FilterRegistrationBean<>(accessFilter);
            registration.addUrlPatterns("/*");
            registration.setDispatcherTypes(DispatcherType.REQUEST);
            context.getBeanFactory().registerSingleton("snowmanAccessFilterRegistration", registration);
        });
        try {
            application.run();
        } catch (RuntimeException failure) {
            PortInUseException.ifPortBindingException(failure, cause -> {
                System.err.println(cause);
                if (failure.getSuppressed().length == 0) {
                    System.out.println(SHUTDOWN_COMPLETE);
                }
            });
            throw failure;
        }
    }

    @Bean
    WebServerFactoryCustomizer<JettyServletWebServerFactory> snowmanJetty() {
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

    private static class SnowmanWebContext extends AnnotationConfigServletWebServerApplicationContext {
        @Override
        protected void doClose() {
            boolean active = isActive();
            super.doClose();
            if (active) {
                System.out.println(SHUTDOWN_COMPLETE);
            }
        }
    }
}
