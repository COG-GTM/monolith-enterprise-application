package com.mycompany.entapp.snowman.infrastructure.management;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.healthcheck.HealthStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

@Component
public class SnowmanDbHealthIndicator implements HealthIndicator {

    private final HealthCheck healthCheck;
    private final long cacheTtlNanos;
    private final LongSupplier nanoTime;
    private Health cachedHealth;
    private long checkedAt;
    private CompletableFuture<Health> inFlight;

    @Autowired
    public SnowmanDbHealthIndicator(HealthCheck healthCheck,
                                    @Value("${snowman.readiness.cache-ttl-ms:5000}") long cacheTtlMs) {
        this(healthCheck, cacheTtlMs, System::nanoTime);
    }

    SnowmanDbHealthIndicator(HealthCheck healthCheck, long cacheTtlMs, LongSupplier nanoTime) {
        if (cacheTtlMs < 0) {
            throw new IllegalArgumentException("snowman.readiness.cache-ttl-ms must not be negative");
        }
        this.healthCheck = healthCheck;
        this.cacheTtlNanos = TimeUnit.MILLISECONDS.toNanos(cacheTtlMs);
        this.nanoTime = nanoTime;
    }

    @Override
    public Health health() {
        CompletableFuture<Health> result;
        boolean checkRequired;
        synchronized (this) {
            long now = nanoTime.getAsLong();
            if (cachedHealth != null && now - checkedAt < cacheTtlNanos) {
                return cachedHealth;
            }
            checkRequired = inFlight == null;
            if (checkRequired) {
                inFlight = new CompletableFuture<>();
            }
            result = inFlight;
        }
        if (!checkRequired) {
            return result.join();
        }
        try {
            Health health = (healthCheck.getHealthStatus() == HealthStatus.UP ? Health.up() : Health.down()).build();
            synchronized (this) {
                cachedHealth = health;
                checkedAt = nanoTime.getAsLong();
                result.complete(health);
                inFlight = null;
            }
            return health;
        } catch (RuntimeException | Error failure) {
            synchronized (this) {
                result.completeExceptionally(failure);
                inFlight = null;
            }
            throw failure;
        }
    }
}
