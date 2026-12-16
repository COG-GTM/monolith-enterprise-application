package com.mycompany.entapp.snowman.config;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ActuatorHealthConfig {

    @Bean
    HealthIndicator snowmanDatabaseHealthIndicator(HealthCheck healthCheck) {
        return () -> healthCheck.getHealthStatus() == HealthStatus.UP
            ? Health.up().build()
            : Health.down().build();
    }
}
