package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Health;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SnowmanDbHealthIndicatorUTest {

    @Test
    void reportsTheExistingDatabaseCheckStatusWithoutDetails() {
        var healthCheck = mock(HealthCheck.class);
        var indicator = new SnowmanDbHealthIndicator(healthCheck, 0);
        when(healthCheck.getHealthStatus()).thenReturn(HealthStatus.UP, HealthStatus.DOWN);

        assertEquals(Health.up().build(), indicator.health());
        assertEquals(Health.down().build(), indicator.health());
    }

    @Test
    void cachesUpAndDownUntilTheTtlExpires() {
        var healthCheck = mock(HealthCheck.class);
        var now = new AtomicLong();
        var indicator = new SnowmanDbHealthIndicator(healthCheck, 5000, now::get);
        when(healthCheck.getHealthStatus()).thenReturn(HealthStatus.UP, HealthStatus.DOWN, HealthStatus.UP);

        assertEquals(Health.up().build(), indicator.health());
        now.set(TimeUnit.MILLISECONDS.toNanos(4999));
        assertEquals(Health.up().build(), indicator.health());
        verify(healthCheck).getHealthStatus();

        now.set(TimeUnit.MILLISECONDS.toNanos(5000));
        assertEquals(Health.down().build(), indicator.health());
        now.set(TimeUnit.MILLISECONDS.toNanos(9999));
        assertEquals(Health.down().build(), indicator.health());
        now.set(TimeUnit.MILLISECONDS.toNanos(10000));
        assertEquals(Health.up().build(), indicator.health());
        verify(healthCheck, times(3)).getHealthStatus();
    }

    @Test
    void concurrentRequestsShareOneDatabaseCheckEvenWithoutCaching() throws Exception {
        var healthCheck = mock(HealthCheck.class);
        var checking = new CountDownLatch(1);
        var joined = new CountDownLatch(1);
        var clockReads = new AtomicInteger();
        var indicator = new SnowmanDbHealthIndicator(healthCheck, 0, () -> {
            if (clockReads.incrementAndGet() == 2) {
                joined.countDown();
            }
            return 0;
        });
        when(healthCheck.getHealthStatus()).thenAnswer(invocation -> {
            checking.countDown();
            assertTrue(joined.await(5, TimeUnit.SECONDS));
            return HealthStatus.UP;
        });

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(indicator::health);
            assertTrue(checking.await(5, TimeUnit.SECONDS));
            var second = executor.submit(indicator::health);

            assertEquals(Health.up().build(), first.get(5, TimeUnit.SECONDS));
            assertEquals(Health.up().build(), second.get(5, TimeUnit.SECONDS));
            verify(healthCheck).getHealthStatus();
        }
    }
}
