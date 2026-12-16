package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component
public class SnowmanDbHealthIndicator implements HealthIndicator {

    private final HealthCheck healthCheck;

    public SnowmanDbHealthIndicator(HealthCheck healthCheck) {
        this.healthCheck = healthCheck;
    }

    @Override
    public Health health() {
        return (healthCheck.getHealthStatus() == HealthStatus.UP ? Health.up() : Health.down()).build();
    }
}
