package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SnowmanDbHealthIndicatorUTest {

    @Test
    void reportsTheExistingDatabaseCheckStatusWithoutDetails() {
        var healthCheck = mock(HealthCheck.class);
        var indicator = new SnowmanDbHealthIndicator(healthCheck);
        when(healthCheck.getHealthStatus()).thenReturn(HealthStatus.UP, HealthStatus.DOWN);

        assertEquals(Health.up().build(), indicator.health());
        assertEquals(Health.down().build(), indicator.health());
    }
}
