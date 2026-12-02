package com.mycompany.entapp.snowman.domain.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.Semaphore;

@Component
public class UnsignedApiReadBudget {

    public static final int DEFAULT_LIMIT = 4;
    public static final int MAX_LOOKUP_WORKERS = 16;
    public static final String RETRY_AFTER_SECONDS = "1";

    private final Semaphore permits;

    public UnsignedApiReadBudget(@Value("${api.unsigned.maxConcurrentReads:4}") int limit,
            @Value("${jdbc.maximumPoolSize:10}") int maximumPoolSize) {
        if (limit < 1) {
            throw new IllegalArgumentException("API_UNSIGNED_MAX_CONCURRENT_READS must be positive");
        }
        permits = new Semaphore(Math.min(limit, Math.min(maximumPoolSize, MAX_LOOKUP_WORKERS) - 1));
    }

    public boolean tryAcquire() {
        return permits.tryAcquire();
    }

    public void release() {
        permits.release();
    }
}
