package com.mycompany.entapp.snowman.infrastructure.scheduling;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportResource;
import org.springframework.core.type.AnnotatedTypeMetadata;

@Configuration(proxyBeanMethods = false)
@Conditional(QuartzSchedulingConfiguration.Enabled.class)
@ImportResource("classpath:META-INF/application-context-scheduling.xml")
public class QuartzSchedulingConfiguration {

    static class Enabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return switch (context.getEnvironment().getProperty("QUARTZ_ENABLED", "true")) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException("QUARTZ_ENABLED must be true or false");
            };
        }
    }
}
